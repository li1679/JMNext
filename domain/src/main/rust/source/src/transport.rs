use super::*;
use anyhow::bail;
use reqwest::StatusCode;

enum Body<'a> {
    Query(&'a [(&'a str, String)]),
    Form(&'a [(&'a str, String)]),
    Json(&'a Value),
}

impl State {
    fn authorize(&self, mut req: reqwest::RequestBuilder, login: bool) -> reqwest::RequestBuilder {
        let cookies = self
            .cookies
            .iter()
            .filter(|(name, _)| !login || name.as_str() != "AVS")
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ");
        if !cookies.is_empty() {
            req = req.header(COOKIE, cookies);
        }
        if let Some(jwt) = self.bearer.as_ref().filter(|_| !login) {
            req = req.bearer_auth(jwt);
        }
        req
    }
}

fn transport_failure(error: &anyhow::Error) -> bool {
    error.downcast_ref::<reqwest::Error>().is_some_and(|e| {
        e.is_timeout()
            || e.is_connect()
            || e.is_decode()
            || e.is_body()
            || e.status().is_some_and(|s| s.is_server_error())
    })
}

impl Client {
    pub async fn user_id(&self) -> Option<u64> {
        self.state.read().await.user_id
    }

    async fn clear_session(&self) -> State {
        let mut state = self.state.write().await;
        let generation = state.generation + 1;
        std::mem::replace(
            &mut *state,
            State {
                generation,
                ..Default::default()
            },
        )
    }

    pub async fn logout_local(&self) {
        self.clear_session().await;
    }

    /// Clear the local session even if the remote service is unavailable.
    pub async fn logout(&self) -> Result<()> {
        let old = self.clear_session().await;
        let ts = timestamp()?;
        let req = self.build_request("/logout", Body::Form(&[]), ts);
        let (data, _) = Self::receive(old.authorize(req, false), ts, "/logout").await?;
        ensure!(
            data["status"] != "fail" && nonempty(&data["error"]).is_none(),
            "logout: {}",
            data["msg"]
        );
        Ok(())
    }

    pub async fn album_download_info(&self, album_id: u64) -> Result<Value> {
        let info = self
            .get(&format!("/album_download_2/{album_id}"), &[])
            .await?;
        ensure!(
            nonempty(&info["download_url"]).is_some(),
            "download unavailable: {}",
            info["msg"]
        );
        Ok(info)
    }

    pub(super) async fn get(&self, path: &str, params: &[(&str, String)]) -> Result<Value> {
        let (generation, revision, guest) = {
            let state = self.state.read().await;
            (
                state.generation,
                state.revision,
                state.user_id.is_none() && state.bearer.is_none(),
            )
        };
        let first = self
            .request(path, Body::Query(params), Some(generation))
            .await;
        match &first {
            Err(e) if e.is::<LoginRequired>() && !guest => {
                self.refresh_login(generation, revision).await?;
                return self
                    .request(path, Body::Query(params), Some(generation))
                    .await;
            }
            Err(e) if transport_failure(e) => {}
            Ok(data)
                if path == "/chapter"
                    && data["name"].is_string()
                    && data["images"].as_array().is_none_or(Vec::is_empty) => {}
            _ => return first,
        }
        // Never send an account cookie or a mutation to a different API origin.
        if let (true, Some(cell)) = (guest, &self.alternate) {
            let other = cell.get_or_try_init(|| self.backup()).await?;
            let result = other.request(path, Body::Query(params), None).await;
            ensure!(
                self.state.read().await.generation == generation,
                "account changed during failover"
            );
            return result;
        }
        self.request(path, Body::Query(params), Some(generation))
            .await
    }

    // Concurrent expired reads share a single refresh. Never replay a POST.
    async fn refresh_login(&self, generation: u64, revision: u64) -> Result<()> {
        let _guard = self.renewal.lock().await;
        let (username, password) = {
            let state = self.state.read().await;
            ensure!(
                state.generation == generation,
                "account changed before renewal"
            );
            if state.revision != revision {
                return Ok(());
            }
            state.credentials.clone().ok_or(LoginRequired)?
        };
        self.request(
            "/login",
            Body::Form(&[("username", username), ("password", password)]),
            Some(generation),
        )
        .await?;
        Ok(())
    }

    pub(super) async fn post(&self, path: &str, params: &[(&str, String)]) -> Result<Value> {
        self.request(path, Body::Form(params), None).await
    }

    pub(super) async fn post_json(&self, path: &str, payload: &Value) -> Result<Value> {
        self.request(path, Body::Json(payload), None).await
    }

    pub(super) async fn fetch_settings(&self) -> Result<Value> {
        self.request("/setting", Body::Query(&[]), None).await
    }

    fn build_request(&self, path: &str, body: Body<'_>, ts: u64) -> reqwest::RequestBuilder {
        let (token, param) = self.protocol.headers(
            ts,
            &self.version,
            !matches!(body, Body::Query(_)),
            path == "/chapter_view_template",
        );
        let url = format!("{}{path}", self.origin);
        let req = match body {
            Body::Query(p) => self.http.get(url).query(p),
            Body::Form(p) => self.http.post(url).form(p),
            Body::Json(v) => self.http.post(url).json(v),
        };
        req.header("token", token)
            .header("tokenparam", param)
            .timeout(Duration::from_secs(20))
    }

    async fn receive(
        req: reqwest::RequestBuilder,
        ts: u64,
        path: &str,
    ) -> Result<(Value, HeaderMap)> {
        let res = req.send().await?;
        if res.status() == StatusCode::UNAUTHORIZED {
            return Err(LoginRequired.into());
        }
        let res = res.error_for_status()?;
        ensure!(
            res.status().is_success(),
            "unexpected JM {path} status {}",
            res.status()
        );
        let headers = res.headers().clone();
        let data = if path == "/chapter_view_template" {
            Value::String(res.text().await?)
        } else {
            protocol::decode(ts, res.json().await?).with_context(|| format!("JM {path}"))?
        };
        Ok((data, headers))
    }

    async fn request(&self, path: &str, body: Body<'_>, expected: Option<u64>) -> Result<Value> {
        let ts = timestamp()?;
        let login = path == "/login";
        let credentials = match &body {
            Body::Form(fields) if login => {
                let get = |key| {
                    fields
                        .iter()
                        .find(|(k, _)| *k == key)
                        .map(|(_, v)| v.clone())
                };
                Some((
                    get("username").context("missing username")?,
                    get("password").context("missing password")?,
                ))
            }
            _ => None,
        };
        let request = self.build_request(path, body, ts);
        let (req, generation, revision) = {
            let state = self.state.read().await;
            if expected.is_some_and(|g| g != state.generation) {
                bail!("account changed before requesting {path}");
            }
            (
                state.authorize(request, login),
                state.generation,
                state.revision,
            )
        };
        let (data, headers) = Self::receive(req, ts, path).await?;
        let mut state = self.state.write().await;
        ensure!(
            state.generation == generation,
            "account changed while requesting {path}"
        );
        if login {
            state.login(&data, &headers, expected.is_some())?;
            state.credentials = credentials;
        } else if state.revision == revision {
            state.merge(&headers);
        }
        Ok(data)
    }
}
