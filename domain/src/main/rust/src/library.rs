//! Account-scoped, lazy favorite indexes. One producer per folder and sort order.
use crate::model::{cards, Comic, Page};
use anyhow::{ensure, Result};
use jm_source::{account::FavoriteOrder, Client};
use serde::{Deserialize, Serialize};
use std::{
    borrow::Cow,
    collections::{BTreeMap, HashSet, VecDeque},
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc,
    },
    time::{Duration, Instant},
};
use tokio::sync::Mutex;

const PAGE: usize = 20;
type Key = (u64, bool);
type Shelf = Arc<Mutex<Index>>;
type Folders = BTreeMap<String, String>;

#[derive(Default)]
pub struct Library {
    shelves: Mutex<VecDeque<(Key, Shelf)>>,
    revision: AtomicU64,
    folders: Mutex<BTreeMap<String, (Instant, Option<String>)>>,
}

#[derive(Default, Deserialize)]
#[serde(default)]
pub struct Query {
    pub folder: u64,
    pub updated: bool,
    pub page: u32,
    pub search: String,
    pub tags: Vec<String>,
    pub authors: Vec<String>,
    pub logic: String,
}

fn normalized(list: &[String]) -> HashSet<String> {
    list.iter()
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .collect()
}

#[derive(Clone, PartialEq)]
struct Filter {
    search: String,
    tags: HashSet<String>,
    authors: HashSet<String>,
    logic: String,
}

/// Chinese-only labels and already normalized Latin text need no copy.
fn folded(s: &str) -> Cow<'_, str> {
    if s.chars().any(char::is_uppercase) {
        Cow::Owned(s.to_lowercase())
    } else {
        Cow::Borrowed(s)
    }
}

impl Filter {
    fn new(q: &Query) -> Self {
        Self {
            search: q.search.trim().to_lowercase(),
            tags: normalized(&q.tags),
            authors: normalized(&q.authors),
            logic: q.logic.clone(),
        }
    }
    fn accepts(&self, c: &Comic) -> bool {
        if !self.search.is_empty()
            && !folded(&c.name).contains(&self.search)
            && !c
                .author_list
                .iter()
                .chain(&c.tag_list)
                .chain(&c.role_list)
                .chain(&c.work_list)
                .any(|s| folded(s).contains(&self.search))
        {
            return false;
        }
        if !self.authors.is_empty()
            && !c
                .author_list
                .iter()
                .any(|s| self.authors.contains(folded(s).as_ref()))
        {
            return false;
        }
        if self.tags.is_empty() {
            return true;
        }
        let matches = |key: &String| {
            c.tag_list
                .iter()
                .chain(&c.role_list)
                .chain(&c.work_list)
                .any(|s| folded(s).as_ref() == key)
        };
        match self.logic.as_str() {
            "NOT" => !self.tags.iter().any(matches),
            "OR" => self.tags.iter().any(matches),
            _ => self.tags.iter().all(matches),
        }
    }
}

#[derive(Default, Serialize, Clone)]
pub struct Stats {
    tags: BTreeMap<String, u32>,
    authors: BTreeMap<String, u32>,
    folders: Folders,
}
impl Stats {
    fn count(&mut self, c: &Comic, add: bool) {
        for (counts, values) in [
            (&mut self.tags, &c.tag_list),
            (&mut self.authors, &c.author_list),
        ] {
            for key in values {
                if add {
                    *counts.entry(key.clone()).or_default() += 1;
                } else if let Some(n) = counts.get_mut(key) {
                    *n -= 1;
                    if *n == 0 {
                        counts.remove(key);
                    }
                }
            }
        }
    }
}

/// Keep just one active result set per shelf. Repeated page requests only
/// evaluate the rows appended since the previous scan.
struct Selection {
    filter: Filter,
    matches: Vec<usize>,
    scanned: usize,
}

#[derive(Default)]
struct Index {
    refreshed: Option<Instant>,
    loaded: u32,
    complete: bool,
    total: u64,
    rows: Vec<Comic>,
    seen: HashSet<i32>,
    stats: Stats,
    selection: Option<Selection>,
}
impl Index {
    fn expire(&mut self) {
        if self
            .refreshed
            .is_some_and(|s| s.elapsed() > Duration::from_secs(90))
        {
            *self = Index::default();
        }
    }

    fn select(&mut self, filter: &Filter) -> usize {
        if filter.search.is_empty() && filter.authors.is_empty() && filter.tags.is_empty() {
            self.selection = None;
            return self.rows.len();
        }
        if self.selection.as_ref().is_none_or(|s| &s.filter != filter) {
            self.selection = Some(Selection {
                filter: filter.clone(),
                matches: vec![],
                scanned: 0,
            });
        }
        let selection = self.selection.as_mut().unwrap();
        for i in selection.scanned..self.rows.len() {
            if filter.accepts(&self.rows[i]) {
                selection.matches.push(i);
            }
        }
        selection.scanned = self.rows.len();
        selection.matches.len()
    }

    async fn append(&mut self, client: &Client, key: Key) -> Result<()> {
        let order = if key.1 {
            FavoriteOrder::Updated
        } else {
            FavoriteOrder::Collected
        };
        let p = client.favorites(self.loaded + 1, key.0, order).await?;
        let page = cards(&p.items)?;
        let before = self.rows.len();
        if p.folders.len() > 1 || self.loaded == 0 {
            self.stats.folders = p.folders;
        }
        self.loaded += 1;
        self.refreshed = Some(Instant::now());
        for comic in page {
            if self.seen.insert(comic.id) {
                self.stats.count(&comic, true);
                self.rows.push(comic);
            }
        }
        let received = self.rows.len() as u64;
        self.total = if p.has_total {
            p.total.max(received)
        } else {
            received
        };
        self.complete = self.rows.len() == before
            || if p.has_total {
                received >= p.total
            } else {
                p.items.len() < PAGE
            };
        Ok(())
    }

