//! Android owns the Bitmap and writes a temporary file. Commit, reuse and
//! eviction share a single index, including the worker's read-only lookups.
use super::{delete, walk};
use anyhow::{ensure, Context, Result};
use std::{
    collections::{BTreeSet, HashMap},
    fs,
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    time::{Duration, SystemTime},
};

const LIMIT: u64 = 512 * 1024 * 1024;
static INDEX: Mutex<Pages> = Mutex::new(Pages::new());

struct Entry {
    size: u64,
    touched: SystemTime,
    version: i64,
}

#[derive(Default)]
struct Index {
    root: PathBuf,
    complete: bool,
    size: u64,
    entries: HashMap<Arc<Path>, Entry>,
    oldest: BTreeSet<(SystemTime, Arc<Path>)>,
}

impl Index {
    fn forget(&mut self, path: &Path) {
        if let Some((path, entry)) = self.entries.remove_entry(path) {
            self.size -= entry.size;
            self.oldest.remove(&(entry.touched, path));
        }
    }

    fn add(&mut self, path: &Path, size: u64, touched: SystemTime, version: i64) {
        let key = Arc::<Path>::from(path);
        self.size += size;
        self.oldest.insert((touched, key.clone()));
        self.entries.insert(
            key,
            Entry {
                size,
                touched,
                version,
            },
        );
    }

    fn evict(&mut self, limit: u64) -> Result<()> {
        while self.size > limit {
            let Some((_, path)) = self.oldest.first() else {
                break;
            };
            let path = path.clone();
            delete(&path)?;
            self.forget(&path);
        }
        Ok(())
    }

    fn touch(&mut self, path: &Path) -> Option<i64> {
        let (key, old) = self.entries.get_key_value(path)?;
        let now = SystemTime::now();
        let key = key.clone();
        self.oldest.remove(&(old.touched, key.clone()));
        self.oldest.insert((now, key));
        // In-process LRU stays exact without writing the filesystem timestamp
        // on every reverse scroll. Missing files are detected by the decoder.
        if now.duration_since(old.touched).unwrap_or_default() >= Duration::from_secs(60) {
            if let Ok(file) = fs::File::open(path) {
                let _ = file.set_modified(now);
            }
        }
        let entry = self.entries.get_mut(path)?;
        entry.touched = now;
        Some(entry.version)
    }
}

struct Pages {
    index: Option<Index>,
    generation: i64,
    version: i64,
}

impl Pages {
    const fn new() -> Self {
        Self {
            index: None,
            generation: 1,
            version: 0,
        }
    }

    fn lookup_index(&mut self, root: &Path, path: &Path, publish: bool) -> Result<&mut Index> {
        ensure!(
            root.file_name().is_some_and(|s| s == "pic_decode"),
            "阅读缓存目录无效"
        );
        let index = self.index.get_or_insert_with(|| Index {
            root: root.to_owned(),
            ..Index::default()
        });
        ensure!(index.root == root, "阅读缓存目录已变更");
        if !index.complete {
            // First-frame reads probe just the requested page. Only a writer
            // needs the complete quota. Preserve already issued hit tokens.
            let mut add = |file: &Path, meta: &fs::Metadata| -> Result<()> {
                if matches!(
                    file.extension().and_then(|s| s.to_str()),
                    Some("webp" | "gif" | "raw")
                ) && !index.entries.contains_key(file)
                {
                    self.version += 1;
                    index.add(
                        file,
                        meta.len(),
                        meta.modified().unwrap_or(SystemTime::UNIX_EPOCH),
                        self.version,
                    );
                }
                Ok(())
            };
            if publish {
                walk(root, add)?;
                index.evict(LIMIT)?;
                index.complete = true;
            } else if let Ok(meta) = path.symlink_metadata() {
                if meta.is_file()
                    && root.symlink_metadata()?.is_dir()
                    && path.parent().unwrap().symlink_metadata()?.is_dir()
                {
                    add(path, &meta)?;
                }
            }
        }
        Ok(index)
    }

