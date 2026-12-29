//! High-frequency path: only chapter ID, album ID and fraction cross the
//! bridge. The connection was opened by the worker's claim; never open a
//! second or unnamed database to process a late packet.
use super::DB;
use anyhow::{ensure, Context, Result};
use bytes::Bytes;
use rusqlite::{params, Connection, OptionalExtension};

pub(super) fn initialize(db: &Connection) -> Result<()> {
    // One disposable row per album that reports progress. Installation and
    // deletion invalidate only that album. Status and progress deltas commit
    // with their source row, including rollback on a failed transaction.
    db.execute_batch(
        "CREATE TEMP TABLE IF NOT EXISTS jm_meter (
            album INTEGER PRIMARY KEY, total INTEGER NOT NULL, done REAL NOT NULL
         );
         CREATE TEMP TRIGGER IF NOT EXISTS jm_meter_add AFTER INSERT ON main.download_comics
         BEGIN
            DELETE FROM jm_meter WHERE album=COALESCE(NULLIF(NEW.groupId,0),NEW.id);
         END;
         CREATE TEMP TRIGGER IF NOT EXISTS jm_meter_delete AFTER DELETE ON main.download_comics
         BEGIN
            DELETE FROM jm_meter WHERE album=COALESCE(NULLIF(OLD.groupId,0),OLD.id);
         END;
         CREATE TEMP TRIGGER IF NOT EXISTS jm_meter_tick
         AFTER UPDATE OF status,progress ON main.download_comics
         BEGIN
            UPDATE jm_meter SET done=done
               + CASE WHEN NEW.status='complete' THEN 1.0 ELSE NEW.progress END
               - CASE WHEN OLD.status='complete' THEN 1.0 ELSE OLD.progress END
            WHERE album=COALESCE(NULLIF(NEW.groupId,0),NEW.id);
         END;",
    )?;
    Ok(())
}

pub(super) fn fraction(db: &Connection, album: i32) -> Result<f32> {
    let mut stmt = db.prepare_cached("SELECT done / total FROM jm_meter WHERE album=?1")?;
    if let Some(value) = stmt
        .query_row([album], |row| row.get::<_, f32>(0))
        .optional()?
    {
        return Ok(value.clamp(0.0, 1.0));
    }
    let (done, total): (f64, i64) = db.prepare_cached(
        "SELECT COALESCE(SUM(CASE WHEN status='complete' THEN 1.0 ELSE progress END),0.0),COUNT(*)
         FROM download_comics WHERE COALESCE(NULLIF(groupId,0),id)=?1",
    )?.query_row([album], |r| Ok((r.get(0)?,r.get(1)?)))?;
    if total == 0 {
        return Ok(0.0);
    }
    db.execute(
        "INSERT INTO jm_meter(album,total,done) VALUES(?1,?2,?3)",
        params![album, total, done],
    )?;
    Ok(((done / total as f64) as f32).clamp(0.0, 1.0))
}

#[derive(Debug)]
struct Tick {
    id: i32,
    album: i32,
    value: f32,
}

impl Tick {
    fn decode(packet: &[u8]) -> Result<Self> {
        ensure!(packet.len() == 12, "下载进度数据长度无效");
        let id = i32::from_le_bytes(packet[0..4].try_into()?);
        let album = i32::from_le_bytes(packet[4..8].try_into()?);
        let value = f32::from_le_bytes(packet[8..12].try_into()?);
        ensure!(
            id > 0 && album > 0 && (0.0..1.0).contains(&value),
            "下载进度无效"
        );
        Ok(Self { id, album, value })
    }

    fn apply(self, db: &Connection) -> Result<Bytes> {
        // The first tick after resuming may legitimately go backwards if a
        // replaced manifest invalidated a previously downloaded page.
        let updated = db
            .prepare_cached(
                "UPDATE download_comics SET progress=?3 WHERE id=?1 AND status='downloading'
             AND COALESCE(NULLIF(groupId,0),id)=?2",
            )?
            .execute(params![self.id, self.album, self.value])?;
        ensure!(updated == 1, "下载任务已变更");
        Ok(Bytes::copy_from_slice(
            &fraction(db, self.album)?.to_le_bytes(),
        ))
    }
}

#[cfg(test)]
pub(super) fn apply_packet(db: &Connection, packet: &[u8]) -> Result<Bytes> {
    Tick::decode(packet)?.apply(db)
}

pub(crate) async fn progress(packet: &[u8]) -> Result<Bytes> {
    let tick = Tick::decode(packet)?;
    DB.run_open(move |db| tick.apply(db))
        .await
        .context("保存下载进度")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ticks_share_the_committed_album_meter_and_cannot_reopen_a_paused_chapter() -> Result<()> {
        let mut db = Connection::open_in_memory()?;
        super::super::initialize(&db)?;
        db.execute_batch(
            "INSERT INTO download_comics VALUES
            (10,'A','[]','[]','','',0,'downloading',1,7,'A','1'),
            (11,'A','[]','[]','','',0,'downloading',2,7,'A','2');",
        )?;
        let tick = |id: i32, value: f32| {
            Tick::decode(&[id.to_le_bytes(), 7_i32.to_le_bytes(), value.to_le_bytes()].concat())
        };
        let reply = tick(10, 0.5)?.apply(&db)?;
        assert_eq!(&reply[..], &0.25_f32.to_le_bytes());
        tick(11, 0.25)?.apply(&db)?;
        assert_eq!(fraction(&db, 7)?, 0.375);
        {
            let tx = db.transaction()?;
            tick(11, 0.75)?.apply(&tx)?;
            assert_eq!(fraction(&tx, 7)?, 0.625);
            tx.rollback()?;
        }
        db.execute("UPDATE download_comics SET status='paused' WHERE id=11", [])?;
        assert!(tick(11, 0.75)?.apply(&db).is_err());
        assert_eq!(fraction(&db, 7)?, 0.375);
        db.execute("DELETE FROM download_comics WHERE id=11", [])?;
        assert_eq!(fraction(&db, 7)?, 0.5);
        assert!(tick(10, f32::NAN).is_err());
        assert!(Tick::decode(&[1; 11]).is_err());
        Ok(())
    }
}