    fn remove(&mut self, id: i32) {
        if self.seen.remove(&id) {
            if let Some(pos) = self.rows.iter().position(|c| c.id == id) {
                let c = self.rows.remove(pos);
                self.stats.count(&c, false);
                self.total = self.total.saturating_sub(1);
                self.selection = None;
            }
        }
    }
}

impl Library {
    async fn shelf(&self, key: Key) -> Shelf {
        let mut all = self.shelves.lock().await;
        let entry = all
            .iter()
            .position(|(k, _)| *k == key)
            .and_then(|i| all.remove(i));
        let shelf = entry.map(|(_, s)| s).unwrap_or_default();
        all.push_front((key, shelf.clone()));
        all.truncate(4);
        shelf
    }

    // Both shelf pages and statistics can arrive from a lagging replica. Apply
    // confirmed edits without replaying POSTs, only within this account instance.
    pub async fn folder_change(&self, id: u64, name: Option<String>) {
        self.folders
            .lock()
            .await
            .insert(id.to_string(), (Instant::now(), name));
        self.invalidate().await;
    }

    async fn merge_folders(&self, mut folders: Folders) -> Folders {
        self.folders.lock().await.retain(|id, (at, change)| {
            if at.elapsed() > Duration::from_secs(180) || folders.get(id) == change.as_ref() {
                return false;
            }
            if let Some(name) = change {
                folders.insert(id.clone(), name.clone());
            } else {
                folders.remove(id);
            }
            true
        });
        folders
    }

    fn check(&self, version: u64) -> Result<()> {
        ensure!(
            version == self.revision.load(Ordering::Acquire),
            "收藏已变更，请刷新"
        );
        Ok(())
    }

    /// The first page, folder picker and counts share the same fetch, even if opened together.
    pub async fn page(&self, client: &Client, q: Query) -> Result<Page<Comic>> {
        ensure!(q.page > 0, "页码从 1 开始");
        let revision = self.revision.load(Ordering::Acquire);
        let key = (q.folder, q.updated);
        let shelf = self.shelf(key).await;
        let filter = Filter::new(&q);
        let end = (q.page as usize)
            .checked_mul(PAGE)
            .ok_or_else(|| anyhow::anyhow!("页码过大"))?;
        let start = end - PAGE;
        let mut index = shelf.lock().await;
        if q.page == 1 {
            index.expire();
        }
        let matched = loop {
            self.check(revision)?;
            let n = index.select(&filter);
            if index.complete || n >= end {
                break n;
            }
            index.append(client, key).await?;
        };
        let list = (start..end.min(matched))
            .map(|i| {
                let position = index.selection.as_ref().map_or(i, |s| s.matches[i]);
                index.rows[position].clone()
            })
            .collect();
        let more = !index.complete || matched > end;
        let total = if index.complete {
            matched as u64
        } else {
            index.total
        };
        let mut result = Page::new(list, total, q.page.checked_add(1).filter(|_| more));
        let folders = index.stats.folders.clone();
        drop(index);
        result.folder_list = Some(self.merge_folders(folders).await);
        self.check(revision)?;
        Ok(result)
    }

    pub async fn stats(&self, client: &Client, key: Key) -> Result<Stats> {
        let revision = self.revision.load(Ordering::Acquire);
        let shelf = self.shelf(key).await;
        let mut stats = loop {
            let mut index = shelf.lock().await;
            self.check(revision)?;
            index.expire();
            if index.complete {
                break index.stats.clone();
            }
            index.append(client, key).await?;
            // Release between pages so the screen can use an already loaded page.
            drop(index);
            tokio::task::yield_now().await;
        };
        stats.folders = self.merge_folders(stats.folders).await;
        self.check(revision)?;
        Ok(stats)
    }

    pub async fn invalidate(&self) {
        let mut shelves = self.shelves.lock().await;
        shelves.clear();
        self.revision.fetch_add(1, Ordering::Release);
    }

    pub async fn removed(&self, ids: &[i32]) {
        let mut shelves = self.shelves.lock().await;
        // Incomplete snapshots have shifted page boundaries and must be re-fetched.
        shelves.retain(|(_, s)| {
            let Ok(mut index) = s.try_lock() else {
                return false;
            };
            if !index.complete {
                return false;
            }
            for &id in ids {
                index.remove(id);
            }
            true
        });
        self.revision.fetch_add(1, Ordering::Release);
    }

    pub async fn moved(&self) {
        let mut shelves = self.shelves.lock().await;
        shelves.retain(|((folder, _), _)| *folder == 0);
        self.revision.fetch_add(1, Ordering::Release);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn selection_indexes_only_new_rows_and_resets_after_removal() -> Result<()> {
        let mut index = Index::default();
        let filter = Filter::new(&Query {
            tags: vec!["主役".into(), "BLACK".into()],
            authors: vec!["Author".into()],
            ..Query::default()
        });
        for id in 1..=3 {
            let card = Comic::parse(
                &json!({
                    "id":id, "author":["author"],"tags":["Black"], "actors":["主役"]
                }),
                false,
            )?;
            index.stats.count(&card, true);
            index.seen.insert(id);
            index.rows.push(card);
            assert_eq!(index.select(&filter), id as usize);
        }
        assert_eq!(index.select(&filter), 3);
        index.remove(2);
        assert_eq!(index.select(&filter), 2);
        assert_eq!(index.selection.unwrap().matches, [0, 1]);
        assert_eq!(index.stats.authors["author"], 2);
        Ok(())
    }
}
