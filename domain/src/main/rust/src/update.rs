//! GitHub updates have their own connection pool, never a JM session or route.
use anyhow::{anyhow, ensure, Context, Result};
use percent_encoding::percent_decode_str;
use regex::Regex;
use reqwest::{Client, Response, StatusCode, Url};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    io::SeekFrom,
    path::Path,
    sync::{LazyLock, Mutex, MutexGuard},
    time::{Duration, Instant},
};
use tokio::{
    fs::File,
    io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt, BufWriter},
};

static HTTP: LazyLock<reqwest::Result<Client>> = LazyLock::new(|| {
    Client::builder()
        .user_agent("jmcomic-next-android")
        .https_only(true)
        .connect_timeout(Duration::from_secs(8))
        .read_timeout(Duration::from_secs(12))
        .build()
});

fn client() -> Result<&'static Client> {
    HTTP.as_ref().map_err(|_| anyhow!("无法启动更新服务"))
}

// Don't send a redirected URL containing GitHub's temporary download token to the UI.
fn network_error(error: reqwest::Error) -> anyhow::Error {
    if error.is_timeout() {
        anyhow!("GitHub 连接超时，请稍后重试")
    } else if error.is_decode() {
        anyhow!("GitHub 返回的数据不完整或格式无效")
    } else {
        anyhow!("无法连接 GitHub，请检查网络后重试")
    }
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub(crate) enum Command {
    Latest {
        api: String,
        releases: String,
        abis: Vec<String>,
        current: String,
    },
    Cached {
        directory: String,
        abis: Vec<String>,
        current: String,
    },
    Prepare {
        file: String,
        url: String,
    },
    Advance {
        file: String,
    },
    Close {
        file: String,
    },
}

pub(crate) async fn execute(command: Command) -> Result<Value> {
    match command {
        Command::Latest {
            api,
            releases,
            abis,
            current,
        } => latest(&api, &releases, &abis, &current).await,
        Command::Cached {
            directory,
            abis,
            current,
        } => cached(Path::new(&directory), &abis, &current).await,
        Command::Prepare { file, url } => {
            let path = Path::new(&file);
            ensure!(
                path.extension().is_some_and(|ext| ext == "part")
                    && path
                        .parent()
                        .and_then(Path::file_name)
                        .is_some_and(|dir| dir == "updates"),
                "安装包临时路径无效"
            );
            let mut tasks = tasks();
            ensure!(!tasks.contains_key(&file), "更新任务已经存在");
            tasks.insert(file, Some(Task::Ready(url)));
            Ok(Value::Null)
        }
        Command::Advance { file } => advance(&file).await,
        Command::Close { file } => {
            tasks().remove(&file);
            Ok(Value::Null)
        }
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct Release {
    tag_name: String,
    name: Option<String>,
    html_url: Option<String>,
    body: Option<String>,
    assets: Vec<Asset>,
}

#[derive(Deserialize)]
struct Asset {
    name: String,
    browser_download_url: String,
}

fn version(value: &str) -> Option<&str> {
    value.split_whitespace().find_map(|part| {
        let number = part
            .trim_start_matches(['v', 'V'])
            .split(['-', '+'])
            .next()?;
        number
            .split('.')
            .all(|v| v.parse::<i32>().is_ok())
            .then_some(number)
    })
}

// Match the filename emitted in app/build.gradle.kts. splitn preserves x86_64.
// For each build type prefer supported splits, in Android order, then universal.
fn package<'a>(name: &'a str, abis: &[String]) -> Option<(&'a str, usize)> {
    let (stem, ext) = name.rsplit_once('.')?;
    let mut fields = stem.splitn(4, '_');
    if !ext.eq_ignore_ascii_case("apk") || !fields.next()?.eq_ignore_ascii_case("jmnext") {
        return None;
    }
    let number = fields.next()?.strip_prefix(['v', 'V'])?;
    if version(number)? != number {
        return None;
    }
    let build = match fields.next()?.to_ascii_lowercase().as_str() {
        "release" => 0,
        "debug" => abis.len() + 1,
        _ => return None,
    };
    let cpu = match fields.next() {
        Some(cpu) => abis.iter().position(|abi| abi.eq_ignore_ascii_case(cpu))?,
        None => abis.len(),
    };
    Some((number, build + cpu))
}

fn select<'a>(assets: &'a [Asset], version: &str, abis: &[String]) -> Option<&'a Asset> {
    assets
        .iter()
        .filter_map(|asset| {
            let (number, rank) = package(&asset.name, abis)?;
            (number == version && asset.browser_download_url.starts_with("https://"))
                .then_some((rank, asset))
        })
        .min_by_key(|(rank, _)| *rank)
        .map(|(_, asset)| asset)
}

