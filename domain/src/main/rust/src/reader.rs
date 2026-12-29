//! Synchronous, account-independent decisions. Kotlin owns lifecycle, Android pixels
//! and the durable WorkManager queue; planning never waits for the network.
use anyhow::{ensure, Result};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::LazyLock;
use tokio::sync::watch;

const MIB: u64 = 1024 * 1024;

/// A page can become visible after it was queued for prefetch. Watch only
/// the wait for a background permit; never cancel/restart a running decoder.
type Viewports = HashMap<i64, (u64, usize, usize)>;
static VIEWPORTS: LazyLock<watch::Sender<Viewports>> =
    LazyLock::new(|| watch::channel(Viewports::new()).0);

pub(crate) fn show(viewer: i64, chapter: u64, first: usize, last: usize) {
    let window = (chapter, first, last);
    VIEWPORTS.send_if_modified(|active| active.insert(viewer, window) != Some(window));
}

pub(crate) fn close(viewer: i64) {
    VIEWPORTS.send_if_modified(|active| active.remove(&viewer).is_some());
}

pub(crate) async fn wait_visible(page: Option<(u64, usize)>) {
    let Some((chapter, index)) = page else {
        return std::future::pending().await;
    };
    let mut views = VIEWPORTS.subscribe();
    let _visible = views
        .wait_for(|active| {
            active
                .values()
                .any(|&(id, first, last)| id == chapter && (first..=last).contains(&index))
        })
        .await;
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
enum Request {
    MediaRules,
    Avatar {
        host: String,
        name: String,
    },
    MediaPolicy {
        url: String,
    },
    SearchInput {
        text: String,
        tags: Vec<String>,
    },
    Backup {
        command: crate::backup::Command,
    },
    Offline {
        command: crate::offline::Command,
    },
    DownloadBudget {
        heap: u64,
    },
    Download {
        count: u32,
        complete: Vec<u32>,
        slots: u32,
    },
    Cache {
        directory: PathBuf,
        #[serde(default)]
        offline: Vec<PathBuf>,
        #[serde(default)]
        clear: Vec<crate::cache::Bucket>,
    },
    PdfVolumes {
        counts: Vec<usize>,
        merged: bool,
    },
}

/// Android reports the bounded resident set only. Nonnegative entries are
/// published pages (including failures); !index means a decoder owns the slot.
/// Running also counts cancelled decoders until they release Android resources.
pub struct Window {
    pub count: i32,
    pub first: i32,
    pub last: i32,
    pub forward: bool,
    pub moving: bool,
    pub prefetch: i32,
    pub parallel: i32,
    pub heap: u64,
    pub peak: u64,
    pub running: usize,
}

impl Window {
    /// Result: release count, release indices, then launches in priority order.
    /// A launch is index for a visible page, !index for speculative work.
    pub fn plan(&self, resident: &[i32]) -> Result<Vec<i32>> {
        let (first, last) = (self.first, self.last);
        ensure!(
            0 <= first && first <= last && last < self.count,
            "invalid visible pages"
        );
        let estimate = if self.peak == 0 {
            9 * MIB
        } else {
            self.peak.max(MIB)
        };
        let capacity = ((self.heap / 3).min(64 * MIB) / estimate) as i32;
        let parallel = self.parallel.clamp(1, 4).min((capacity / 2).max(1));
        let visible = last - first + 1;
        let extra = (capacity - visible)
            .saturating_sub(parallel)
            .clamp(0, self.prefetch.clamp(0, 6));
        let mut nearby = [0; 6];
        let mut len = 0;
        let (mut lo, mut hi) = (first, last);
        for step in 0..extra {
            let ahead = self.forward != (step % 3 == 1);
            let page = if (ahead && hi + 1 < self.count) || lo == 0 {
                if hi + 1 >= self.count {
                    break;
                }
                hi += 1;
                hi
            } else {
                lo -= 1;
                lo
            };
            nearby[len] = page;
            len += 1;
        }
        let ready = |i: i32| resident.contains(&i);
        let pending = |i: i32| resident.contains(&!i);
        // Reserve decoder slots for every unfinished visible page first.
        // A jump may evict several speculative requests, not just one.
        let visible_need = (first..=last).filter(|&i| !ready(i)).count();
        let speculative = (parallel as usize).saturating_sub(visible_need);
        let mut retained = [0; 4];
        let mut kept = 0;
        for &i in &nearby[..len] {
            if kept == speculative {
                break;
            }
            // A drag often starts before the next page finishes. Don't cancel
            // and re-fetch that page unless the viewport needs its slot.
            let adjacent = if self.forward { last + 1 } else { first - 1 };
            if (!self.moving || i == adjacent) && pending(i) {
                retained[kept] = i;
                kept += 1;
            }
        }
        let mut actions = Vec::with_capacity(1 + resident.len() + parallel as usize);
        actions.push(0);
        for &value in resident {
            let i = if value < 0 { !value } else { value };
            let keep = if value < 0 {
                (first..=last).contains(&i) || retained[..kept].contains(&i)
            } else {
                (lo..=hi).contains(&i)
            };
            if !keep {
                actions.push(i);
            }
        }
        actions[0] = (actions.len() - 1) as i32;
        // Android cancellation is cooperative. Never spend a cancelled
        // decoder's slot until the completion signal actually arrives.
        let mut free = (parallel as usize).saturating_sub(self.running);
        let foreground = (0..visible).map(|n| if self.forward { first + n } else { last - n });
        for i in foreground.chain(nearby[..len].iter().copied()) {
            if free == 0 {
                break;
            }
            let foreground = (first..=last).contains(&i);
            if !foreground && self.moving {
                break;
            }
            if ready(i) || pending(i) {
                continue;
            }
            actions.push(if foreground { i } else { !i });
            free -= 1;
        }
        Ok(actions)
    }
}

pub fn plan(input: &[u8]) -> Result<Value> {
    match serde_json::from_slice(input)? {
        Request::MediaRules => Ok(crate::media::rules()),
        Request::Avatar { host, name } => Ok(crate::media::avatar(&host, &name)),
        Request::MediaPolicy { url } => crate::media::policy(&url),
        Request::SearchInput { text, tags } => Ok(crate::search::syntax(text, tags)),
        Request::Backup { command } => crate::backup::plan(command),
        Request::Offline { command } => crate::offline::plan(command),
        Request::DownloadBudget { heap } => {
            // A full 1280×1809 page can briefly need two 9 MiB buffers plus
            // compressed bytes. This ceiling is process-wide, not per chapter.
            let pages = (heap / (80 * MIB)).clamp(1, 4);
            Ok(json!({"pages":pages,"chapters":pages.min(2)}))
        }
        Request::Download {
            count,
            complete,
            slots,
        } => {
            ensure!(
                count > 0 && (1..=4).contains(&slots),
                "invalid download bounds"
            );
            let mut pending = vec![true; count as usize];
            for index in complete {
                if let Some(missing) = pending.get_mut(index as usize) {
                    *missing = false;
                }
            }
            let queue: Vec<_> = (0..count).filter(|&i| pending[i as usize]).collect();
            Ok(json!({"workers":queue.len().min(slots as usize),"queue":queue}))
        }
        Request::Cache {
            directory,
            offline,
            clear,
        } => crate::cache::inspect(directory, offline, clear),
        Request::PdfVolumes { counts, merged } => {
            // Bound PdfDocument ownership without duplicating references to every page.
            const LIMIT: usize = 120;
            ensure!(
                !counts.is_empty() && counts.iter().all(|c| *c > 0),
                "缺少可导出的图片"
            );
            let total: usize = counts.iter().sum();
            let chunks = if merged { vec![total] } else { counts };
            let mut volumes = Vec::new();
            for (document, count) in chunks.into_iter().enumerate() {
                for start in (0..count).step_by(LIMIT) {
                    let part = if count > LIMIT { start / LIMIT + 1 } else { 0 };
                    volumes.push([document, part, (count - start).min(LIMIT)]);
                }
            }
            Ok(json!({"total":total,"volumes":volumes}))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn prefetch_can_be_promoted_after_it_queues_or_before_it_starts() {
        use std::task::Poll;
        show(44, 101, 0, 0);
        let promotion = wait_visible(Some((101, 1)));
        tokio::pin!(promotion);
        assert_eq!(futures_util::poll!(&mut promotion), Poll::Pending);
        show(55, 102, 0, 2);
        assert_eq!(futures_util::poll!(&mut promotion), Poll::Pending);
        show(44, 101, 1, 1);
        assert_eq!(futures_util::poll!(&mut promotion), Poll::Ready(()));
        assert_eq!(
            futures_util::poll!(Box::pin(wait_visible(Some((101, 1))))),
            Poll::Ready(())
        );
        close(44);
        assert_eq!(
            futures_util::poll!(Box::pin(wait_visible(Some((101, 1))))),
            Poll::Pending
        );
        close(55);
    }

    #[test]
    fn prefetch_levels_are_distinct_when_memory_allows() -> Result<()> {
        let mut view = Window {
            count: 200,
            first: 20,
            last: 20,
            forward: true,
            moving: false,
            prefetch: 0,
            parallel: 2,
            heap: 256 * MIB,
            peak: 2 * MIB,
            running: 0,
        };
        for n in 0..=6 {
            view.prefetch = n;
            let pages: Vec<_> = (1..=40).collect();
            let actions = view.plan(&pages)?;
            let kept = pages.len() - actions[0] as usize;
            assert_eq!(kept, 1 + n as usize);
        }
        Ok(())
    }

    #[test]
    fn selection_is_bounded_and_directional() -> Result<()> {
        let mut window = Window {
            count: 500,
            first: 20,
            last: 21,
            forward: true,
            moving: false,
            prefetch: 3,
            parallel: 2,
            heap: 256 * MIB,
            peak: 9 * MIB,
            running: 0,
        };
        assert_eq!(window.plan(&[3, 19, 20])?, [1, 3, 21, !22]);
        assert_eq!(window.plan(&[20, 21])?, [0, !22, !19]);
        window.moving = true;
        assert_eq!(window.plan(&[3, 19, 20])?, [1, 3, 21]);
        window.moving = false;
        window.forward = false;
        assert_eq!(window.plan(&[])?, [0, 21, 20]);
        assert_eq!(window.plan(&[20, 21])?, [0, !19, !22]);
        window.heap = 32 * MIB;
        assert_eq!(window.plan(&[19, 20, 22])?, [2, 19, 22, 21]);
        Ok(())
    }

    #[test]
    fn jump_preempts_background_without_oversubscribing_cancelled_decoders() -> Result<()> {
        let mut view = Window {
            count: 100,
            first: 20,
            last: 21,
            forward: true,
            moving: false,
            prefetch: 4,
            parallel: 2,
            heap: 256 * MIB,
            peak: 5 * MIB,
            running: 2,
        };
        assert_eq!(view.plan(&[!19, !22, 40])?, [3, 19, 22, 40]);
        assert_eq!(view.plan(&[])?, [0]);
        view.running = 1;
        assert_eq!(view.plan(&[!21])?, [0, 20]);
        assert_eq!(view.plan(&[!19, 20, 21])?, [0, !22]);
        view.moving = true;
        assert_eq!(view.plan(&[!19, 20, 21])?, [1, 19]);
        assert_eq!(view.plan(&[20, 21, !22])?, [0]);
        view.forward = false;
        assert_eq!(view.plan(&[!19, 20, 21])?, [0]);
        assert_eq!(view.plan(&[!19])?, [1, 19, 21]);
        Ok(())
    }

    fn plan(args: &Value) -> Result<Value> {
        super::plan(&serde_json::to_vec(args)?)
    }

    #[test]
    fn resume_enqueues_each_missing_page_once() -> Result<()> {
        let download =
            plan(&json!({"kind":"download","count":6,"slots":4,"complete":[0,1,1,4,5]}))?;
        assert_eq!(download["queue"], json!([2, 3]));
        assert_eq!(download["workers"], 2);
        Ok(())
    }

    #[test]
    fn export_retains_chapter_boundaries_and_limits() -> Result<()> {
        let separate = plan(&json!({"kind":"pdf_volumes","merged":false,"counts":[120,121]}))?;
        assert_eq!(
            separate["volumes"],
            json!([[0, 0, 120], [1, 1, 120], [1, 2, 1]])
        );
        let merged = plan(&json!({"kind":"pdf_volumes","merged":true,"counts":[120,121]}))?;
        assert_eq!(
            merged["volumes"],
            json!([[0, 1, 120], [0, 2, 120], [0, 3, 1]])
        );
        Ok(())
    }
}
