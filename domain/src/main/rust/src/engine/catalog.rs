//! The native client owns metadata freshness and one forward cursor per
//! Android PagingSource. Account/route swaps replace the entire catalogue.
use super::{encode, filter, model, Instance};
use crate::search::Search;
use anyhow::{ensure, Context, Result};
use bytes::Bytes;
use jm_source::{
    browse::{Filter, SearchResult},
    Client,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::{HashSet, VecDeque},
    future::Future,
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::sync::Mutex;

const DIRECTORY_AGE: Duration = Duration::from_secs(30 * 60);
const HOT_AGE: Duration = Duration::from_secs(10 * 60);
const WEEK_AGE: Duration = Duration::from_secs(5 * 60);
const MAX_CURSORS: usize = 9;

#[derive(Default)]
pub(super) struct Catalog {
    categories: Cache<Vec<Value>>,
    week: Cache<Value>,
    hot: Cache<Vec<String>>,
    cursors: Mutex<VecDeque<(u64, Arc<Mutex<Cursor>>)>>,
}

#[derive(Default)]
struct Cache<T>(Mutex<Option<(Instant, T)>>);

impl<T: Clone> Cache<T> {
    // One producer per resource. An interrupted fetch cannot overwrite a
    // previous success and waiting refreshes share the first response.
    async fn read(
        &self,
        ttl: Duration,
        force: bool,
        fetch: impl Future<Output = Result<T>>,
    ) -> Result<T> {
        let started = Instant::now();
        let mut entry = self.0.lock().await;
        if let Some((updated, value)) = entry.as_ref() {
            if *updated > started || (!force && updated.elapsed() < ttl) {
                return Ok(value.clone());
            }
        }
        let value = fetch.await?;
        *entry = Some((Instant::now(), value.clone()));
        Ok(value)
    }
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub(super) enum Command {
    Hot,
    Categories {
        slug: String,
        sub: Option<String>,
        force: bool,
    },
    Week {
        issue: Option<String>,
        section: Option<String>,
        force: bool,
    },
    Search {
        cursor: u64,
        page: u32,
        query: String,
        order: String,
        excluded: Vec<String>,
    },
    Category {
        cursor: u64,
        page: u32,
        slug: String,
        sub: Option<String>,
        order: String,
        search: bool,
    },
    Weekly {
        cursor: u64,
        page: u32,
        issue: String,
        section: String,
    },
    History {
        cursor: u64,
        page: u32,
    },
    Tracking {
        cursor: u64,
        page: u32,
    },
}

fn directory(mut categories: Vec<Value>, slug: &str, sub: Option<String>) -> Value {
    if !categories.iter().any(|c| c["slug"] == "0") {
        categories.insert(
            0,
            json!({"id":"0","name":"全部","slug":"0","children":[],"search":false}),
        );
    }
    let selected = categories.iter().find(|c| c["slug"] == slug);
    let sub = sub.filter(|wanted| {
        selected
            .and_then(|c| c["children"].as_array())
            .is_some_and(|rows| rows.iter().any(|s| s["slug"] == wanted.as_str()))
    });
    json!({"categories":categories,"slug":selected.map_or("0",|_|slug),"sub":sub,
           "search":selected.is_some_and(|c|c["search"]==true)})
}

fn week(mut data: Value, issue: Option<String>, section: Option<String>) -> Result<Value> {
    for (field, selected, value) in [("issues", "issue", issue), ("types", "section", section)] {
        let rows = data[field].as_array().context("缺少周刊目录")?;
        let id = rows
            .iter()
            .find(|r| value.as_deref() == r[0].as_str())
            .or_else(|| rows.first())
            .context("暂无周刊")?[0]
            .clone();
        data[selected] = id;
    }
    Ok(data)
}

pub(super) async fn execute(instance: &Instance, command: Command) -> Result<Bytes> {
    let catalog = &instance.catalog;
    let client = &instance.client;
    let (id, page, source) = match command {
        Command::Hot => {
            let tags = catalog
                .hot
                .read(HOT_AGE, false, async {
                    let mut tags = client.hot_tags().await?;
                    let mut seen = HashSet::new();
                    tags.retain(|s| seen.insert(s.clone()));
                    Ok(tags)
                })
                .await?;
            return encode(tags);
        }
        Command::Categories { slug, sub, force } => {
            let categories = catalog
                .categories
                .read(DIRECTORY_AGE, force, async {
                    let rows = model::categories(client.categories().await?)?;
                    ensure!(!rows.is_empty(), "暂无分类");
                    Ok(rows)
                })
                .await?;
            return encode(directory(categories, &slug, sub));
        }
        Command::Week {
            issue,
            section,
            force,
        } => {
            let data = catalog
                .week
                .read(WEEK_AGE, force, async { model::week(client.week().await?) })
                .await?;
            return encode(week(data, issue, section)?);
        }
        Command::Search {
            cursor,
            page,
            query,
            order,
            excluded,
        } => (
            cursor,
            page,
            Source::Search(Search::new(&query, &excluded), filter(&order)?),
        ),
        Command::Category {
            cursor,
            page,
            slug,
            sub,
            order,
            search,
        } => (
            cursor,
            page,
            Source::Category {
                slug,
                sub,
                order: filter(&order)?,
                search,
            },
        ),
        Command::Weekly {
            cursor,
            page,
            issue,
            section,
        } => (cursor, page, Source::Week(issue, section)),
        Command::History { cursor, page } => (cursor, page, Source::History),
        Command::Tracking { cursor, page } => (cursor, page, Source::Tracking),
    };
    ensure!(page > 0, "页码从 1 开始");
    let Some(cursor) = catalog.cursor(id, page).await else {
        // A long-backgrounded Pager can outlive this bounded history. Ask
        // Paging to refresh rather than append rows with missing provenance.
        return encode(json!({"list":[],"total":0,"cursorExpired":true}));
    };
    let mut cursor = cursor.lock().await;
    if let Some((previous, bytes)) = &cursor.last {
        if *previous == page {
            return Ok(bytes.clone());
        }
    }
    let mut scan = Scan::default();
    let mut current = page;
    loop {
        let (mut result, filtered, known_total) = source.load(client, current, &mut scan).await?;
        if let Some(next) = scan.advance(&cursor, current, filtered, &mut result)? {
            current = next;
            continue;
        }
        if known_total && (cursor.seen.len() + result.list.len()) as u64 >= result.total {
            result.next_page = None;
        }
        if page > 1 {
            result.redirect_comic_id = None;
        }
        return cursor.commit(page, &result);
    }
}

enum Source {
    Search(Search, Filter),
    Category {
        slug: String,
        sub: Option<String>,
        order: Filter,
        search: bool,
    },
    Week(String, String),
    History,
    Tracking,
}

impl Source {
    async fn load(
        &self,
        client: &Client,
        page: u32,
        scan: &mut Scan,
    ) -> Result<(model::Page<model::Comic>, bool, bool)> {
        let mut filtered = false;
        let data = match self {
            Self::Search(query, order) => {
                match client.search_result(&query.query, page, order).await? {
                    SearchResult::Redirect(id) => {
                        ensure!(id <= i32::MAX as u64, "作品编号超出范围");
                        if query.has_filters() {
                            // The redirect carries no tags: validate exactly that
                            // one target rather than fetching details for every card.
                            let mut target = vec![client.album(id).await?];
                            query.filter(&mut target);
                            if target.is_empty() {
                                return Ok((model::Page::new(vec![], 0, None), false, false));
                            }
                        }
                        model::redirect(id)
                    }
                    SearchResult::Page(mut raw) => {
                        let before = scan.filtered_ids.len();
                        if query.has_filters() {
                            scan.filtered_ids
                                .extend(raw.items.iter().map(|r| model::text(&r["id"])));
                        }
                        query.filter(&mut raw.items);
                        filtered = before != scan.filtered_ids.len() && raw.items.is_empty();
                        model::page(raw)?
                    }
                }
            }
            Self::Category {
                slug,
                sub,
                order,
                search,
            } => model::page(if *search {
                client.search(slug, page, order).await?
            } else {
                client.category(slug, sub.as_deref(), page, order).await?
            })?,
            Self::Week(issue, section) => model::page(client.weekly(issue, section, page).await?)?,
            // watch_list has no reliable total. Use its forward hint and
            // let Scan bound repeated nonempty terminal responses.
            Self::History => model::history(client.history(page).await?)?,
            Self::Tracking => {
                let result = client.tracked_albums(page).await?;
                let next_page = page
                    .checked_add(1)
                    .filter(|_| !result.items.is_empty() || (result.has_total && result.total > 0));
                let rows = model::Page::new(model::cards(&result.items)?, result.total, next_page);
                return Ok((rows, false, result.has_total));
            }
        };
        Ok((data, filtered, false))
    }
}

impl Catalog {
    async fn cursor(&self, id: u64, page: u32) -> Option<Arc<Mutex<Cursor>>> {
        if id == 0 {
            return Some(Default::default());
        }
        let mut entries = self.cursors.lock().await;
        let cursor = if let Some(i) = entries.iter().position(|(key, _)| *key == id) {
            entries.remove(i)?.1
        } else if page == 1 {
            Arc::default()
        } else {
            return None;
        };
        entries.push_front((id, cursor.clone()));
        entries.truncate(MAX_CURSORS);
        Some(cursor)
    }
}

#[derive(Default)]
struct Cursor {
    seen: HashSet<i32>,
    last: Option<(u32, Bytes)>,
}

impl Cursor {
    // There is no commit while awaiting the next raw page. If cancellation
    // happens after serialization but before delivery, the same key replays
    // exactly the same bytes rather than dropping all previously accepted IDs.
    fn commit(&mut self, key: u32, page: &model::Page<model::Comic>) -> Result<Bytes> {
        let bytes = encode(page)?;
        self.seen.extend(page.list.iter().map(|row| row.id));
        self.last = Some((key, bytes.clone()));
        Ok(bytes)
    }
}

#[derive(Default)]
struct Scan {
    filtered_ids: HashSet<String>,
    holes: u8,
}

impl Scan {
    fn advance(
        &mut self,
        cursor: &Cursor,
        current: u32,
        filtered: bool,
        page: &mut model::Page<model::Comic>,
    ) -> Result<Option<u32>> {
        page.list.retain(|row| !cursor.seen.contains(&row.id));
        let Some(next) = page.next_page else {
            return Ok(None);
        };
        ensure!(next > current, "目录页码异常");
        if !page.list.is_empty() {
            return Ok(None);
        }
        // Always advance past an isolated overlap or empty result. An endpoint
        // ignoring page numbers must not turn one append into an endless loop.
        if filtered {
            self.holes = 0;
        } else {
            self.holes += 1;
        }
        if self.holes >= 3 {
            page.next_page = None;
            return Ok(None);
        }
        Ok(Some(next))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn overlap_empty_retry_and_repeating_pages() -> Result<()> {
        let mut cursor = Cursor::default();
        let mut scan = Scan::default();
        let first = model::Page::new(model::cards(&[json!({"id":1})])?, 201, Some(2));
        cursor.commit(1, &first)?;
        let mut dup = model::Page::new(first.list.clone(), 201, Some(3));
        assert_eq!(scan.advance(&cursor, 2, false, &mut dup)?, Some(3));
        assert!(dup.list.is_empty());
        let mut empty = model::Page::new(vec![], 201, Some(4));
        assert_eq!(scan.advance(&cursor, 3, false, &mut empty)?, Some(4));
        let mut fresh = model::Page::new(
            model::cards(&[json!({"id":1}), json!({"id":2})])?,
            201,
            None,
        );
        assert_eq!(scan.advance(&cursor, 4, false, &mut fresh)?, None);
        assert_eq!(fresh.list.len(), 1);
        assert!(!cursor.seen.contains(&2));
        let bytes = cursor.commit(2, &fresh)?;
        assert_eq!(cursor.last, Some((2, bytes)));
        let mut scan = Scan::default();
        for i in 5..=7 {
            let mut repeated = model::Page::new(vec![], 900, Some(i + 1));
            let next = scan.advance(&cursor, i, false, &mut repeated)?;
            assert_eq!(next.is_none(), i == 7);
        }
        Ok(())
    }

    #[tokio::test]
    async fn refresh_isolation_and_metadata_expiry() -> Result<()> {
        let catalog = Catalog::default();
        let cursor = catalog.cursor(1, 1).await.unwrap();
        cursor.lock().await.seen.insert(42);
        assert!(catalog
            .cursor(1, 2)
            .await
            .unwrap()
            .lock()
            .await
            .seen
            .contains(&42));
        assert!(catalog
            .cursor(2, 1)
            .await
            .unwrap()
            .lock()
            .await
            .seen
            .is_empty());
        for i in 3..=MAX_CURSORS + 1 {
            catalog.cursor(i as u64, 1).await.unwrap();
        }
        assert!(catalog.cursor(1, 2).await.is_none());
        let cache = Cache::<u32>::default();
        assert_eq!(cache.read(WEEK_AGE, false, async { Ok(1) }).await?, 1);
        assert_eq!(cache.read(WEEK_AGE, false, async { Ok(2) }).await?, 1);
        assert_eq!(cache.read(Duration::ZERO, false, async { Ok(3) }).await?, 3);
        Ok(())
    }

    #[test]
    fn metadata_changes_clear_disappeared_options() -> Result<()> {
        let rows = vec![json!({"slug":"x","search":true,"children":[{"slug":"X"}]})];
        let selected = directory(rows, "x", Some("absent".into()));
        assert_eq!(selected["categories"][0]["slug"], "0");
        assert_eq!(selected["search"], true);
        assert!(selected["sub"].is_null());
        let latest = week(
            json!({"issues":[["new","1"]],"types":[["story","2"]]}),
            Some("old".into()),
            None,
        )?;
        assert_eq!(latest["issue"], "new");
        assert_eq!(latest["section"], "story");
        Ok(())
    }
}
