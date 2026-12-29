//! A process owns one client. Account changes replace the entire set of account-bound
//! caches. Responses from a detached instance cannot be published to its successor.
mod account;
mod catalog;
mod home;
mod interactions;

use crate::{
    library::{Library, Query},
    model::{self, Comic},
    store,
};
use anyhow::{bail, ensure, Context, Result};
use bytes::Bytes;
use jm_source::{
    browse::{Filter, Order},
    Client,
};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::{
    collections::{BTreeMap, HashMap, HashSet},
    sync::{Arc, Weak},
    time::{Duration, Instant},
};
use tokio::sync::{Mutex, Notify, OnceCell, Semaphore};

type Data = Bytes;
#[derive(Default)]
struct Flight {
    body: OnceCell<Data>,
    visible: Notify,
}
struct Instance {
    catalog: catalog::Catalog,
    interactions: interactions::Interactions,
    account: account::Account,
    client: Arc<Client>,
    library: Library,
    images: Mutex<HashMap<jm_source::images::ImagePage, Weak<Flight>>>,
    recent: Mutex<Option<(Instant, Arc<Comic>)>>,
    writes: Mutex<()>,
}

static CURRENT: Mutex<Option<Arc<Instance>>> = Mutex::const_new(None);
// A route probe or login serializes only with another transition. When an
// active client exists, normal reads never wait on its successor's network.
static TRANSITION: Mutex<()> = Mutex::const_new(());
static IMAGES: Semaphore = Semaphore::const_new(4);
static BACKGROUND: Semaphore = Semaphore::const_new(3);
static LAST_FAILURE: std::sync::Mutex<Option<Instant>> = std::sync::Mutex::new(None);

/// Multiple shelves awaiting a cold start must observe the same outage, rather
/// than each blocking behind another complete discovery pass.
async fn connect() -> Result<Client> {
    let last = *LAST_FAILURE.lock().unwrap_or_else(|e| e.into_inner());
    ensure!(
        !last.is_some_and(|t| t.elapsed() < Duration::from_secs(2)),
        crate::failure::Recovery::Route
    );
    let result = tokio::time::timeout(Duration::from_secs(16), Client::connect())
        .await
        .context(crate::failure::Recovery::Route)
        .and_then(|r| r.context(crate::failure::Recovery::Route));
    *LAST_FAILURE.lock().unwrap_or_else(|e| e.into_inner()) = result.is_err().then(Instant::now);
    result
}

impl Instance {
    fn new(client: impl Into<Arc<Client>>) -> Arc<Self> {
        Arc::new(Self {
            catalog: Default::default(),
            interactions: Default::default(),
            account: Default::default(),
            client: client.into(),
            library: Library::default(),
            images: Default::default(),
            recent: Default::default(),
            writes: Mutex::new(()),
        })
    }

    async fn shared() -> Result<Arc<Self>> {
        if let Some(active) = CURRENT.lock().await.clone() {
            return Ok(active);
        }
        let _swap = TRANSITION.lock().await;
        if let Some(active) = CURRENT.lock().await.clone() {
            return Ok(active);
        }
        let next = Self::new(connect().await?);
        *CURRENT.lock().await = Some(next.clone());
        Ok(next)
    }

    /// Details always refresh on explicit open/pull; chapter navigation can reuse
    /// the one book already on screen instead of loading child and parent again.
    async fn album(&self, id: u64, reading: bool) -> Result<Arc<Comic>> {
        if reading {
            let recent = self.recent.lock().await;
            if let Some((loaded, comic)) = recent.as_ref() {
                if loaded.elapsed() < Duration::from_secs(90) && comic.contains_chapter(id) {
                    return Ok(comic.clone());
                }
            }
        }
        let mut comic = Comic::parse(&self.client.album(id).await?, true)?;
        self.interactions.project(&mut comic);
        let comic = Arc::new(comic);
        *self.recent.lock().await = Some((Instant::now(), comic.clone()));
        Ok(comic)
    }

