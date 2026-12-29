//! Chapter metadata, CDN requests and page restoration. Page order is the API's order.
use crate::{Client, Result};
use anyhow::{ensure, Context};
#[cfg(feature = "files")]
mod files;
#[cfg(feature = "files")]
pub use files::{restore_image, DownloadOptions, DownloadProgress};
use reqwest::{header, Url};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    collections::VecDeque,
    sync::{atomic::Ordering, Arc},
    time::Duration,
};
use tokio::sync::OnceCell;

const DEFAULT_SCRAMBLE_ID: u64 = 220980;

type ChapterSlot = Arc<OnceCell<Arc<ChapterImages>>>;

/// Metadata only. Eviction and logout do not invalidate pages already held by readers.
#[derive(Default)]
pub(super) struct ChapterCache(VecDeque<(u64, ChapterSlot)>);

impl ChapterCache {
    fn trim(&mut self) {
        // Keep room for the reader and concurrent workers even on unusually
        // long chapters. Charge old chapters by page count, not just title.
        let mut pages = 0;
        let mut recent = 0;
        self.0.retain(|(_, slot)| {
            let Some(chapter) = slot.get() else {
                return true;
            };
            recent += 1;
            pages += chapter.pages.len();
            recent <= 4 || pages <= 4096
        });
    }

    fn slot(&mut self, id: u64, refresh: bool) -> ChapterSlot {
        let existing = self
            .0
            .iter()
            .position(|(key, _)| *key == id)
            .and_then(|pos| self.0.remove(pos));
        let slot = existing
            .map(|(_, slot)| slot)
            .filter(|slot| !refresh || !slot.initialized())
            .unwrap_or_default();
        self.0.push_front((id, slot.clone()));
        self.0.truncate(100);
        slot
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ChapterImages {
    pub photo_id: u64,
    pub scramble_id: u64,
    pub pages: Vec<ImagePage>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq, Hash)]
pub struct ImagePage {
    pub url: String,
    /// Zero means the original bytes need no rearrangement.
    pub strips: u32,
}

#[derive(Debug)]
pub struct MissingPage;
impl std::fmt::Display for MissingPage {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("page no longer exists")
    }
}
impl std::error::Error for MissingPage {}

impl ImagePage {
    /// Signed URLs and the mirror may change without replacing a page.
    pub fn identity(&self) -> (u32, &str) {
        let path = self.url.split(['?', '#']).next().unwrap_or_default();
        (self.strips, path.rsplit('/').next().unwrap_or_default())
    }
}

fn media_url(host: &str, directory: &str, file: &str) -> String {
    if file.starts_with("https://") || file.starts_with("http://") {
        file.to_owned()
    } else if file.starts_with("//") {
        format!("https:{file}")
    } else if file.starts_with("/media/") {
        format!("https://{host}{file}")
    } else {
        format!("https://{host}/media/{directory}/{file}")
    }
}

fn strip_count(photo_id: u64, scramble_id: u64, file: &str) -> u32 {
    let (stem, ext) = file.rsplit_once('.').unwrap_or((file, ""));
    if photo_id < scramble_id || ext.eq_ignore_ascii_case("gif") {
        return 0;
    }
    if photo_id < 268850 {
        return 10;
    }
    let modulus = if photo_id < 421926 { 10 } else { 8 };
    // JM uses the character code of the final lowercase hex digit, not its value.
    let digest = md5::compute(format!("{photo_id}{stem}"));
    let digit = b"0123456789abcdef"[(digest[15] & 15) as usize];
    u32::from(digit % modulus) * 2 + 2
}

fn template_id(html: &str) -> Option<u64> {
    let (_, value) = html.split_once("var scramble_id")?;
    let value = value.trim_start().strip_prefix('=')?.trim_start();
    value.split(';').next()?.trim().parse().ok()
}

fn image_names(data: &Value) -> Result<Vec<&str>> {
    let images = data["images"].as_array().context("missing images array")?;
    ensure!(!images.is_empty(), "empty images array");
    images
        .iter()
        .enumerate()
        .map(|(index, item)| {
            item.as_str()
                .or_else(|| item["image"].as_str())
                .filter(|name| !name.trim().is_empty())
                .with_context(|| format!("invalid image at index {index}"))
        })
        .collect()
}