fn version_key(value: &str) -> Result<Vec<i32>> {
    let number = version(value).context("无法读取应用版本号")?;
    let mut digits: Vec<_> = number
        .split('.')
        .map(str::parse::<i32>)
        .collect::<std::result::Result<_, _>>()?;
    while digits.last() == Some(&0) {
        digits.pop();
    }
    Ok(digits)
}

async fn cached(directory: &Path, abis: &[String], current: &str) -> Result<Value> {
    ensure!(
        directory.file_name().is_some_and(|dir| dir == "updates"),
        "安装包目录无效"
    );
    let mut entries = match tokio::fs::read_dir(directory).await {
        Ok(entries) => entries,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(json!([])),
        Err(e) => return Err(e).context("无法打开安装包目录"),
    };
    let current = version_key(current)?;
    let mut rows = Vec::new();
    while let Some(entry) = entries.next_entry().await? {
        let Ok(name) = entry.file_name().into_string() else {
            continue;
        };
        let Some((version, rank)) = package(&name, abis) else {
            continue;
        };
        let key = version_key(version)?;
        if key > current && entry.file_type().await?.is_file() {
            rows.push((
                std::cmp::Reverse(key),
                rank,
                json!({"version":version, "fileName":name}),
            ));
        }
    }
    rows.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.cmp(&b.1)));
    Ok(Value::Array(
        rows.into_iter().map(|(_, _, row)| row).collect(),
    ))
}

impl Release {
    fn model(&self, releases: &str, abis: &[String], current: &str) -> Result<Value> {
        let name = self.name.as_deref().unwrap_or_default();
        let version = version(&self.tag_name)
            .or_else(|| version(name))
            .context("未读取到 Release 版本号")?;
        let asset = select(&self.assets, version, abis);
        let has_update = version_key(version)? > version_key(current)?;
        let url = match self.html_url.as_deref() {
            Some(url) if !url.trim().is_empty() => url.to_owned(),
            _ if self.tag_name.is_empty() => releases.to_owned(),
            _ => format!("{releases}/tag/{}", self.tag_name),
        };
        Ok(json!({
            "version": version,
            "hasUpdate": has_update,
            "name": name,
            "url": url,
            "body": self.body.as_deref().unwrap_or_default(),
            "downloadUrl": asset.map_or("", |a| a.browser_download_url.as_str()),
            "fileName": asset.map_or("", |a| a.name.as_str()),
        }))
    }
}

const METADATA_TIMEOUT: Duration = Duration::from_secs(20);

async fn latest(api: &str, releases: &str, abis: &[String], current: &str) -> Result<Value> {
    let response = client()?
        .get(api)
        .header("Accept", "application/vnd.github+json")
        .timeout(METADATA_TIMEOUT)
        .send()
        .await
        .map_err(network_error)?;
    let status = response.status();
    let release = match status {
        StatusCode::FORBIDDEN | StatusCode::TOO_MANY_REQUESTS => {
            drop(response);
            from_web(releases).await?
        }
        _ => {
            ensure!(status.is_success(), "GitHub 返回 HTTP {}", status.as_u16());
            response.json::<Release>().await.map_err(network_error)?
        }
    };
    release.model(releases, abis, current)
}

async fn from_web(releases: &str) -> Result<Release> {
    let page = client()?
        .get(format!("{releases}/latest"))
        .timeout(METADATA_TIMEOUT)
        .send()
        .await
        .map_err(network_error)?;
    ensure!(
        page.status().is_success(),
        "无法打开发布页：HTTP {}",
        page.status().as_u16()
    );
    let url = page.url().to_string();
    drop(page);
    let tag = url
        .strip_prefix(&format!("{releases}/tag/"))
        .filter(|tag| !tag.is_empty() && !tag.contains('/'))
        .context("GitHub 发布页未读取到版本号")?;
    let response = client()?
        .get(format!("{releases}/expanded_assets/{tag}"))
        .timeout(METADATA_TIMEOUT)
        .send()
        .await
        .map_err(network_error)?;
    let assets = if response.status().is_success() {
        web_assets(
            &response.text().await.map_err(network_error)?,
            releases,
            tag,
        )?
    } else {
        // The release itself is still usable through the existing “打开发布页” action.
        Vec::new()
    };
    Ok(Release {
        tag_name: percent_decode_str(tag).decode_utf8()?.into_owned(),
        html_url: Some(url),
        assets,
        ..Default::default()
    })
}

