//! Authoritative interaction receipts. A success code does not say which
//! side of a toggle won. Only a read, never a second speculative write,
//! may fill in missing response fields.
use super::{encode, model::Comic, Instance, CURRENT, TRANSITION};
use anyhow::{ensure, Context, Result};
use bytes::Bytes;
use jm_source::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, VecDeque},
    sync::Mutex,
    time::{Duration, Instant},
};

#[derive(Deserialize)]
pub(super) struct Command {
    uid: u64,
    id: i32,
    #[serde(flatten)]
    action: Action,
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
enum Action {
    Favorite { wanted: bool, folder: u64 },
    Like,
    Tracked,
    ToggleTracking,
    Vote { album: u64 },
}

#[derive(Default)]
pub(super) struct Interactions {
    favorites: Mutex<HashMap<i32, (bool, Instant)>>,
    // A comment receipt rarely includes its new count. Retain a bounded
    // source page index so the readback costs at most one forum request.
    comments: Mutex<VecDeque<(u64, u32, Vec<i32>)>>,
}

impl Interactions {
    fn remember(&self, ids: &[i32], wanted: bool) {
        let mut rows = self.favorites.lock().unwrap_or_else(|e| e.into_inner());
        rows.retain(|_, (_, at)| at.elapsed() < Duration::from_secs(90));
        for &id in ids {
            rows.insert(id, (wanted, Instant::now()));
        }
    }

    pub(super) fn removed(&self, ids: &[i32]) {
        self.remember(ids, false);
    }

    pub(super) fn project(&self, comic: &mut Comic) {
        let mut rows = self.favorites.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(&(value, at)) = rows.get(&comic.id) {
            if value == comic.is_collect || at.elapsed() >= Duration::from_secs(90) {
                rows.remove(&comic.id);
            } else {
                comic.is_collect = value;
            }
        }
    }

    pub(super) fn remember_comments(&self, album: u64, page: u32, items: &[Value]) {
        let ids = items.iter().filter_map(|row| number(&row["CID"])).collect();
        let mut index = self.comments.lock().unwrap_or_else(|e| e.into_inner());
        index.retain(|(a, p, _)| (*a, *p) != (album, page));
        index.push_front((album, page, ids));
        index.truncate(64);
    }

