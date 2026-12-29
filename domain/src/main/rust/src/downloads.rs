//! Only this module opens Android's app_database. Preserve the v1 column names,
//! JSON lists and chapter identifiers so an upgrade keeps files and running work.
mod bulk;
mod files;
mod progress;
mod queue;
mod shelf;

pub(crate) use bulk::{batch, BatchCommand};
pub(crate) use progress::progress;

use crate::{model::Comic, store::Database};
use anyhow::{ensure, Context, Result};
use bytes::Bytes;
use rusqlite::{params, Connection, Row};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};
use std::path::PathBuf;

static DB: Database = Database::new(initialize);

fn initialize(db: &Connection) -> Result<()> {
    let version: i32 = db.query_row("PRAGMA user_version", [], |r| r.get(0))?;
    ensure!(matches!(version, 0 | 1), "无法打开下载数据库版本 {version}");
    db.execute_batch(
        "PRAGMA foreign_keys=ON;
         BEGIN IMMEDIATE;
         CREATE TABLE IF NOT EXISTS download_comics (
           id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL,
           authorList TEXT NOT NULL, tagList TEXT NOT NULL,
           coverPath TEXT NOT NULL, zipPath TEXT NOT NULL,
           progress REAL NOT NULL, status TEXT NOT NULL, createTime INTEGER NOT NULL,
           groupId INTEGER NOT NULL, groupName TEXT NOT NULL, chapterName TEXT NOT NULL
         );
         CREATE INDEX IF NOT EXISTS jm_group ON download_comics(
           COALESCE(NULLIF(groupId,0),id),createTime
         );
         CREATE INDEX IF NOT EXISTS jm_status ON download_comics(status,createTime);
         CREATE TABLE IF NOT EXISTS jm_chapter_order (
           chapter INTEGER PRIMARY KEY REFERENCES download_comics(id) ON DELETE CASCADE,
           position INTEGER NOT NULL
         );
         CREATE TABLE IF NOT EXISTS jm_batch (
           chapter INTEGER PRIMARY KEY REFERENCES download_comics(id) ON DELETE CASCADE,
           batch TEXT NOT NULL
         );
         CREATE INDEX IF NOT EXISTS jm_batch_members ON jm_batch(batch);
         CREATE TEMP TRIGGER IF NOT EXISTS detach_batch
         AFTER UPDATE OF status ON main.download_comics
         WHEN NEW.status='paused' OR (OLD.status='error' AND NEW.status='pending')
         BEGIN
             DELETE FROM jm_batch WHERE chapter=NEW.id;
         END;
         -- This connection is opened once per app process, before any worker
         -- can claim a row. A dead process cannot still own a decoder slot.
         UPDATE download_comics SET status='pending' WHERE status='downloading';
         CREATE TEMP VIEW IF NOT EXISTS jm_catalogue AS
           SELECT d.*, COALESCE(NULLIF(d.groupId,0),d.id) AS album, o.position
           FROM download_comics d LEFT JOIN jm_chapter_order o ON d.id=o.chapter;
         PRAGMA user_version=1;
         COMMIT;",
    )?;
    progress::initialize(db)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Task {
    id: i32,
    name: String,
    author_list: Vec<String>,
    tag_list: Vec<String>,
    cover_path: String,
    zip_path: String,
    progress: f32,
    status: String,
    create_time: i64,
    group_id: i32,
    group_name: String,
    chapter_name: String,
}

impl Task {
    fn read(row: &Row<'_>) -> Result<Self> {
        Ok(Self {
            id: row.get("id")?,
            name: row.get("name")?,
            author_list: serde_json::from_str(row.get_ref("authorList")?.as_str()?)?,
            tag_list: serde_json::from_str(row.get_ref("tagList")?.as_str()?)?,
            cover_path: row.get("coverPath")?,
            zip_path: row.get("zipPath")?,
            progress: row.get::<_, f32>("progress")?.clamp(0.0, 1.0),
            status: row.get("status")?,
            create_time: row.get("createTime")?,
            group_id: row.get("groupId")?,
            group_name: row.get("groupName")?,
            chapter_name: row.get("chapterName")?,
        })
    }

    fn album(&self) -> i32 {
        if self.group_id == 0 {
            self.id
        } else {
            self.group_id
        }
    }

    fn title(&self) -> &str {
        if self.group_name.trim().is_empty() {
            &self.name
        } else {
            &self.group_name
        }
    }
}

// The same compact model is used for selection, bulk downloads and encrypted
// backup contents. It deliberately has no device paths or transient status.
#[derive(Serialize, Deserialize)]
pub(crate) struct Album {
    pub(crate) id: i32,
    pub(crate) name: String,
    pub(crate) authors: Vec<String>,
    pub(crate) tags: Vec<String>,
    pub(crate) chapters: Vec<Chapter>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Chapter {
    pub(crate) id: i32,
    pub(crate) name: String,
    pub(crate) sort_order: i64,
}

impl From<Comic> for Album {
    fn from(comic: Comic) -> Self {
        Self {
            id: comic.id,
            name: comic.name,
            authors: comic.author_list,
            tags: comic.tag_list,
            chapters: comic
                .comic_chapter_list
                .into_iter()
                .map(|c| Chapter {
                    id: c.id,
                    name: c.name,
                    sort_order: c.sort_order.into(),
                })
                .collect(),
        }
    }
}

#[derive(Serialize)]
struct Added {
    ids: Vec<i32>,
    groups: usize,
}

/// Restore reading order without changing insertion times (used by the task
/// island). Chapters absent from a partial catalogue keep their relative slots.
fn order_chapters(db: &Connection, album: i32, order: &[i32]) -> Result<()> {
    if order.len() < 2 {
        return Ok(());
    }
    let current = ids(db,
        "SELECT id FROM jm_catalogue WHERE album=?1 ORDER BY position IS NULL,position,createTime,id",
        [album])?;
    let mut owned: HashSet<_> = current.iter().copied().collect();
    let requested: Vec<_> = order
        .iter()
        .copied()
        .filter(|id| owned.remove(id))
        .collect();
    // Only the IDs not mentioned in the incoming catalogue are still in owned.
    let mut replacement = requested.into_iter();
    let mut corrected = current.clone();
    for id in &mut corrected {
        if !owned.contains(id) {
            *id = replacement.next().context("章节顺序不完整")?;
        }
    }
    if current != corrected {
        let mut update = db.prepare_cached(
            "INSERT INTO jm_chapter_order(chapter,position) VALUES(?1,?2)
             ON CONFLICT(chapter) DO UPDATE SET position=excluded.position",
        )?;
        for (position, id) in corrected.iter().enumerate() {
            update.execute(params![id, position])?;
        }
    }
    Ok(())
}

/// A failure rolls back the batch. Existing chapters retain their status, paths
/// and progress, even if a selection repeats an ID or was restored twice.
fn add(db: &mut Connection, groups: Vec<Album>, now: i64, order: Vec<i32>) -> Result<Added> {
    let tx = db.transaction()?;
    let mut added = Added {
        ids: Vec::new(),
        groups: 0,
    };
    let mut time = now.max(
        tx.query_row(
            "SELECT COALESCE(MAX(createTime),0) FROM download_comics",
            [],
            |r| r.get::<_, i64>(0),
        )?
        .saturating_add(1),
    );
    {
        let mut insert = tx.prepare_cached(
            "INSERT INTO download_comics
             (id,name,authorList,tagList,coverPath,zipPath,progress,status,createTime,groupId,groupName,chapterName)
             VALUES (?1,?2,?3,?4,'','',0,'pending',?5,?6,?7,?8)
             ON CONFLICT(id) DO NOTHING"
        )?;
        for mut album in groups {
            ensure!(
                album.id > 0 && !album.chapters.is_empty(),
                "下载目录缺少作品编号或章节"
            );
            let before = added.ids.len();
            album.chapters.sort_by_key(|c| c.sort_order);
            let authors = serde_json::to_string(&album.authors)?;
            let tags = serde_json::to_string(&album.tags)?;
            for chapter in &album.chapters {
                ensure!(chapter.id > 0, "章节编号无效");
                let name = if chapter.name == album.name {
                    ""
                } else {
                    &chapter.name
                };
                let title = format!("{} {}", album.name, name);
                if insert.execute(params![
                    chapter.id,
                    title.trim(),
                    authors,
                    tags,
                    time,
                    album.id,
                    album.name,
                    name
                ])? == 1
                {
                    added.ids.push(chapter.id);
                    time = time.saturating_add(1);
                }
            }
            if order.is_empty() {
                let sequence = album.chapters.iter().map(|c| c.id).collect::<Vec<_>>();
                order_chapters(&tx, album.id, &sequence)?;
            } else {
                order_chapters(&tx, album.id, &order)?;
            }
            if before != added.ids.len() {
                added.groups += 1;
            }
        }
    }
    tx.commit()?;
    Ok(added)
}

fn backup(db: &Connection) -> Result<Vec<Album>> {
    let mut groups = BTreeMap::<i32, Album>::new();
    let mut stmt = db.prepare_cached(
        "SELECT * FROM jm_catalogue ORDER BY album,position IS NULL,position,createTime,id",
    )?;
    let mut rows = stmt.query([])?;
    while let Some(row) = rows.next()? {
        let item = Task::read(row)?;
        let album = groups.entry(item.album()).or_insert_with(|| Album {
            id: item.album(),
            name: item.title().into(),
            authors: item.author_list.clone(),
            tags: item.tag_list.clone(),
            chapters: vec![],
        });
        album.chapters.push(Chapter {
            id: item.id,
            name: item.chapter_name,
            sort_order: album.chapters.len() as i64 + 1,
        });
    }
    Ok(groups.into_values().collect())
}

fn tasks(db: &Connection, sql: &str, params: impl rusqlite::Params) -> Result<Vec<Task>> {
    let mut stmt = db.prepare_cached(sql)?;
    let mut rows = stmt.query(params)?;
    let mut items = vec![];
    while let Some(row) = rows.next()? {
        items.push(Task::read(row)?);
    }
    Ok(items)
}

fn group(db: &Connection, album: i32, complete: bool) -> Result<Vec<Task>> {
    tasks(
        db,
        "SELECT * FROM jm_catalogue WHERE album=?1
        AND (NOT ?2 OR status='complete') ORDER BY position IS NULL,position,createTime,id",
        params![album, complete],
    )
}

fn ids(db: &Connection, sql: &str, params: impl rusqlite::Params) -> Result<Vec<i32>> {
    let mut stmt = db.prepare_cached(sql)?;
    let rows = stmt.query_map(params, |row| row.get(0))?;
    Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
}

/// Single-statement transitions inspect the state *after* WorkManager stops.
/// A last-moment completion must not be undone by a pause or resume.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Change {
    Pause,
    StageRemoval,
    Resume,
    Retry,
    ScheduleFailed,
    Rebuild,
    Delete,
}

fn change(db: &Connection, action: Change, selected: Vec<i32>) -> Result<Vec<i32>> {
    let sql = match action {
        // Make any interrupted delete or rebuild recoverable, never readable
        // as a completed chapter after some of its files have been removed.
        Change::StageRemoval => {
            "UPDATE download_comics SET status='paused', progress=0
             WHERE id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
        Change::Pause => {
            "UPDATE download_comics SET status='paused' WHERE status IN ('downloading','pending')
             AND id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
        Change::Resume => {
            "UPDATE download_comics SET status='pending' WHERE status IN ('paused','error')
             AND id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
        Change::Retry => {
            "UPDATE download_comics SET status='pending',progress=0 WHERE status='error'
             AND id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
        Change::ScheduleFailed => {
            "UPDATE download_comics SET status='error' WHERE status='pending'
             AND id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
        Change::Rebuild => {
            "UPDATE download_comics SET status='pending',progress=0,zipPath=''
             WHERE status='paused' AND id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
        Change::Delete => {
            "DELETE FROM download_comics WHERE id IN (SELECT value FROM json_each(?1)) RETURNING id"
        }
    };
    ids(db, sql, [serde_json::to_string(&selected)?])
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub(crate) enum Command {
    AcceptBatch {
        token: String,
        now: i64,
    },
    CloseBatch {
        token: String,
    },
    Add {
        groups: Vec<Album>,
        now: i64,
        #[serde(default)]
        order: Vec<i32>,
    },
    HasDownloads,
    PrepareBackup {
        options: crate::backup::Options,
        protection: String,
        timestamp: i64,
        settings: Option<serde_json::Value>,
    },
    Chapter {
        id: i32,
    },
    Group {
        id: i32,
        complete: bool,
    },
    Detail {
        id: i32,
    },
    Groups {
        tab: shelf::Tab,
    },
    Working {
        after: i64,
    },
    CompletedIds {
        id: i32,
    },
    HasPending,
    Schedule {
        ids: Option<Vec<i32>>,
        live: Vec<i32>,
        batch: String,
    },
    Restartable {
        action: queue::Restart,
        ids: Option<Vec<i32>>,
        album: Option<i32>,
    },
    Claim {
        id: i32,
    },
    Release {
        id: i32,
    },
    Finish {
        id: i32,
        attempt: u32,
        roots: Vec<PathBuf>,
        pages: Option<usize>,
        path: Option<String>,
    },
    Preflight {
        ids: Vec<i32>,
        roots: Vec<PathBuf>,
    },
    RemoveFiles {
        album: i32,
        ids: Vec<i32>,
        roots: Vec<PathBuf>,
        rebuild: bool,
    },
    AllIds,
    GroupIds {
        album: i32,
    },
    Owners {
        ids: Vec<i32>,
    },
    Cover {
        id: i32,
        path: String,
        directory: String,
    },
    Downloading {
        id: i32,
    },
    Change {
        action: Change,
        ids: Vec<i32>,
    },
    Clear {
        roots: Vec<PathBuf>,
    },
}

fn encode(value: impl Serialize) -> Result<Bytes> {
    Ok(serde_json::to_vec(&value)?.into())
}

fn run(db: &mut Connection, command: Command) -> Result<Bytes> {
    use Command::*;
    match command {
        AcceptBatch { token, now } => return encode(bulk::accept(db, token, now)?),
        CloseBatch { token } => bulk::close(&token),
        Add { groups, now, order } => return encode(add(db, groups, now, order)?),
        HasDownloads => {
            return encode(db.query_row(
                "SELECT EXISTS(SELECT 1 FROM download_comics)",
                [],
                |row| row.get::<_, bool>(0),
            )?)
        }
        PrepareBackup {
            options,
            protection,
            timestamp,
            settings,
        } => {
            // Feed the snapshot directly to the format writer, never reconstruct
            // thousands of Android chapter objects just to send them back.
            let catalogue = Some(crate::backup::Catalogue {
                groups: backup(db)?,
            });
            return encode(crate::backup::plan(crate::backup::Command::Prepare {
                options,
                protection,
                timestamp,
                settings,
                catalogue,
            })?);
        }
        Chapter { id } => {
            return encode(tasks(
                db,
                "SELECT * FROM download_comics WHERE id=?1",
                [id],
            )?)
        }
        Group { id, complete } => return encode(group(db, id, complete)?),
        Detail { id } => return encode(shelf::detail(group(db, id, false)?)?.as_slice()),
        Groups { tab } => return encode(shelf::groups(db, tab)?),
        Working { after } => return encode(shelf::working(db, after)?),
        Schedule { ids, live, batch } => return encode(queue::plan(db, ids, live, batch)?),
        Restartable { action, ids, album } => {
            return encode(queue::restartable(db, action, ids, album)?)
        }
        Claim { id } => return encode(queue::claim(db, id)?.as_slice()),
        Release { id } => return encode(queue::release(db, id)?),
        Finish {
            id,
            attempt,
            roots,
            path,
            pages,
        } => return encode(files::finish(db, id, attempt, &roots, path, pages)?),
        Preflight { ids, roots } => files::preflight(db, &roots, &ids)?,
        RemoveFiles {
            album,
            ids,
            roots,
            rebuild,
        } => return encode(files::remove(db, &roots, album, ids, rebuild)?),
        CompletedIds { id } => {
            return encode(ids(
                db,
                "SELECT id FROM download_comics
            WHERE COALESCE(NULLIF(groupId,0),id)=?1 AND status='complete'",
                [id],
            )?)
        }
        HasPending => {
            return encode(db.query_row(
                "SELECT EXISTS(SELECT 1 FROM download_comics WHERE status='pending')",
                [],
                |row| row.get::<_, bool>(0),
            )?)
        }
        AllIds => return encode(ids(db, "SELECT id FROM download_comics", [])?),
        GroupIds { album } => {
            return encode(ids(
                db,
                "SELECT id FROM jm_catalogue WHERE album=?1",
                [album],
            )?)
        }
        Owners { ids: selected } => {
            return encode(ids(
                db,
                "SELECT DISTINCT COALESCE(NULLIF(groupId,0),id)
            FROM download_comics WHERE id IN (SELECT value FROM json_each(?1))",
                [serde_json::to_string(&selected)?],
            )?)
        }
        Cover {
            id,
            path,
            directory,
        } => {
            db.execute(
                "UPDATE download_comics SET coverPath=?2,zipPath=?3 WHERE id=?1 AND status='downloading'",
                params![id, path, directory],
            )?;
        }
        Downloading { id } => return encode(queue::downloading(db, id)?),
        Change { action, ids } => return encode(change(db, action, ids)?),
        Clear { roots } => files::clear(db, &roots)?,
    }
    encode(true)
}

pub(crate) async fn execute(path: String, command: Command) -> Result<Bytes> {
    DB.run(path, move |db| run(db, command))
        .await
        .context("下载数据库")
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    // Exercise the same operation names, serde types, SQL and return shapes as Android.
    fn call(db: &mut Connection, request: Value) -> Result<Value> {
        let input = serde_json::from_value(request)?;
        Ok(serde_json::from_slice(&run(db, input)?)?)
    }

    #[test]
    fn upgrade_keeps_completed_pages_and_restores_only_new_chapters() -> Result<()> {
        let schema: Value = serde_json::from_str(include_str!("../tests/fixtures/room-v1.json"))?;
        let mut db = Connection::open_in_memory()?;
        let create = schema["database"]["entities"][0]["createSql"]
            .as_str()
            .unwrap();
        db.execute_batch(&create.replace("${TABLE_NAME}", "download_comics"))?;
        db.execute_batch("PRAGMA user_version=1;
            INSERT INTO download_comics VALUES(10,'原作','[]','[]','','/offline/a',1,'complete',7,42,'原作','上');")?;
        initialize(&db)?;
        let add = json!({"kind":"add","now":9,"groups":[{
            "id":42,"name":"原作","authors":["A"],"tags":["B"],
            "chapters":[{"id":11,"name":"下","sortOrder":2},{"id":10,"name":"上","sortOrder":1}]
        }]});
        assert_eq!(call(&mut db, add.clone())?, json!({"ids":[11],"groups":1}));
        assert_eq!(call(&mut db, add)?, json!({"ids":[],"groups":0}));
        let working = call(&mut db, json!({"kind":"working","after":0}))?;
        assert_eq!(working["count"], 1);
        assert_eq!(working["groupId"], 42);
        let claim = call(&mut db, json!({"kind":"claim","id":11}))?;
        assert_eq!(claim[0]["task"]["status"], "downloading");
        let packet = [
            11_i32.to_le_bytes(),
            42_i32.to_le_bytes(),
            0.5_f32.to_le_bytes(),
        ]
        .concat();
        assert_eq!(
            &progress::apply_packet(&db, &packet)?[..],
            &0.75_f32.to_le_bytes()
        );
        let active = call(&mut db, json!({"kind":"groups","tab":"active"}))?;
        assert_eq!(active[0]["itemIds"], json!([11]));
        assert_eq!(active[0]["chapterCount"], 2);
        assert_eq!(active[0]["progress"], 0.75);
        assert_eq!(
            call(
                &mut db,
                json!({"kind":"change","action":"pause","ids":[10,11,11]})
            )?,
            json!([11])
        );
        assert_eq!(
            call(
                &mut db,
                json!({"kind":"change","action":"resume","ids":[10,11]})
            )?,
            json!([11])
        );
        let detail = call(&mut db, json!({"kind":"detail","id":42}))?;
        assert_eq!(detail[0]["items"][0]["zipPath"], "/offline/a");
        assert_eq!(detail[0]["items"][1]["progress"], 0.5);
        call(&mut db, json!({"kind":"claim","id":11}))?;
        // This fixture has no disk; model the verified terminal transition.
        queue::finish(&mut db, 11, 1, Some("/offline/b".into()))?;
        assert_eq!(call(&mut db, json!({"kind":"hasPending"}))?, false);
        assert_eq!(
            call(&mut db, json!({"kind":"completedIds","id":42}))?,
            json!([10, 11])
        );
        let export = json!({"kind":"prepareBackup","options":{"includeLocalSetting":false,
            "includeComicCache":true},"protection":"pattern","timestamp":42});
        let prepared = call(&mut db, export)?;
        let payload: Value = serde_json::from_str(prepared["payload"].as_str().unwrap())?;
        let groups = &payload["comicCache"]["groups"];
        assert_eq!(groups[0]["chapters"][1]["id"], 11);
        assert!(groups[0].get("zipPath").is_none());

        // Filling a gap cannot move earlier chapters to the end of the PDF.
        let restore = json!({"kind":"add","now":99,"groups":[{
            "id":42,"name":"原作","authors":[],"tags":[],
            "chapters":[{"id":10,"name":"上","sortOrder":2},{"id":9,"name":"序","sortOrder":1},
                        {"id":11,"name":"下","sortOrder":3}]
        }]});
        assert_eq!(call(&mut db, restore)?["ids"], json!([9]));
        let detail = call(&mut db, json!({"kind":"detail","id":42}))?;
        assert_eq!(detail[0]["summary"]["itemIds"], json!([9, 10, 11]));
        assert_eq!(detail[0]["summary"]["latestTime"], 99);
        assert_eq!(detail[0]["items"][1]["createTime"], 7);
        assert_eq!(backup(&db)?[0].chapters[0].id, 9);
        call(
            &mut db,
            json!({"kind":"change","action":"stageRemoval","ids":[10]}),
        )?;
        let interrupted = call(&mut db, json!({"kind":"chapter","id":10}))?;
        assert_eq!(interrupted[0]["status"], "paused");
        assert_eq!(interrupted[0]["zipPath"], "/offline/a");
        assert_eq!(
            call(&mut db, json!({"kind":"completedIds","id":42}))?,
            json!([11])
        );
        call(
            &mut db,
            json!({"kind":"change","action":"delete","ids":[10]}),
        )?;
        assert_eq!(
            db.query_row(
                "SELECT COUNT(*) FROM jm_chapter_order WHERE chapter=10",
                [],
                |r| r.get::<_, i32>(0)
            )?,
            0
        );
        Ok(())
    }
}
