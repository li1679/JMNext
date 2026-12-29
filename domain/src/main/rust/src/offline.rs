//! Offline files are probed only on I/O threads. The worker holds the
//! per-chapter lock for checkpoints and the per-album lock for catalog commits.
use anyhow::{ensure, Context, Result};
use jm_source::images::ImagePage;
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::HashSet,
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
};

const MANIFEST: &str = ".jm-pages.json";

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub(crate) enum Command {
    Checkpoint {
        directory: PathBuf,
        urls: Vec<String>,
        strips: Vec<u32>,
        original: bool,
    },
    Inspect {
        directories: Vec<PathBuf>,
        list: bool,
    },
    Archive {
        names: Vec<String>,
    },
    Locations {
        roots: Vec<PathBuf>,
        album: i32,
        title: String,
        id: i32,
        chapter: String,
        stored: String,
        writing: bool,
    },
    FileName {
        title: String,
        suffix: String,
    },
}

pub(crate) fn plan(command: Command) -> Result<Value> {
    match command {
        Command::Checkpoint {
            directory,
            urls,
            strips,
            original,
        } => checkpoint(&directory, urls, strips, original),
        Command::Inspect { directories, list } => {
            for dir in directories {
                if !dir.is_dir() {
                    continue;
                }
                let pages = match read_optional(&dir.join(MANIFEST))? {
                    Some(bytes) => manifest_pages(&dir, &bytes, list)?,
                    None => legacy_pages(&dir, list)?,
                };
                if pages.count > 0 {
                    return Ok(json!({
                        "directory": dir, "count": pages.count, "bytes": pages.bytes,
                        "names": pages.names
                    }));
                }
            }
            Ok(json!({"count": 0, "bytes": 0, "names": []}))
        }
        Command::Archive { names } => archive(names),
        Command::FileName { title, suffix } => Ok(json!({"name":component(&title,"",&suffix)?})),
        Command::Locations {
            roots,
            album,
            title,
            id,
            chapter,
            stored,
            writing,
        } => {
            let paths = locations(&roots, album, &title, id, &chapter)?;
            let mut candidates = Vec::new();
            if !stored.is_empty() {
                match safe_path(&roots, Path::new(&stored)) {
                    Ok(()) => candidates.push(PathBuf::from(&stored)),
                    Err(e) if writing => return Err(e),
                    Err(_) => (),
                }
            }
            for path in &paths {
                if !candidates.contains(path) {
                    candidates.push(path.clone());
                }
            }
            let target = paths
                .iter()
                .step_by(3)
                .find(|p| p.is_dir())
                .unwrap_or(&paths[0]);
            if writing {
                safe_path(&roots, &target.parent().unwrap().join("cover.webp"))?;
            }
            let archive = candidates
                .iter()
                .find(|p| p.is_file() && p.as_path() == Path::new(&stored));
            Ok(json!({"target":target,"candidates":candidates,"archive":archive}))
        }
    }
}

fn read_optional(path: &Path) -> Result<Option<Vec<u8>>> {
    match fs::read(path) {
        Ok(bytes) => Ok(Some(bytes)),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e).with_context(|| format!("无法读取 {}", path.display())),
    }
}

// Filenames on disk are always derived from the index, never from a remote path.
fn page_name(index: usize, identity: &str) -> String {
    let gif = identity
        .rsplit_once('.')
        .is_some_and(|(_, ext)| ext.eq_ignore_ascii_case("gif"));
    format!("{index}.{}", if gif { "gif" } else { "webp" })
}

fn generated_index(name: &str) -> Option<usize> {
    let (stem, ext) = name.split_once('.')?;
    let index = stem.parse::<usize>().ok()?;
    (matches!(ext, "webp" | "gif") && stem == index.to_string()).then_some(index)
}

