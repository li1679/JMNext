//! One cancellable feed per collector. A pending Next sleeps until an input
//! or network completion; the bridge only sends changed sections, in order.
use super::{
    encode,
    model::{self, Shelf},
    store, Data, Instance, CURRENT,
};
use anyhow::{ensure, Context, Result};
use futures_util::future::BoxFuture;
use jm_source::Client;
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, VecDeque},
    future::poll_fn,
    sync::{Arc, LazyLock, Mutex},
    task::Poll,
    time::{Duration, Instant},
};
use tokio::sync::{mpsc, Mutex as AsyncMutex};

const LANES: usize = 3;
const FRESH: Duration = Duration::from_secs(90);
const RETRY: Duration = Duration::from_secs(3);

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub(super) enum Command {
    Open { db: String, owner: i32 },
    Select { id: String },
    Pause,
    Refresh,
    Next,
    Close,
}

enum Event {
    Select(String),
    Pause,
    Refresh,
}
struct Session {
    send: mpsc::UnboundedSender<Event>,
    feed: Arc<AsyncMutex<Feed>>,
}
static SESSIONS: LazyLock<Mutex<HashMap<u64, Session>>> = LazyLock::new(Default::default);

pub(super) async fn execute(id: u64, command: Command) -> Result<Data> {
    match command {
        Command::Open { db, owner } => {
            let cached = async {
                let bytes = store::snapshot(db.clone(), owner)
                    .await?
                    .unwrap_or_default();
                if bytes.is_empty() {
                    return Ok::<_, anyhow::Error>(vec![]);
                }
                let sections: Vec<Shelf> = serde_json::from_slice(&bytes)?;
                ensure!(
                    sections.iter().all(|s| s.id.starts_with("promote_")),
                    "首页快照格式无效"
                );
                Ok(sections)
            }
            .await;
            let (rows, warning) = match cached {
                Ok(rows) => (rows, None),
                Err(e) => (vec![], Some(crate::message(e))),
            };
            let (send, receive) = mpsc::unbounded_channel();
            let (feed, mut initial) = Feed::new(db, owner, receive, rows);
            initial.warning = warning;
            let bytes = encode(initial)?;
            let session = Session {
                send,
                feed: Arc::new(AsyncMutex::new(feed)),
            };
            SESSIONS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .insert(id, session);
            Ok(bytes)
        }
        Command::Next => {
            let session = SESSIONS
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .get(&id)
                .context("首页已关闭")?
                .feed
                .clone();
            let result = session.lock().await.next().await?;
            encode(result)
        }
        other => {
            let mut sessions = SESSIONS.lock().unwrap_or_else(|e| e.into_inner());
            let event = match other {
                Command::Pause => Event::Pause,
                Command::Refresh => Event::Refresh,
                Command::Select { id } => Event::Select(id),
                _ => {
                    sessions.remove(&id);
                    return encode(());
                }
            };
            sessions
                .get(&id)
                .context("首页已关闭")?
                .send
                .send(event)
                .map_err(|_| anyhow::anyhow!("首页已关闭"))?;
            encode(())
        }
    }
}

// Rows already displayed remain on Android. Rust retains IDs and state only.
struct Slot {
    key: &'static str,
    ids: Vec<String>,
    has_content: bool,
    attempt: Option<(Instant, bool)>,
}

#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
struct Patch {
    start: usize,
    remove: usize,
    sections: Vec<Shelf>,
    section_error: Option<String>,
    loading: bool,
    error_message: Option<String>,
    warning: Option<String>,
}

type Response = Result<(Vec<Shelf>, Option<String>)>;
struct Request {
    index: usize,
    response: BoxFuture<'static, Response>,
}

struct Feed {
    path: String,
    owner: i32,
    events: mpsc::UnboundedReceiver<Event>,
    slots: Vec<Slot>,
    selected: Option<usize>,
    refreshing: Option<usize>,
    refresh_on_select: bool,
    demand: VecDeque<usize>,
    flying: Vec<Request>,
}

impl Feed {
    fn new(
        path: String,
        owner: i32,
        events: mpsc::UnboundedReceiver<Event>,
        cached: Vec<Shelf>,
    ) -> (Self, Patch) {
        let mut cached = Some(cached).filter(|rows| !rows.is_empty());
        let mut initial = Patch::default();
        let mut slots = vec![];
        for (key, title) in Client::home_catalog() {
            let rows = if key == "promote" {
                cached.take()
            } else {
                None
            }
            .unwrap_or_else(|| vec![Shelf::pending(key, title)]);
            slots.push(Slot {
                key,
                ids: rows.iter().map(|r| r.id.clone()).collect(),
                has_content: rows.iter().any(|r| !r.list.is_empty()),
                attempt: None,
            });
            initial.sections.extend(rows);
        }
        (
            Self {
                path,
                owner,
                events,
                slots,
                selected: None,
                refreshing: None,
                refresh_on_select: false,
                demand: VecDeque::new(),
                flying: Vec::with_capacity(LANES),
            },
            initial,
        )
    }

