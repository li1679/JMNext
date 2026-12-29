//! WorkManager executes these plans; Rust never runs a second scheduler.
//! A row in jm_batch records membership only, never a second task status.
use super::{ids, progress, Task};
use anyhow::{ensure, Result};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

const MAX_ATTEMPTS: u32 = 6;
const SUBMIT_WINDOW: usize = 16;
const BACKOFF_SECONDS: u64 = 30;
const PAGE_TIMEOUT_MS: u64 = 180_000;
const TICK_INTERVAL_MS: u64 = 500;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Plan {
    batches: Vec<Vec<i32>>,
    total: usize,
    backoff_seconds: u64,
    backoff_policy: &'static str,
}

/// A missing selection denotes process recovery. Preserve existing unique
/// jobs and their WorkManager backoff, even when the process died mid-page.
pub(super) fn plan(
    db: &mut Connection,
    selected: Option<Vec<i32>>,
    live: Vec<i32>,
    batch: String,
) -> Result<Plan> {
    let tx = db.transaction()?;
    let mut ordered = match selected {
        None => ids(
            &tx,
            "SELECT id FROM download_comics WHERE status='pending'
             ORDER BY progress DESC,createTime,id",
            [],
        )?,
        Some(wanted) => ids(
            &tx,
            "SELECT id FROM download_comics WHERE status='pending'
             AND id IN (SELECT value FROM json_each(?1)) ORDER BY progress DESC,createTime,id",
            [serde_json::to_string(&wanted)?],
        )?,
    };
    // Resume chapters with verified partial work first; equal progress keeps
    // creation order. The separate reading-order table is never rewritten here.
    let live: HashSet<_> = live.into_iter().collect();
    ordered.retain(|id| !live.contains(id));
    if ordered.len() > 1 {
        let chosen = serde_json::to_string(&ordered)?;
        ensure!(!batch.is_empty(), "缺少下载批次");
        // An interrupted submission keeps its original receipt membership.
        tx.execute(
            "INSERT OR IGNORE INTO jm_batch(chapter,batch)
            SELECT value,?2 FROM json_each(?1)",
            params![chosen, batch],
        )?;
    }
    tx.commit()?;
    Ok(Plan {
        batches: ordered
            .chunks(SUBMIT_WINDOW)
            .map(|chunk| chunk.to_vec())
            .collect(),
        total: ordered.len(),
        backoff_seconds: BACKOFF_SECONDS,
        backoff_policy: "LINEAR",
    })
}

#[derive(Deserialize, Clone, Copy)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Restart {
    Resume,
    Retry,
}

