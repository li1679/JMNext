//! Read models for the download screen, detail and live task indicator.
//! Opening a different screen only transfers that screen's projection over JNI.
use super::{tasks, Task};
use anyhow::{Context, Result};
use rusqlite::Connection;
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet},
    path::Path,
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Tab {
    Active,
    Complete,
    Error,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Summary {
    id: i32,
    name: String,
    author_list: Vec<String>,
    tag_list: Vec<String>,
    cover_path: String,
    item_ids: Vec<i32>,
    chapter_count: usize,
    latest_time: i64,
    status: String,
    progress: f32,
}

fn cover(tasks: &[Task]) -> String {
    let direct = tasks
        .iter()
        .map(|row| row.cover_path.as_str())
        .find(|s| !s.is_empty());
    if let Some(path) = direct.filter(|s| Path::new(s).is_file()) {
        return path.to_owned();
    }
    // Some legacy rows only have a chapter path.
    if let Some(path) = tasks.iter().find_map(|t| Path::new(&t.zip_path).parent()) {
        let file = path.join("cover.webp");
        if file.is_file() {
            return file.to_string_lossy().into_owned();
        }
    }
    direct.unwrap_or_default().to_owned()
}

#[derive(Serialize, Default)]
pub(super) struct Counts {
    downloading: usize,
    pending: usize,
    paused: usize,
    error: usize,
}

fn summarize(tasks: &[Task]) -> Result<(Summary, Counts)> {
    let first = tasks.first().context("没有下载章节")?;
    let display = tasks
        .iter()
        .find(|t| !t.cover_path.is_empty())
        .unwrap_or(first);
    let mut counts = Counts::default();
    let mut sum = 0.0;
    let mut tags = vec![];
    let mut unique = HashSet::new();
    for task in tasks {
        match task.status.as_str() {
            "downloading" => counts.downloading += 1,
            "pending" => counts.pending += 1,
            "paused" => counts.paused += 1,
            "error" => counts.error += 1,
            _ => (),
        }
        sum += if task.status == "complete" {
            1.0
        } else {
            task.progress
        };
        for tag in &task.tag_list {
            if unique.insert(tag) {
                tags.push(tag.clone());
            }
        }
    }
    let status = if counts.downloading > 0 {
        "downloading"
    } else if counts.pending > 0 {
        "pending"
    } else if counts.paused > 0 {
        "paused"
    } else if counts.error > 0 {
        "error"
    } else {
        "complete"
    };
    Ok((
        Summary {
            id: first.album(),
            name: display.title().into(),
            author_list: display.author_list.clone(),
            tag_list: tags,
            cover_path: cover(tasks),
            item_ids: tasks.iter().map(|t| t.id).collect(),
            chapter_count: tasks.len(),
            latest_time: tasks.iter().map(|t| t.create_time).max().unwrap_or(0),
            status: status.into(),
            progress: sum / tasks.len() as f32,
        },
        counts,
    ))
}

pub(super) fn progress(db: &Connection, id: i32) -> Result<(f32, usize, String)> {
    Ok(db
        .prepare_cached(
            "SELECT COALESCE(AVG(CASE WHEN status='complete' THEN 1.0 ELSE progress END),0.0),
                COUNT(*),COALESCE(MAX(coverPath),'')
         FROM download_comics WHERE COALESCE(NULLIF(groupId,0),id)=?1",
        )?
        .query_row([id], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?)
}

pub(super) fn groups(db: &Connection, tab: Tab) -> Result<Vec<Summary>> {
    let sql = match tab {
        Tab::Complete => {
            "SELECT * FROM download_comics WHERE status='complete' ORDER BY createTime,id"
        }
        Tab::Error => "SELECT * FROM download_comics WHERE status='error' ORDER BY createTime,id",
        Tab::Active => {
            "SELECT * FROM download_comics WHERE status IN ('pending','downloading','paused')
                       ORDER BY createTime,id"
        }
    };
    let mut grouped = HashMap::<i32, Vec<Task>>::new();
    for row in tasks(db, sql, [])? {
        grouped.entry(row.album()).or_default().push(row);
    }
    let mut list = Vec::with_capacity(grouped.len());
    for (id, tasks) in grouped {
        let (mut item, _) = summarize(&tasks)?;
        if matches!(tab, Tab::Active) {
            // The action targets only active chapter IDs. The denominator and
            // fraction match the whole album in detail and OS notifications.
            let (fraction, count, cover) = progress(db, id)?;
            item.progress = fraction;
            item.chapter_count = count;
            if item.cover_path.is_empty() {
                item.cover_path = cover;
            }
        }
        list.push(item);
    }
    list.sort_unstable_by_key(|s| std::cmp::Reverse((s.latest_time, s.id)));
    Ok(list)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Detail {
    summary: Summary,
    counts: Counts,
    zip_path: String,
    cache_path: String,
    items: Vec<Task>,
}

pub(super) fn detail(items: Vec<Task>) -> Result<Option<Detail>> {
    if items.is_empty() {
        return Ok(None);
    }
    let (summary, counts) = summarize(&items)?;
    let zip_path = items
        .iter()
        .filter(|t| !t.zip_path.is_empty())
        .min_by_key(|t| t.status != "complete")
        .map(|t| t.zip_path.clone())
        .unwrap_or_default();
    let chapter = Path::new(&zip_path);
    let cache_path = if !zip_path.is_empty() {
        if chapter.is_dir() {
            chapter.parent().unwrap_or(chapter)
        } else {
            chapter
        }
    } else {
        Path::new(&summary.cover_path)
            .parent()
            .unwrap_or(Path::new(""))
    }
    .to_string_lossy()
    .into_owned();
    Ok(Some(Detail {
        summary,
        counts,
        zip_path,
        cache_path,
        items,
    }))
}

#[derive(Serialize, Default)]
#[serde(rename_all = "camelCase")]
pub(super) struct Working {
    chapter_id: i32,
    group_id: i32,
    status: String,
    progress: f32,
    count: i32,
    through: i64,
}

pub(super) fn working(db: &Connection, after: i64) -> Result<Working> {
    use rusqlite::OptionalExtension;
    Ok(db.query_row(
        "SELECT COALESCE(NULLIF(groupId,0),id),status,progress,COUNT(*) OVER(),MAX(createTime) OVER(),id
         FROM download_comics WHERE status IN ('pending','downloading') AND createTime>?1
         ORDER BY status='downloading' DESC, createTime DESC, id DESC LIMIT 1", [after],
        |r| Ok(Working { group_id:r.get(0)?, status:r.get(1)?, progress:r.get(2)?,
                         count:r.get(3)?, through:r.get(4)?, chapter_id:r.get(5)? })
    ).optional()?.unwrap_or_default())
}
