//! JMNext catalog. Comic objects retain the API's detail and metadata fields.
use crate::{Client, Result};
use anyhow::{bail, ensure, Context};
use futures_util::{stream, StreamExt};
use regex::Regex;
use serde::Serialize;
use serde_json::{json, Value};
use std::{collections::HashSet, sync::LazyLock};

/// Recognize clipboard numbers, JM codes in shared text, and album/chapter links.
pub fn extract_comic_id(text: &str) -> Option<u64> {
    static CODE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(concat!(
            r"(?i)(?:jm[\s:：]*|/(?:albums?|photos?)",
            r"(?:/|/?\?(?:[^\s#&]*&)*id=))",
            r"([0-9]{3,12})(?:[^0-9]|$)"
        ))
        .unwrap()
    });
    let text = text.trim();
    if (3..=12).contains(&text.len()) && text.bytes().all(|b| b.is_ascii_digit()) {
        return text.parse().ok().filter(|&id| id > 0);
    }
    CODE.captures(text)?[1].parse().ok().filter(|&id| id > 0)
}

/// Manual entry on the extract-code screen, not automatic clipboard detection.
/// Intentionally joins digit groups: a user can paste a separated code.
pub fn extract_digits(text: &str) -> Option<u64> {
    text.chars()
        .filter(char::is_ascii_digit)
        .collect::<String>()
        .parse()
        .ok()
        .filter(|&n| n > 0)
}

#[derive(Clone, Copy, Debug, Default)]
pub enum Order {
    #[default]
    Latest,
    MostViewed,
    MostImages,
    MostLiked,
    Oldest,
    Score,
    Comments,
}

impl Order {
    fn code(self) -> &'static str {
        match self {
            Self::Latest => "mr",
            Self::MostViewed => "mv",
            Self::MostImages => "mp",
            Self::MostLiked => "tf",
            Self::Oldest => "old",
            Self::Score => "tr",
            Self::Comments => "md",
        }
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub enum Period {
    #[default]
    All,
    Today,
    Week,
    Month,
}

impl Period {
    fn code(self) -> &'static str {
        match self {
            Self::All => "a",
            Self::Today => "t",
            Self::Week => "w",
            Self::Month => "m",
        }
    }
}

#[derive(Clone, Copy, Debug, Default)]
#[repr(u8)]
pub enum MainTag {
    #[default]
    Site = 0,
    Work = 1,
    Author = 2,
    Tag = 3,
    Actor = 4,
}

#[derive(Clone, Debug, Default)]
pub struct Filter {
    pub order: Order,
    /// Category date window. For /search the server ignores this legacy field;
    /// use year and month for search date filters.
    pub time: Period,
    /// The following fields only apply to /search.
    pub main_tag: MainTag,
    pub year: Option<u16>,
    pub month: Option<u8>,
}

impl Filter {
    fn category_order(&self) -> String {
        let code = self.order.code();
        match self.time {
            Period::All => code.into(),
            time => format!("{code}_{}", time.code()),
        }
    }
}

#[derive(Clone, Debug, Serialize)]
pub struct ComicPage {
    pub items: Vec<Value>,
    /// For bare array endpoints this is the current batch size, not a global count.
    pub total: u64,
    pub page: u32,
    pub next_page: Option<u32>,
}

pub enum SearchResult {
    Page(ComicPage),
    Redirect(u64),
}

fn number(v: &Value) -> Option<u64> {
    v.as_u64().or_else(|| v.as_str()?.parse().ok())
}