fn checkpoint(dir: &Path, urls: Vec<String>, strips: Vec<u32>, original: bool) -> Result<Value> {
    ensure!(
        !urls.is_empty() && (original || urls.len() == strips.len()),
        "章节与页面信息不一致"
    );
    let mut identities = Vec::with_capacity(urls.len());
    let mut targets = Vec::with_capacity(urls.len());
    for (index, url) in urls.into_iter().enumerate() {
        let page = ImagePage {
            url,
            strips: if original { 0 } else { strips[index] },
        };
        let (seed, name) = page.identity();
        ensure!(!name.is_empty(), "第 {} 页缺少文件名", index + 1);
        let identity = format!("{seed}:{name}");
        targets.push(page_name(index, &identity));
        identities.push(identity);
    }

    // Only a worker with fresh online metadata may repair a malformed manifest.
    // Unidentified files never advance progress or masquerade as a new page.
    let old: Vec<String> = read_optional(&dir.join(MANIFEST))?
        .and_then(|bytes| serde_json::from_slice(&bytes).ok())
        .unwrap_or_default();
    let mut candidates = Vec::new();
    let mut retire = Vec::new();
    let mut leftovers = Vec::new();
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        if !entry.file_type()?.is_file() {
            continue;
        }
        let Ok(name) = entry.file_name().into_string() else {
            continue;
        };
        if let Some(page) = name
            .strip_prefix(".jm-old-")
            .and_then(|s| s.strip_suffix(".tmp"))
        {
            if generated_index(page).is_some() {
                leftovers.push(name);
            }
            continue;
        }
        let Some(index) = generated_index(&name) else {
            continue;
        };
        let current = targets.get(index) == Some(&name);
        if current && old.get(index) == identities.get(index) {
            candidates.push(index);
        } else if current
            || old
                .get(index)
                .is_some_and(|id| page_name(index, id) == name)
        {
            let backup = format!(".jm-old-{name}.tmp");
            retire.push((name, backup));
        }
    }
    Ok(json!({
        "targets": targets, "candidates": candidates, "retire": retire, "leftovers": leftovers,
        "manifest": (old != identities).then_some(identities),
    }))
}

#[derive(Default)]
struct Pages {
    count: usize,
    bytes: u64,
    names: Vec<String>,
}

impl Pages {
    fn add(&mut self, name: String, bytes: u64, list: bool) -> Result<()> {
        ensure!(bytes > 0, "缓存图片为空：{name}，请重新下载");
        self.count += 1;
        self.bytes += bytes;
        if list {
            self.names.push(name);
        }
        Ok(())
    }
}

// A present manifest is authoritative. Never fall back to a partial directory
// listing, include obsolete files or silently renumber pages around a hole.
fn manifest_pages(dir: &Path, bytes: &[u8], list: bool) -> Result<Pages> {
    const INVALID: &str = "章节清单损坏，请重新下载";
    let ids: Vec<String> = serde_json::from_slice(bytes).context(INVALID)?;
    ensure!(!ids.is_empty(), INVALID);
    let mut pages = Pages::default();
    for (index, id) in ids.iter().enumerate() {
        let (strips, source) = id.split_once(':').context(INVALID)?;
        ensure!(
            strips.parse::<u32>().is_ok()
                && !source.is_empty()
                && !source.contains(['/', '?', '#']),
            INVALID
        );
        let name = page_name(index, id);
        let meta = dir
            .join(&name)
            .symlink_metadata()
            .with_context(|| format!("缺少第 {} 页，请重新下载", index + 1))?;
        ensure!(meta.is_file(), "第 {} 页不是图片文件", index + 1);
        pages.add(name, meta.len(), list)?;
    }
    Ok(pages)
}

fn is_image(path: &Path) -> bool {
    path.extension()
        .and_then(|s| s.to_str())
        .is_some_and(|ext| {
            ["webp", "gif", "jpeg", "jpg", "png"]
                .iter()
                .any(|e| ext.eq_ignore_ascii_case(e))
        })
}

// Android handles ZIP streams and their CRC checks. Resolve flattened filenames
// once against the central directory, before any extraction is published.
fn archive(names: Vec<String>) -> Result<Value> {
    let mut seen = HashSet::new();
    let mut pages = Vec::new();
    for (index, path) in names.iter().enumerate() {
        let name = path.rsplit(['/', '\\']).next().unwrap_or_default();
        if is_image(Path::new(name)) {
            ensure!(!name.contains('\0'), "压缩包内的图片名无效");
            ensure!(seen.insert(name), "压缩包内有重名页面：{name}");
            pages.push((index, name));
        }
    }
    ensure!(!pages.is_empty(), "压缩包内没有可阅读的图片");
    Ok(json!({"pages": pages}))
}