fn pages(host: &str, id: u64, scramble_id: u64, names: &[&str]) -> Result<Vec<ImagePage>> {
    let directory = format!("photos/{id}");
    names
        .iter()
        .map(|name| {
            let url = media_url(host, &directory, name);
            let file = url
                .split(['?', '#'])
                .next()
                .unwrap_or("")
                .rsplit('/')
                .next()
                .unwrap_or("");
            ensure!(!file.is_empty(), "missing filename in page URL");
            let strips = strip_count(id, scramble_id, file);
            Ok(ImagePage { url, strips })
        })
        .collect()
}

pub const COVER_PREFIX: &str = "/media/albums/";
pub const COVER_SUFFIX: &str = "_3x4.jpg";

pub fn cover_url(host: &str, id: u64) -> String {
    format!("https://{host}{COVER_PREFIX}{id}{COVER_SUFFIX}")
}

pub fn avatar_url(host: &str, name: &str) -> String {
    media_url(host, "users", name)
}

impl Client {
    pub fn cover_url(&self, id: u64) -> String {
        cover_url(&self.image_hosts[0], id)
    }

    pub fn avatar_url(&self, name: &str) -> String {
        avatar_url(&self.image_hosts[0], name)
    }

    /// Use the chapter's photo ID, not the parent album ID.
    pub async fn chapter_images(&self, id: u64) -> Result<ChapterImages> {
        Ok((*self.shared_chapter_images(id).await?).clone())
    }

    /// Refresh on explicit open; the Android serializer borrows every URL.
    pub async fn shared_chapter_images(&self, id: u64) -> Result<Arc<ChapterImages>> {
        self.chapter_slot(id, true).await
    }

    /// Zero-based reader index, matching JMNext. Concurrent requests share one chapter load.
    pub async fn page_at(&self, id: u64, index: usize) -> Result<ImagePage> {
        let chapter = self.chapter_slot(id, false).await?;
        chapter
            .pages
            .get(index)
            .cloned()
            .ok_or(MissingPage)
            .with_context(|| format!("chapter {id}: page index {index} out of range"))
    }

    async fn chapter_slot(&self, id: u64, refresh: bool) -> Result<Arc<ChapterImages>> {
        if !refresh {
            let state = self.state.read().await;
            if let Some((_, slot)) = state.chapters.0.front().filter(|(key, _)| *key == id) {
                if let Some(chapter) = slot.get() {
                    return Ok(chapter.clone());
                }
            }
        }
        let slot = self.state.write().await.chapters.slot(id, refresh);
        if let Some(chapter) = slot.get() {
            return Ok(chapter.clone());
        }
        let chapter = slot
            .get_or_try_init(|| async { self.fetch_chapter(id).await.map(Arc::new) })
            .await?;
        self.state.write().await.chapters.trim();
        Ok(chapter.clone())
    }

    async fn fetch_chapter(&self, id: u64) -> Result<ChapterImages> {
        match self.chapter_from("/chapter", id).await {
            Ok(chapter) => Ok(chapter),
            Err(first) => self
                .chapter_from("/comic_read", id)
                .await
                .with_context(|| format!("comic_read failed for {id}; chapter: {first:#}")),
        }
    }

    async fn chapter_from(&self, endpoint: &str, id: u64) -> Result<ChapterImages> {
        let data = self.get(endpoint, &[("id", id.to_string())]).await?;
        let names = image_names(&data)?;
        let field = &data["scramble_id"];
        let scramble_id = match field.as_u64().or_else(|| field.as_str()?.parse().ok()) {
            Some(value) => value,
            None if endpoint == "/chapter" => {
                template_id(&self.chapter_template(id).await?).unwrap_or(DEFAULT_SCRAMBLE_ID)
            }
            None => DEFAULT_SCRAMBLE_ID,
        };
        let pages = pages(&self.image_hosts[0], id, scramble_id, &names)?;
        Ok(ChapterImages {
            photo_id: id,
            scramble_id,
            pages,
        })
    }

