//! 会话、收藏、历史、评论和签到。页内条目保留服务端字段，避免丢掉扩展元数据。

use crate::{Client, Result};
use anyhow::{bail, ensure, Context};
use regex::Regex;
use serde::Serialize;
use serde_json::Value;
use std::{collections::BTreeMap, sync::LazyLock};

#[derive(Clone, Copy, Debug, Default)]
pub enum FavoriteOrder {
    #[default]
    Collected,
    Updated,
}

#[derive(Debug, Serialize)]
pub struct AccountPage {
    pub page: u32,
    /// 没有 total 的历史接口以本页数量为准。
    pub total: u64,
    /// Bare arrays and some list endpoints report no global total.
    #[serde(skip)]
    pub has_total: bool,
    pub items: Vec<Value>,
    /// 收藏列表的 FID → 名称；0 代表全部。
    pub folders: BTreeMap<String, String>,
}

#[derive(Debug, PartialEq, Eq, Serialize)]
pub enum CheckIn {
    Signed {
        coins: Option<u64>,
        exp: Option<u64>,
    },
    AlreadySigned,
}

fn number(v: &Value) -> Option<u64> {
    v.as_u64().or_else(|| v.as_str()?.parse().ok())
}

// 外层 code=200 不保证业务成功。
fn check(data: &Value) -> Result<()> {
    ensure!(data.is_object(), "账户响应不是对象");
    if let Some(error) = data["error"].as_str().filter(|s| !s.trim().is_empty()) {
        bail!("{error}");
    }
    let status = &data["status"];
    let success = status.is_null()
        || number(status) == Some(1)
        || status
            .as_str()
            .is_some_and(|s| s.eq_ignore_ascii_case("ok") || s.eq_ignore_ascii_case("success"));
    ensure!(
        success && (data["code"].is_null() || number(&data["code"]) == Some(200)),
        "{}",
        data["msg"].as_str().unwrap_or("账户操作失败")
    );
    Ok(())
}

fn receipt(data: Value) -> Result<Value> {
    check(&data)?;
    ensure!(!data["status"].is_null(), "操作未返回明确状态");
    Ok(data)
}

// 这些操作允许外层 code=200 且没有业务回执；删评、屏蔽等仍需明确 status。
fn action(data: Value) -> Result<()> {
    if data.is_null() || data == "" || data.as_array().is_some_and(Vec::is_empty) {
        return Ok(());
    }
    check(&data)
}

fn parse_page(mut data: Value, page: u32) -> Result<AccountPage> {
    // 历史、通知可能直接返回数组，追更使用 item 和 totalCnt。
    if let Value::Array(items) = data {
        return Ok(AccountPage {
            page,
            total: items.len() as u64,
            has_total: false,
            items,
            folders: BTreeMap::new(),
        });
    }
    check(&data)?;
    let total = number(&data["totalCnt"]).or_else(|| number(&data["total"]));
    let list = ["item", "list", "content"]
        .into_iter()
        .find(|key| data[*key].is_array());
    let items = match list {
        Some(key) => std::mem::take(data[key].as_array_mut().unwrap()),
        None if total == Some(0)
            && data["list"].is_null()
            && data["item"].is_null()
            && data["content"].is_null() =>
        {
            Vec::new()
        }
        _ => bail!("列表响应缺少有效的条目数组"),
    };
    let has_total = total.is_some();
    let total = total.unwrap_or(items.len() as u64);
    let mut folders = BTreeMap::new();
    if let Some(list) = data["folder_list"].as_array() {
        for item in list {
            let fid = &item["FID"];
            let key = match fid {
                Value::String(s) if !s.trim().is_empty() => s.clone(),
                Value::Number(n) => n.to_string(),
                _ => continue,
            };
            folders
                .entry(key)
                .or_insert_with(|| item["name"].as_str().unwrap_or_default().to_owned());
        }
    }
    Ok(AccountPage {
        page,
        total,
        has_total,
        items,
        folders,
    })
}