    async fn open_chapter(&self, id: u64, db: String) -> Result<Data> {
        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct Open<'a> {
            album: Option<&'a Comic>,
            album_error: Option<String>,
            history_id: u64,
            chapter: model::Images<'a>,
        }
        // A failed page lookup cancels the sibling lookup. Lack of album
        // details alone must not make a valid chapter unreadable.
        let (pages, detail) = tokio::try_join!(self.client.shared_chapter_images(id), async {
            Ok::<_, anyhow::Error>(self.album(id, true).await)
        },)?;
        let (album, album_error) = match detail {
            Ok(book) => (Some(book), None),
            Err(e) => (None, Some(crate::message(e))),
        };
        let history_id = match &album {
            Some(book) => book.history_id as u64,
            None => store::known_album(db, id.try_into()?)
                .await?
                .unwrap_or(id as i32) as u64,
        };
        encode(Open {
            history_id,
            album: album.as_deref(),
            album_error,
            chapter: pages.as_ref().into(),
        })
    }

    async fn image(
        &self,
        id: u64,
        index: usize,
        background: bool,
        expected: Option<(u32, String)>,
    ) -> Result<Data> {
        // Another reader/worker can refresh the chapter while this page waits for
        // a permit. Never combine bytes from a changed page order with old strips.
        let page = self.client.page_at(id, index).await.map_err(|e| {
            if e.is::<jm_source::images::MissingPage>() {
                e.context(crate::failure::Recovery::Reload)
            } else {
                e
            }
        })?;
        if let Some((strips, name)) = expected {
            ensure!(
                (strips, name.as_str()) == page.identity(),
                crate::failure::Recovery::Reload
            );
        }
        self.transfer(page, background, Some((id, index))).await
    }

    async fn transfer(
        &self,
        page: jm_source::images::ImagePage,
        background: bool,
        position: Option<(u64, usize)>,
    ) -> Result<Data> {
        // The last waiter dropping the Arc cancels the transfer. No long-lived raw-image cache.
        let flight = {
            let mut map = self.images.lock().await;
            map.retain(|_, f| f.strong_count() > 0);
            let weak = map.entry(page.clone()).or_default();
            if let Some(existing) = weak.upgrade() {
                existing
            } else {
                let new = Arc::new(Flight::default());
                *weak = Arc::downgrade(&new);
                new
            }
        };
        if !background {
            // Promote a shared page that is queued behind background transfers
            // instead of starting a second request for the same image.
            flight.visible.notify_one();
        }
        let bytes = flight
            .body
            .get_or_try_init(|| async {
                let _background = if background {
                    tokio::select! {
                        permit = BACKGROUND.acquire() => Some(permit?),
                        _ = flight.visible.notified() => None,
                        _ = crate::reader::wait_visible(position) => None,
                    }
                } else {
                    None
                };
                let _all = IMAGES.acquire().await?;
                self.client.download_shared_image(&page).await
            })
            .await?;
        Ok(bytes.clone())
    }
}

#[derive(Deserialize, Clone, Copy)]
#[serde(rename_all = "camelCase")]
enum Batch {
    Unfavorite,
    Move,
    DeleteHistory,
}

#[derive(Serialize, Default)]
struct Receipt {
    done: Vec<i32>,
    failed: Vec<i32>,
    error: Option<String>,
}