fn legacy_pages(dir: &Path, list: bool) -> Result<Pages> {
    let mut pages = Pages::default();
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        if !is_image(&entry.path()) || !entry.file_type()?.is_file() {
            continue;
        }
        let name = entry
            .file_name()
            .into_string()
            .map_err(|_| anyhow::anyhow!("文件名编码无效"))?;
        pages.add(name, entry.metadata()?.len(), list)?;
    }
    fn number(name: &str) -> i32 {
        name.rsplit_once('.')
            .and_then(|(s, _)| s.parse().ok())
            .unwrap_or(i32::MAX)
    }
    pages
        .names
        .sort_unstable_by(|a, b| number(a).cmp(&number(b)).then_with(|| a.cmp(b)));
    Ok(pages)
}

pub(crate) fn verify(dir: &Path, expected: usize) -> Result<()> {
    let bytes = read_optional(&dir.join(MANIFEST))?.context("找不到章节清单")?;
    let pages = manifest_pages(dir, &bytes, false)?;
    ensure!(pages.count == expected, "下载页数与清单不一致");
    Ok(())
}

/// The owner verified every completed page before committing its chapter.
/// For the derived index read only the manifest length, or a legacy directory.
pub(crate) fn page_count(path: &Path) -> Result<usize> {
    if !path.is_dir() {
        return Ok(0);
    }
    if let Some(bytes) = read_optional(&path.join(MANIFEST))? {
        return Ok(serde_json::from_slice::<Vec<String>>(&bytes)?.len());
    }
    Ok(legacy_pages(path, false)?.count)
}

pub(crate) fn validate_root(root: &Path) -> Result<()> {
    ensure!(
        root.is_absolute()
            && root.file_name().is_some_and(|name| name == "download")
            && !root
                .components()
                .any(|p| matches!(p, std::path::Component::ParentDir)),
        "下载目录无效"
    );
    match root.symlink_metadata() {
        Ok(meta) => ensure!(meta.is_dir(), "下载目录不是普通目录"),
        Err(e) if e.kind() == ErrorKind::NotFound => {
            ensure!(
                root.parent().is_some_and(Path::is_dir),
                "下载所在的存储空间不可访问"
            );
        }
        Err(e) => return Err(e.into()),
    }
    Ok(())
}

/// Only descendants of mounted application roots qualify. Reject symlinks
/// in any component, including nonexistent targets beneath a symlink.
pub(crate) fn safe_path(roots: &[PathBuf], path: &Path) -> Result<()> {
    let root = roots
        .iter()
        .find(|r| path.starts_with(r))
        .context("原下载目录不可访问，请先恢复存储设备")?;
    validate_root(root)?;
    let parts = path.strip_prefix(root)?;
    ensure!(!parts.as_os_str().is_empty(), "不能将下载根目录作为章节");
    let mut current = root.to_owned();
    for part in parts.components() {
        ensure!(
            matches!(part, std::path::Component::Normal(_)),
            "下载路径无效"
        );
        current.push(part);
        match current.symlink_metadata() {
            Ok(meta) => ensure!(!meta.is_symlink(), "下载路径包含链接"),
            Err(e) if e.kind() == ErrorKind::NotFound => (),
            Err(e) => return Err(e.into()),
        }
    }
    Ok(())
}

fn clean(title: &str) -> String {
    let mut name = String::with_capacity(title.len());
    let mut space = false;
    for c in title.chars() {
        if c.is_ascii_whitespace() || c == '\x0b' {
            space = true;
            continue;
        }
        if space && !name.is_empty() {
            name.push(' ');
        }
        space = false;
        name.push(if r#"/\:*?"<>|"#.contains(c) || c == '\0' {
            '_'
        } else {
            c
        });
    }
    let trimmed = name.trim().trim_end_matches('.');
    if trimmed.trim().is_empty() {
        "未命名漫画".to_owned()
    } else {
        trimmed.to_owned()
    }
}

