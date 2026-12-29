use super::*;
use futures_util::{stream, StreamExt};
use image::{GenericImage, GenericImageView, ImageFormat};
use std::{
    io::{Cursor, ErrorKind, Write},
    path::{Path, PathBuf},
};
#[derive(Clone, Copy, Debug)]
pub struct DownloadOptions {
    /// Maximum number of pages in flight.
    pub concurrency: usize,
    /// Reuse complete pages from an earlier run in this chapter directory.
    pub resume: bool,
}

impl Default for DownloadOptions {
    fn default() -> Self {
        Self {
            concurrency: 3,
            resume: true,
        }
    }
}

#[derive(Clone, Copy, Debug, Serialize)]
pub struct DownloadProgress {
    pub photo_id: u64,
    /// One-based page number in reading order. Completions may arrive out of order.
    pub page: usize,
    pub completed: usize,
    pub total: usize,
    pub reused: bool,
}

#[derive(Serialize, Deserialize)]
struct Manifest {
    photo_id: u64,
    pages: Vec<Option<SavedPage>>,
}

#[derive(Clone, Serialize, Deserialize)]
struct SavedPage {
    source: String,
    strips: u32,
    extension: String,
    bytes: u64,
}

impl Manifest {
    async fn open(path: &Path, photo_id: u64, count: usize, resume: bool) -> Result<Self> {
        let mut manifest = Self {
            photo_id,
            pages: Vec::new(),
        };
        if resume {
            match tokio::fs::read(path).await {
                Ok(data) => {
                    manifest = serde_json::from_slice(&data)?;
                    ensure!(
                        manifest.photo_id == photo_id,
                        "directory belongs to chapter {}",
                        manifest.photo_id
                    );
                }
                Err(e) if e.kind() == ErrorKind::NotFound => (),
                Err(e) => return Err(e.into()),
            }
        } else {
            // Overwriting a chapter invalidates any previous resume information.
            match tokio::fs::remove_file(path).await {
                Err(e) if e.kind() != ErrorKind::NotFound => return Err(e.into()),
                _ => (),
            }
        }
        manifest.pages.resize_with(count, || None);
        Ok(manifest)
    }
}

impl SavedPage {
    fn path(&self, dir: &Path, number: usize) -> PathBuf {
        dir.join(format!("{number:05}.{}", self.extension))
    }

    async fn reusable(&self, dir: &Path, number: usize, source: &str, strips: u32) -> Result<bool> {
        if self.source != source
            || self.strips != strips
            || self.bytes == 0
            || !matches!(
                self.extension.as_str(),
                "jpg" | "jpeg" | "png" | "gif" | "webp"
            )
        {
            return Ok(false);
        }
        let path = self.path(dir, number);
        match tokio::fs::metadata(&path).await {
            Ok(info) if info.is_file() && info.len() == self.bytes => (),
            Ok(_) => return Ok(false),
            Err(e) if e.kind() == ErrorKind::NotFound => return Ok(false),
            Err(e) => return Err(e.into()),
        }
        // Validate dimensions without decoding the whole cached image.
        Ok(tokio::task::spawn_blocking(move || image::image_dimensions(path).is_ok()).await?)
    }
}

async fn write_atomic(path: PathBuf, bytes: Vec<u8>) -> Result<()> {
    tokio::task::spawn_blocking(move || -> Result<()> {
        let mut tmp = tempfile::NamedTempFile::new_in(path.parent().context("missing parent")?)?;
        tmp.write_all(&bytes)?;
        tmp.persist(&path)
            .with_context(|| path.display().to_string())?;
        Ok(())
    })
    .await?
}

pub(super) fn chapter_ids(album: &Value) -> Result<Vec<u64>> {
    let series = album["series"].as_array().context("album missing series")?;
    ensure!(!series.is_empty(), "empty album");
    series
        .iter()
        .map(|chapter| {
            let id = &chapter["id"];
            id.as_u64()
                .or_else(|| id.as_str()?.parse().ok())
                .filter(|id| *id != 0)
                .context("missing chapter ID")
        })
        .collect()
}

