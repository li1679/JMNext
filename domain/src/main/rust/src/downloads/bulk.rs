//! Network expansion happens outside the Android command lock. Under that
//! lock, AcceptBatch consumes one native result, without a chapter-list round trip.
use super::{add, encode, Added, Album, Comic};
use anyhow::{ensure, Context, Result};
use bytes::Bytes;
use futures_util::{stream, StreamExt};
use jm_source::Client;
use rusqlite::Connection;
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet, VecDeque},
    sync::{LazyLock, Mutex},
};

const WIDTH: usize = 2;

#[derive(Deserialize)]
pub(crate) struct BatchCommand {
    token: String,
    ids: Option<Vec<u64>>,
}

#[derive(Default)]
struct Pending {
    user: Option<u64>,
    waiting: VecDeque<u64>,
    ready: Vec<Album>,
    failed: usize,
}

#[derive(Serialize)]
pub(super) struct Accepted {
    ids: Vec<i32>,
    failed: usize,
    more: bool,
}

impl Pending {
    fn new(user: Option<u64>, ids: Vec<u64>) -> Self {
        let mut seen = HashSet::new();
        Self {
            user,
            waiting: ids.into_iter().filter(|id| seen.insert(*id)).collect(),
            ..Self::default()
        }
    }

    fn take(&mut self) -> Vec<u64> {
        self.waiting
            .drain(..self.waiting.len().min(WIDTH))
            .collect()
    }

    fn accept(&mut self, db: &mut Connection, now: i64) -> Result<Accepted> {
        let albums = std::mem::take(&mut self.ready);
        let Added { ids, .. } = add(db, albums, now, Vec::new())?;
        Ok(Accepted {
            ids,
            failed: std::mem::take(&mut self.failed),
            more: !self.waiting.is_empty(),
        })
    }
}

// The caller closes its token in finally, including a cancelled or rejected
// request. While awaiting the network the session lives in the future itself.
static BATCHES: LazyLock<Mutex<HashMap<String, Pending>>> = LazyLock::new(Default::default);

pub(crate) async fn batch(client: &Client, db: String, request: BatchCommand) -> Result<Bytes> {
    let BatchCommand { token, ids } = request;
    let user = client.user_id().await;
    let mut batch = match ids {
        Some(ids) => {
            // Fail before album lookups when the local queue cannot be opened.
            super::DB.run(db, |_| Ok(())).await?;
            Pending::new(user, ids)
        }
        None => BATCHES
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(&token)
            .context("下载批次已结束")?,
    };
    ensure!(
        batch.user == user && batch.ready.is_empty(),
        "账号或下载批次已变更"
    );
    let mut results = stream::iter(batch.take())
        .map(|id| async move { Comic::parse(&client.album(id).await?, true) })
        .buffered(WIDTH);
    while let Some(result) = results.next().await {
        match result {
            Ok(comic) if !comic.comic_chapter_list.is_empty() => batch.ready.push(comic.into()),
            _ => batch.failed += 1,
        }
    }
    BATCHES
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .insert(token, batch);
    encode(true)
}

pub(super) fn accept(db: &mut Connection, token: String, now: i64) -> Result<Accepted> {
    let mut batch = BATCHES
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .remove(&token)
        .context("下载批次已结束")?;
    let result = batch.accept(db, now)?;
    if result.more {
        BATCHES
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(token, batch);
    }
    Ok(result)
}

pub(super) fn close(token: &str) {
    BATCHES
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .remove(token);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn expansion_deduplicates_across_windows_and_returns_only_new_ids() -> Result<()> {
        let mut db = Connection::open_in_memory()?;
        super::super::initialize(&db)?;
        let mut session = Pending::new(Some(1), vec![10, 20, 10, 30]);
        assert_eq!(session.take(), vec![10, 20]);
        let album = || Album {
            id: 10,
            name: "A".into(),
            authors: vec![],
            tags: vec![],
            chapters: vec![super::super::Chapter {
                id: 11,
                name: "一".into(),
                sort_order: 1,
            }],
        };
        session.ready.push(album());
        session.failed = 1;
        let first = session.accept(&mut db, 1)?;
        assert!(first.more && first.failed == 1 && first.ids == [11]);
        assert_eq!(session.take(), vec![30]);
        session.ready.push(album());
        let last = session.accept(&mut db, 2)?;
        assert!(!last.more && last.failed == 0 && last.ids.is_empty());
        Ok(())
    }
}
