//! Names and expiry are site policy. Android still owns Coil snapshots and codecs.
use anyhow::{ensure, Result};
use jm_source::images::{avatar_url, COVER_PREFIX, COVER_SUFFIX};
use serde_json::{json, Value};

const DAY: u64 = 86_400_000;
const COVER_TTL: u64 = 7 * DAY;
const COVER_NAMESPACE: &str = "jm-cover:";

pub(crate) fn rules() -> Value {
    // Materialize once per process. The hot grid path only substitutes the ID.
    json!({
        "coverPrefix": COVER_PREFIX, "coverSuffix": COVER_SUFFIX,
        "coverNamespace": COVER_NAMESPACE, "coverTtl": COVER_TTL,
        "capacity": 256_u64 * 1024 * 1024
    })
}

pub(crate) fn avatar(host: &str, name: &str) -> Value {
    let host = host
        .trim_end_matches('/')
        .trim_start_matches("https://")
        .trim_start_matches("http://");
    json!({"url":avatar_url(host,name)})
}

pub(crate) fn policy(url: &str) -> Result<Value> {
    let parsed = reqwest::Url::parse(url)?;
    ensure!(matches!(parsed.scheme(), "https" | "http"), "图片地址无效");
    let path = parsed.path();
    let cover = path.starts_with(COVER_PREFIX) && parsed.query().is_none();
    let signed = parsed.query().is_some();
    let key = if cover {
        format!("{COVER_NAMESPACE}{path}")
    } else {
        url.to_owned()
    };
    let ttl = if path.starts_with("/media/users/") {
        DAY
    } else {
        COVER_TTL
    };
    Ok(json!({"key":key,"maxAge":ttl,"stale":!signed}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use jm_source::images::cover_url;
    #[test]
    fn mirrors_share_only_unsigned_cover_keys() -> Result<()> {
        let a = policy(&cover_url("cdn.example", 17))?;
        let b = policy(&cover_url("mirror.example", 17))?;
        assert_eq!(a["key"], b["key"]);
        let signed = policy("https://cdn.example/media/albums/17_3x4.jpg?token=sample")?;
        assert_ne!(a["key"], signed["key"]);
        assert_eq!(signed["stale"], false);
        assert_eq!(
            policy(&avatar_url("cdn.example", "a.jpg"))?["maxAge"],
            86_400_000
        );
        Ok(())
    }
}
