//! Assemble the server query and apply exclusions to known metadata. Missing
//! tags never cause a cascade of per-card album requests.
use anyhow::Result;
use jm_source::browse::{exclude_tags, extract_comic_id};
use std::collections::HashSet;
use std::sync::Mutex;

fn exclusions(tags: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    tags.iter()
        .map(|s| s.trim().trim_start_matches(['+', '-']).trim())
        .filter(|tag| !tag.is_empty() && seen.insert(tag.to_lowercase()))
        .map(str::to_owned)
        .collect()
}

// The editor displays explicit pluses and repeated terms as typed. Hidden
// exclusions use the existing route delimiter and merge with typed operands.
pub(crate) fn syntax(text: String, mut tags: Vec<String>) -> serde_json::Value {
    let mut visible = String::new();
    // URL punctuation is part of the path/signature. Only a leading sign
    // denotes an operator, not a hyphen inside an author name or tag.
    for word in text.split_whitespace() {
        if let Some(tag) = word.strip_prefix('-') {
            tags.push(tag.to_owned());
        } else if word != "+" {
            if !visible.is_empty() {
                visible.push(' ');
            }
            visible.push_str(word);
        }
    }
    let tags = exclusions(&tags);
    let direct = extract_comic_id(&visible)
        .and_then(|id| i32::try_from(id).ok())
        .filter(|_| tags.is_empty());
    serde_json::json!({"visible":visible,"encoded":tags.join("\u{1f}"),"excludes":tags,"direct":direct})
}

// Android stores one Keystore-protected JSON list. Keep the matching index in
// memory; typing never transfers or decrypts the entire list again.
static RECENT: Mutex<Vec<(String, String)>> = Mutex::new(Vec::new());

pub(crate) fn restore(json: &str) -> Result<()> {
    let saved: Vec<String> = serde_json::from_str(json)?;
    let rows = saved
        .into_iter()
        .map(|s| {
            let key = s.to_lowercase();
            (s, key)
        })
        .collect();
    *RECENT.lock().unwrap_or_else(|e| e.into_inner()) = rows;
    Ok(())
}

pub(crate) fn record(text: String) -> Result<bytes::Bytes> {
    let mut rows = RECENT.lock().unwrap_or_else(|e| e.into_inner());
    rows.retain(|(s, _)| s != &text);
    let key = text.to_lowercase();
    rows.insert(0, (text, key));
    let words = rows.iter().map(|(s, _)| s).collect::<Vec<_>>();
    Ok(serde_json::to_vec(&words)?.into())
}

pub(crate) fn suggest(query: &str, all: bool) -> Vec<String> {
    let key = query.trim().to_lowercase();
    // The tenth entry indicates that the collapsed list can expand.
    let limit = if !key.is_empty() {
        6
    } else if all {
        usize::MAX
    } else {
        10
    };
    RECENT
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .iter()
        .filter(|(_, normalized)| normalized.contains(&key))
        .take(limit)
        .map(|(text, _)| text.clone())
        .collect()
}

pub(crate) struct Search {
    pub query: String,
    excluded: Vec<String>,
}

impl Search {
    pub fn new(text: &str, excluded: &[String]) -> Self {
        let mut query = text.split_whitespace().collect::<Vec<_>>().join(" ");
        let tags = exclusions(excluded);
        if !tags.is_empty() {
            if let Some(id) = extract_comic_id(&query) {
                query = format!("JM{id}");
            }
        }
        for tag in &tags {
            if !query.is_empty() {
                query.push(' ');
            }
            query.push('-');
            query.push_str(tag);
        }
        Self {
            query,
            excluded: tags,
        }
    }

    pub fn has_filters(&self) -> bool {
        !self.excluded.is_empty()
    }

    pub fn filter(&self, rows: &mut Vec<serde_json::Value>) {
        if self.has_filters() {
            exclude_tags(rows, &self.excluded);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn navigation_round_trip_keeps_pluses_and_known_exclusions() {
        let form = syntax(
            "artist +tag -a -b +漫画".into(),
            vec!["-A".into(), "+角色".into()],
        );
        assert_eq!(form["visible"], "artist +tag +漫画");
        assert_eq!(form["excludes"], json!(["A", "角色", "b"]));
        assert_eq!(form["encoded"], "A\u{1f}角色\u{1f}b");
    }

    #[test]
    fn links_and_hyphenated_names_are_not_exclusions() {
        let url = "https://a-b.example/album/12345?sig=x+y-z";
        let form = syntax(url.into(), vec![]);
        assert_eq!(form["visible"], url);
        assert_eq!(form["direct"], 12345);
        let filtered = syntax(format!("{url} -tag"), vec![]);
        assert!(filtered["direct"].is_null());
        assert_eq!(filtered["excludes"], json!(["tag"]));
        assert_eq!(Search::new(url, &["tag".into()]).query, "JM12345 -tag");
        assert_eq!(syntax("A-B +C-D".into(), vec![])["visible"], "A-B +C-D");
    }

    #[test]
    fn known_tags_do_not_require_per_card_detail_requests() {
        let search = Search::new(
            " artist  +tag ",
            &[" -Blocked ".into(), "+blocked".into(), "b".into()],
        );
        assert_eq!(search.query, "artist +tag -Blocked -b");
        let mut items = vec![
            json!({"id":1,"tags":[" BLOCKED "]}),
            json!({"id":2,"actors":"blocked"}),
            json!({"id":3,"works":["Blocked"]}),
            json!({"id":4,"tags":"b"}),
            json!({"id":5}),
            json!({"id":6,"tags":["blocked sequel"]}),
        ];
        search.filter(&mut items);
        assert_eq!(
            items
                .iter()
                .map(|r| r["id"].as_i64().unwrap())
                .collect::<Vec<_>>(),
            [5, 6]
        );
    }
}