    fn request(&mut self, event: Event) -> bool {
        match event {
            Event::Pause => {
                // Dropping the futures cancels HTTP work without losing the shelf
                // IDs, freshness, or an outstanding explicit pull on resume.
                self.selected = None;
                self.demand.clear();
                self.flying.clear();
                false
            }
            Event::Refresh => {
                if self.refreshing.is_some() || self.refresh_on_select {
                    return false;
                }
                let Some(selected) = self.selected else {
                    self.refresh_on_select = true;
                    return true;
                };
                // A pull while loading joins the existing request.
                self.refreshing = Some(selected);
                if !self.flying.iter().any(|r| r.index == selected) {
                    self.demand.retain(|&i| i != selected);
                    self.demand.push_front(selected);
                }
                true
            }
            Event::Select(id) => {
                let Some((index, slot)) = self
                    .slots
                    .iter()
                    .enumerate()
                    .find(|(_, s)| s.ids.contains(&id))
                else {
                    return false;
                };
                self.selected = Some(index);
                if std::mem::take(&mut self.refresh_on_select) {
                    self.refreshing = Some(index);
                }
                let left = slot.ids.first() == Some(&id);
                let right = slot.ids.last() == Some(&id);
                // Keep the original three-way race for an empty first screen.
                // With a snapshot, only fetch the visible group and its neighbours.
                let cold = index == 0 && !slot.has_content && slot.attempt.is_none();
                let wanted = [
                    Some(index),
                    right.then_some(index + 1),
                    if left { index.checked_sub(1) } else { None },
                    cold.then_some(2),
                ];
                // A distant tab jump must not wait for three old speculative reads.
                self.flying.retain(|r| {
                    self.refreshing == Some(r.index) || wanted.contains(&Some(r.index))
                });
                self.demand.clear();
                for i in self
                    .refreshing
                    .into_iter()
                    .chain(wanted.into_iter().flatten())
                {
                    let Some(slot) = self.slots.get(i) else {
                        continue;
                    };
                    if self.flying.iter().any(|r| r.index == i) || self.demand.contains(&i) {
                        continue;
                    }
                    if let Some((last, ok)) = slot.attempt {
                        if self.refreshing != Some(i)
                            && (i != index || last.elapsed() < if ok { FRESH } else { RETRY })
                        {
                            continue;
                        }
                    }
                    self.demand.push_back(i);
                }
                false
            }
        }
    }

    fn start(&mut self) {
        while self.flying.len() < LANES {
            let Some(index) = self.demand.pop_front() else {
                break;
            };
            self.flying.push(Request {
                index,
                response: Box::pin(fetch(self.slots[index].key, self.path.clone(), self.owner)),
            });
        }
    }

    fn finish(&mut self, (index, response): (usize, Response)) -> Patch {
        self.flying.retain(|r| r.index != index);
        let mut patch = Patch {
            start: self.slots[..index].iter().map(|s| s.ids.len()).sum(),
            remove: self.slots[index].ids.len(),
            ..Patch::default()
        };
        let slot = &mut self.slots[index];
        slot.attempt = Some((Instant::now(), response.is_ok()));
        match response {
            Ok((rows, warning)) => {
                slot.has_content = rows.iter().any(|s| !s.list.is_empty());
                slot.ids = rows.iter().map(|r| r.id.clone()).collect();
                patch.sections = rows;
                patch.warning = warning;
            }
            Err(e) => patch.section_error = Some(crate::message(e)),
        }
        if self.refreshing == Some(index) {
            self.refreshing = None;
        }
        patch.loading = self.refreshing.is_some();
        if self.demand.is_empty()
            && self.flying.is_empty()
            && self.slots.iter().all(|s| !s.has_content)
            && self
                .slots
                .iter()
                .any(|s| matches!(s.attempt, Some((_, false))))
        {
            patch.error_message = Some("首页加载失败，请下拉重试".into());
        }
        patch
    }

    async fn next(&mut self) -> Result<Patch> {
        loop {
            self.start();
            tokio::select! {
                input = self.events.recv() => {
                    if self.request(input.context("首页已关闭")?) {
                        return Ok(Patch { loading:true, ..Patch::default() });
                    }
                },
                // At most LANES futures. Keep them in place across commands so a
                // retained neighbour can become visible without a second request.
                done = poll_fn(|cx| {
                    for request in &mut self.flying {
                        if let Poll::Ready(response) = request.response.as_mut().poll(cx) {
                            return Poll::Ready((request.index, response));
                        }
                    }
                    Poll::Pending
                }) => {
                    return Ok(self.finish(done));
                }
            }
        }
    }
}

