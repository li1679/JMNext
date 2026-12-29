//! Backup wire format and selective restore. Android owns the document URI and
//! authenticated encryption. Passwords and patterns are never planner inputs.
use crate::downloads::Album;
use anyhow::{anyhow, bail, ensure, Context, Result};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::HashSet;

const VERSION: i32 = 2;

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub(crate) enum Command {
    Prepare {
        options: Options,
        protection: String,
        timestamp: i64,
        settings: Option<Value>,
        catalogue: Option<Catalogue>,
    },
    Header {
        document: String,
    },
    Decode {
        payload: String,
        meta: Meta,
    },
    Restore {
        options: Options,
        has_settings: bool,
        count: usize,
        default_checked: bool,
        changed: HashSet<usize>,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Options {
    include_local_setting: bool,
    include_comic_cache: bool,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Meta {
    version: i32,
    #[serde(default)]
    timestamp: i64,
    protection_type: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    encryption_salt: Option<String>,
    // These public hints cannot authorize a restore. Recompute them from the payload.
    #[serde(default)]
    include_local_setting: bool,
    #[serde(default)]
    include_comic_cache: bool,
    #[serde(default)]
    comic_cache_count: i32,
}

impl Meta {
    fn validate(&self) -> Result<()> {
        ensure!(
            (1..=VERSION).contains(&self.version),
            "不支持的备份版本：{}",
            self.version
        );
        ensure!(
            matches!(
                self.protection_type.as_str(),
                "password" | "pattern" | "both"
            ),
            "备份保护方式无效"
        );
        Ok(())
    }

    fn describe(&mut self, content: &Content) {
        self.include_local_setting = content.local_setting.is_some();
        self.comic_cache_count = content
            .comic_cache
            .as_ref()
            .map_or(0, |c| c.groups.len() as i32);
        self.include_comic_cache = self.comic_cache_count > 0;
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Envelope {
    meta: Meta,
    encrypted_data: String,
}

#[derive(Deserialize, Serialize)]
pub(crate) struct Catalogue {
    pub(crate) groups: Vec<Album>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Content {
    #[serde(skip_serializing_if = "Option::is_none")]
    local_setting: Option<Value>,
    #[serde(skip_serializing_if = "Option::is_none")]
    comic_cache: Option<Catalogue>,
}

pub(crate) fn plan(command: Command) -> Result<Value> {
    match command {
        Command::Prepare {
            options,
            protection,
            timestamp,
            settings,
            catalogue,
        } => {
            ensure!(
                options.include_local_setting || options.include_comic_cache,
                "至少需要选择一项备份内容"
            );
            let content = Content {
                local_setting: if options.include_local_setting {
                    Some(preferences(settings.context("缺少本地设置")?)?)
                } else {
                    None
                },
                comic_cache: if options.include_comic_cache {
                    Some(validate_catalogue(catalogue.context("缺少下载清单")?)?)
                } else {
                    None
                },
            };
            let mut meta = Meta {
                version: VERSION,
                timestamp,
                protection_type: protection,
                encryption_salt: None,
                include_local_setting: false,
                include_comic_cache: false,
                comic_cache_count: 0,
            };
            meta.validate()?;
            meta.describe(&content);
            let mut response = json!({"meta": meta});
            response["payload"] = Value::String(serde_json::to_string(&content)?);
            Ok(response)
        }
        Command::Header { document } => {
            // Version 1 may also have obsolete hash fields. Ignore them and
            // never accept the public data field as decrypted content.
            let envelope: Envelope = serde_json::from_str(document.trim_start_matches('\u{feff}'))
                .map_err(|_| anyhow!("备份文件格式无效"))?;
            drop(document);
            envelope.meta.validate()?;
            ensure!(
                envelope
                    .meta
                    .encryption_salt
                    .as_ref()
                    .is_some_and(|s| !s.trim().is_empty()),
                "备份文件缺少加密参数"
            );
            ensure!(
                !envelope.encrypted_data.trim().is_empty(),
                "备份文件缺少加密数据"
            );
            let mut response = json!({"meta": envelope.meta});
            response["encryptedData"] = Value::String(envelope.encrypted_data);
            Ok(response)
        }
        Command::Decode { payload, meta } => decode(payload, meta),
        Command::Restore {
            options,
            has_settings,
            count,
            default_checked,
            changed,
        } => {
            ensure!(
                options.include_local_setting || options.include_comic_cache,
                "未选择需要恢复的内容"
            );
            ensure!(
                !options.include_local_setting || has_settings,
                "缺少本地设置"
            );
            // The picker owns one immutable, validated catalogue. Pass only
            // changed positions. Selecting every album costs a constant reply.
            let all = options.include_comic_cache && default_checked && changed.is_empty();
            let mut indices = Vec::new();
            if options.include_comic_cache {
                ensure!(count > 0, "缺少下载清单");
                ensure!(changed.iter().all(|&i| i < count), "所选作品不在此备份中");
                if !all {
                    indices.extend((0..count).filter(|i| default_checked != changed.contains(i)));
                    ensure!(!indices.is_empty(), "请选择要恢复的作品");
                }
            }
            Ok(json!({"settings": options.include_local_setting, "all": all, "indices": indices}))
        }
    }
}

fn decode(payload: String, mut meta: Meta) -> Result<Value> {
    meta.validate()?;
    let mut data: Map<String, Value> =
        serde_json::from_str(&payload).map_err(|_| anyhow!("备份内容格式无效"))?;
    drop(payload);
    let settings = data.remove("localSetting").map(preferences).transpose();
    let catalogue = data
        .remove("comicCache")
        .map(|raw| {
            let catalogue = serde_json::from_value(raw).map_err(|_| anyhow!("下载清单格式无效"))?;
            validate_catalogue(catalogue)
        })
        .transpose();

    // Either section can be omitted. A damaged optional section must be visible
    // and unselectable, without destroying the other authenticated section.
    let mut issues = Vec::new();
    let content = Content {
        local_setting: settings.unwrap_or_else(|e| {
            issues.push(e.to_string());
            None
        }),
        comic_cache: catalogue.unwrap_or_else(|e| {
            issues.push(e.to_string());
            None
        }),
    };
    meta.describe(&content);
    if !meta.include_local_setting && !meta.include_comic_cache {
        if issues.is_empty() {
            bail!("备份没有可恢复的内容");
        }
        bail!("{}", issues.join("；"));
    }
    let mut response = serde_json::to_value(content)?;
    response["meta"] = serde_json::to_value(meta)?;
    if !issues.is_empty() {
        response["warning"] = Value::String(issues.join("；"));
    }
    Ok(response)
}

fn validate_catalogue(mut catalogue: Catalogue) -> Result<Catalogue> {
    ensure!(!catalogue.groups.is_empty(), "下载清单为空");
    let mut albums = HashSet::new();
    let mut chapters = HashSet::new();
    for album in &mut catalogue.groups {
        ensure!(
            album.id > 0 && albums.insert(album.id),
            "下载清单的作品编号无效或重复"
        );
        ensure!(!album.chapters.is_empty(), "下载清单中有作品缺少章节");
        album.chapters.sort_by_key(|c| c.sort_order);
        for chapter in &album.chapters {
            ensure!(
                chapter.id > 0 && chapters.insert(chapter.id),
                "下载清单的章节编号无效或重复"
            );
        }
    }
    Ok(catalogue)
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Template {
    name: String,
    tag_list: Vec<String>,
}

// LocalSetting's Kotlin constructor supplies defaults for fields missing from
// older files. Only portable preferences enter it: no credentials, session,
// lock flags or device paths, including those found in older backup files.
fn preferences(input: Value) -> Result<Value> {
    let Value::Object(fields) = input else {
        bail!("本地设置格式无效")
    };
    let empty = fields.is_empty(); // A v1 empty settings object means defaults.
    let mut settings = Map::new();
    for (key, mut value) in fields {
        let valid = match key.as_str() {
            "theme" => matches!(value.as_str(), Some("auto" | "light" | "dark")),
            "themeList" => value.as_array().is_some_and(|list| {
                !list.is_empty()
                    && list
                        .iter()
                        .all(|s| matches!(s.as_str(), Some("auto" | "light" | "dark")))
            }),
            "readMode" => matches!(value.as_str(), Some("scroll" | "page" | "tap")),
            "readTapMode" => matches!(value.as_str(), Some("default" | "side")),
            "launcherDisguise" => {
                matches!(value.as_str(), Some("default" | "system_tools" | "gallery"))
            }
            "colorPalettePreset" => matches!(
                value.as_str(),
                Some("default" | "ocean" | "sunset" | "forest" | "lavender" | "custom" | "monet")
            ),
            "customColorPrimary"
            | "customColorSecondary"
            | "customColorTertiary"
            | "customColorError" => {
                value.is_null()
                    || value.as_str().is_some_and(|color| {
                        let hex = color.strip_prefix('#').unwrap_or(color);
                        matches!(hex.len(), 6 | 8) && hex.bytes().all(|b| b.is_ascii_hexdigit())
                    })
            }
            "prefetchCount"
            | "homeGridColumns"
            | "collectGridColumns"
            | "downloadGridColumns"
            | "historyGridColumns"
            | "searchGridColumns" => matches!(value.as_i64(), Some(0..=6)),
            "readDecodeConcurrency" => matches!(value.as_i64(), Some(1..=4)),
            "showComicScrollReadTip"
            | "showComicPageReadTip"
            | "showComicCacheNotification"
            | "showComicCacheNotificationName"
            | "nsfwWarningDismissed"
            | "onboardingCompleted"
            | "clipboardAutoDetectEnabled"
            | "autoSignInEnabled" => value.is_boolean(),
            "blockedTagList" => value
                .as_array()
                .is_some_and(|a| a.iter().all(Value::is_string)),
            "blockedTagTemplateList" => {
                let templates: Vec<Template> = serde_json::from_value(value)
                    .map_err(|_| anyhow!("本地设置中的排除模板无效"))?;
                value = serde_json::to_value(templates)?;
                true
            }
            _ => continue,
        };
        ensure!(valid, "本地设置字段无效：{key}");
        settings.insert(key, value);
    }
    ensure!(empty || !settings.is_empty(), "没有可恢复的本地设置");
    Ok(Value::Object(settings))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn call(command: Value) -> Result<Value> {
        crate::reader::plan(&serde_json::to_vec(
            &json!({"kind":"backup", "command":command}),
        )?)
    }

    #[test]
    fn v2_payload_excludes_lock_and_account_and_restores_the_selection() -> Result<()> {
        let options = json!({"includeLocalSetting": true, "includeComicCache": true});
        let prepared = call(json!({
            "op":"prepare", "options":options, "timestamp":123, "protection":"both",
            "settings":{"theme":"dark", "readDecodeConcurrency":3, "appLockEnabled":true,
                "appLockPassword":"removed", "appLockPattern":"removed", "userId":7},
            "catalogue":{"groups":[
                {"id":9, "name":"甲", "authors":[], "tags":[], "chapters":[
                    {"id":12, "name":"乙", "sortOrder":2}, {"id":11, "name":"甲", "sortOrder":1}
                ]},
                {"id":3, "name":"乙", "authors":[], "tags":[], "chapters":[
                    {"id":4, "name":"丙", "sortOrder":1}
                ]}
            ]}
        }))?;
        assert_eq!(prepared["meta"]["version"], 2);
        let payload: Value = serde_json::from_str(prepared["payload"].as_str().unwrap())?;
        assert_eq!(
            payload["localSetting"],
            json!({"theme":"dark", "readDecodeConcurrency":3})
        );
        let mut meta = prepared["meta"].clone();
        meta["includeLocalSetting"] = json!(false);
        meta["comicCacheCount"] = json!(999);
        let restored = call(json!({"op":"decode","meta":meta,"payload":prepared["payload"]}))?;
        assert_eq!(restored["meta"]["includeLocalSetting"], true);
        assert_eq!(restored["meta"]["comicCacheCount"], 2);
        assert_eq!(restored["comicCache"]["groups"][0]["chapters"][0]["id"], 11);
        let mut selection = json!({"op":"restore","options":options,"has_settings":true,
            "count":2, "default_checked":true, "changed":[0,0]});
        assert_eq!(
            call(selection.clone())?,
            json!({"settings":true, "all":false, "indices":[1]})
        );
        selection["changed"] = json!([]);
        assert_eq!(call(selection.clone())?["all"], true);
        selection["changed"] = json!([999]);
        assert!(call(selection).is_err());
        Ok(())
    }

    #[test]
    fn v1_defaults_and_recovery_of_one_valid_section() -> Result<()> {
        let mut envelope = json!({
            "meta":{"version":1,"protectionType":"password","passwordHash":"legacy","encryptionSalt":"salt"},
            "encryptedData":"ciphertext", "data":{"localSetting":{"theme":"dark"}}
        });
        let header = call(json!({"op":"header","document":envelope.to_string()}))?;
        assert!(header.get("data").is_none());
        assert!(header["meta"].get("passwordHash").is_none());
        let mut decode = json!({"op":"decode","meta":header["meta"],
            "payload":json!({"localSetting":{},"comicCache":{"groups":[]}}).to_string()});
        let result = call(decode.clone())?;
        assert_eq!(result["localSetting"], json!({}));
        assert_eq!(result["meta"]["includeComicCache"], false);
        assert!(result["warning"].is_string());
        decode["payload"] = json!(r#"{"localSetting":{"readMode":null}}"#);
        assert!(call(decode).is_err());
        envelope["meta"]["version"] = json!(999);
        assert!(call(json!({"op":"header","document":envelope.to_string()})).is_err());
        Ok(())
    }
}