fn web_assets(html: &str, releases: &str, tag: &str) -> Result<Vec<Asset>> {
    let base = Url::parse(releases)?;
    let prefix = format!("{releases}/download/{tag}/");
    let href = Regex::new(r#"(?i)\bhref=["']([^"']+\.apk)["']"#)?;
    Ok(href
        .captures_iter(html)
        .filter_map(|m| {
            let url = base.join(&m[1]).ok()?;
            let name = url.as_str().strip_prefix(&prefix)?;
            let name = percent_decode_str(name).decode_utf8().ok()?.into_owned();
            Some(Asset {
                name,
                browser_download_url: url.to_string(),
            })
        })
        .collect())
}

// Android reserves a different .part file for each generation. Taking a task makes
// "advance" exclusive without holding a lock across I/O. Close removes even a
// busy slot, so a cancelled JNI request cannot recreate a stale download.
enum Task {
    Ready(String),
    Reading(Box<Transfer>),
}

type Tasks = HashMap<String, Option<Task>>;
static TASKS: LazyLock<Mutex<Tasks>> = LazyLock::new(Default::default);

fn tasks() -> MutexGuard<'static, Tasks> {
    TASKS.lock().unwrap_or_else(|e| e.into_inner())
}

fn report(file: &str, transfer: Box<Transfer>, speed: u64) -> Result<Value> {
    let progress = json!({
        "done": false,
        "written": transfer.written,
        "total": transfer.total,
        "speed": speed,
    });
    let mut tasks = tasks();
    let slot = tasks.get_mut(file).context("下载任务已取消")?;
    *slot = Some(Task::Reading(transfer));
    Ok(progress)
}

async fn advance(file: &str) -> Result<Value> {
    let task = tasks()
        .get_mut(file)
        .and_then(Option::take)
        .context("下载任务已结束")?;
    let mut transfer = match task {
        Task::Ready(url) => {
            // Give a pause requested during connection setup a chance to stop
            // the body before downloading even a fast, small APK in one turn.
            let transfer = Box::new(Transfer::start(&url, file).await?);
            return report(file, transfer, 0);
        }
        Task::Reading(transfer) => transfer,
    };
    let start = Instant::now();
    let before = transfer.written;
    while let Some(bytes) = transfer.response.chunk().await.map_err(network_error)? {
        transfer
            .output
            .write_all(&bytes)
            .await
            .context("写入更新包失败")?;
        transfer.written += bytes.len() as u64;
        let elapsed = start.elapsed();
        if elapsed >= Duration::from_millis(500) {
            let speed = (transfer.written - before) * 1000 / elapsed.as_millis() as u64;
            return report(file, transfer, speed);
        }
    }
    transfer.finish().await?;
    Ok(json!({ "done": true, "written": transfer.written }))
}

struct Transfer {
    response: Response,
    output: BufWriter<File>,
    total: u64,
    written: u64,
}

impl Transfer {
    async fn start(url: &str, file: &str) -> Result<Self> {
        let response = client()?
            .get(url)
            .header("Accept-Encoding", "identity")
            .send()
            .await
            .map_err(network_error)?;
        ensure!(
            response.status() == StatusCode::OK,
            "下载失败：HTTP {}",
            response.status().as_u16()
        );
        // Never create a new file here: Android may already have cancelled and unlinked it.
        let output = File::options()
            .read(true)
            .write(true)
            .truncate(true)
            .open(file)
            .await
            .context("无法打开更新包临时文件")?;
        Ok(Self {
            total: response.content_length().unwrap_or(0),
            response,
            output: BufWriter::with_capacity(64 * 1024, output),
            written: 0,
        })
    }

    async fn finish(&mut self) -> Result<()> {
        self.output.flush().await.context("无法保存更新包")?;
        let file = self.output.get_mut();
        ensure!(
            self.written >= 26
                && (self.total == 0 || self.total == self.written)
                && file.metadata().await?.len() == self.written,
            "安装包下载不完整，请重试"
        );
        let mut magic = [0; 4];
        file.seek(SeekFrom::Start(0)).await?;
        file.read_exact(&mut magic).await?;
        // A ZIP header alone also matches an interrupted APK. Read at most the
        // end record and maximum ZIP comment. Android verifies the package on install.
        let tail_len = self.written.min(22 + u16::MAX as u64);
        let mut tail = vec![0; tail_len as usize];
        file.seek(SeekFrom::End(-(tail_len as i64))).await?;
        file.read_exact(&mut tail).await?;
        ensure!(
            &magic == b"PK\x03\x04" && has_zip_end(&tail, self.written),
            "下载内容不是完整的 APK，请打开发布页重试"
        );
        Ok(())
    }
}