fn check_in_result(data: Value) -> Result<CheckIn> {
    static REWARD: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^Jcoin:\s*([0-9]+)\s+EXP:\s*([0-9]+)$").unwrap());
    let msg = data["msg"].as_str().unwrap_or_default().trim();
    if [
        "已签到",
        "已簽到",
        "已經簽到",
        "已经签到",
        "已完成打卡",
        "今日已完成",
        "已打卡",
    ]
    .iter()
    .any(|s| msg.contains(s))
    {
        return Ok(CheckIn::AlreadySigned);
    }
    check(&data)?;
    if let Some(parts) = REWARD.captures(msg) {
        return Ok(CheckIn::Signed {
            coins: Some(parts[1].parse()?),
            exp: Some(parts[2].parse()?),
        });
    }
    ensure!(
        matches!(
            msg,
            "签到成功"
                | "簽到成功"
                | "补签成功"
                | "補簽成功"
                | "補簽成功！獲得經驗"
                | "补签成功！获得经验"
        ) || (msg.is_empty() && data["status"] == "ok"),
        "无法确认签到成功：{msg}"
    );
    Ok(CheckIn::Signed {
        coins: None,
        exp: None,
    })
}

impl Client {
    /// 会话由 Client 持有；返回不含会话令牌的个人资料。
    pub async fn login(&self, username: &str, password: &str) -> Result<Value> {
        let data = self
            .post(
                "/login",
                &[("username", username.into()), ("password", password.into())],
            )
            .await?;
        self.profile(data)
    }

    fn profile(&self, mut data: Value) -> Result<Value> {
        let profile = data.as_object_mut().context("缺少个人资料")?;
        for key in ["s", "jwttoken", "password", "password_confirm"] {
            profile.remove(key);
        }
        add_avatar(&mut data, &|name| self.avatar_url(name));
        Ok(data)
    }

    pub async fn user_profile(&self, user_id: u64) -> Result<Value> {
        let data = self.get(&format!("/useredit/{user_id}"), &[]).await?;
        // Profile fields such as status are not an action receipt.
        if let Some(error) = data["error"].as_str().filter(|s| !s.trim().is_empty()) {
            bail!("{error}");
        }
        ensure!(
            ["username", "nickName", "email", "birthday", "aboutMe"]
                .iter()
                .any(|key| data.get(*key).is_some())
                && data["status"] != "fail",
            "资料读取失败：{}",
            data["msg"].as_str().unwrap_or("未返回用户资料")
        );
        self.profile(data)
    }

    /// 服务端写入只返回回执，读取最新资料失败不代表修改失败。
    pub async fn edit_user_profile(
        &self,
        user_id: u64,
        fields: &[(&str, String)],
    ) -> Result<Value> {
        ensure!(!fields.is_empty(), "需要提供待更新字段");
        action(self.post(&format!("/useredit/{user_id}"), fields).await?)?;
        self.user_profile(user_id)
            .await
            .context("已提交资料修改，重新读取失败")
    }

    pub async fn favorites(
        &self,
        page: u32,
        folder_id: u64,
        order: FavoriteOrder,
    ) -> Result<AccountPage> {
        ensure!(page > 0, "页码从 1 开始");
        let sort = match order {
            FavoriteOrder::Collected => "mr",
            FavoriteOrder::Updated => "mp",
        };
        let mut query = vec![("page", page.to_string()), ("o", sort.into())];
        if folder_id != 0 {
            query.push(("folder_id", folder_id.to_string()));
        }
        let mut result = parse_page(self.get("/favorite", &query).await?, page)?;
        for item in &mut result.items {
            crate::browse::normalize_card(item, false, false);
        }
        result.folders.insert("0".into(), "全部".into());
        Ok(result)
    }