    fn comment_page(&self, album: u64, id: i32) -> Option<u32> {
        self.comments
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .find(|(a, _, ids)| *a == album && ids.contains(&id))
            .map(|(_, page, _)| *page)
    }
}

fn number(v: &Value) -> Option<i32> {
    let value = v.as_i64().or_else(|| v.as_str()?.trim().parse().ok())?;
    i32::try_from(value).ok().filter(|n| *n >= 0)
}

fn vote_count(v: &Value) -> Option<i32> {
    number(&v["vote_up"]).max(number(&v["likes"]))
}

fn liked(v: &Value) -> Option<bool> {
    match &v["liked"] {
        Value::Bool(flag) => Some(*flag),
        n if n.as_i64() == Some(1) => Some(true),
        n if n.as_i64() == Some(0) => Some(false),
        Value::String(s) => match s.trim().to_ascii_lowercase().as_str() {
            "true" | "1" | "yes" => Some(true),
            "false" | "0" | "no" => Some(false),
            _ => None,
        },
        _ => None,
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Like {
    liked: bool,
    count: Option<i32>,
}

async fn like(c: &Client, id: u64) -> Result<Bytes> {
    let receipt = c.toggle_like(id).await?;
    let explicit = liked(&receipt);
    let count = number(&receipt["like_count"]).or_else(|| number(&receipt["likes"]));
    if let (Some(liked), Some(count)) = (explicit, count) {
        return encode(Like {
            liked,
            count: Some(count),
        });
    }
    let fresh = c.album(id).await.ok();
    let state = explicit
        .or_else(|| fresh.as_ref().and_then(liked))
        .context("喜欢操作已提交，未确认最新状态，请刷新详情")?;
    let count = count.or_else(|| {
        let album = fresh.as_ref()?;
        if album["likes"].is_null() || liked(album) != Some(state) {
            return None;
        }
        number(&album["like_count"])
    });
    encode(Like {
        liked: state,
        count,
    })
}

async fn favorite(instance: &Instance, id: i32, wanted: bool, folder: u64) -> Result<Bytes> {
    ensure!(wanted || folder == 0, "取消收藏时不能指定收藏夹");
    instance.client.set_favorite(id as u64, wanted).await?;
    instance.interactions.remember(&[id], wanted);
    instance.recent.lock().await.take();
    if wanted {
        instance.library.invalidate().await;
    } else {
        instance.library.removed(&[id]).await;
    }
    // A folder failure never rolls back a successful favorite. The caller
    // receives both facts even when the folder server times out.
    let warning = if wanted && folder != 0 {
        let result = instance.client.move_to_folder(id as u64, folder).await;
        instance.library.moved().await;
        result.err().map(crate::message)
    } else {
        None
    };
    encode(json!({"collected":wanted,"folderError":warning}))
}

async fn vote(instance: &Instance, id: i32, album: u64) -> Result<Bytes> {
    ensure!(album > 0, "无效作品编号");
    let receipt = instance.client.like_comment(id as u64).await?;
    let mut count = vote_count(&receipt);
    if count.is_none() {
        if let Some(page) = instance.interactions.comment_page(album, id) {
            if let Ok(comments) = instance.client.comments(album, page).await {
                count = comments
                    .items
                    .iter()
                    .find(|row| number(&row["CID"]) == Some(id))
                    .and_then(vote_count);
            }
        }
    }
    // The vote was acknowledged. Leave the number unchanged when the
    // refreshed page no longer contains this comment.
    encode(json!({"count":count}))
}

pub(super) async fn execute(instance: &Instance, command: Command) -> Result<Bytes> {
    let Command { uid, id, action } = command;
    let client = &instance.client;
    ensure!(
        uid > 0 && id > 0 && client.user_id().await == Some(uid),
        "账号或内容已变更"
    );
    if matches!(action, Action::Tracked) {
        return encode(client.is_album_tracked(id as u64).await?);
    }
    let _writes = instance.writes.lock().await;
    let _swap = TRANSITION.lock().await;
    ensure!(
        CURRENT
            .lock()
            .await
            .as_deref()
            .is_some_and(|c| std::ptr::eq(c, instance)),
        "账号已切换"
    );
    match action {
        Action::Favorite { wanted, folder } => favorite(instance, id, wanted, folder).await,
        Action::Like => {
            let result = like(client, id as u64).await;
            instance.recent.lock().await.take();
            result
        }
        Action::ToggleTracking => {
            let tracked = match client.tracking_receipt(id as u64).await? {
                Some(value) => value,
                None => client
                    .is_album_tracked(id as u64)
                    .await
                    .context("追更操作已提交，请重新查询状态")?,
            };
            encode(tracked)
        }
        Action::Vote { album } => vote(instance, id, album).await,
        Action::Tracked => unreachable!(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mutations_keep_explicit_false_and_never_invent_a_vote_count() {
        let command: Command = serde_json::from_value(
            json!({"uid":55,"id":3,"kind":"favorite","wanted":true,"folder":7}),
        )
        .unwrap();
        assert!(matches!(
            command.action,
            Action::Favorite {
                wanted: true,
                folder: 7
            }
        ));
        assert_eq!(liked(&json!({"status":"success"})), None);
        assert_eq!(liked(&json!({"liked":"0"})), Some(false));
        assert_eq!(vote_count(&json!({"status":"ok"})), None);
        assert_eq!(vote_count(&json!({"vote_up":"13","likes":1})), Some(13));
        let index = Interactions::default();
        index.remember_comments(7, 4, &[json!({"CID":"18"})]);
        assert_eq!(index.comment_page(7, 18), Some(4));
        assert_eq!(index.comment_page(8, 18), None);
    }

    #[test]
    fn single_and_batch_favorite_receipts_override_a_lagging_details_read() -> Result<()> {
        let mut row = Comic::parse(&json!({"id":7,"name":"A","is_favorite":false}), false)?;
        let changes = Interactions::default();
        changes.remember(&[7], true);
        changes.project(&mut row);
        assert!(row.is_collect);
        changes.removed(&[6, 7]);
        changes.project(&mut row);
        assert!(!row.is_collect);
        Ok(())
    }
}