/// Keep server mutations sequential, de-duplicate *before* writing, never
/// retry unknown receipts. Update local projections from confirmed successes.
async fn batch(
    instance: &Instance,
    uid: u64,
    action: Batch,
    ids: Vec<i32>,
    folder: Option<u64>,
) -> Result<Receipt> {
    let _writes = instance.writes.lock().await;
    let client = &instance.client;
    ensure!(uid > 0 && client.user_id().await == Some(uid), "账号已切换");
    ensure!(ids.iter().all(|&id| id > 0), "无效作品编号");
    let mut seen = HashSet::new();
    let mut receipt = Receipt::default();
    for id in ids.into_iter().filter(|id| seen.insert(*id)) {
        ensure!(
            CURRENT
                .lock()
                .await
                .as_deref()
                .is_some_and(|c| std::ptr::eq(c, instance)),
            "账号已切换"
        );
        let result = match action {
            Batch::Unfavorite => client.set_favorite(id as u64, false).await,
            Batch::Move => client
                .move_to_folder(id as u64, folder.context("缺少收藏夹")?)
                .await
                .map(|_| ()),
            Batch::DeleteHistory => client.delete_history(id as u64).await,
        };
        match result {
            Ok(()) => receipt.done.push(id),
            Err(e) => {
                receipt.failed.push(id);
                receipt.error.get_or_insert_with(|| crate::message(e));
            }
        }
    }
    if !receipt.done.is_empty() {
        match action {
            Batch::Unfavorite => {
                instance.interactions.removed(&receipt.done);
                instance.recent.lock().await.take();
                instance.library.removed(&receipt.done).await;
            }
            Batch::Move => instance.library.moved().await,
            Batch::DeleteHistory => (),
        }
    }
    Ok(receipt)
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "camelCase")]
enum Request {
    BatchChange {
        uid: u64,
        action: Batch,
        ids: Vec<i32>,
        folder: Option<u64>,
    },
    Update {
        command: crate::update::Command,
    },
    Downloads {
        db: String,
        command: crate::downloads::Command,
    },
    DownloadBatch {
        db: String,
        command: crate::downloads::BatchCommand,
    },
    Interact {
        command: interactions::Command,
    },
    Catalog {
        command: catalog::Command,
    },
    RestoreSearch {
        json: String,
    },
    RecordSearch {
        text: String,
    },
    Suggest {
        query: String,
        all: bool,
    },
    Settings,
    Info,
    Account {
        command: account::Command,
    },
    Home {
        id: u64,
        command: home::Command,
    },
    HistoryLoad {
        db: String,
        albums: Vec<i32>,
        opened: bool,
    },
    HistoryImport {
        db: String,
        records: BTreeMap<String, store::Progress>,
    },
    ResumePage {
        db: String,
        album: i32,
        chapter: i32,
        pages: i32,
    },
    Album {
        id: u64,
        #[serde(default)]
        reading: bool,
    },
    Chapter {
        id: u64,
    },
    OpenChapter {
        id: u64,
        db: String,
    },
    ReadingTarget {
        db: String,
        album: i32,
        chapters: Vec<i32>,
        opened: bool,
    },
    Media {
        url: String,
    },
    #[serde(skip)]
    Image {
        id: u64,
        index: usize,
        background: bool,
        expected: Option<(u32, String)>,
    },
    Favorites {
        query: Query,
    },
    FavoriteStats {
        folder: u64,
        updated: bool,
    },
    FavoriteTags,
    ChangeFavoriteTag {
        tag: String,
        add: bool,
    },
    BlockedTags,
    SetBlockedTags {
        tags: Vec<String>,
    },
    InvalidateFavorites,
    Folder {
        action: String,
        id: u64,
        name: Option<String>,
    },
    DeleteHistory {
        id: u64,
    },
    Comments {
        id: u64,
        page: u32,
        mine: bool,
    },
    Comment {
        id: u64,
        text: String,
        parent: Option<u64>,
    },
    Years {
        uid: u64,
    },
    Months {
        title: String,
    },
    Notifications,
    Mark {
        id: String,
        read: bool,
    },
}

fn encode(value: impl Serialize) -> Result<Data> {
    Ok(serde_json::to_vec(&value)?.into())
}

fn filter(code: &str) -> Result<Filter> {
    let order = match code {
        "mr" | "LATEST" => Order::Latest,
        "mv" | "MOST_VIEWED" => Order::MostViewed,
        "mp" | "MOST_IMAGES" => Order::MostImages,
        "tf" | "MOST_LIKED" => Order::MostLiked,
        _ => bail!("不支持的排序方式"),
    };
    Ok(Filter {
        order,
        ..Default::default()
    })
}

fn info(client: &Client) -> String {
    format!(
        "接口 {} · 协议 {}\n图床 {}",
        client.origin().trim_start_matches("https://"),
        match client.protocol() {
            jm_source::Protocol::Java => "A",
            jm_source::Protocol::Python => "B",
        },
        client.image_hosts()[0]
    )
}