    /// 返回切换后的实际状态，不能根据本地旧值猜测。
    pub async fn toggle_favorite(&self, album_id: u64) -> Result<bool> {
        let data = receipt(
            self.post("/favorite", &[("aid", album_id.to_string())])
                .await?,
        )?;
        match data["type"].as_str() {
            Some("add") => Ok(true),
            Some("remove") => Ok(false),
            _ => bail!("收藏状态不明确，请刷新详情"),
        }
    }

    /// 只有明确收到反向回执才纠正一次；超时或未知回执不重发。
    pub async fn set_favorite(&self, album_id: u64, wanted: bool) -> Result<()> {
        if self.toggle_favorite(album_id).await? != wanted {
            let restored = self
                .toggle_favorite(album_id)
                .await
                .context("收藏状态恢复失败，请刷新详情")?;
            ensure!(restored == wanted, "收藏状态发生冲突，请刷新详情");
        }
        Ok(())
    }

    async fn folder_action(
        &self,
        op: &str,
        id: u64,
        name: Option<&str>,
        album_id: Option<u64>,
    ) -> Result<Value> {
        let mut form = vec![("type", op.to_owned()), ("folder_id", id.to_string())];
        if let Some(name) = name {
            ensure!(!name.trim().is_empty(), "收藏夹名称不能为空");
            form.push(("folder_name", name.to_owned()));
        }
        if let Some(aid) = album_id {
            form.push(("aid", aid.to_string()));
        }
        receipt(self.post("/favorite_folder", &form).await?)
    }

    pub async fn create_folder(&self, name: &str) -> Result<Value> {
        self.folder_action("add", 0, Some(name), None).await
    }

    pub async fn rename_folder(&self, folder_id: u64, name: &str) -> Result<Value> {
        self.folder_action("edit", folder_id, Some(name), None)
            .await
    }

    pub async fn delete_folder(&self, folder_id: u64) -> Result<Value> {
        self.folder_action("del", folder_id, None, None).await
    }

    pub async fn move_to_folder(&self, album_id: u64, folder_id: u64) -> Result<Value> {
        self.folder_action("move", folder_id, None, Some(album_id))
            .await
    }

    pub async fn history(&self, page: u32) -> Result<AccountPage> {
        ensure!(page > 0, "页码从 1 开始");
        let mut result = parse_page(
            self.get("/watch_list", &[("page", page.to_string())])
                .await?,
            page,
        )?;
        for item in &mut result.items {
            crate::browse::normalize_card(item, true, false);
        }
        Ok(result)
    }

    pub async fn delete_history(&self, id: u64) -> Result<()> {
        action(self.post("/watch_list", &[("id", id.to_string())]).await?)
    }

    pub async fn comments(&self, album_id: u64, page: u32) -> Result<AccountPage> {
        self.forum("aid", album_id, page).await
    }

    pub async fn comment_history(&self, user_id: u64, page: u32) -> Result<AccountPage> {
        self.forum("uid", user_id, page).await
    }

    async fn forum(&self, key: &str, id: u64, page: u32) -> Result<AccountPage> {
        ensure!(page > 0, "页码从 1 开始");
        let data = self
            .get(
                "/forum",
                &[
                    (key, id.to_string()),
                    ("mode", "all".into()),
                    ("page", page.to_string()),
                ],
            )
            .await?;
        let mut result = parse_page(data, page)?;
        for item in &mut result.items {
            normalize_comment(item, &Value::Null, &|name| self.avatar_url(name))?;
        }
        Ok(result)
    }

    /// parent_id 为 None 时发表顶层评论，否则回复指定 CID。
    pub async fn post_comment(
        &self,
        album_id: u64,
        text: &str,
        parent_id: Option<u64>,
    ) -> Result<Value> {
        let data = self
            .post(
                "/comment",
                &[
                    ("aid", album_id.to_string()),
                    ("comment", text.to_owned()),
                    ("comment_id", parent_id.unwrap_or_default().to_string()),
                ],
            )
            .await?;
        receipt(data)
    }