impl Client {
    /// Restored still pages are lossless PNG. GIFs and unmodified pages retain their format.
    pub async fn restored_image_bytes(&self, page: &ImagePage) -> Result<Vec<u8>> {
        let bytes = self.download_image_bytes(page).await?;
        let strips = page.strips;
        tokio::task::spawn_blocking(move || restore_image(bytes, strips)).await?
    }

    /// Write 00001.ext, 00002.ext, ... to a chapter-specific directory supplied by the caller.
    pub async fn download_chapter(
        &self,
        id: u64,
        directory: &Path,
        concurrency: usize,
    ) -> Result<Vec<PathBuf>> {
        self.download_chapter_with(
            id,
            directory,
            DownloadOptions {
                concurrency,
                resume: false,
            },
            |_| {},
        )
        .await
    }

    /// The directory is exclusive to this chapter. Cancel by dropping the future.
    /// Resume checkpoints retain paths and lengths, not signed query parameters.
    pub async fn download_chapter_with(
        &self,
        id: u64,
        directory: &Path,
        options: DownloadOptions,
        mut progress: impl FnMut(DownloadProgress),
    ) -> Result<Vec<PathBuf>> {
        ensure!(
            options.concurrency > 0,
            "download concurrency must be positive"
        );
        let chapter = self.chapter_images(id).await?;
        let total = chapter.pages.len();
        tokio::fs::create_dir_all(directory).await?;
        let checkpoint = directory.join(".jm-source.json");
        let mut manifest = Manifest::open(&checkpoint, id, total, options.resume).await?;
        let cached = manifest.pages.clone();
        let mut jobs = stream::iter(chapter.pages.into_iter().zip(cached).enumerate())
            .map(|(index, (page, saved))| async move {
                let number = index + 1;
                let source = Url::parse(&page.url)?.path().to_owned();
                if let Some(record) = saved {
                    if record
                        .reusable(directory, number, &source, page.strips)
                        .await?
                    {
                        return Ok::<_, anyhow::Error>((index, record, true));
                    }
                }
                let bytes = self
                    .restored_image_bytes(&page)
                    .await
                    .with_context(|| format!("chapter {id} page {number}"))?;
                let record = SavedPage {
                    source,
                    strips: page.strips,
                    extension: image::guess_format(&bytes)?.extensions_str()[0].into(),
                    bytes: bytes.len() as u64,
                };
                write_atomic(record.path(directory, number), bytes).await?;
                Ok((index, record, false))
            })
            .buffer_unordered(options.concurrency);
        let mut paths = vec![PathBuf::new(); total];
        let mut completed = 0;
        while let Some(result) = jobs.next().await {
            let (index, record, reused) = result?;
            paths[index] = record.path(directory, index + 1);
            manifest.pages[index] = Some(record);
            if options.resume && !reused {
                write_atomic(checkpoint.clone(), serde_json::to_vec(&manifest)?).await?;
            }
            completed += 1;
            progress(DownloadProgress {
                photo_id: id,
                page: index + 1,
                completed,
                total,
                reused,
            });
        }
        Ok(paths)
    }

    /// Download chapters in series order, each under its own stable photo ID.
    pub async fn download_album(
        &self,
        id: u64,
        directory: &Path,
        options: DownloadOptions,
        mut progress: impl FnMut(DownloadProgress),
    ) -> Result<Vec<Vec<PathBuf>>> {
        ensure!(
            options.concurrency > 0,
            "download concurrency must be positive"
        );
        let ids = chapter_ids(&self.album(id).await?)?;
        let mut chapters = Vec::with_capacity(ids.len());
        for photo_id in ids {
            let dir = directory.join(photo_id.to_string());
            chapters.push(
                self.download_chapter_with(photo_id, &dir, options, &mut progress)
                    .await?,
            );
        }
        Ok(chapters)
    }
}