fn text(v: &Value) -> String {
    match v {
        Value::String(s) => s.trim().to_owned(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

pub(crate) fn normalize_card(card: &mut Value, include_category: bool, home: bool) {
    let Some(obj) = card.as_object_mut() else {
        return;
    };
    for (key, alias) in [
        ("id", "album_id"),
        ("name", "title"),
        ("author", "authors"),
        ("image", "cover"),
    ] {
        if obj.get(key).is_none_or(Value::is_null) {
            if let Some(value) = obj.get(alias).cloned() {
                obj.insert(key.into(), value);
            }
        }
    }
    for key in ["author", "tags", "actors", "works"] {
        let Some(field) = obj.get_mut(key) else {
            continue;
        };
        if field.is_string() {
            *field = Value::Array(vec![field.take()]);
        }
        if let Some(list) = field.as_array_mut() {
            let mut seen = HashSet::new();
            list.retain_mut(|v| {
                if let Value::String(name) = v {
                    if name.len() != name.trim().len() {
                        *name = name.trim().to_owned();
                    }
                    return !name.is_empty() && seen.insert(name.clone());
                }
                !v.is_null()
            });
        }
    }
    if home
        || (!include_category
            && obj
                .get("tags")
                .and_then(Value::as_array)
                .is_some_and(|v| !v.is_empty()))
    {
        return;
    }
    for field in ["category", "category_sub"] {
        let Some(category) = obj.get(field) else {
            continue;
        };
        let title = text(&category["title"]);
        if title.is_empty() {
            continue;
        }
        let tags = obj.entry("tags").or_insert_with(|| json!([]));
        if tags.is_null() {
            *tags = json!([]);
        }
        if let Value::Array(tags) = tags {
            if !tags.iter().any(|tag| tag.as_str() == Some(title.as_str())) {
                tags.push(title.into());
            }
        }
    }
}

#[derive(Clone, Copy)]
enum Listing {
    Search,
    HomeCategory,
    HomeSerial,
    Weekly,
    Latest,
    Serialization,
    Random,
    Promote,
}

impl ComicPage {
    fn parse(mut value: Value, page: u32, kind: Listing) -> Result<Self> {
        let (key, size) = match kind {
            Listing::Search | Listing::HomeCategory => ("content", 80),
            Listing::Weekly => ("list", 20),
            Listing::Latest => ("", 80),
            Listing::Serialization | Listing::HomeSerial => ("list", 40),
            Listing::Random => ("", u64::MAX),
            Listing::Promote => ("list", 27),
        };
        if !value["error"].is_null() {
            bail!("catalog: {}", value["error"]);
        }
        let bare = value.is_array();
        let list = if bare {
            &mut value
        } else if value[key].is_null()
            && matches!(
                kind,
                Listing::Search | Listing::Weekly | Listing::HomeCategory
            )
            && number(&value["total"]) == Some(0)
        {
            return Ok(Self {
                items: Vec::new(),
                total: 0,
                page,
                next_page: None,
            });
        } else {
            value.get_mut(key).context("missing comic list")?
        };
        let mut items = std::mem::take(list.as_array_mut().context("missing comic list")?);
        let total = if bare {
            items.len() as u64
        } else {
            number(&value["total"]).context("invalid comic total")?
        };
        let more = if bare {
            total >= size
        } else {
            u64::from(page) * size < total
        };
        for card in &mut items {
            ensure!(card.is_object(), "invalid comic card");
            let home = matches!(
                kind,
                Listing::HomeCategory | Listing::HomeSerial | Listing::Latest | Listing::Random
            );
            normalize_card(card, matches!(kind, Listing::Weekly), home);
        }
        // An explicit total may span a transient empty server page. The
        // catalogue cursor advances across holes and detects repeated pages.
        let next_page = more.then(|| page.checked_add(1)).flatten();
        Ok(Self {
            items,
            total,
            page,
            next_page,
        })
    }

    /// Filter only metadata already known. Preserve server pagination across locally empty pages.
    pub fn exclude_tags(&mut self, excluded: &[String]) {
        exclude_tags(&mut self.items, excluded)
    }
}

/// Apply the same metadata filter to home, history or favorites without fetching details.
pub fn exclude_tags(items: &mut Vec<Value>, excluded: &[String]) {
    let tags: HashSet<_> = excluded
        .iter()
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
        .collect();
    if tags.is_empty() {
        return;
    }
    items.retain(|comic| {
        !["tags", "actors", "works"].iter().any(|&key| {
            let blocked = |v: &Value| tags.contains(&text(v).to_lowercase());
            match &comic[key] {
                Value::Array(values) => values.iter().any(blocked),
                value => blocked(value),
            }
        })
    });
}

fn display_count(value: &Value) -> u64 {
    if let Some(n) = number(value) {
        return n;
    }
    let raw = text(value).replace(',', "");
    let (number, scale) = match raw.as_bytes().last() {
        Some(b'K' | b'k') => (&raw[..raw.len() - 1], 1_000.0),
        Some(b'M' | b'm') => (&raw[..raw.len() - 1], 1_000_000.0),
        _ => (raw.as_str(), 1.0),
    };
    (number.trim().parse::<f64>().unwrap_or(0.0) * scale) as u64
}

fn parse_hot_tags(value: Value) -> Result<Vec<String>> {
    let list = value
        .as_array()
        .or_else(|| value["list"].as_array())
        .context("missing hot tags")?;
    list.iter()
        .map(|v| {
            let tag = text(v);
            ensure!(!tag.is_empty(), "invalid hot tag");
            Ok(tag)
        })
        .collect()
}

fn detail(mut value: Value, id: u64) -> Result<Value> {
    ensure!(
        number(&value["id"]).is_some(),
        "album {id} unavailable: {}",
        value["error"]
    );
    normalize_card(&mut value, false, true);
    value["read_count"] = display_count(&value["total_views"]).into();
    value["like_count"] = display_count(&value["likes"]).into();
    if let Some(related) = value.get_mut("related_list").and_then(Value::as_array_mut) {
        for card in related {
            normalize_card(card, false, false);
        }
    }
    if value["series"].is_null() || value["series"].as_array().is_some_and(Vec::is_empty) {
        value["series"] = json!([{"id": value["id"], "name": value["name"], "sort": 1}]);
    }
    value["series"]
        .as_array_mut()
        .context("invalid album series")?
        .sort_by_key(|v| number(&v["sort"]));
    Ok(value)
}

impl Client {
    /// Resolve a chapter ID to its parent at most once, as in the Python source.
    pub async fn album(&self, id: u64) -> Result<Value> {
        let value = self.get("/album", &[("id", id.to_string())]).await?;
        if let Some(parent) = number(&value["series_id"]).filter(|&n| n != 0 && n != id) {
            return detail(
                self.get("/album", &[("id", parent.to_string())]).await?,
                parent,
            );
        }
        detail(value, id)
    }

    pub async fn toggle_like(&self, id: u64) -> Result<Value> {
        let value = self.post("/like", &[("id", id.to_string())]).await?;
        ensure!(
            text(&value["status"]).eq_ignore_ascii_case("success"),
            "like: {}",
            value["msg"]
        );
        Ok(value)
    }

    pub async fn hot_tags(&self) -> Result<Vec<String>> {
        parse_hot_tags(self.get("/hot_tags", &[]).await?)
    }

    /// Expose redirects before resolving them so a reader can navigate without a second detail request.
    pub async fn search_result(
        &self,
        query: &str,
        page: u32,
        filter: &Filter,
    ) -> Result<SearchResult> {
        ensure!(page > 0, "pages start at 1");
        let mut params = vec![
            ("search_query", query.into()),
            ("page", page.to_string()),
            ("main_tag", (filter.main_tag as u8).to_string()),
            ("o", filter.order.code().into()),
            ("t", filter.time.code().into()),
        ];
        if let Some(year) = filter.year {
            params.push(("y", year.to_string()));
        }
        if let Some(month) = filter.month {
            ensure!((1..=12).contains(&month), "invalid month");
            params.push(("m", month.to_string()));
        }
        let value = self.get("/search", &params).await?;
        if let Some(id) = number(&value["redirect_aid"]).filter(|&n| n > 0) {
            return Ok(SearchResult::Redirect(id));
        }
        ComicPage::parse(value, page, Listing::Search).map(SearchResult::Page)
    }

    pub async fn search(&self, query: &str, page: u32, filter: &Filter) -> Result<ComicPage> {
        match self.search_result(query, page, filter).await? {
            SearchResult::Page(result) => Ok(result),
            SearchResult::Redirect(id) => Ok(ComicPage {
                items: if page == 1 {
                    vec![self.album(id).await?]
                } else {
                    Vec::new()
                },
                page,
                total: 1,
                next_page: None,
            }),
        }
    }

    pub async fn categories(&self) -> Result<Value> {
        let mut value = self.get("/categories", &[]).await?;
        for item in value
            .get_mut("categories")
            .and_then(Value::as_array_mut)
            .context("missing categories")?
        {
            if number(&item["id"]) == Some(0) && text(&item["slug"]).is_empty() {
                item["slug"] = json!("0");
            }
            ensure!(!text(&item["slug"]).is_empty(), "empty category slug");
            for sub in item["sub_categories"].as_array().into_iter().flatten() {
                ensure!(!text(&sub["slug"]).is_empty(), "empty subcategory slug");
            }
        }
        Ok(value)
    }

    /// Pass an entry from categories()["categories"] to route search-backed categories automatically.
    pub async fn category_page(
        &self,
        entry: &Value,
        sub: Option<&str>,
        page: u32,
        filter: &Filter,
    ) -> Result<ComicPage> {
        let slug = text(&entry["slug"]);
        if entry["type"] == "search" {
            self.search(&slug, page, filter).await
        } else {
            self.category(&slug, sub, page, filter).await
        }
    }

    pub async fn category(
        &self,
        slug: &str,
        sub: Option<&str>,
        page: u32,
        filter: &Filter,
    ) -> Result<ComicPage> {
        ensure!(
            page > 0 && !slug.trim().is_empty(),
            "invalid category or page"
        );
        let category = match sub {
            Some(s) if slug != "0" && !s.is_empty() => format!("{slug}_{s}"),
            _ => slug.into(),
        };
        self.category_listing(&category, page, filter, Listing::Search)
            .await
    }

    async fn category_listing(
        &self,
        slug: &str,
        page: u32,
        filter: &Filter,
        listing: Listing,
    ) -> Result<ComicPage> {
        let value = self
            .get(
                "/categories/filter",
                &[
                    ("page", page.to_string()),
                    ("order", String::new()),
                    ("c", slug.into()),
                    ("o", filter.category_order()),
                ],
            )
            .await?;
        ComicPage::parse(value, page, listing)
    }

    pub async fn week(&self) -> Result<Value> {
        let mut value = self.get("/week", &[]).await?;
        ensure!(value["categories"].is_array(), "missing week categories");
        value
            .get_mut("type")
            .and_then(Value::as_array_mut)
            .context("missing week types")?
            .retain(|v| !text(&v["id"]).is_empty() && !text(&v["title"]).is_empty());
        Ok(value)
    }

    pub async fn weekly(&self, issue: &str, kind: &str, page: u32) -> Result<ComicPage> {
        ensure!(
            page > 0 && !kind.trim().is_empty(),
            "invalid week type or page"
        );
        let value = self
            .get(
                "/week/filter",
                &[
                    ("id", issue.into()),
                    ("type", kind.into()),
                    ("page", page.to_string()),
                ],
            )
            .await?;
        ComicPage::parse(value, page, Listing::Weekly)
    }

    pub async fn latest(&self, page: u32) -> Result<ComicPage> {
        ensure!(page > 0, "pages start at 1");
        let value = self
            .get("/latest", &[("page", (page - 1).to_string())])
            .await?;
        ComicPage::parse(value, page, Listing::Latest)
    }

    pub async fn serialization(&self, page: u32) -> Result<ComicPage> {
        self.serialization_by("0", "all", page).await
    }

    /// "0" = finished, "1" through "7" = Monday through Sunday.
    pub async fn serialization_by(&self, date: &str, kind: &str, page: u32) -> Result<ComicPage> {
        self.serial_listing(date, kind, page, Listing::Serialization)
            .await
    }

    async fn serial_listing(
        &self,
        date: &str,
        kind: &str,
        page: u32,
        listing: Listing,
    ) -> Result<ComicPage> {
        ensure!(page > 0, "pages start at 1");
        ensure!(
            matches!(date.as_bytes(), [b'0'..=b'7']),
            "invalid serialization date"
        );
        ensure!(
            matches!(kind, "all" | "manga" | "hanman"),
            "invalid serialization type"
        );
        let mut value = self
            .get(
                "/serialization",
                &[
                    ("page", page.to_string()),
                    ("date", date.into()),
                    ("type", kind.into()),
                ],
            )
            .await?;
        if matches!(value["error"].as_str(), Some("沒有資料" | "没有资料")) {
            value = json!([]);
        }
        ComicPage::parse(value, page, listing)
    }

    pub async fn random(&self) -> Result<ComicPage> {
        ComicPage::parse(
            self.get("/random_recommend", &[]).await?,
            1,
            Listing::Random,
        )
    }
}

#[derive(Debug, Serialize)]
pub struct HomeSection {
    pub id: String,
    pub title: String,
    pub slug: String,
    pub kind: String,
    pub filter_value: String,
    pub items: Vec<Value>,
    pub error: Option<String>,
}

fn promotions(mut value: Value) -> Result<Vec<HomeSection>> {
    let mut sections = Vec::new();
    for row in value.as_array_mut().context("missing promote sections")? {
        let mut items = std::mem::take(
            row.get_mut("content")
                .and_then(Value::as_array_mut)
                .context("missing promote content")?,
        );
        items.retain_mut(|card| {
            normalize_card(card, false, true);
            number(&card["id"]).is_some() && !text(&card["name"]).is_empty()
        });
        if items.is_empty() {
            continue;
        }
        let mut title = text(&row["title"]);
        if title.is_empty() {
            title = "首页推荐".into();
        }
        let id = text(&row["id"]);
        sections.push(HomeSection {
            id: format!("promote_{}", if id.is_empty() { &title } else { &id }),
            title,
            slug: text(&row["slug"]),
            kind: text(&row["type"]),
            filter_value: text(&row["filter_val"]),
            items,
            error: None,
        });
    }
    Ok(sections)
}

enum Feed {
    Promote,
    Latest,
    Random,
    Serial,
    Category(&'static str),
    Ranked(Order, Period),
}

const FEEDS: &[(&str, &str, Feed)] = &[
    ("promote", "首页推荐", Feed::Promote),
    ("builtin_latest", "最新上架", Feed::Latest),
    (
        "builtin_week_hot",
        "本周热门",
        Feed::Ranked(Order::MostViewed, Period::Week),
    ),
    (
        "builtin_month_hot",
        "本月热门",
        Feed::Ranked(Order::MostViewed, Period::Month),
    ),
    (
        "builtin_most_liked",
        "最多喜欢",
        Feed::Ranked(Order::MostLiked, Period::All),
    ),
    ("builtin_random", "随机推荐", Feed::Random),
    ("builtin_serialization", "连载系列", Feed::Serial),
    ("builtin_doujin", "同人", Feed::Category("doujin")),
    ("builtin_single", "单本", Feed::Category("single")),
    ("builtin_short", "短篇", Feed::Category("short")),
    ("builtin_korean", "韩漫", Feed::Category("hanman")),
    ("builtin_american", "美漫", Feed::Category("meiman")),
    (
        "builtin_cosplay",
        "Cosplay",
        Feed::Category("doujin_cosplay"),
    ),
    ("builtin_3d", "3D", Feed::Category("3D")),
    (
        "builtin_most_images",
        "图片最多",
        Feed::Ranked(Order::MostImages, Period::All),
    ),
];

impl Client {
    pub async fn promote(&self) -> Result<Vec<HomeSection>> {
        promotions(self.get("/promote", &[]).await?)
    }

    pub async fn promote_list(&self, section: &HomeSection, page: u32) -> Result<ComicPage> {
        ensure!(page > 0, "pages start at 1");
        match section.kind.as_str() {
            "category_id" => {
                self.category(&section.slug, None, page, &Filter::default())
                    .await
            }
            "not_in_category_id" => self.search(&section.title, page, &Filter::default()).await,
            "promote" => {
                let id = section
                    .id
                    .strip_prefix("promote_")
                    .context("invalid promote section")?;
                let value = self
                    .get(
                        "/promote_list",
                        &[("id", id.into()), ("page", page.to_string())],
                    )
                    .await?;
                ComicPage::parse(value, page, Listing::Promote)
            }
            "builtin" => {
                let (_, _, feed) = FEEDS
                    .iter()
                    .find(|(id, _, _)| *id == section.id)
                    .context("unknown built-in section")?;
                self.feed_page(feed, page).await
            }
            _ => bail!("unknown promote type {}", section.kind),
        }
    }

    async fn feed_page(&self, feed: &Feed, page: u32) -> Result<ComicPage> {
        match feed {
            Feed::Promote => bail!("promotion group has no single page"),
            Feed::Latest => self.latest(page).await,
            Feed::Random => self.random().await,
            Feed::Serial => {
                self.serial_listing("0", "all", page, Listing::HomeSerial)
                    .await
            }
            Feed::Ranked(order, time) => {
                self.category_listing(
                    "0",
                    page,
                    &Filter {
                        order: *order,
                        time: *time,
                        ..Default::default()
                    },
                    Listing::HomeCategory,
                )
                .await
            }
            Feed::Category(slug) => {
                self.category_listing(slug, page, &Filter::default(), Listing::HomeCategory)
                    .await
            }
        }
    }

    pub fn home_catalog() -> impl Iterator<Item = (&'static str, &'static str)> {
        FEEDS.iter().map(|&(id, title, _)| (id, title))
    }

    pub async fn home_feed(&self, id: &str) -> Result<Vec<HomeSection>> {
        let &(key, title, ref feed) = FEEDS
            .iter()
            .find(|(key, _, _)| *key == id)
            .context("unknown homepage feed")?;
        if matches!(feed, Feed::Promote) {
            let rows = self.promote().await?;
            ensure!(!rows.is_empty(), "首页推荐为空");
            return Ok(rows);
        }
        Ok(vec![HomeSection {
            id: key.into(),
            title: title.into(),
            slug: key.into(),
            kind: "builtin".into(),
            filter_value: String::new(),
            items: self.feed_page(feed, 1).await?.items,
            error: None,
        }])
    }

    /// Preserve JMNext's configured order and expose failures next to successful sections.
    pub async fn home(&self) -> Result<Vec<HomeSection>> {
        let mut results = stream::iter((0..FEEDS.len()).map(|index| async move {
            let (id, title, _) = &FEEDS[index];
            let sections = self.home_feed(id).await.unwrap_or_else(|error| {
                vec![HomeSection {
                    id: (*id).into(),
                    title: (*title).into(),
                    slug: (*id).into(),
                    kind: "builtin".into(),
                    filter_value: String::new(),
                    items: Vec::new(),
                    error: Some(error.to_string()),
                }]
            });
            (index, sections)
        }))
        .buffer_unordered(5)
        .collect::<Vec<_>>()
        .await;
        results.sort_unstable_by_key(|(index, _)| *index);
        let sections: Vec<_> = results.into_iter().flat_map(|(_, group)| group).collect();
        if sections.iter().all(|s| s.error.is_some()) {
            bail!(
                "home: {}",
                sections
                    .first()
                    .and_then(|s| s.error.as_deref())
                    .unwrap_or("empty response")
            );
        }
        Ok(sections)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clipboard() {
        assert_eq!(extract_comic_id("作品 JM： 123456。"), Some(123456));
        assert_eq!(extract_comic_id("https://host/photo/4567?x=2"), Some(4567));
        assert_eq!(
            extract_comic_id("https://host/album/?lang=zh&id=1234"),
            Some(1234)
        );
        assert_eq!(extract_comic_id("https://host/photos/54321/"), Some(54321));
        assert_eq!(extract_comic_id("https://host/profile?id=1234"), None);
        assert_eq!(extract_digits("1 · 2 · 3"), Some(123));
        assert_eq!(extract_comic_id(" 123 "), Some(123));
        assert_eq!(extract_comic_id("123 pages"), None);
        assert_eq!(extract_comic_id("JM1234567891234"), None);
    }

    #[test]
    fn category_order_and_local_filter() {
        let filter = Filter {
            order: Order::MostViewed,
            time: Period::Week,
            ..Default::default()
        };
        assert_eq!(filter.category_order(), "mv_w");
        let mut page = ComicPage::parse(json!({"total":"81", "content":[
            {"id":1, "actors":["ABC"]}, {"id":2,"works":["xyz"]}, {"id":3,"category":{"title":"abc"}}, {"id":4}
        ]}), 1, Listing::Search).unwrap();
        page.exclude_tags(&[" abc ".into(), "XYZ".into()]);
        assert_eq!(page.items, vec![json!({"id":4})]);
        assert_eq!(page.next_page, Some(2));
        assert_eq!(page.total, 81);
    }

    #[test]
    fn single_and_multiple_chapters() {
        let single = detail(json!({"id":"23","name":"Book","series":[]}), 23).unwrap();
        assert_eq!(single["series"][0]["id"], "23");
        let many = detail(json!({"id":23, "series":[{"sort":"10"},{"sort":"2"}]}), 23).unwrap();
        assert_eq!(many["series"][0]["sort"], "2");
        assert!(detail(json!([]), 23).is_err());
    }

    #[test]
    fn promote_cards() {
        let sections = promotions(json!([{"id":4,"content":[{},{"album_id":5, "title":"Book", "author":"A", "cover":"url"}]}])).unwrap();
        assert_eq!(sections[0].id, "promote_4");
        assert_eq!(sections[0].items.len(), 1);
        assert_eq!(sections[0].items[0]["author"], json!(["A"]));
        assert_eq!(sections[0].items[0]["image"], "url");
    }

    #[test]
    fn tags_depend_on_their_source() {
        let card = json!({"id":1, "tags":[" x ", "", "x"],"category":{"title":"A"},"category_sub":{"title":"A"}});
        let week =
            ComicPage::parse(json!({"list":[card],"total":"21"}), 1, Listing::Weekly).unwrap();
        assert_eq!(week.next_page, Some(2));
        assert_eq!(week.items[0]["tags"], json!(["x", "A"]));
        let raw = json!({"total":2,"content":[card, {"tags":null,"category":{"title":"B"}}]});
        let normal = ComicPage::parse(raw.clone(), 1, Listing::Search).unwrap();
        assert_eq!(normal.items[0]["tags"], json!(["x"]));
        assert_eq!(normal.items[1]["tags"], json!(["B"]));
        let home = ComicPage::parse(raw, 1, Listing::HomeCategory).unwrap();
        assert!(home.items[1]["tags"].is_null());
        let empty = ComicPage::parse(json!({"total":0}), 1, Listing::Search).unwrap();
        assert!(empty.items.is_empty());
    }
    #[test]
    fn detail_counts_and_hot_tags() {
        let album = detail(json!({"id":1,"likes":"1.5K","total_views":"2.3M"}), 1).unwrap();
        assert_eq!(album["read_count"], 2_300_000);
        assert_eq!(album["like_count"], 1500);
        assert_eq!(album["likes"], "1.5K");
        assert_eq!(parse_hot_tags(json!(["ABC"])).unwrap(), vec!["ABC"]);
        assert_eq!(
            parse_hot_tags(json!({"list":["ABC",123]})).unwrap(),
            vec!["ABC", "123"]
        );
        assert!(parse_hot_tags(json!({"error":"failed"})).is_err());
    }
}