/// Preserve every previously valid component, truncating only title bytes.
pub(crate) fn component(title: &str, prefix: &str, suffix: &str) -> Result<String> {
    let mut text = clean(title);
    let limit = 255usize
        .checked_sub(prefix.len() + suffix.len())
        .context("文件名过长")?;
    if text.len() > limit {
        let mut at = limit;
        while !text.is_char_boundary(at) {
            at -= 1;
        }
        text.truncate(at);
        text.truncate(text.trim_end_matches([' ', '.']).len());
    }
    Ok(format!("{prefix}{text}{suffix}"))
}

pub(crate) fn locations(
    roots: &[PathBuf],
    album: i32,
    title: &str,
    id: i32,
    chapter: &str,
) -> Result<Vec<PathBuf>> {
    ensure!(!roots.is_empty() && album > 0 && id > 0, "缺少章节目录");
    let folder = component(title, &format!("{album}_"), "")?;
    let legacy = component(title, "", "")?;
    let chapter = component(
        if chapter.trim().is_empty() {
            "单篇"
        } else {
            chapter
        },
        "",
        &format!("_{id}"),
    )?;
    let mut paths = Vec::with_capacity(roots.len() * 3);
    for root in roots {
        paths.push(root.join(&folder).join(&chapter));
        paths.push(root.join(&legacy).join(&chapter));
        paths.push(root.join(id.to_string()));
    }
    for path in &paths {
        safe_path(roots, path)?;
    }
    Ok(paths)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn same_book_and_chapter_names_preserve_ids_even_after_truncation() -> Result<()> {
        assert_ne!(component("a/b", "1_", "")?, component("a:b", "2_", "")?);
        assert_eq!(component("same", "10_", "")?, "10_same");
        assert_eq!(component("第一话/上", "", "_22")?, "第一话_上_22");
        for title in ["", "同名", "///", &"長".repeat(175)] {
            let a = component(title, "", "_12")?;
            assert!(a.ends_with("_12") && a.len() <= 255);
            assert_ne!(a, component(title, "", "_13")?);
            assert_eq!(a, component(title, "", "_12")?);
        }
        Ok(())
    }

    #[test]
    fn signed_urls_resume_but_changed_seeds_and_missing_pages_do_not() -> Result<()> {
        let nonce = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?;
        let dir = std::env::temp_dir().join(format!(
            "jm-chapter-{}-{}",
            std::process::id(),
            nonce.as_nanos()
        ));
        fs::create_dir(&dir)?;
        fs::write(dir.join(MANIFEST), r#"["8:1.jpg","0:2.GIF"]"#)?;
        fs::write(dir.join("0.webp"), [1u8; 5])?;
        fs::write(dir.join("1.webp"), [2u8; 9])?;
        let read = || {
            crate::reader::plan(&serde_json::to_vec(&json!({
                "kind": "offline", "command": {"op": "inspect", "directories": [&dir], "list": true}
            }))?)
        };
        assert!(read().is_err());
        fs::write(dir.join("1.gif"), [3u8; 7])?;
        let pages = read()?;
        assert_eq!(pages["names"], json!(["0.webp", "1.gif"]));
        assert_eq!(pages["bytes"], 12);
        let result = checkpoint(
            &dir,
            vec!["https://a/1.jpg?token=b".into(), "https://b/2.GIF#q".into()],
            vec![10, 0],
            false,
        )?;
        assert_eq!(result["candidates"], json!([1]));
        assert_eq!(result["retire"], json!([["0.webp", ".jm-old-0.webp.tmp"]]));
        assert_eq!(result["manifest"], json!(["10:1.jpg", "0:2.GIF"]));
        verify(&dir, 2)?;
        assert!(verify(&dir, 3).is_err());
        for name in [MANIFEST, "0.webp", "1.webp", "1.gif"] {
            fs::remove_file(dir.join(name))?;
        }
        fs::remove_dir(dir)?;
        Ok(())
    }
}