    pub async fn like_comment(&self, comment_id: u64) -> Result<Value> {
        self.vote_comment(comment_id, true).await
    }

    pub async fn vote_comment(&self, comment_id: u64, up: bool) -> Result<Value> {
        let vote = if up { "up" } else { "down" };
        receipt(
            self.post(
                "/comment_vote",
                &[
                    ("comment_id", comment_id.to_string()),
                    ("vote_type", vote.into()),
                ],
            )
            .await?,
        )
    }

    pub async fn delete_comment(&self, comment_id: u64, album_id: Option<u64>) -> Result<()> {
        let mut fields = vec![("comment_id", comment_id.to_string())];
        if let Some(album_id) = album_id {
            fields.push(("aid", album_id.to_string()));
        }
        receipt(self.post("/comment_delete", &fields).await?)?;
        Ok(())
    }

    /// 支持字符串列表和带 updated_at 的标签对象。
    pub async fn favorite_tags(&self) -> Result<Vec<Value>> {
        let data = self.get("/tags_favorite", &[]).await?;
        let mut items = parse_page(data, 1)?.items;
        for item in &mut items {
            if item.is_string() {
                *item = serde_json::json!({"tag":item.take()});
            }
            if item.is_object() && item["tag"].is_null() {
                item["tag"] = item["name"].clone();
            }
        }
        items.retain(|v| v["tag"].as_str().is_some_and(|s| !s.trim().is_empty()));
        Ok(items)
    }

    pub async fn add_favorite_tags(&self, tags: &[&str]) -> Result<()> {
        self.update_favorite_tags("add", tags).await
    }

    pub async fn remove_favorite_tags(&self, tags: &[&str]) -> Result<()> {
        self.update_favorite_tags("remove", tags).await
    }

    async fn update_favorite_tags(&self, op: &str, tags: &[&str]) -> Result<()> {
        let list = tags
            .iter()
            .flat_map(|s| s.split(','))
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .collect::<Vec<_>>();
        ensure!(!list.is_empty(), "收藏标签不能为空");
        action(
            self.post(
                "/tags_favorite_update",
                &[("type", op.into()), ("tags", list.join(","))],
            )
            .await?,
        )
    }

    /// 获取账号级屏蔽设置，包括可编辑状态、上次操作和下次可编辑时间。
    pub async fn blocked_tags(&self) -> Result<Value> {
        let data = self.get("/tag_block", &[("action", "form".into())]).await?;
        check(&data)?;
        ensure!(
            data["saved_tags"].is_array()
                && data["tag_list"].is_array()
                && number(&data["level"]).is_some(),
            "屏蔽表单缺少标签或等级"
        );
        Ok(data)
    }

    /// 完整替换服务端已选标签；空数组明确清空，空白标签视为输入错误。
    pub async fn set_blocked_tags(&self, tags: &[&str]) -> Result<()> {
        ensure!(
            tags.iter().all(|s| !s.trim().is_empty()),
            "屏蔽标签不能为空白"
        );
        receipt(
            self.post_json("/tag_block", &serde_json::json!({"tags":tags}))
                .await?,
        )?;
        Ok(())
    }

    pub async fn notifications(&self) -> Result<AccountPage> {
        parse_page(self.get("/notifications", &[]).await?, 1)
    }

    pub async fn mark_notification(&self, id: &str, read: bool) -> Result<()> {
        ensure!(!id.trim().is_empty(), "通知 ID 不能为空");
        let data = self
            .post(
                "/notifications",
                &[("id", id.into()), ("read", u8::from(read).to_string())],
            )
            .await?;
        match data.as_str() {
            Some("改成未讀" | "改成未读") if !read => Ok(()),
            Some("改成已讀" | "改成已读") if read => Ok(()),
            _ => action(data),
        }
    }

