use crate::{protocol, Client, Protocol, Result, Session, State};
use anyhow::{bail, ensure, Context};
use futures_util::{stream, StreamExt};
use serde_json::Value;
use std::time::Duration;
use tokio::{sync::RwLock, time::timeout};

const API: &[&str] = &[
    "www.cdnutc.club",
    "www.cdnutc.cc",
    "www.cdngwc.net",
    "www.cdngwc.club",
    "www.cdnutc.me",
];
const DISCOVERY: &[&str] = &[
    "https://rup4a04-c01.tos-ap-southeast-1.bytepluses.com/newsvr-2025.txt",
    "https://rup4a04-c02.tos-cn-hongkong.bytepluses.com/newsvr-2025.txt",
    "https://rup4a04-c03.tos-cn-beijing.bytepluses.com.cn/newsvr-2025.txt",
];
const CDN: &[&str] = &[
    "cdn-msp2.jmdanjonproxy.vip",
    "cdn-msp12.jmdanjonproxy.xyz",
    "cdn-msp3.jmapiproxy3.cc",
    "cdn-msp.jmapiproxy1.cc",
    "cdn-msp.jmapiproxy2.cc",
    "cdn-msp.jmapinodeudzn.net",
];
const VERSION: &str = "2.1.15";

fn transport() -> Result<reqwest::Client> {
    Ok(reqwest::Client::builder()
        .user_agent("Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36")
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(60))
        .connect_timeout(Duration::from_secs(8)).build()?)
}

fn version(s: &str) -> Result<Vec<u32>> {
    Ok(s.split('.').map(str::parse).collect::<Result<_, _>>()?)
}

impl Client {
    /// Race anonymous settings requests. Only try the published directory when seeds fail.
    pub async fn connect() -> Result<Self> {
        let http = transport()?;
        let mut errors = vec![];
        match Self::probe(&http, API.iter().map(|s| s.to_string()).collect()).await {
            Ok(client) => return Ok(client.automatic()),
            Err(error) => errors.push(error.to_string()),
        }
        for server in DISCOVERY {
            let discover = async {
                let text = http
                    .get(*server)
                    .timeout(Duration::from_secs(5))
                    .send()
                    .await?
                    .error_for_status()?
                    .text()
                    .await?;
                Self::probe(&http, protocol::domain_list(&text)?).await
            };
            match discover.await {
                Ok(client) => return Ok(client.automatic()),
                Err(e) => errors.push(format!("{server}: {e:#}")),
            }
        }
        bail!("JM discovery failed: {}", errors.join("; "))
    }

    async fn probe(http: &reqwest::Client, hosts: Vec<String>) -> Result<Self> {
        let mut probes = stream::iter(hosts)
            .map(|host| async move {
                let mut errors = vec![];
                for protocol in [Protocol::Java, Protocol::Python] {
                    let client = Self::new(http.clone(), format!("https://{host}"), protocol);
                    match timeout(Duration::from_secs(5), client.initialize()).await {
                        Ok(Ok(client)) => return Ok(client),
                        Ok(Err(e)) => errors.push(format!("{host} {protocol:?}: {e:#}")),
                        Err(_) => {
                            errors.push(format!("{host}: timeout"));
                            break;
                        }
                    }
                }
                Err(errors)
            })
            .buffer_unordered(5);
        let mut errors = vec![];
        while let Some(result) = probes.next().await {
            match result {
                Ok(client) => return Ok(client),
                Err(e) => errors.extend(e),
            }
        }
        bail!("{}", errors.join("; "))
    }

    fn automatic(mut self) -> Self {
        self.alternate = Some(Default::default());
        self
    }

    /// Reuse discovery and the connection pool, never an active account's
    /// mutable state. In-flight reads may finish on the old client until swap.
    pub async fn for_login(&self) -> Self {
        let mut next = Self::new(self.http.clone(), self.origin.clone(), self.protocol);
        next.version.clone_from(&self.version);
        next.image_hosts.clone_from(&self.image_hosts);
        next.settings.clone_from(&self.settings);
        let state = self.state.read().await;
        if state.user_id.is_none() {
            next.state.get_mut().cookies.clone_from(&state.cookies);
        }
        next
    }

    pub(super) async fn backup(&self) -> Result<Box<Self>> {
        let hosts = API
            .iter()
            .filter(|host| self.origin != format!("https://{host}"))
            .map(|host| host.to_string())
            .collect();
        Ok(Box::new(Self::probe(&self.http, hosts).await?))
    }

    pub(super) fn new(http: reqwest::Client, origin: String, protocol: Protocol) -> Self {
        Self {
            image_http: Default::default(),
            preferred_cdn: Default::default(),
            alternate: None,
            renewal: Default::default(),
            http,
            origin,
            protocol,
            version: VERSION.into(),
            image_hosts: CDN.iter().map(|s| s.to_string()).collect(),
            state: RwLock::new(State::default()),
            settings: Value::Null,
        }
    }

    /// Pin one API host, bypassing automatic discovery.
    pub async fn connect_to(host: &str, protocol: Protocol) -> Result<Self> {
        let host = protocol::host_name(host).context("expected an API hostname")?;
        Self::new(transport()?, format!("https://{host}"), protocol)
            .initialize()
            .await
    }

    pub async fn resume(session: Session) -> Result<Self> {
        let mut client = Self::new(transport()?, session.origin, session.protocol);
        let state = client.state.get_mut();
        state.cookies = session.cookies;
        state.bearer = session.bearer;
        state.user_id = session.user_id;
        client.initialize().await
    }

    /// Only bind renewals after checking that this is still the expected account.
    pub async fn resume_user(
        session: Session,
        uid: u64,
        username: String,
        password: String,
    ) -> Result<Self> {
        ensure!(session.user_id == Some(uid) && uid > 0, "账号已切换");
        let mut client = Self::resume(session).await?;
        let profile = client.user_profile(uid).await?;
        if let Some(id) = profile["uid"]
            .as_u64()
            .or_else(|| profile["uid"].as_str()?.parse().ok())
        {
            ensure!(uid == id, "恢复会话时账号不符");
        }
        client.state.get_mut().credentials = Some((username, password));
        Ok(client)
    }

    /// Re-probe without copying a live site's cookies to a different origin.
    pub async fn reselect(&self) -> Result<Self> {
        let next = Self::connect().await?;
        let (uid, credentials) = {
            let state = self.state.read().await;
            (state.user_id, state.credentials.clone())
        };
        if let Some(uid) = uid {
            let (name, password) = credentials.ok_or(crate::LoginRequired)?;
            next.login(&name, &password).await?;
            ensure!(next.user_id().await == Some(uid), "重新连接后账号不符");
        }
        Ok(next)
    }

    async fn initialize(mut self) -> Result<Self> {
        let settings = self.fetch_settings().await?;
        let host = settings["img_host"].as_str().and_then(protocol::host_name);
        let latest = crate::nonempty(&settings["jm3_version"]);
        ensure!(host.is_some() || latest.is_some(), "unusable JM settings");
        if let Some(latest) = latest {
            if version(latest)? > version(VERSION)? {
                self.version = latest.into();
            }
        }
        if let Some(host) = host {
            self.image_hosts.retain(|h| *h != host);
            self.image_hosts.insert(0, host);
        }
        self.settings = settings;
        Ok(self)
    }
}
