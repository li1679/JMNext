//! Async JMNext data source. Share a client via Arc, one per active account.
pub mod account;
pub mod browse;
pub mod images;
mod protocol;
mod routes;
mod transport;
#[cfg(all(test, feature = "files"))]
mod wire_tests;

pub use anyhow::Result;
use anyhow::{ensure, Context};
pub use protocol::{LoginRequired, Protocol};
use reqwest::header::{HeaderMap, COOKIE, SET_COOKIE};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    collections::BTreeMap,
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::sync::{Mutex, OnceCell, RwLock};

pub struct Client {
    http: reqwest::Client,
    image_http: OnceCell<reqwest::Client>,
    origin: String,
    protocol: Protocol,
    version: String,
    image_hosts: Vec<String>,
    preferred_cdn: std::sync::atomic::AtomicUsize,
    alternate: Option<OnceCell<Box<Client>>>,
    renewal: Mutex<()>,
    settings: Value,
    state: RwLock<State>,
}

/// Save with serde_json and pass to Client::resume on the next launch.
#[derive(Serialize, Deserialize, Clone)]
pub struct Session {
    origin: String,
    protocol: Protocol,
    cookies: BTreeMap<String, String>,
    bearer: Option<String>,
    #[serde(default)]
    user_id: Option<u64>,
}

#[derive(Default)]
struct State {
    chapters: images::ChapterCache,
    generation: u64,
    revision: u64,
    user_id: Option<u64>,
    credentials: Option<(String, String)>,
    cookies: BTreeMap<String, String>,
    bearer: Option<String>,
}

fn timestamp() -> Result<u64> {
    Ok(SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs())
}

impl State {
    fn merge(&mut self, headers: &HeaderMap) {
        for header in headers.get_all(SET_COOKIE) {
            let Ok(raw) = header.to_str() else { continue };
            let mut parts = raw.split(';');
            let Some((key, value)) = parts.next().and_then(|p| p.split_once('=')) else {
                continue;
            };
            if value.is_empty() || parts.any(|p| p.trim().eq_ignore_ascii_case("max-age=0")) {
                self.cookies.remove(key);
            } else {
                self.cookies.insert(key.to_owned(), value.to_owned());
            }
        }
    }

    fn login(&mut self, data: &Value, headers: &HeaderMap, renewing: bool) -> Result<()> {
        nonempty(&data["username"]).context("missing login username")?;
        let uid = data["uid"]
            .as_u64()
            .or_else(|| data["uid"].as_str()?.parse().ok())
            .filter(|id| *id != 0)
            .context("missing login identity")?;
        let mut next = State {
            generation: self.generation + 1,
            user_id: Some(uid),
            cookies: self.cookies.clone(),
            ..Default::default()
        };
        if renewing {
            ensure!(
                self.user_id == Some(uid),
                "renewal returned a different account"
            );
            next.generation = self.generation;
            next.revision = self.revision + 1;
        }
        next.cookies.remove("AVS");
        next.merge(headers);
        if let Some(s) = nonempty(&data["s"]) {
            next.cookies.insert("AVS".into(), s.into());
        }
        ensure!(next.cookies.contains_key("AVS"), "login missing AVS");
        next.bearer = nonempty(&data["jwttoken"]).map(str::to_owned);
        *self = next;
        Ok(())
    }
}

fn nonempty(v: &Value) -> Option<&str> {
    v.as_str().filter(|s| !s.trim().is_empty())
}

impl Client {
    pub fn origin(&self) -> &str {
        &self.origin
    }
    pub fn protocol(&self) -> Protocol {
        self.protocol
    }
    pub fn settings(&self) -> &Value {
        &self.settings
    }
    pub fn image_hosts(&self) -> &[String] {
        &self.image_hosts
    }

    pub async fn session(&self) -> Session {
        let state = self.state.read().await;
        Session {
            origin: self.origin.clone(),
            protocol: self.protocol,
            cookies: state.cookies.clone(),
            bearer: state.bearer.clone(),
            user_id: state.user_id,
        }
    }

    async fn chapter_template(&self, id: u64) -> Result<String> {
        let data = self
            .get(
                "/chapter_view_template",
                &[
                    ("id", id.to_string()),
                    ("mode", "vertical".into()),
                    ("page", "0".into()),
                    ("app_img_shunt", "1".into()),
                    ("express", "off".into()),
                    ("v", timestamp()?.to_string()),
                ],
            )
            .await?;
        Ok(data
            .as_str()
            .context("missing chapter template")?
            .to_owned())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn login_is_atomic_and_replaces_previous_identity() {
        let mut state = State::default();
        let mut headers = HeaderMap::new();
        headers.append(SET_COOKIE, "AVS=old; Path=/".parse().unwrap());
        let user = json!({"username":"one","uid":1,"jwttoken":"first"});
        state.login(&user, &headers, false).unwrap();
        assert!(state.login(&user, &HeaderMap::new(), false).is_err());
        assert!(state
            .login(&json!({"username":"two","uid":2,"s":"new"}), &headers, true)
            .is_err());
        assert_eq!(state.cookies["AVS"], "old");
        assert_eq!(state.bearer.as_deref(), Some("first"));
        state
            .login(
                &json!({"username":"two","uid":"2","s":"new"}),
                &headers,
                false,
            )
            .unwrap();
        assert_eq!(state.cookies["AVS"], "new");
        assert!(state.bearer.is_none());
        assert_eq!(state.generation, 2);
    }
}