async fn fetch(key: &str, path: String, owner: i32) -> Result<(Vec<Shelf>, Option<String>)> {
    let instance = Instance::shared().await?;
    let user = instance.client.user_id().await.unwrap_or_default();
    let sections = model::home(instance.client.home_feed(key).await?)?;
    ensure!(!sections.is_empty(), "首页栏目为空");
    ensure!(
        CURRENT
            .lock()
            .await
            .as_ref()
            .is_some_and(|c| Arc::ptr_eq(c, &instance)),
        "会话已切换"
    );
    let warning = if key == "promote"
        && user == owner as u64
        && sections.iter().any(|s| !s.list.is_empty())
    {
        let preview = model::preview(&sections)?;
        store::remember(path, owner, preview)
            .await
            .err()
            .map(|e| e.to_string())
    } else {
        None
    };
    Ok((sections, warning))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn network_waits_for_selection_and_resumes_an_interrupted_pull() {
        let (_, rx) = mpsc::unbounded_channel();
        let (mut feed, initial) = Feed::new(String::new(), 0, rx, vec![]);
        feed.start();
        assert!(feed.flying.is_empty());
        assert!(feed.request(Event::Refresh));
        feed.start();
        assert!(feed.flying.is_empty());

        feed.request(Event::Select(initial.sections[4].id.clone()));
        feed.start();
        assert_eq!(feed.refreshing, Some(4));
        assert_eq!(feed.flying.len(), 3);
        feed.request(Event::Select(initial.sections[9].id.clone()));
        assert_eq!(feed.flying.len(), 1);
        assert_eq!(feed.flying[0].index, 4);
        assert_eq!(feed.demand.front(), Some(&9));
        feed.start();
        feed.request(Event::Pause);
        assert!(feed.flying.is_empty() && feed.demand.is_empty());

        feed.request(Event::Select(initial.sections[9].id.clone()));
        feed.start();
        assert_eq!(feed.flying[0].index, 4);
        assert_eq!(feed.flying[1].index, 9);
        let result = feed.finish((4, Err(anyhow::anyhow!("offline"))));
        assert!(!result.loading);
        assert_eq!(result.start, 4);
    }

    #[test]
    fn snapshot_neighbours_share_a_request_and_do_not_refetch_fresh_rows() {
        let (_, rx) = mpsc::unbounded_channel();
        let cached = vec![
            Shelf::pending("promote_a", "A"),
            Shelf::pending("promote_b", "B"),
        ];
        let (mut feed, _) = Feed::new(String::new(), 0, rx, cached);
        feed.slots[0].has_content = true;
        feed.request(Event::Select("promote_a".into()));
        feed.start();
        assert_eq!(feed.flying.len(), 1);
        feed.request(Event::Select("promote_b".into()));
        assert_eq!(feed.demand, [1]);
        feed.finish((0, Ok((vec![Shelf::pending("promote_a", "A")], None))));
        feed.request(Event::Pause);
        feed.request(Event::Select("promote_a".into()));
        assert_eq!(feed.demand, [1]);
    }

    #[test]
    fn grouped_promotions_and_late_failures_keep_the_right_slots() {
        let (_, rx) = mpsc::unbounded_channel();
        let (mut feed, initial) = Feed::new(String::new(), 0, rx, vec![]);
        assert_eq!(initial.sections.len(), Client::home_catalog().count());
        feed.request(Event::Select("promote".into()));
        feed.start();
        assert_eq!(feed.flying.len(), 3);
        feed.request(Event::Select("promote".into()));
        assert!(feed.demand.is_empty());
        assert!(feed.request(Event::Refresh));
        assert!(!feed.request(Event::Refresh));
        let patch = feed.finish((
            0,
            Ok((
                vec![
                    Shelf::pending("promote_a", "A"),
                    Shelf::pending("promote_b", "B"),
                ],
                None,
            )),
        ));
        assert_eq!((patch.start, patch.remove, patch.sections.len()), (0, 1, 2));
        assert!(!patch.loading);
        let err = feed.finish((1, Err(anyhow::anyhow!("offline"))));
        assert_eq!(err.start, 2);
        assert_eq!(err.section_error.as_deref(), Some("offline"));
        feed.request(Event::Select("promote_b".into()));
        assert!(feed.demand.is_empty());
        assert!(feed.request(Event::Refresh));
        assert_eq!(feed.demand.front(), Some(&0));
        let stale = feed.finish((0, Err(anyhow::anyhow!("offline"))));
        assert_eq!(stale.remove, 2);
        assert_eq!(feed.slots[0].ids, ["promote_a", "promote_b"]);
    }
}