// Shared packet layout with ComicRepositoryImpl: background byte, chapter ID,
// zero-based page, optional strips + stable name. No expiring URL is sent back.
fn image_packet(mut packet: &[u8]) -> Result<Request> {
    use bytes::Buf;
    ensure!(packet.len() == 9 || packet.len() > 13, "图片请求长度无效");
    let background = packet.get_u8() != 0;
    let id = u64::from(packet.get_u32_le());
    let index = packet.get_u32_le() as usize;
    let expected = if packet.is_empty() {
        None
    } else {
        Some((packet.get_u32_le(), std::str::from_utf8(packet)?.to_owned()))
    };
    Ok(Request::Image {
        id,
        index,
        background,
        expected,
    })
}

pub async fn execute(input: Vec<u8>) -> Result<Data> {
    use Request::*;
    let request: Request = match input.split_first() {
        Some((&1, packet)) => return crate::downloads::progress(packet).await,
        Some((&2, packet)) => image_packet(packet)?,
        Some((&3, _)) => return encode(store::save(input).await?),
        _ => serde_json::from_slice(&input).context("数据源参数无效")?,
    };
    drop(input);
    match request {
        Update { command } => return encode(crate::update::execute(command).await?),
        Downloads { db, command } => return crate::downloads::execute(db, command).await,
        RestoreSearch { json } => return encode(crate::search::restore(&json)?),
        RecordSearch { text } => return crate::search::record(text),
        Suggest { query, all } => return encode(crate::search::suggest(&query, all)),
        HistoryLoad { db, albums, opened } => {
            return encode(store::load(db, albums, opened).await?)
        }
        HistoryImport { db, records } => return encode(store::import(db, records).await?),
        ReadingTarget {
            db,
            album,
            chapters,
            opened,
        } => return encode(store::target(db, album, chapters, opened).await?),
        ResumePage {
            db,
            album,
            chapter,
            pages,
        } => return encode(store::resume(db, album, chapter, pages).await?),
        Home { id, command } => return home::execute(id, command).await,
        Account { command } => return account::execute(command).await,
        _ => (),
    }
    let instance = Instance::shared().await?;
    let value = dispatch(&instance, request).await?;
    ensure!(
        CURRENT
            .lock()
            .await
            .as_ref()
            .is_some_and(|active| Arc::ptr_eq(active, &instance)),
        "会话已切换"
    );
    Ok(value)
}

