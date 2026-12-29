//! Account-independent space accounting. Coil owns its journal, WorkManager
//! owns the lifetime of offline files and the installer owns update packages.
pub(crate) mod pages;
use anyhow::{ensure, Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
};

#[derive(Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Bucket {
    Reader,
    Pdf,
    Other,
}

#[derive(Default, Serialize)]
struct Sizes {
    reader: u64,
    pdf: u64,
    other: u64,
    offline: u64,
}

fn walk(root: &Path, mut visit: impl FnMut(&Path, &fs::Metadata) -> Result<()>) -> Result<()> {
    let mut stack = vec![root.to_path_buf()];
    while let Some(path) = stack.pop() {
        let meta = match path.symlink_metadata() {
            Ok(meta) => meta,
            Err(e) if e.kind() == ErrorKind::NotFound => continue,
            Err(e) => return Err(e.into()),
        };
        if meta.is_dir() {
            match fs::read_dir(&path) {
                Ok(entries) => {
                    for entry in entries {
                        stack.push(entry?.path());
                    }
                }
                Err(e) if e.kind() == ErrorKind::NotFound => continue,
                Err(e) => return Err(e.into()),
            }
        } else if meta.is_file() {
            visit(&path, &meta)?;
        }
    }
    Ok(())
}

fn delete(path: &Path) -> Result<()> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e).context("清理缓存失败"),
    }
}

pub(crate) fn inspect(root: PathBuf, offline: Vec<PathBuf>, clear: Vec<Bucket>) -> Result<Value> {
    ensure!(
        root.file_name().is_some_and(|s| s == "cache") && root.symlink_metadata()?.is_dir(),
        "缓存目录无效"
    );
    let mut sizes = Sizes::default();
    let mut failed = 0;
    if clear.contains(&Bucket::Reader) {
        pages::clear(&root.join("pic_decode"))?;
    }
    for entry in fs::read_dir(root)? {
        let entry = entry?;
        let (bucket, total) = match entry.file_name().to_str() {
            Some("common" | "updates") => continue,
            Some("pic_decode") if !clear.is_empty() => continue,
            Some("pic_decode") => (Bucket::Reader, &mut sizes.reader),
            Some("pdf_export") => (Bucket::Pdf, &mut sizes.pdf),
            _ => (Bucket::Other, &mut sizes.other),
        };
        let remove = clear.contains(&bucket);
        if !clear.is_empty() && !remove {
            continue;
        }
        walk(&entry.path(), |path, meta| {
            if matches!(
                path.extension().and_then(|s| s.to_str()),
                Some("tmp" | "part")
            ) {
                return Ok(());
            }
            if remove {
                if delete(path).is_err() {
                    failed += 1;
                }
            } else {
                *total += meta.len();
            }
            Ok(())
        })?;
    }
    ensure!(failed == 0, "有 {failed} 个文件未能清理");
    for path in offline
        .into_iter()
        .collect::<std::collections::HashSet<_>>()
    {
        crate::offline::validate_root(&path)?;
        walk(&path, |_, meta| {
            sizes.offline += meta.len();
            Ok(())
        })?;
    }
    Ok(serde_json::to_value(sizes)?)
}