fn has_zip_end(tail: &[u8], size: u64) -> bool {
    tail.windows(22).enumerate().rev().any(|(index, header)| {
        if !header.starts_with(b"PK\x05\x06") {
            return false;
        }
        let entries = u16::from_le_bytes([header[10], header[11]]);
        let length = u32::from_le_bytes(header[12..16].try_into().unwrap());
        let offset = u32::from_le_bytes(header[16..20].try_into().unwrap());
        let comment = u16::from_le_bytes([header[20], header[21]]) as usize;
        entries > 0
            && index + 22 + comment == tail.len()
            && u64::from(offset) + u64::from(length) + 22 + comment as u64 == size
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const RELEASES: &str = "https://github.com/li1679/JMNext/releases";

    #[test]
    fn release_matches_version_and_prefers_a_compatible_split() -> Result<()> {
        let release: Release = serde_json::from_value(json!({
            "tag_name": "v1.1.0", "name": "JMNext 1.1.0", "body": "notes",
            "html_url": "https://github.com/li1679/JMNext/releases/tag/v1.1.0",
            "assets": [
                {"name":"other.apk", "browser_download_url":"https://example.test/other.apk"},
                {"name":"jmnext_v1.1.0_debug.apk", "browser_download_url":"https://example.test/debug.apk"},
                {"name":"jmnext_v1.1.0_release.apk", "browser_download_url":"https://example.test/release.apk"},
                {"name":"jmnext_v1.1.0_release_armeabi-v7a.apk", "browser_download_url":"https://example.test/32.apk"},
                {"name":"jmnext_v1.1.0_release_arm64-v8a.apk", "browser_download_url":"https://example.test/64.apk"}
            ]
        }))?;
        let universal = release.model(RELEASES, &["x86".into()], "1.0.9")?;
        assert_eq!(universal["version"], "1.1.0");
        assert_eq!(universal["hasUpdate"], true);
        assert_eq!(universal["fileName"], "jmnext_v1.1.0_release.apk");
        assert_eq!(universal["downloadUrl"], "https://example.test/release.apk");
        let arm = release.model(
            RELEASES,
            &["arm64-v8a".into(), "armeabi-v7a".into()],
            "v1.1",
        )?;
        assert_eq!(arm["hasUpdate"], false);
        assert_eq!(arm["downloadUrl"], "https://example.test/64.apk");
        assert!(select(&release.assets[3..], "1.1.0", &["x86".into()]).is_none());
        assert!(select(&release.assets, "1.1", &[]).is_none());
        assert_eq!(
            package("jmnext_v2.1.0_release_x86_64.apk", &["x86_64".into()]),
            Some(("2.1.0", 0))
        );
        assert!(package("jmnext_v2.1.0_release_x86_64.apk", &["x86".into()]).is_none());
        assert!(package("jmnext_v2.1.0_release.apk.part", &[]).is_none());
        assert!(Release::default().model(RELEASES, &[], "1.0.0").is_err());
        Ok(())
    }

    #[test]
    fn normalizes_release_tags_and_missing_patch_parts() -> Result<()> {
        assert!(version_key("v1.2.0")? > version_key("1.1.9")?);
        assert_eq!(version_key("1.1.0-beta")?, version_key("v1.1.0")?);
        assert_eq!(version_key("1.2")?, version_key("1.2.0")?);
        assert!(version_key("1.10.0")? > version_key("1.9.9")?);
        Ok(())
    }

    #[test]
    fn expanded_assets_only_include_apks_from_the_selected_release() -> Result<()> {
        let html = r#"
            <a href="/li1679/JMNext/releases/download/v1.1.0/jmnext_v1.1.0_abc.apk">apk</a>
            <a href="/li1679/JMNext/releases/download/v1.0.0/old.apk">old</a>
        "#;
        let assets = web_assets(html, RELEASES, "v1.1.0")?;
        assert_eq!(assets.len(), 1);
        assert_eq!(assets[0].name, "jmnext_v1.1.0_abc.apk");
        assert_eq!(
            assets[0].browser_download_url,
            format!("{RELEASES}/download/v1.1.0/jmnext_v1.1.0_abc.apk")
        );
        Ok(())
    }

    #[test]
    fn partial_archives_do_not_look_complete() {
        let mut end = [0u8; 22];
        end[..4].copy_from_slice(b"PK\x05\x06");
        end[10] = 1;
        end[12] = 64;
        end[16] = 32;
        assert!(has_zip_end(&end, 32 + 64 + 22));
        assert!(!has_zip_end(&end[..21], 32 + 64 + 21));
        assert!(!has_zip_end(&end, 32 + 63 + 22));
    }
}