    pub async fn unread_count(&self) -> Result<Value> {
        let counts = self.get("/notifications/unreadCount", &[]).await?;
        check(&counts)?;
        Ok(counts)
    }

    pub async fn tracked_albums(&self, page: u32) -> Result<AccountPage> {
        ensure!(page > 0, "页码从 1 开始");
        parse_page(
            self.post("/album_tracking", &[("page", page.to_string())])
                .await?,
            page,
        )
    }

    /// 服务端仅对系列作品返回可靠的追更状态，单本请以追更列表为准。
    pub async fn is_album_tracked(&self, album_id: u64) -> Result<bool> {
        self.get("/album_sertracking", &[("id", album_id.to_string())])
            .await?
            .as_bool()
            .context("追更状态不是布尔值")
    }

    pub async fn toggle_album_tracking(&self, album_id: u64) -> Result<()> {
        self.tracking_receipt(album_id).await.map(|_| ())
    }

    /// Only accept an explicit resulting state. A textual success receipt
    /// confirms submission, not whether tracking is now enabled.
    pub async fn tracking_receipt(&self, album_id: u64) -> Result<Option<bool>> {
        let data = self
            .post("/album_sertracking", &[("id", album_id.to_string())])
            .await?;
        if let Some(text) = data.as_str().filter(|s| !s.is_ascii()) {
            ensure!(
                !text.contains("失败")
                    && !text.contains("失敗")
                    && !text.to_lowercase().contains("failed"),
                "{text}"
            );
            return Ok(None);
        }
        if data.is_object() {
            check(&data)?;
            return Ok(data["tracked"]
                .as_bool()
                .or_else(|| data["is_tracked"].as_bool()));
        }
        action(data)?;
        Ok(None)
    }

    /// 保留原始分周 record，同时按 JMNext 的一基日序生成 date_map。
    pub async fn sign_in_data(&self, user_id: u64) -> Result<Value> {
        calendar(
            self.get("/daily", &[("user_id", user_id.to_string())])
                .await?,
        )
    }

    pub async fn sign_in(&self, user_id: u64, daily_id: u64) -> Result<CheckIn> {
        self.submit_check_in(user_id, daily_id, None).await
    }

    /// date 使用服务端日历 record 中的 YYYY-MM-DD。
    pub async fn makeup_sign_in(&self, user_id: u64, daily_id: u64, date: &str) -> Result<CheckIn> {
        validate_date(date)?;
        self.submit_check_in(user_id, daily_id, Some(date)).await
    }

    async fn submit_check_in(
        &self,
        user_id: u64,
        daily_id: u64,
        date: Option<&str>,
    ) -> Result<CheckIn> {
        let mut fields = vec![
            ("user_id", user_id.to_string()),
            ("daily_id", daily_id.to_string()),
        ];
        if let Some(date) = date {
            fields.push(("date", date.into()));
        }
        check_in_result(self.post("/daily_chk", &fields).await?)
    }

    /// 保留年份标题原文，直接传给 sign_in_months。
    pub async fn sign_in_years(&self, user_id: u64) -> Result<Vec<String>> {
        let data = self
            .get("/daily_list", &[("user_id", user_id.to_string())])
            .await?;
        parse_page(data, 1)?
            .items
            .into_iter()
            .map(|item| {
                item["title"]
                    .as_str()
                    .filter(|s| !s.trim().is_empty())
                    .map(str::to_owned)
                    .context("缺少签到年份标题")
            })
            .collect()
    }

    pub async fn sign_in_months(&self, title: &str) -> Result<Vec<Value>> {
        ensure!(!title.trim().is_empty(), "年份筛选条件不能为空");
        let data = self
            .post("/daily_list/filter", &[("data", title.into())])
            .await?;
        let items = parse_page(data, 1)?.items;
        for month in &items {
            ensure!(
                ["id", "year", "month"]
                    .iter()
                    .all(|k| number(&month[*k]).is_some()
                        || month[*k].as_str().is_some_and(|s| !s.trim().is_empty())),
                "签到月份格式错误"
            );
        }
        Ok(items)
    }
}

