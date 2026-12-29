//! Normalize wire values once, before they cross into Compose.
//! Kotlin field names are kept by :core:model's consumer R8 configuration.
use anyhow::{ensure, Context, Result};
use jm_source::{
    account::AccountPage,
    browse::{ComicPage, HomeSection},
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashSet};

pub fn text(value: &Value) -> String {
    match value {
        Value::String(s) => s.trim().to_owned(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn strings(value: &Value) -> Vec<String> {
    match value {
        Value::Array(xs) => xs.iter().map(text).filter(|s| !s.is_empty()).collect(),
        Value::String(s) if !s.trim().is_empty() => vec![s.trim().to_owned()],
        _ => vec![],
    }
}

fn int(value: &Value) -> i32 {
    value
        .as_i64()
        .or_else(|| value.as_str()?.trim().parse().ok())
        .unwrap_or(0)
        .clamp(0, i32::MAX as i64) as i32
}

fn flag(value: &Value) -> bool {
    value.as_bool().unwrap_or_else(|| {
        matches!(
            text(value).to_ascii_lowercase().as_str(),
            "1" | "yes" | "true"
        )
    })
}

fn optional(value: &Value) -> Option<String> {
    let s = text(value);
    (!s.is_empty()).then_some(s)
}

#[derive(Serialize, Deserialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct Chapter {
    pub id: i32,
    pub name: String,
    pub sort_order: i32,
}

#[derive(Serialize, Deserialize, Clone)]
#[serde(rename_all = "camelCase")]
pub struct Comic {
    pub id: i32,
    #[serde(default)]
    pub history_id: i32,
    pub name: String,
    pub author_list: Vec<String>,
    description: String,
    read_count: i32,
    like_count: i32,
    comment_count: i32,
    pub tag_list: Vec<String>,
    pub role_list: Vec<String>,
    pub work_list: Vec<String>,
    is_like: bool,
    pub(crate) is_collect: bool,
    pub comic_chapter_list: Vec<Chapter>,
    series_id: String,
    price: i32,
    is_buy: bool,
    tags_complete: bool,
    cover_url: Option<String>,
    category_id: Option<String>,
    category_name: Option<String>,
    sub_category_id: Option<String>,
    sub_category_name: Option<String>,
    updated_at: Option<i32>,
}

impl Comic {
    pub fn contains_chapter(&self, id: u64) -> bool {
        self.id as u64 == id || self.comic_chapter_list.iter().any(|c| c.id as u64 == id)
    }

    pub fn parse(v: &Value, detail: bool) -> Result<Self> {
        let id = int(&v["id"]);
        ensure!(id > 0, "作品编号无效");
        let mut chapters = vec![];
        if detail {
            for (index, row) in v["series"]
                .as_array()
                .context("缺少章节")?
                .iter()
                .enumerate()
            {
                let chapter_id = int(&row["id"]);
                ensure!(chapter_id > 0, "无效章节编号");
                let sort = int(&row["sort"]);
                chapters.push(Chapter {
                    id: chapter_id,
                    name: text(&row["name"]),
                    sort_order: if sort > 0 { sort } else { index as i32 + 1 },
                });
            }
        }
        let category = &v["category"];
        let sub = &v["category_sub"];
        Ok(Self {
            id,
            history_id: match int(&v["series_id"]) {
                0 => id,
                parent => parent,
            },
            name: text(&v["name"]),
            author_list: strings(&v["author"]),
            description: text(&v["description"]),
            read_count: int(&v["read_count"]),
            like_count: int(&v["like_count"]),
            comment_count: int(&v["comment_total"]),
            tag_list: strings(&v["tags"]),
            role_list: strings(&v["actors"]),
            work_list: strings(&v["works"]),
            is_like: flag(&v["liked"]),
            is_collect: flag(&v["is_favorite"]),
            comic_chapter_list: chapters,
            series_id: text(&v["series_id"]),
            price: int(&v["price"]),
            is_buy: flag(&v["purchased"]),
            tags_complete: detail,
            cover_url: optional(&v["image"]),
            category_id: optional(&category["id"]),
            category_name: optional(&category["title"]),
            sub_category_id: optional(&sub["id"]),
            sub_category_name: optional(&sub["title"]),
            updated_at: Some(int(&v["update_at"])).filter(|n| *n > 0),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Images<'a> {
    photo_id: u64,
    scramble_id: u64,
    speed: &'static str,
    list: Vec<&'a str>,
    strips: Vec<u32>,
}

impl<'a> From<&'a jm_source::images::ChapterImages> for Images<'a> {
    fn from(meta: &'a jm_source::images::ChapterImages) -> Self {
        let (list, strips) = meta
            .pages
            .iter()
            .map(|p| (p.url.as_str(), p.strips))
            .unzip();
        Self {
            photo_id: meta.photo_id,
            scramble_id: meta.scramble_id,
            speed: "0",
            list,
            strips,
        }
    }
}

pub fn cards(items: &[Value]) -> Result<Vec<Comic>> {
    let mut seen = HashSet::new();
    let mut comics = Vec::with_capacity(items.len());
    for item in items {
        let comic = Comic::parse(item, false)?;
        if seen.insert(comic.id) {
            comics.push(comic);
        }
    }
    Ok(comics)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Page<T> {
    pub list: Vec<T>,
    pub total: u64,
    pub next_page: Option<u32>,
    pub redirect_comic_id: Option<u64>,
    pub folder_list: Option<BTreeMap<String, String>>,
}

impl<T> Page<T> {
    pub fn new(list: Vec<T>, total: u64, next_page: Option<u32>) -> Self {
        Self {
            list,
            total,
            next_page,
            redirect_comic_id: None,
            folder_list: None,
        }
    }
}

pub fn page(p: ComicPage) -> Result<Page<Comic>> {
    Ok(Page::new(cards(&p.items)?, p.total, p.next_page))
}

pub fn redirect(id: u64) -> Page<Comic> {
    Page {
        redirect_comic_id: Some(id),
        ..Page::new(Vec::new(), 1, None)
    }
}

pub fn history(p: AccountPage) -> Result<Page<Comic>> {
    let list = cards(&p.items)?;
    let next = (!list.is_empty()).then_some(p.page + 1);
    Ok(Page::new(list, p.total, next))
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Shelf {
    pub id: String,
    title: String,
    slug: String,
    #[serde(rename = "type")]
    kind: String,
    filter_value: String,
    pub list: Vec<Comic>,
    error_message: Option<String>,
    #[serde(default)]
    pending: bool,
}

impl Shelf {
    pub fn pending(key: &str, title: &str) -> Self {
        Self {
            id: key.into(),
            title: title.into(),
            slug: key.into(),
            kind: "builtin".into(),
            filter_value: String::new(),
            list: vec![],
            error_message: None,
            pending: true,
        }
    }
}

pub fn home(sections: Vec<HomeSection>) -> Result<Vec<Shelf>> {
    let mut ids = HashSet::new();
    sections
        .into_iter()
        .filter(|s| ids.insert(s.id.clone()))
        .map(|s| {
            Ok(Shelf {
                id: s.id,
                title: s.title,
                slug: s.slug,
                kind: s.kind,
                filter_value: s.filter_value,
                list: cards(&s.items)?,
                error_message: s.error,
                pending: false,
            })
        })
        .collect()
}

pub fn preview(sections: &[Shelf]) -> Result<Vec<u8>> {
    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct Preview<'a> {
        id: &'a str,
        title: &'a str,
        slug: &'a str,
        #[serde(rename = "type")]
        kind: &'a str,
        filter_value: &'a str,
        list: &'a [Comic],
    }
    let rows = sections
        .iter()
        .map(|s| Preview {
            id: &s.id,
            title: &s.title,
            slug: &s.slug,
            kind: &s.kind,
            filter_value: &s.filter_value,
            list: &s.list[..s.list.len().min(18)],
        })
        .collect::<Vec<_>>();
    Ok(serde_json::to_vec(&rows)?)
}

pub fn categories(v: Value) -> Result<Vec<Value>> {
    v["categories"].as_array().context("分类目录为空")?.iter().map(|r|{
        let subs:Vec<_>=r["sub_categories"].as_array().into_iter().flatten().map(|sub|{
            json!({"id":text(&sub["CID"]),"slug":text(&sub["slug"]),"name":text(&sub["name"]),"children":[],"search":false})
        }).collect();
        Ok(json!({"id":text(&r["id"]),"slug":text(&r["slug"]),"name":text(&r["name"]),
            "search":r["type"]=="search","children":subs}))
    }).collect()
}

pub fn week(v: Value) -> Result<Value> {
    let mut categories = vec![];
    let mut types = vec![];
    let mut titles = BTreeMap::new();
    for c in v["categories"].as_array().context("缺少周刊")? {
        let id = text(&c["id"]);
        categories.push([id.clone(), text(&c["time"])]);
        titles.insert(id, text(&c["title"]));
    }
    for t in v["type"].as_array().context("缺少周刊类型")? {
        types.push([text(&t["id"]), text(&t["title"])]);
    }
    Ok(json!({"issues":categories,"types":types,"titles":titles}))
}

pub fn user(v: &Value) -> Value {
    json!({"id":int(&v["uid"]),"username":text(&v["username"]),"password":"",
        "avatar":text(&v["avatar"]),"level":int(&v["level"]),"levelName":text(&v["level_name"]),
        "currentLevelExp":int(&v["exp"]),"nextLevelExp":int(&v["nextLevelExp"]),
        "currentCollectCount":int(&v["album_favorites"]),"maxCollectCount":int(&v["album_favorites_max"]),
        "jCoin":int(&v["coin"]),"email":optional(&v["email"]),
        "expPercent":v["expPercent"].as_f64().or_else(|| text(&v["expPercent"]).parse::<f64>().ok())})
}

fn comment_day(raw: &str) -> Option<String> {
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    let (left, right) = raw.split_once(',')?;
    let (month, day) = left.split_once(' ')?;
    let month = MONTHS.iter().position(|s| *s == month)? + 1;
    let day = day.trim().parse::<u32>().ok()?;
    let year = right.trim_start().get(..4)?.parse::<u32>().ok()?;
    (1..=31)
        .contains(&day)
        .then(|| format!("{year:04}-{month:02}-{day:02}"))
}

fn comment(v: &Value) -> Value {
    let posted = text(&v["addtime"]);
    let name = text(&v["nickname"]);
    let replies: Vec<_> = v["replys"]
        .as_array()
        .into_iter()
        .flatten()
        .map(comment)
        .collect();
    json!({"id":int(&v["CID"]),"userId":int(&v["UID"]),"comicId":int(&v["AID"]),
        "time":comment_day(&posted).as_deref().unwrap_or(&posted),"postedAt":posted,"updatedAt":text(&v["update_at"]),
        "content":text(&v["text"]),"likeCount":int(&v["likes"]).max(int(&v["vote_up"])),
        "username":optional(&v["username"]).unwrap_or_else(||name.clone()),"nickname":name,
        "avatar":text(&v["avatar"]),"parentId":int(&v["parent_CID"]),"spoiler":flag(&v["is_spoiler"]),
        "replyCommentList":replies,"sourceComicName":text(&v["name"]),
        "sourceChapterId":text(&v["BID"]),"sourceBlogId":text(&v["BID"]),"gender":optional(&v["gender"])})
}

pub fn comments(p: AccountPage) -> Page<Value> {
    let has_more = !p.items.is_empty()
        && if p.has_total {
            u64::from(p.page) * 10 < p.total
        } else {
            p.items.len() >= 10
        };
    Page::new(
        p.items.iter().map(comment).collect(),
        p.total,
        has_more.then_some(p.page + 1),
    )
}

pub fn block_form(v: Value) -> Result<Value> {
    let mut options = Vec::new();
    for item in v["tag_list"].as_array().context("屏蔽列表格式错误")? {
        let tag = optional(&item["tag"]).context("屏蔽选项缺少名称")?;
        let label = optional(&item["tag_label"]).unwrap_or_else(|| tag.clone());
        options.push(json!({"tag":tag,"label":label}));
    }
    let mut saved = Vec::new();
    for name in v["saved_tags"].as_array().context("已选标签格式错误")? {
        saved.push(
            name.as_str()
                .filter(|s| !s.is_empty())
                .context("已选标签缺少名称")?,
        );
    }
    Ok(json!({
        "editable":flag(&v["editable"]),"unlocked":flag(&v["unlocked"]),
        "lockReason":text(&v["lock_reason"]),"nextEditableAt":text(&v["next_editable_at"]),
        "confirmNextPreview":text(&v["confirm_next_preview"]),"saved":saved,"options":options
    }))
}

pub fn notifications(p: AccountPage) -> Vec<Value> {
    p.items.iter().map(|v| {
        let body=&v["content"];
        let content=if let Some(entries)=body.as_array(){
            entries.iter().map(|row| optional(&row["name"]).unwrap_or_else(||text(row)))
                .filter(|s|!s.is_empty()).collect::<Vec<_>>().join("、")
        } else { text(body) };
        let aid=[&v["aid"],&v["album_id"],&body[0]["aid"],&body[0]["album_id"]].into_iter().map(int).find(|id|*id>0);
        json!({"id":text(&v["id"]),"title":text(&v["title"]),"content":content,
            "time":optional(&v["date"]).unwrap_or_else(||text(&v["time"])),"read":flag(&v["read"]),"comicId":aid})
    }).collect()
}

fn day_key(date: &str, month: &str, position: usize) -> Option<u32> {
    let day = date.split([' ', 'T']).next()?.replace('/', "-");
    let number = match day.rsplit_once('-') {
        Some((ym, value)) if ym.len() >= 6 => {
            if ym != month {
                return None;
            }
            value
        }
        Some((m, value)) if m.len() <= 2 => {
            if m.parse::<u32>().ok()? != month.rsplit('-').next()?.parse::<u32>().ok()? {
                return None;
            }
            value
        }
        _ => day.as_str(),
    };
    // Older responses use a label instead of an ISO date.
    let key = number.parse::<u32>().unwrap_or(position as u32);
    (1..=31).contains(&key).then_some(key)
}

pub fn daily(v: Value, month: &str) -> Value {
    let mut days = BTreeMap::new();
    let mut record = vec![];
    let mut position = 0;
    for week in v["record"].as_array().into_iter().flatten() {
        let mut rows = vec![];
        for day in week.as_array().into_iter().flatten() {
            let date = text(&day["date"]);
            let signed = flag(&day["signed"]);
            let bonus = flag(&day["bonus"]);
            position += 1;
            if let Some(day) = day_key(&date, month, position) {
                days.insert(
                    day,
                    json!({"date":date,"isSign":signed,"hasExtraBonus":bonus}),
                );
            }
            rows.push(json!({"date":date,"signed":signed,"bonus":bonus}));
        }
        record.push(rows);
    }
    json!({"dailyId":int(&v["daily_id"]),"threeDaysCoin":int(&v["three_days_coin"]),
        "threeDaysExp":int(&v["three_days_exp"]),"sevenDaysCoin":int(&v["seven_days_coin"]),
        "sevenDaysExp":int(&v["seven_days_exp"]),"eventName":text(&v["event_name"]),
        "currentProgress":text(&v["currentProgress"]),"dateMap":days,"record":record,
        "backgroundPc":optional(&v["background_pc"]),"backgroundPhone":optional(&v["background_phone"])})
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sparse_calendars_do_not_shift_today_or_import_another_month() {
        let result = daily(
            json!({"record":[[
                {"date":"2026-11-30","signed":true},
                {"date":"2026-12-02","signed":true},
                {"date":"2026-12-04","bonus":true}
            ]]}),
            "2026-12",
        );
        assert_eq!(result["dateMap"]["2"]["isSign"], true);
        assert_eq!(result["dateMap"]["4"]["hasExtraBonus"], true);
        assert!(result["dateMap"]["1"].is_null());
        assert!(result["dateMap"]["30"].is_null());
        assert_eq!(
            comment_day("Dec 4, 2026 12:00").as_deref(),
            Some("2026-12-04")
        );
    }
}