/// Re-evaluate a possibly stale selection before asking Android to cancel
/// anything. In a mixed selection, already-running siblings keep their jobs.
pub(super) fn restartable(
    db: &Connection,
    action: Restart,
    selected: Option<Vec<i32>>,
    album: Option<i32>,
) -> Result<Vec<i32>> {
    ensure!(selected.is_some() ^ album.is_some(), "请选择章节或一部作品");
    let selected = selected.map(|v| serde_json::to_string(&v)).transpose()?;
    ids(
        db,
        "SELECT id FROM jm_catalogue WHERE (status='error' OR (?1 AND status='paused'))
         AND (album=?2 OR id IN (SELECT value FROM json_each(?3))) ORDER BY createTime,id",
        params![matches!(action, Restart::Resume), album, selected],
    )
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Claim {
    task: Task,
    album: i32,
    progress: f32,
    timeout_ms: u64,
    interval_ms: u64,
}

/// Under the Android chapter lock a downloading row can only be a restarted
/// worker. Terminal, paused and deleted tasks never return a claim.
pub(super) fn claim(db: &mut Connection, id: i32) -> Result<Option<Claim>> {
    let tx = db.transaction()?;
    let task = {
        let mut stmt = tx.prepare_cached(
            "UPDATE download_comics SET status='downloading' WHERE id=?1
             AND status IN ('pending','downloading') RETURNING *",
        )?;
        let mut rows = stmt.query([id])?;
        rows.next()?.map(Task::read).transpose()?
    };
    let Some(task) = task else {
        return Ok(None);
    };
    let album = task.album();
    let progress = progress::fraction(&tx, album)?;
    tx.commit()?;
    Ok(Some(Claim {
        task,
        album,
        progress,
        timeout_ms: PAGE_TIMEOUT_MS,
        interval_ms: TICK_INTERVAL_MS,
    }))
}

#[derive(Serialize)]
pub(super) struct Receipt {
    success: usize,
    failed: usize,
}

fn receipt(db: &Connection, id: i32, success: bool) -> Result<Option<Receipt>> {
    let batch = db
        .query_row("SELECT batch FROM jm_batch WHERE chapter=?1", [id], |row| {
            row.get::<_, String>(0)
        })
        .optional()?;
    let Some(batch) = batch else {
        return Ok(Some(Receipt {
            success: success as usize,
            failed: (!success) as usize,
        }));
    };
    let outstanding: bool = db.query_row(
        "SELECT EXISTS(SELECT 1 FROM jm_batch b JOIN download_comics d ON d.id=b.chapter
         WHERE b.batch=?1 AND d.status IN ('pending','downloading'))",
        [&batch],
        |row| row.get(0),
    )?;
    if outstanding {
        return Ok(None);
    }
    let (done, failed): (usize, usize) = db.query_row(
        "SELECT SUM(status='complete'),SUM(status='error') FROM jm_batch b
         JOIN download_comics d ON d.id=b.chapter WHERE b.batch=?1",
        [&batch],
        |row| Ok((row.get(0)?, row.get(1)?)),
    )?;
    db.execute("DELETE FROM jm_batch WHERE batch=?1", [batch])?;
    Ok(Some(Receipt {
        success: done,
        failed,
    }))
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Outcome {
    pub(super) accepted: bool,
    pub(super) retry: bool,
    pub(super) idle: bool,
    pub(super) warning: Option<String>,
    progress: f32,
    receipt: Option<Receipt>,
}

/// The caller submits a path only after validating the complete manifest.
/// No retry re-enqueues work: WorkManager owns its attempt counter and delay.
pub(super) fn finish(
    db: &mut Connection,
    id: i32,
    attempt: u32,
    path: Option<String>,
) -> Result<Outcome> {
    ensure!(
        attempt > 0 && path.as_ref().is_none_or(|s| !s.is_empty()),
        "下载结束参数无效"
    );
    let tx = db.transaction()?;
    let retry = path.is_none() && attempt < MAX_ATTEMPTS;
    let next = if path.is_some() {
        "complete"
    } else if retry {
        "pending"
    } else {
        "error"
    };
    let album: Option<i32> = tx
        .query_row(
            "UPDATE download_comics SET status=?2,
            zipPath=COALESCE(?3,zipPath),progress=CASE WHEN ?3 IS NULL THEN progress ELSE 1.0 END
         WHERE id=?1 AND status='downloading' RETURNING COALESCE(NULLIF(groupId,0),id)",
            params![id, next, path],
            |r| r.get(0),
        )
        .optional()?;
    let Some(album) = album else {
        return Ok(Outcome {
            accepted: false,
            warning: None,
            retry: false,
            idle: false,
            progress: 0.0,
            receipt: None,
        });
    };
    let idle = !downloading(&tx, album)?;
    let progress = progress::fraction(&tx, album)?;
    let receipt = if retry {
        None
    } else {
        receipt(&tx, id, path.is_some())?
    };
    tx.commit()?;
    Ok(Outcome {
        accepted: true,
        warning: None,
        retry,
        idle,
        progress,
        receipt,
    })
}

/// Constraint loss can stop a worker without a user command. Release the
/// claim, but never turn a paused, deleted or committed chapter back on.
pub(super) fn release(db: &Connection, id: i32) -> Result<bool> {
    let album: Option<i32> = db
        .query_row(
            "UPDATE download_comics SET status='pending' WHERE id=?1 AND status='downloading'
         RETURNING COALESCE(NULLIF(groupId,0),id)",
            [id],
            |row| row.get(0),
        )
        .optional()?;
    match album {
        Some(album) => Ok(!downloading(db, album)?),
        None => Ok(false),
    }
}

pub(super) fn downloading(db: &Connection, album: i32) -> Result<bool> {
    Ok(db.query_row(
        "SELECT EXISTS(SELECT 1 FROM download_comics
        WHERE COALESCE(NULLIF(groupId,0),id)=?1 AND status='downloading')",
        [album],
        |row| row.get(0),
    )?)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::downloads::{change, initialize, Change};

    #[test]
    fn recovery_skips_live_jobs_and_only_reports_the_terminal_batch_once() -> Result<()> {
        let mut db = Connection::open_in_memory()?;
        initialize(&db)?;
        db.execute_batch(
            "INSERT INTO download_comics VALUES
            (22,'A','[]','[]','','',0,'pending',1,9,'A','1'),
            (23,'A','[]','[]','','',0.5,'pending',2,9,'A','2'),
            (24,'A','[]','[]','','',0,'paused',3,9,'A','3');",
        )?;
        let first = plan(&mut db, None, vec![], "initial".into())?;
        assert_eq!(first.batches, [vec![23, 22]]);
        assert!(claim(&mut db, 24)?.is_none());
        assert_eq!(
            restartable(&db, Restart::Resume, Some(vec![22, 23, 24]), None)?,
            [24]
        );
        let claimed = claim(&mut db, 23)?.unwrap();
        assert_eq!(claimed.album, 9);
        assert!(finish(&mut db, 23, 1, None)?.retry);
        let restored = plan(&mut db, None, vec![23], "recovered".into())?;
        assert_eq!(restored.batches, [vec![22]]);
        claim(&mut db, 22)?;
        claim(&mut db, 23)?;
        let one = finish(&mut db, 22, 1, Some("/a".into()))?;
        assert!(!one.idle && one.receipt.is_none());
        let last = finish(&mut db, 23, MAX_ATTEMPTS, None)?;
        assert!(!last.retry && last.idle);
        let receipt = last.receipt.unwrap();
        assert_eq!((receipt.success, receipt.failed), (1, 1));
        assert!(!finish(&mut db, 23, MAX_ATTEMPTS, None)?.accepted);
        assert_eq!(restartable(&db, Restart::Retry, None, Some(9))?, [23]);
        change(&db, Change::Retry, vec![23])?;
        claim(&mut db, 23)?;
        change(&db, Change::Pause, vec![23])?;
        assert!(!release(&db, 23)?);
        assert!(claim(&mut db, 23)?.is_none());
        Ok(())
    }
}
