//! Small, local-only data. Keep reading position updates independent of the
//! number of books. downloads.rs owns the separate persistent queue.
use anyhow::{ensure, Context, Result};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::{collections::BTreeMap, sync::Mutex};

/// One serial connection per physical database. Blocking SQLite never runs on
/// the network executor and the queue cannot delay a progress write by holding
/// its connection. Transactions are never interleaved on a connection.
pub(crate) struct Database {
    connection: Mutex<Option<Connection>>,
    init: fn(&Connection) -> Result<()>,
}

impl Database {
    pub const fn new(init: fn(&Connection) -> Result<()>) -> Self {
        Self {
            connection: Mutex::new(None),
            init,
        }
    }

    pub async fn run<T: Send + 'static>(
        &'static self,
        path: String,
        action: impl FnOnce(&mut Connection) -> Result<T> + Send + 'static,
    ) -> Result<T> {
        self.access(Some(path), action).await
    }

    /// Compact update packets are accepted only after a successful open.
    pub async fn run_open<T: Send + 'static>(
        &'static self,
        action: impl FnOnce(&mut Connection) -> Result<T> + Send + 'static,
    ) -> Result<T> {
        self.access(None, action).await
    }

    async fn access<T: Send + 'static>(
        &'static self,
        path: Option<String>,
        action: impl FnOnce(&mut Connection) -> Result<T> + Send + 'static,
    ) -> Result<T> {
        tokio::task::spawn_blocking(move || {
            let mut slot = self.connection.lock().unwrap_or_else(|e| e.into_inner());
            if slot.is_none() {
                let path = path.context("数据库尚未打开")?;
                if let Some(parent) = std::path::Path::new(&path).parent() {
                    std::fs::create_dir_all(parent)?;
                }
                let connection = Connection::open(path)?;
                connection.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;")?;
                (self.init)(&connection)?;
                *slot = Some(connection);
            }
            action(slot.as_mut().unwrap())
        })
        .await?
    }
}

pub(crate) static DB: Database = Database::new(|db| {
    db.execute_batch(
        "CREATE TABLE IF NOT EXISTS progress (
            album INTEGER PRIMARY KEY, chapter INTEGER NOT NULL,
            page INTEGER NOT NULL, pages INTEGER NOT NULL, touched INTEGER NOT NULL
         );
         CREATE TABLE IF NOT EXISTS opened (
            album INTEGER NOT NULL, chapter INTEGER NOT NULL,
            PRIMARY KEY(album,chapter)
         ) WITHOUT ROWID;
         CREATE TABLE IF NOT EXISTS chapter_parent (
            chapter INTEGER PRIMARY KEY, album INTEGER NOT NULL
         );
         CREATE INDEX IF NOT EXISTS opened_by_chapter ON opened(chapter);
         CREATE TABLE IF NOT EXISTS home (
            owner INTEGER PRIMARY KEY, snapshot BLOB NOT NULL
         );",
    )?;
    Ok(())
});
#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Progress {
    last_chapter_id: i32,
    read_chapter_ids: Vec<i32>,
    last_page_index: i32,
    last_chapter_page_count: i32,
    last_read_at: i64,
}

// Query just the requested shelves. Opened chapter IDs are much larger than
// positions and are needed only while a chapter selector is on screen.
fn select(db: &Connection, albums: &[i32], opened: bool) -> Result<BTreeMap<i32, Progress>> {
    let keys = serde_json::to_string(albums)?;
    let mut result = BTreeMap::new();
    let mut stmt = db.prepare_cached(
        "SELECT album,chapter,page,pages,touched FROM progress
         WHERE album IN (SELECT value FROM json_each(?1))",
    )?;
    let mut rows = stmt.query([&keys])?;
    while let Some(row) = rows.next()? {
        result.insert(
            row.get(0)?,
            Progress {
                last_chapter_id: row.get(1)?,
                last_page_index: row.get(2)?,
                last_chapter_page_count: row.get(3)?,
                last_read_at: row.get(4)?,
                ..Progress::default()
            },
        );
    }
    if opened {
        let mut stmt = db.prepare_cached(
            "SELECT album,chapter FROM opened WHERE album IN (SELECT value FROM json_each(?1))",
        )?;
        let mut rows = stmt.query([keys])?;
        while let Some(row) = rows.next()? {
            if let Some(entry) = result.get_mut(&row.get::<_, i32>(0)?) {
                entry.read_chapter_ids.push(row.get(1)?);
            }
        }
    }
    Ok(result)
}

pub async fn load(path: String, albums: Vec<i32>, opened: bool) -> Result<BTreeMap<i32, Progress>> {
    DB.run(path, move |db| select(db, &albums, opened)).await
}