    async fn image_request(&self, url: Url) -> Result<bytes::Bytes> {
        // Only the image transport follows redirects. It never carries API credentials.
        let http = self
            .image_http
            .get_or_try_init(|| async {
                reqwest::Client::builder()
                    .connect_timeout(Duration::from_secs(8))
                    .timeout(Duration::from_secs(30))
                    .redirect(reqwest::redirect::Policy::limited(5))
                    .build()
            })
            .await?;
        let bytes = http.get(url)
            .header(header::REFERER, "https://18comic.vip")
            .header(header::USER_AGENT, "Mozilla/5.0 (Linux; Android 9; wv) AppleWebKit/537.36 Chrome/91.0.4472.114 Mobile Safari/537.36")
            .send().await?.error_for_status()?.bytes().await?;
        #[cfg(feature = "files")]
        image::guess_format(&bytes).context("CDN did not return an image")?;
        #[cfg(not(feature = "files"))]
        ensure!(
            bytes.starts_with(&[0xff, 0xd8, 0xff])
                || bytes.starts_with(&[0x89, 0x50, 0x4e, 0x47])
                || bytes.starts_with(b"GIF8")
                || bytes.get(8..12) == Some(b"WEBP")
                || bytes.get(4..8) == Some(b"ftyp"),
            "CDN 未返回有效图片"
        );
        Ok(bytes)
    }

    /// External public artwork does not participate in JM mirror selection.
    pub async fn download_public_image(&self, url: &str) -> Result<bytes::Bytes> {
        self.image_request(Url::parse(url)?).await
    }

    /// Original, possibly scrambled bytes. Preserve query parameters on CDN failover.
    pub async fn download_image_bytes(&self, page: &ImagePage) -> Result<Vec<u8>> {
        Ok(self.download_shared_image(page).await?.to_vec())
    }

    /// Share the HTTP body between live consumers without a full-size Vec copy.
    pub async fn download_shared_image(&self, page: &ImagePage) -> Result<bytes::Bytes> {
        let original = Url::parse(&page.url)?;
        // Index zero means the original URL. Prefer the last working mirror for this client.
        let preferred = self.preferred_cdn.load(Ordering::Relaxed);
        let mut last_error = None;
        for index in std::iter::once(preferred)
            .chain((0..=self.image_hosts.len()).filter(|&i| i != preferred))
        {
            let mut url = original.clone();
            if index != 0 {
                let host = &self.image_hosts[index - 1];
                if original.host_str() == Some(host.as_str()) && original.scheme() == "https" {
                    continue;
                }
                url.set_scheme("https")
                    .map_err(|_| anyhow::anyhow!("invalid CDN URL"))?;
                url.set_host(Some(host))?;
            }
            match self.image_request(url).await {
                Ok(bytes) => {
                    if last_error.is_some() {
                        self.preferred_cdn.store(index, Ordering::Relaxed);
                    }
                    return Ok(bytes);
                }
                Err(error) => last_error = Some(error),
            }
        }
        Err(last_error.context("no image source")?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn mixed_page_entries_keep_signed_urls_and_ignore_query_for_seed() -> Result<()> {
        let raw = "https://cdn.example/media/photos/500000/00001.webp?t=42";
        let data = json!({"images": ["00001.webp", {"image": raw}, "00003.GIF?v=1"]});
        let list = pages("other.example", 500000, 220980, &image_names(&data)?)?;
        assert_eq!(
            list[0].url,
            "https://other.example/media/photos/500000/00001.webp"
        );
        assert_eq!(list[1].url, raw);
        assert_eq!(list[0].strips, list[1].strips);
        assert_eq!(list[2].strips, 0);
        assert!(image_names(&json!({"images": []})).is_err());
        Ok(())
    }

    #[test]
    fn seed_boundaries() {
        assert_eq!(template_id("var scramble_id = 220980;"), Some(220980));
        assert_eq!(strip_count(220979, 220980, "00001.jpg"), 0);
        assert_eq!(strip_count(220980, 220980, "00001.jpg"), 10);
        assert_eq!(strip_count(268849, 220980, "00001.jpg"), 10);
        for (id, modulus) in [(268850, 10), (421925, 10), (421926, 8)] {
            let hex = format!("{:x}", md5::compute(format!("{id}00001")));
            assert_eq!(
                strip_count(id, 220980, "00001.webp"),
                (hex.as_bytes()[31] as u32 % modulus) * 2 + 2
            );
        }
    }
}