fn calendar(mut data: Value) -> Result<Value> {
    check(&data)?;
    let id = number(&data["daily_id"]).context("签到状态缺少 daily_id")?;
    data["daily_id"] = id.into();
    let mut days = serde_json::Map::new();
    if !data["record"].is_null() {
        for week in data["record"].as_array().context("签到记录应按周分组")? {
            for day in week.as_array().context("签到周记录格式错误")? {
                ensure!(
                    day["date"].as_str().is_some_and(|s| !s.trim().is_empty()),
                    "签到记录缺少日期"
                );
                let mut normalized = day.clone();
                for key in ["signed", "bonus"] {
                    if normalized[key].is_null() {
                        normalized[key] = false.into();
                    }
                    ensure!(normalized[key].is_boolean(), "签到字段 {key} 不是布尔值");
                }
                days.insert((days.len() + 1).to_string(), normalized);
            }
        }
    }
    data["date_map"] = days.into();
    Ok(data)
}

fn validate_date(date: &str) -> Result<()> {
    let mut fields = date.split('-');
    let mut field = |len| {
        fields
            .next()
            .filter(|f| f.len() == len && f.bytes().all(|b| b.is_ascii_digit()))
            .and_then(|f| f.parse::<u32>().ok())
            .context("日期应为 YYYY-MM-DD")
    };
    let (year, month, day) = (field(4)?, field(2)?, field(2)?);
    let limit = match month {
        2 if year % 400 == 0 || (year % 4 == 0 && year % 100 != 0) => 29,
        2 => 28,
        4 | 6 | 9 | 11 => 30,
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        _ => 0,
    };
    ensure!(
        fields.next().is_none() && year > 0 && (1..=limit).contains(&day),
        "无效补签日期"
    );
    Ok(())
}

fn add_avatar(item: &mut Value, avatar_url: &impl Fn(&str) -> String) {
    if let Some(photo) = item["photo"].as_str().filter(|s| !s.is_empty()) {
        item["avatar"] = avatar_url(photo).into();
    }
}