fn position(db: &Connection, album: i32, chapter: i32, pages: i32) -> Result<i32> {
    ensure!(album > 0 && chapter > 0 && pages > 0, "章节信息不完整");
    let previous = db
        .prepare_cached("SELECT page FROM progress WHERE album=?1 AND chapter=?2 AND pages>0")?
        .query_row(params![album, chapter], |row| row.get::<_, i32>(0))
        .optional()?;
    Ok(previous.unwrap_or(0).clamp(0, pages - 1))
}

pub async fn known_album(path: String, chapter: i32) -> Result<Option<i32>> {
    DB.run(path, move |db| {
        Ok(db
            .query_row(
                "SELECT album FROM chapter_parent WHERE chapter=?1
         UNION ALL SELECT album FROM opened WHERE chapter=?1 AND album!=?1 LIMIT 1",
                [chapter],
                |row| row.get(0),
            )
            .optional()?)
    })
    .await
}

// An earlier offline/partial lookup may have recorded the chapter as a
// standalone work. Reconcile only proven children and keep the newest position.
fn bind(db: &mut Connection, album: i32, chapters: &[i32]) -> Result<()> {
    ensure!(
        album > 0 && chapters.iter().all(|&c| c > 0),
        "无效作品或章节"
    );
    if chapters.is_empty() || chapters == [album] {
        return Ok(());
    }
    // Reader resume is normally a single already-known chapter. A standalone
    // progress row can still appear later, so verify both tables, not just
    // the parent mapping, before skipping the reconciliation transaction.
    if let [chapter] = chapters {
        let known: bool = db
            .prepare_cached(
                "SELECT EXISTS(SELECT 1 FROM chapter_parent WHERE chapter=?1 AND album=?2)
             AND NOT EXISTS(SELECT 1 FROM progress WHERE album=?1 AND chapter=?1)",
            )?
            .query_row(params![chapter, album], |r| r.get(0))?;
        if known {
            return Ok(());
        }
    }
    let keys = serde_json::to_string(chapters)?;
    let tx = db.transaction()?;
    tx.execute(
        "INSERT INTO chapter_parent(chapter,album)
        SELECT value,?1 FROM json_each(?2) WHERE value!=?1
        ON CONFLICT(chapter) DO UPDATE SET album=excluded.album WHERE album!=excluded.album",
        params![album, keys],
    )?;
    let orphans: bool = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM progress WHERE album IN (SELECT value FROM json_each(?1))
         AND album=chapter AND album!=?2)",
        params![keys, album],
        |r| r.get(0),
    )?;
    if orphans {
        tx.execute("INSERT INTO progress(album,chapter,page,pages,touched)
            SELECT ?1,chapter,page,pages,touched FROM progress WHERE album IN (SELECT value FROM json_each(?2))
            AND album=chapter AND album!=?1 ORDER BY touched DESC LIMIT 1
            ON CONFLICT(album) DO UPDATE SET chapter=excluded.chapter,page=excluded.page,
            pages=excluded.pages,touched=excluded.touched WHERE excluded.touched>progress.touched",
            params![album,keys])?;
        tx.execute(
            "INSERT OR IGNORE INTO opened SELECT ?1, chapter FROM opened
            WHERE album IN (SELECT value FROM json_each(?2)) AND album=chapter AND album!=?1",
            params![album, keys],
        )?;
        tx.execute(
            "DELETE FROM opened WHERE album IN (SELECT value FROM json_each(?2))
            AND album=chapter AND album!=?1",
            params![album, keys],
        )?;
        tx.execute(
            "DELETE FROM progress WHERE album IN (SELECT value FROM json_each(?2))
            AND album=chapter AND album!=?1",
            params![album, keys],
        )?;
    }
    tx.commit()?;
    Ok(())
}

#[derive(Serialize)]
pub struct Target {
    chapter: i32,
    resumed: bool,
    progress: Option<Progress>,
}

fn resolve(db: &mut Connection, album: i32, chapters: &[i32], opened: bool) -> Result<Target> {
    bind(db, album, chapters)?;
    let progress = select(db, &[album], opened)?.remove(&album);
    let last = progress
        .as_ref()
        .map(|p| p.last_chapter_id)
        .filter(|id| *id > 0 && (chapters.is_empty() || chapters.contains(id)));
    Ok(Target {
        chapter: last.or_else(|| chapters.first().copied()).unwrap_or(album),
        resumed: last.is_some(),
        progress,
    })
}

pub async fn target(path: String, album: i32, chapters: Vec<i32>, opened: bool) -> Result<Target> {
    DB.run(path, move |db| resolve(db, album, &chapters, opened))
        .await
}

pub async fn resume(path: String, album: i32, chapter: i32, pages: i32) -> Result<i32> {
    DB.run(path, move |db| {
        if chapter != album {
            bind(db, album, &[chapter])?;
        }
        position(db, album, chapter, pages)
    })
    .await
}