/// Restore an already downloaded page. Rows within each strip retain their order.
pub fn restore_image(bytes: Vec<u8>, strips: u32) -> Result<Vec<u8>> {
    let format = image::guess_format(&bytes)?;
    if strips <= 1 || format == ImageFormat::Gif {
        return Ok(bytes);
    }
    let source = image::load_from_memory_with_format(&bytes, format)?.into_rgba8();
    let (width, height) = source.dimensions();
    let step = height / strips;
    if step == 0 {
        return Ok(bytes);
    }
    let mut output = image::RgbaImage::new(width, height);
    let mut y = 0;
    for index in 0..strips {
        // All leftover rows belong to the first output strip.
        let rows = if index == 0 {
            step + height % strips
        } else {
            step
        };
        let strip = source.view(0, height - y - rows, width, rows);
        output.copy_from(&*strip, 0, y)?;
        y += rows;
    }
    let mut buffer = Cursor::new(Vec::new());
    output.write_to(&mut buffer, ImageFormat::Png)?;
    Ok(buffer.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn reverse_strips_with_uneven_height() -> Result<()> {
        let image = image::RgbaImage::from_fn(1, 7, |_, y| image::Rgba([y as u8, 0, 0, 255]));
        let mut input = Cursor::new(Vec::new());
        image.write_to(&mut input, ImageFormat::Png)?;
        let bytes = restore_image(input.into_inner(), 3)?;
        let output = image::load_from_memory(&bytes)?.into_rgba8();
        assert_eq!(
            output.pixels().map(|p| p[0]).collect::<Vec<_>>(),
            [4, 5, 6, 2, 3, 0, 1]
        );
        Ok(())
    }

    #[test]
    fn chapter_order_is_not_id_order() -> Result<()> {
        assert_eq!(
            chapter_ids(&json!({"series":[{"id":"81"},{"id":17}]}))?,
            vec![81, 17]
        );
        assert!(chapter_ids(&json!({"series":[{"id":99},{}]})).is_err());
        Ok(())
    }

    #[tokio::test]
    async fn resume_checks_chapter_source_and_image() -> Result<()> {
        let root = tempfile::tempdir()?;
        let dir = root.path();
        let checkpoint = dir.join(".jm-source.json");
        let mut manifest = Manifest::open(&checkpoint, 42, 2, true).await?;
        let mut image = Cursor::new(Vec::new());
        image::RgbaImage::new(3, 7).write_to(&mut image, ImageFormat::Png)?;
        let page = SavedPage {
            source: "/42/a.webp".into(),
            strips: 8,
            extension: "png".into(),
            bytes: image.get_ref().len() as u64,
        };
        let path = page.path(dir, 1);
        write_atomic(path.clone(), image.into_inner()).await?;
        manifest.pages[0] = Some(page);
        write_atomic(checkpoint.clone(), serde_json::to_vec(&manifest)?).await?;
        assert!(Manifest::open(&checkpoint, 43, 2, true).await.is_err());
        let saved = Manifest::open(&checkpoint, 42, 2, true).await?;
        let page = saved.pages[0].as_ref().unwrap();
        assert!(page.reusable(dir, 1, "/42/a.webp", 8).await?);
        assert!(!page.reusable(dir, 1, "/42/b.webp", 8).await?);
        assert!(!page.reusable(dir, 1, "/42/a.webp", 0).await?);
        write_atomic(path.clone(), vec![0; page.bytes as usize]).await?;
        assert!(!page.reusable(dir, 1, "/42/a.webp", 8).await?);
        write_atomic(path, vec![1, 2]).await?;
        assert!(!page.reusable(dir, 1, "/42/a.webp", 8).await?);
        Manifest::open(&checkpoint, 43, 2, false).await?;
        assert!(!checkpoint.exists());
        Ok(())
    }
}