    fn entry(&mut self, path: &Path, token: i64, temp: Option<&str>) -> Result<i64> {
        let chapter = path.parent().context("缺少章节目录")?;
        let root = chapter.parent().context("缺少阅读缓存目录")?;
        ensure!(
            chapter
                .file_name()
                .and_then(|s| s.to_str())
                .is_some_and(|s| s.parse::<i32>().is_ok())
                && matches!(
                    path.extension().and_then(|s| s.to_str()),
                    Some("webp" | "gif" | "raw")
                ),
            "缓存文件名无效"
        );
        let miss = -self.generation;
        if temp.is_some() && token != miss {
            return Ok(0);
        }
        let index = self.lookup_index(root, path, temp.is_some())?;
        if let Some(name) = temp {
            ensure!(
                name.starts_with("page-") && name.ends_with(".tmp") && !name.contains(['/', '\\']),
                "缓存临时文件名无效"
            );
            // Do not publish a page after Clear or overwrite a concurrent winner.
            if index.entries.contains_key(path) {
                return Ok(0);
            }
            let staging = chapter.join(name);
            let meta = staging.symlink_metadata()?;
            ensure!(
                meta.is_file()
                    && meta.len() > 0
                    && chapter.symlink_metadata()?.is_dir()
                    && root.symlink_metadata()?.is_dir(),
                "阅读缓存不可用"
            );
            if meta.len() > LIMIT {
                return Ok(0);
            }
            fs::rename(&staging, path)?;
            self.publish(path, meta.len())
        } else if token == 0 {
            Ok(index.touch(path).unwrap_or(miss))
        } else if index.entries.get(path).is_some_and(|e| e.version == token) {
            // Never delete a page already repaired by another reader.
            delete(path)?;
            index.forget(path);
            Ok(miss)
        } else {
            Ok(0)
        }
    }

    fn publish(&mut self, path: &Path, size: u64) -> Result<i64> {
        let index = self.index.as_mut().unwrap();
        self.version += 1;
        index.add(path, size, SystemTime::now(), self.version);
        index.evict(LIMIT)?;
        Ok(self.version)
    }
}

pub(crate) fn access(path: &Path, token: i64, temp: Option<&str>) -> Result<i64> {
    INDEX
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .entry(path, token, temp)
}

pub(super) fn clear(root: &Path) -> Result<()> {
    let mut pages = INDEX.lock().unwrap_or_else(|e| e.into_inner());
    pages.generation += 1;
    pages.index = None;
    walk(root, |file, _| {
        if !matches!(
            file.extension().and_then(|s| s.to_str()),
            Some("tmp" | "part")
        ) {
            delete(file)?;
        }
        Ok(())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lookup_rejects_stale_writes_and_only_evicts_least_recent_pages() -> Result<()> {
        let tmp = std::env::temp_dir().join(format!(
            "jm-cache-{}-{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)?
                .as_nanos()
        ));
        let root = tmp.join("pic_decode");
        let dir = root.join("123");
        fs::create_dir_all(&dir)?;
        let mut pages = Pages::new();
        let a = dir.join("a.webp");
        let b = dir.join("b.gif");
        let temp = dir.join("page-1.tmp");
        fs::write(&a, b"123")?;
        let raw = dir.join("c.raw");
        fs::write(&raw, b"raw")?;
        let original = pages.entry(&raw, 0, None)?;
        assert!(original > 0);
        let stale = pages.entry(&b, 0, None)?;
        assert_eq!(pages.index.as_ref().unwrap().size, 3);
        pages.generation += 1;
        fs::write(&temp, b"456")?;
        assert_eq!(pages.entry(&b, stale, Some("page-1.tmp"))?, 0);
        let miss = pages.entry(&b, 0, None)?;
        let hit = pages.entry(&b, miss, Some("page-1.tmp"))?;
        assert!(hit > 0);
        assert_eq!(pages.index.as_ref().unwrap().size, 9);
        assert_eq!(pages.entry(&raw, 0, None)?, original);
        assert!(pages.entry(&raw, original, None)? < 0);
        assert_eq!(pages.entry(&b, hit + 1, None)?, 0);
        // Distinct explicit timestamps avoid relying on clock granularity.
        let index = pages.index.as_mut().unwrap();
        index.forget(&b);
        index.add(&b, 3, SystemTime::UNIX_EPOCH, hit);
        index.evict(3)?;
        assert!(a.is_file() && !b.exists());
        assert_eq!(index.size, 3);
        fs::remove_file(a)?;
        fs::remove_dir(dir)?;
        fs::remove_dir(root)?;
        fs::remove_dir(tmp)?;
        Ok(())
    }
}