pub async fn import(path: String, records: BTreeMap<String, Progress>) -> Result<()> {
    DB.run(path, move |db| {
        if records.is_empty() {
            return Ok(());
        }
        let tx = db.transaction()?;
        for (album, record) in records {
            let album = album.parse::<i32>()?;
            tx.execute(
                "INSERT OR IGNORE INTO progress VALUES(?,?,?,?,?)",
                params![
                    album,
                    record.last_chapter_id,
                    record.last_page_index,
                    record.last_chapter_page_count,
                    record.last_read_at
                ],
            )?;
            for chapter in record.read_chapter_ids {
                tx.execute(
                    "INSERT OR IGNORE INTO opened VALUES(?,?)",
                    params![album, chapter],
                )?;
            }
        }
        tx.commit()?;
        Ok(())
    })
    .await
}

fn commit(db: &mut Connection, mut entries: &[u8]) -> Result<()> {
    use bytes::Buf;
    ensure!(
        !entries.is_empty() && entries.len() % 24 == 0,
        "阅读进度数据不完整"
    );
    let tx = db.transaction()?;
    {
        let mut record = tx.prepare_cached(
            "INSERT INTO progress VALUES(?,?,?,?,?) ON CONFLICT(album) DO UPDATE SET
             chapter=excluded.chapter, page=excluded.page, pages=excluded.pages, touched=excluded.touched"
        )?;
        let mut opened = tx.prepare_cached("INSERT OR IGNORE INTO opened VALUES(?,?)")?;
        while !entries.is_empty() {
            let album = entries.get_i32_le();
            let chapter = entries.get_i32_le();
            let page = entries.get_i32_le();
            let pages = entries.get_i32_le();
            let touched = entries.get_i64_le();
            ensure!(album > 0 && chapter > 0 && pages > 0, "无效阅读记录");
            record.execute(params![
                album,
                chapter,
                page.clamp(0, pages - 1),
                pages,
                touched
            ])?;
            opened.execute(params![album, chapter])?;
        }
    }
    tx.commit()?;
    Ok(())
}

pub async fn save(packet: Vec<u8>) -> Result<()> {
    DB.run_open(move |db| commit(db, &packet[1..])).await
}

pub async fn snapshot(path: String, owner: i32) -> Result<Option<Vec<u8>>> {
    DB.run(path, move |db| {
        Ok(db
            .query_row("SELECT snapshot FROM home WHERE owner=?", [owner], |r| {
                r.get(0)
            })
            .optional()?)
    })
    .await
}

pub async fn remember(path: String, owner: i32, bytes: Vec<u8>) -> Result<()> {
    DB.run(path, move |db| {
        let tx = db.transaction()?;
        tx.execute("DELETE FROM home WHERE owner != ?", [owner])?;
        tx.execute(
            "INSERT OR REPLACE INTO home VALUES(?,?)",
            params![owner, bytes],
        )?;
        tx.commit()?;
        Ok(())
    })
    .await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn verified_parent_adopts_only_its_own_orphans_and_respects_local_selection() -> Result<()> {
        let mut db = Connection::open_in_memory()?;
        (DB.init)(&db)?;
        db.execute_batch("INSERT INTO progress VALUES (3,10,1,10,50),(11,11,7,10,60),(12,12,4,10,20),(13,13,1,4,80);
            INSERT INTO opened VALUES (3,10),(11,11),(12,12),(13,13);")?;
        let full = resolve(&mut db, 3, &[10, 11, 12], true)?;
        assert_eq!((full.chapter, full.resumed), (11, true));
        assert_eq!(full.progress.unwrap().read_chapter_ids, [10, 11, 12]);
        let local = resolve(&mut db, 3, &[10, 12], false)?;
        assert_eq!((local.chapter, local.resumed), (10, false));
        assert_eq!(position(&db, 3, 11, 10)?, 7);
        assert_eq!(position(&db, 13, 13, 4)?, 1);
        bind(&mut db, 3, &[11])?;
        db.execute_batch("INSERT INTO progress VALUES(11,11,8,10,70)")?;
        bind(&mut db, 3, &[11])?;
        assert_eq!(position(&db, 3, 11, 10)?, 8);
        Ok(())
    }

    #[test]
    fn history_returns_only_requested_albums_and_bounds_a_shorter_chapter() -> Result<()> {
        let mut db = Connection::open_in_memory()?;
        (DB.init)(&db)?;
        let mut batch = vec![];
        for (id, chapter) in [(1_i32, 11_i32), (2, 20), (1, 12)] {
            for v in [id, chapter, 8, 10] {
                batch.extend(v.to_le_bytes());
            }
            batch.extend(54_i64.to_le_bytes());
        }
        commit(&mut db, &batch)?;
        assert_eq!(position(&db, 1, 12, 5)?, 4);
        assert_eq!(position(&db, 1, 11, 10)?, 0);
        let page = select(&db, &[1, 4], false)?;
        assert_eq!(page.len(), 1);
        assert!(page[&1].read_chapter_ids.is_empty());
        assert_eq!(select(&db, &[1], true)?[&1].read_chapter_ids, [11, 12]);
        Ok(())
    }
}