// 保留 content 原文；text 用于普通文本控件。回复有时省略作品 ID。
fn normalize_comment(
    item: &mut Value,
    parent: &Value,
    avatar_url: &impl Fn(&str) -> String,
) -> Result<()> {
    static TAG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"</?[a-zA-Z][^>]*>").unwrap());
    ensure!(item.is_object(), "评论条目格式错误");
    for key in ["AID", "BID", "NID", "NCID"] {
        if (item[key].is_null() || item[key] == "") && !parent[key].is_null() {
            item[key] = parent[key].clone();
        }
    }
    if item["parent_CID"].is_null() && !parent["CID"].is_null() {
        item["parent_CID"] = parent["CID"].clone();
    }
    if item["username"].is_null() || item["username"] == "" {
        item["username"] = item["nickname"].clone();
    }
    if item["nickname"].is_null() || item["nickname"] == "" {
        item["nickname"] = item["username"].clone();
    }
    add_avatar(item, avatar_url);
    let content = item["content"].as_str().unwrap_or_default();
    let text = TAG.replace_all(content, " ");
    let plain = html_escape::decode_html_entities(&text)
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    item["text"] = plain.into();
    item["is_spoiler"] = (number(&item["spoiler"]) == Some(2)).into();
    if !item["replys"].is_null() {
        let mut replies = item["replys"].take();
        for child in replies.as_array_mut().context("回复列表格式错误")? {
            normalize_comment(child, item, avatar_url)?;
        }
        item["replys"] = replies;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn folder_ids_can_be_numbers_or_strings() {
        let data = json!({"total":"32","list":[{"id":1}],
            "folder_list":[{"FID":22,"name":"A"},{"FID":"22","name":"B"},{"FID":"3","name":"C"}]});
        let page = parse_page(data, 2).unwrap();
        assert_eq!(page.total, 32);
        assert_eq!(page.folders["22"], "A");
        assert_eq!(page.folders["3"], "C");
        assert!(parse_page(json!({"error":"not logged in","list":[]}), 1).is_err());
    }

    #[test]
    fn nested_replies_keep_parent_context() {
        let mut data = json!({"AID":"73","CID":10,"replys":[
            {"CID":"11","BID":2,"replys":[{"content":"<b>Hello</b> &amp; bye","spoiler":"2","photo":"u.png"}]}
        ]});
        normalize_comment(&mut data, &Value::Null, &|name| {
            format!("/media/users/{name}")
        })
        .unwrap();
        let child = &data["replys"][0]["replys"][0];
        assert_eq!(child["parent_CID"], "11");
        assert_eq!(child["AID"], "73");
        assert_eq!(child["BID"], 2);
        assert_eq!(child["is_spoiler"], true);
        assert_eq!(child["text"], "Hello & bye");
        assert_eq!(child["avatar"], "/media/users/u.png");
    }

    #[test]
    fn distinguish_reward_duplicate_and_failure() {
        assert_eq!(
            check_in_result(json!({"msg":"Jcoin:10 EXP: 20"})).unwrap(),
            CheckIn::Signed {
                coins: Some(10),
                exp: Some(20)
            }
        );
        assert_eq!(
            check_in_result(json!({"msg":"今天已經簽到過了"})).unwrap(),
            CheckIn::AlreadySigned
        );
        assert!(check_in_result(json!({"msg":"签到失败"})).is_err());
        assert!(receipt(json!({"status":"fail","msg":"not logged in"})).is_err());
        assert!(receipt(json!({})).is_err());
    }

    #[test]
    fn account_list_formats() {
        let raw = parse_page(json!([{"id":1}]), 1).unwrap();
        assert_eq!(raw.total, 1);
        let tracked = parse_page(json!({"item":[{"id":"1"}],"totalCnt":"31"}), 2).unwrap();
        assert_eq!((tracked.total, tracked.page), (31, 2));
        assert_eq!(tracked.items[0]["id"], "1");
        assert!(parse_page(json!({"total":0}), 1).unwrap().items.is_empty());
        assert!(parse_page(json!({"total":12}), 1).is_err());
        assert!(action(json!([])).is_ok());
        assert!(receipt(json!([])).is_err());
        assert!(action(json!({"status":"fail"})).is_err());
    }

    #[test]
    fn checkin_duplicate_and_makeup() {
        assert_eq!(
            check_in_result(json!({"status":"fail","msg":"今天已經簽到過了"})).unwrap(),
            CheckIn::AlreadySigned
        );
        assert_eq!(
            check_in_result(json!({"msg":"補簽成功！獲得經驗"})).unwrap(),
            CheckIn::Signed {
                coins: None,
                exp: None
            }
        );
        assert!(check_in_result(json!({"status":"fail","msg":"補簽成功"})).is_err());
        assert!(validate_date("2024-02-29").is_ok());
        for bad in [
            "2023-02-29",
            "2024-04-31",
            "2024-02-01-",
            "0000-02-01",
            "2024-2-1",
        ] {
            assert!(validate_date(bad).is_err());
        }
    }

    #[test]
    fn calendar_preserves_weeks_and_flattens_dates() {
        let result=calendar(json!({"daily_id":"3","record":[[{"date":"2026-12-01","signed":null}],[{"date":"2026-12-02","bonus":true}]]})).unwrap();
        assert_eq!(result["daily_id"], 3);
        assert!(result["record"][0][0]["signed"].is_null());
        assert_eq!(result["date_map"]["1"]["signed"], false);
        assert_eq!(result["date_map"]["2"]["bonus"], true);
    }
}
