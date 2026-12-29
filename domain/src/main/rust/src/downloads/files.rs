//! Disk operations are invoked under Android's worker/cancellation barriers.
//! Only SQLite determines readability. config.json is a replaceable projection.
use super::{change, group, queue, tasks, Change, Task};
use crate::offline::{component, locations, safe_path, validate_root, verify};
use anyhow::{ensure, Context, Result};
use rusqlite::Connection;
use serde_json::json;
use std::{
    collections::HashSet,
    fs,
    io::{BufWriter, ErrorKind, Write},
    path::{Path, PathBuf},
};

fn saved_paths(item: &Task) -> impl Iterator<Item = &Path> {
    [&item.zip_path, &item.cover_path]
        .into_iter()
        .filter(|s| !s.is_empty())
        .map(Path::new)
}

fn validate(roots: &[PathBuf], items: &[Task]) -> Result<()> {
    ensure!(!roots.is_empty(), "下载存储不可用");
    for root in roots {
        validate_root(root)?;
    }
    for item in items {
        for path in saved_paths(item) {
            safe_path(roots, path)?;
        }
    }
    Ok(())
}

/// Preflight runs before cancellation. A missing volume must not even change
/// the completed status of an otherwise readable chapter.
pub(super) fn preflight(db: &Connection, roots: &[PathBuf], ids: &[i32]) -> Result<()> {
    let selected = serde_json::to_string(ids)?;
    let mut stmt = db.prepare_cached(
        "SELECT DISTINCT zipPath FROM download_comics WHERE zipPath!='' AND id IN (SELECT value FROM json_each(?1))
         UNION SELECT DISTINCT coverPath FROM download_comics WHERE coverPath!='' AND id IN (SELECT value FROM json_each(?1))")?;
    for root in roots {
        validate_root(root)?;
    }
    for path in stmt.query_map([selected], |row| row.get::<_, String>(0))? {
        safe_path(roots, Path::new(&path?))?;
    }
    Ok(())
}

pub(super) fn clear(db: &Connection, roots: &[PathBuf]) -> Result<()> {
    let items = tasks(db, "SELECT * FROM download_comics", [])?;
    validate(roots, &items)?;
    ensure!(
        items.iter().all(|item| item.status == "paused"),
        "下载队列已变更"
    );
    for root in roots {
        if !root.try_exists()? {
            continue;
        }
        // Keep the mounted directory itself. Re-open it before deleting any
        // database rows so a volume vanishing mid-clean cannot look empty.
        for entry in fs::read_dir(root)? {
            let entry = entry?;
            if entry.file_type()?.is_dir() {
                fs::remove_dir_all(entry.path())?;
            } else {
                fs::remove_file(entry.path())?;
            }
        }
        ensure!(fs::read_dir(root)?.next().is_none(), "下载文件仍在写入");
    }
    for item in &items {
        for path in saved_paths(item) {
            ensure!(!path.try_exists()?, "部分离线文件尚未删除");
        }
    }
    db.execute("DELETE FROM download_comics", [])?;
    Ok(())
}

fn unlink(roots: &[PathBuf], path: &Path) -> Result<()> {
    safe_path(roots, path)?;
    match path.symlink_metadata() {
        Ok(meta) if meta.is_dir() => fs::remove_dir_all(path)?,
        Ok(_) => fs::remove_file(path)?,
        Err(e) if e.kind() == ErrorKind::NotFound => (),
        Err(e) => return Err(e.into()),
    }
    Ok(())
}

/// Clean just the selected chapters. Never recursively remove an album
/// inferred from a saved path, even when its last DB row was removed.
pub(super) fn remove(
    db: &Connection,
    roots: &[PathBuf],
    album: i32,
    ids: Vec<i32>,
    rebuild: bool,
) -> Result<Vec<i32>> {
    let selected: HashSet<_> = ids.into_iter().collect();
    let (removed, kept): (Vec<_>, Vec<_>) = group(db, album, false)?
        .into_iter()
        .partition(|t| selected.contains(&t.id));
    validate(roots, &removed)?;
    ensure!(
        removed.iter().all(|t| t.status == "paused"),
        "下载队列已变更"
    );
    let mut targets = HashSet::new();
    let mut folders = HashSet::new();
    let mut covers = HashSet::new();
    for item in &removed {
        let paths = locations(roots, album, item.title(), item.id, &item.chapter_name)?;
        for path in paths.iter().step_by(3) {
            folders.insert(path.parent().unwrap().to_owned());
        }
        if !item.zip_path.is_empty() {
            let path = PathBuf::from(&item.zip_path);
            if path.try_exists()? {
                ensure!(
                    paths.contains(&path)
                        || path.is_file()
                        || path
                            .file_name()
                            .and_then(|s| s.to_str())
                            .is_some_and(|s| s.ends_with(&format!("_{}", item.id))),
                    "无法确认章节目录归属"
                );
                targets.insert(path);
            }
        }
        targets.extend(paths);
        if !item.cover_path.is_empty() {
            covers.insert(PathBuf::from(&item.cover_path));
        }
    }
    for target in &targets {
        ensure!(
            !kept
                .iter()
                .flat_map(saved_paths)
                .any(|p| p.starts_with(target)),
            "章节目录仍被其他章节使用"
        );
        unlink(roots, target)?;
    }
    if kept.is_empty() && !rebuild {
        for dir in &folders {
            let config = dir.join("config.json");
            if config.is_file() {
                unlink(roots, &config)?;
            }
            covers.insert(dir.join("cover.webp"));
        }
        for cover in covers {
            let shared: bool = db.query_row(
                "SELECT EXISTS(SELECT 1 FROM jm_catalogue WHERE album!=?1 AND coverPath=?2)",
                rusqlite::params![album, cover.to_string_lossy().as_ref()],
                |r| r.get(0),
            )?;
            if !shared && cover.is_file() {
                unlink(roots, &cover)?;
            }
        }
        for dir in folders {
            if dir.try_exists()? && fs::read_dir(&dir)?.next().is_none() {
                fs::remove_dir(dir)?;
            }
        }
    }
    let action = if rebuild {
        Change::Rebuild
    } else {
        Change::Delete
    };
    if !kept.is_empty() && !rebuild {
        publish(roots, &kept)?;
    }
    change(db, action, removed.into_iter().map(|t| t.id).collect())
}

/// Verify only the just-completed chapter before committing its status.
/// A stale/missing human-readable index may be rebuilt from SQLite and
/// must not cause WorkManager to download an already committed chapter.
pub(super) fn finish(
    db: &mut Connection,
    id: i32,
    attempt: u32,
    roots: &[PathBuf],
    path: Option<String>,
    pages: Option<usize>,
) -> Result<queue::Outcome> {
    if let Some(path) = &path {
        safe_path(roots, Path::new(path))?;
        verify(Path::new(path), pages.context("缺少章节页数")?)?;
    }
    let mut result = queue::finish(db, id, attempt, path)?;
    if result.accepted && !result.retry && result.idle {
        result.warning = publish_if_ready(db, id, roots)
            .err()
            .map(|e| format!("下载目录索引未更新：{e:#}"));
    }
    Ok(result)
}

fn publish_if_ready(db: &Connection, id: i32, roots: &[PathBuf]) -> Result<()> {
    let album: i32 = db.query_row("SELECT album FROM jm_catalogue WHERE id=?1", [id], |r| {
        r.get(0)
    })?;
    let pending: bool = db.query_row(
        "SELECT EXISTS(SELECT 1 FROM jm_catalogue WHERE album=?1 AND status IN ('pending','downloading'))",
        [album],
        |r| r.get(0),
    )?;
    if !pending {
        publish(roots, &group(db, album, false)?)?;
    }
    Ok(())
}

fn publish(roots: &[PathBuf], items: &[Task]) -> Result<()> {
    let Some(book) = items.first() else {
        return Ok(());
    };
    validate(roots, items)?;
    let mut folders = HashSet::new();
    let mut rows = Vec::with_capacity(items.len());
    for chapter in items {
        let path = if chapter.zip_path.is_empty() {
            locations(
                roots,
                chapter.album(),
                chapter.title(),
                chapter.id,
                &chapter.chapter_name,
            )?
            .remove(0)
        } else {
            PathBuf::from(&chapter.zip_path)
        };
        let folder = component(chapter.title(), &format!("{}_", chapter.album()), "")?;
        for root in roots {
            let dir = root.join(&folder);
            safe_path(roots, &dir)?;
            if dir.is_dir() {
                folders.insert(dir);
            }
        }
        let count = if chapter.status == "complete" {
            crate::offline::page_count(&path)?
        } else {
            0
        };
        let title = if chapter.chapter_name.trim().is_empty() {
            if items.len() > 1 {
                chapter.name.as_str()
            } else {
                "单篇"
            }
        } else {
            &chapter.chapter_name
        };
        rows.push(json!({"id":chapter.id,"name":title,"path":path,"status":chapter.status,"imageCount":count}));
    }
    for folder in folders {
        let data = json!({
            "id":book.album(),"title":book.title(),"authors":book.author_list,"tags":book.tag_list,
            "cachePath":folder,"coverPath":folder.join("cover.webp"),"chapters":rows
        });
        let target = folder.join("config.json");
        let temp = folder.join(".jm-catalog.tmp");
        safe_path(roots, &target)?;
        safe_path(roots, &temp)?;
        // Per-album lock and the single DB connection serialize publishers.
        if temp.try_exists()? {
            fs::remove_file(&temp)?;
        }
        let file = fs::OpenOptions::new()
            .create_new(true)
            .write(true)
            .open(&temp)?;
        let write = || -> Result<()> {
            let mut writer = BufWriter::new(file);
            serde_json::to_writer(&mut writer, &data)?;
            writer.flush()?;
            drop(writer);
            fs::rename(&temp, &target)?;
            Ok(())
        };
        if let Err(e) = write() {
            let _ = fs::remove_file(&temp);
            return Err(e);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use rusqlite::params;

    #[test]
    fn multiple_roots_finish_and_cleanup_keep_unmounted_rows() -> Result<()> {
        let mut db = Connection::open_in_memory()?;
        super::super::initialize(&db)?;
        let stamp = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)?
            .as_nanos();
        let base =
            std::env::temp_dir().join(format!("jm-downloads-{}-{stamp}", std::process::id()));
        let roots = vec![base.join("ext/download"), base.join("int/download")];
        let mut paths = vec![];
        for (i, root) in roots.iter().enumerate() {
            let id = 10 + i as i32;
            let folder = root.join("1_title");
            let path = folder.join(format!("part_{id}"));
            fs::create_dir_all(&path)?;
            fs::write(path.join(".jm-pages.json"), r#"["0:a.jpg"]"#)?;
            db.execute("INSERT INTO download_comics VALUES (?1,'part','[]','[]','',?2,0,'downloading',?1,1,'title','part')",
                params![id,path.to_string_lossy().as_ref()])?;
            paths.push(path);
        }
        let path = |i: usize| Some(paths[i].to_string_lossy().into_owned());
        assert!(finish(&mut db, 10, 1, &roots, path(0), Some(1)).is_err());
        for (i, dir) in paths.iter().enumerate() {
            fs::write(dir.join("0.webp"), b"test")?;
            let done = finish(&mut db, 10 + i as i32, 1, &roots, path(i), Some(1))?;
            assert!(done.accepted && done.warning.is_none());
            assert_eq!(dir.parent().unwrap().join("config.json").is_file(), i == 1);
        }
        for dir in &paths {
            let index: serde_json::Value =
                serde_json::from_slice(&fs::read(dir.parent().unwrap().join("config.json"))?)?;
            assert_eq!(index["chapters"][0]["imageCount"], 1);
            assert_eq!(index["chapters"][1]["id"], 11);
        }
        assert!(preflight(&db, &roots[..1], &[10, 11]).is_err());
        assert!(safe_path(&roots, &roots[0].join("../other")).is_err());
        assert!(safe_path(&roots, &roots[0]).is_err());
        change(&db, Change::StageRemoval, vec![10, 11])?;
        assert!(clear(&db, &roots[..1]).is_err());
        assert_eq!(group(&db, 1, false)?.len(), 2);
        assert!(paths.iter().all(|p| p.is_dir()));
        clear(&db, &roots)?;
        assert!(group(&db, 1, false)?.is_empty());
        assert!(paths.iter().all(|p| !p.exists()));
        fs::remove_dir_all(base)?;
        Ok(())
    }
}