async fn dispatch(instance: &Instance, request: Request) -> Result<Data> {
    use Request::*;
    let c = &instance.client;
    let library = &instance.library;
    match request {
        BatchChange {
            uid,
            action,
            ids,
            folder,
        } => encode(batch(instance, uid, action, ids, folder).await?),
        DownloadBatch { db, command } => crate::downloads::batch(c, db, command).await,
        Interact { command } => interactions::execute(instance, command).await,
        Catalog { command } => catalog::execute(instance, command).await,
        Settings => {
            let shunts = c.settings()["app_shunts"]
                .as_array()
                .cloned()
                .unwrap_or_default();
            let host = format!("https://{}", c.image_hosts()[0]);
            encode(json!({"img_host": host, "app_shunts": shunts}))
        }
        Info => encode(info(c)),
        Album { id, reading } => encode(instance.album(id, reading).await?.as_ref()),
        OpenChapter { id, db } => instance.open_chapter(id, db).await,
        Chapter { id } => encode(model::Images::from(
            c.shared_chapter_images(id).await?.as_ref(),
        )),
        Media { url } => {
            // Album covers and account portraits share the CDN pool with
            // chapter downloads, but cannot take the last interactive slot.
            let address = reqwest::Url::parse(&url)?;
            ensure!(matches!(address.scheme(), "http" | "https"), "图片地址无效");
            if address.path().starts_with("/media/") {
                instance
                    .transfer(jm_source::images::ImagePage { url, strips: 0 }, true, None)
                    .await
            } else {
                let _background = BACKGROUND.acquire().await?;
                let _all = IMAGES.acquire().await?;
                c.download_public_image(&url).await
            }
        }
        Image {
            id,
            index,
            background,
            expected,
        } => instance.image(id, index, background, expected).await,
        Favorites { query } => encode(library.page(c, query).await?),
        FavoriteStats { folder, updated } => encode(library.stats(c, (folder, updated)).await?),
        FavoriteTags => {
            let tags = c.favorite_tags().await?;
            encode(
                tags.iter()
                    .map(|v| model::text(&v["tag"]))
                    .collect::<Vec<_>>(),
            )
        }
        ChangeFavoriteTag { tag, add } => {
            ensure!(
                !tag.contains(',') && !tag.trim().is_empty(),
                "请输入单个标签"
            );
            if add {
                c.add_favorite_tags(&[&tag]).await?;
            } else {
                c.remove_favorite_tags(&[&tag]).await?;
            }
            encode(())
        }
        BlockedTags => encode(model::block_form(c.blocked_tags().await?)?),
        SetBlockedTags { tags } => {
            let selected = tags.iter().map(String::as_str).collect::<Vec<_>>();
            c.set_blocked_tags(&selected).await?;
            encode(())
        }
        InvalidateFavorites => encode(library.invalidate().await),
        Folder { action, id, name } => {
            let _writes = instance.writes.lock().await;
            match action.as_str() {
                "add" => {
                    c.create_folder(name.as_deref().context("缺少名称")?)
                        .await?
                }
                "edit" => {
                    c.rename_folder(id, name.as_deref().context("缺少名称")?)
                        .await?
                }
                "del" => c.delete_folder(id).await?,
                _ => bail!("未知收藏夹操作"),
            };
            match action.as_str() {
                "edit" => library.folder_change(id, name).await,
                "del" => library.folder_change(id, None).await,
                _ => library.invalidate().await,
            }
            encode(())
        }
        DeleteHistory { id } => encode(c.delete_history(id).await?),
        Comments { id, page, mine } => {
            let p = if mine {
                c.comment_history(id, page).await?
            } else {
                c.comments(id, page).await?
            };
            if !mine {
                instance.interactions.remember_comments(id, page, &p.items);
            }
            encode(model::comments(p))
        }
        Comment { id, text, parent } => {
            c.post_comment(id, &text, parent).await?;
            instance.recent.lock().await.take();
            encode(())
        }
        Years { uid } => encode(c.sign_in_years(uid).await?),
        Months { title } => {
            let months = c.sign_in_months(&title).await?;
            let rows = months
                .iter()
                .map(|m| {
                    json!({
                        "id": model::text(&m["id"]),
                        "year": model::text(&m["year"]),
                        "month": model::text(&m["month"]),
                        "image": m["img"].as_str().filter(|s| !s.trim().is_empty())
                    })
                })
                .collect::<Vec<_>>();
            encode(rows)
        }
        Notifications => encode(model::notifications(c.notifications().await?)),
        Mark { id, read } => encode(c.mark_notification(&id, read).await?),
        _ => unreachable!("local commands handled before establishing the client"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn image_packet_preserves_zero_based_index_and_utf8_identity() -> Result<()> {
        let mut data = vec![1];
        for value in [421926_u32, 0, 8] {
            data.extend(value.to_le_bytes());
        }
        data.extend("封面.jpg".as_bytes());
        let Request::Image {
            id,
            index,
            background,
            expected,
        } = image_packet(&data)?
        else {
            unreachable!()
        };
        assert_eq!((id, index, background), (421926, 0, true));
        assert_eq!(expected, Some((8, "封面.jpg".into())));
        assert!(image_packet(&data[..12]).is_err());
        Ok(())
    }

    #[tokio::test]
    async fn offline_feed_and_progress_use_the_real_local_dispatch() -> Result<()> {
        async fn call(input: Value) -> Result<Value> {
            Ok(serde_json::from_slice(
                &execute(serde_json::to_vec(&input)?).await?,
            )?)
        }
        let init = call(json!({"op":"home","id":12,"command":{
            "kind":"open","db":":memory:","owner":0
        }}))
        .await?;
        assert_eq!(init["sections"][0]["id"], "promote");
        assert!(init["warning"].is_null());
        call(json!({"op":"home","id":12,"command":{"kind":"close"}})).await?;
        let mut input = vec![3];
        for value in [2_i32, 12, 7, 8] {
            input.extend(value.to_le_bytes());
        }
        input.extend(500_i64.to_le_bytes());
        execute(input).await?;
        let page = call(json!({"op":"resumePage","db":":memory:","album":2,
            "chapter":12,"pages":8}))
        .await?;
        assert_eq!(page, 7);
        Ok(())
    }
}
