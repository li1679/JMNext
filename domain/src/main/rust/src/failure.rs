//! A message explains the failure; a separate code selects the recovery action.
//! No recovery action implicitly repeats a POST.
use std::fmt;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub(crate) enum Recovery {
    Retry = 1,
    Reload = 2,
    Login = 3,
    Route = 4,
}

impl fmt::Display for Recovery {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::Retry => "请求失败，请稍后重试",
            Self::Reload => "章节内容已更新",
            Self::Login => "请重新登录",
            Self::Route => "数据线路连接失败",
        })
    }
}
impl std::error::Error for Recovery {}

pub(crate) fn describe(error: &anyhow::Error) -> (Recovery, String) {
    use Recovery::*;
    if error.is::<jm_source::LoginRequired>() {
        return (Login, Login.to_string());
    }
    if let Some(&action) = error.downcast_ref::<Recovery>() {
        return (action, action.to_string());
    }
    if let Some(e) = error.downcast_ref::<reqwest::Error>() {
        if e.is_timeout() {
            return (Retry, "连接超时，请稍后重试".into());
        }
        if e.is_connect() || e.status().is_some_and(|s| s.is_server_error()) {
            return (Route, Route.to_string());
        }
        // Omit request URLs (including signed query parameters).
        return (
            Retry,
            match e.status() {
                Some(s) => format!("请求失败：HTTP {}", s.as_u16()),
                None => "网络响应不完整，请重试".into(),
            },
        );
    }
    if error.is::<tokio::time::error::Elapsed>() {
        return (Retry, "连接超时，请稍后重试".into());
    }
    (Retry, format!("{error:#}").chars().take(240).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recovery_is_typed_not_inferred_from_translated_text() {
        let changed = anyhow::Error::new(Recovery::Reload).context("page changed");
        assert_eq!(describe(&changed).0, Recovery::Reload);
        assert_eq!(
            describe(&anyhow::anyhow!("章节内容已更新")).0,
            Recovery::Retry
        );
        assert_eq!(
            describe(&anyhow::Error::new(jm_source::LoginRequired)).0,
            Recovery::Login
        );
    }
}
