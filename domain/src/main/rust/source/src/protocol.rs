use aes::cipher::{block_padding::Pkcs7, BlockDecryptMut, KeyInit};
use anyhow::{bail, ensure, Context, Result};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum Protocol {
    Java,
    Python,
}

const DATA_KEY: &str = "185Hcomic3PAPP7R";

impl Protocol {
    pub(crate) fn headers(
        self,
        ts: u64,
        version: &str,
        post: bool,
        template: bool,
    ) -> (String, String) {
        let secret = match (template, self) {
            (true, _) => "18comicAPPContent",
            (_, Self::Java) => "18comicAPP",
            (_, Self::Python) => DATA_KEY,
        };
        let version = if post || self == Self::Python {
            version
        } else {
            ""
        };
        (digest(ts, secret), format!("{ts},{version}"))
    }
}

fn digest(ts: impl std::fmt::Display, secret: &str) -> String {
    format!("{:x}", md5::compute(format!("{ts}{secret}")))
}

fn decrypt(encoded: &str, key: String) -> Result<Value> {
    let mut bytes = STANDARD.decode(encoded.trim())?;
    // The API uses the 32 ASCII hex characters, not the raw MD5 bytes.
    let aes = ecb::Decryptor::<aes::Aes256>::new_from_slice(key.as_bytes()).unwrap();
    let clear = aes
        .decrypt_padded_mut::<Pkcs7>(&mut bytes)
        .map_err(|_| anyhow::anyhow!("JM response: invalid AES padding"))?;
    Ok(serde_json::from_slice(clear)?)
}

pub(crate) fn domain_list(text: &str) -> Result<Vec<String>> {
    let data = decrypt(
        text.trim_start_matches('\u{feff}'),
        digest("", "diosfjckwpqpdfjkvnqQjsik"),
    )?;
    for field in ["jm3_Server", "Server"] {
        let hosts: Vec<_> = data[field]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|entry| {
                if field == "Server" {
                    entry.as_str()
                } else {
                    entry[0].as_str()
                }
            })
            .filter_map(host_name)
            .collect();
        if !hosts.is_empty() {
            return Ok(hosts);
        }
    }
    bail!("empty JM domain list")
}

pub(crate) fn host_name(value: &str) -> Option<String> {
    let name = value
        .trim()
        .trim_start_matches("https://")
        .trim_start_matches("http://")
        .trim_end_matches('/');
    if !name.contains('.')
        || !name
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || c == b'-' || c == b'.')
    {
        return None;
    }
    Some(name.to_owned())
}

#[derive(Debug)]
pub struct LoginRequired;

impl std::fmt::Display for LoginRequired {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("JM: 请重新登录")
    }
}
impl std::error::Error for LoginRequired {}

fn requires_login(value: &Value) -> bool {
    value["type"] == "auth_fail"
        || ["msg", "errorMsg", "error"].iter().any(|&key| {
            value[key].as_str().is_some_and(|s| {
                [
                    "請先登入",
                    "请先登入",
                    "请先登录",
                    "尚未登入",
                    "尚未登录",
                    "Authentication fail.",
                ]
                .iter()
                .any(|m| s.contains(m))
            })
        })
}

pub(crate) fn decode(ts: u64, mut envelope: Value) -> Result<Value> {
    let code = &envelope["code"];
    if code == 401 || code == "401" || requires_login(&envelope) {
        return Err(LoginRequired.into());
    }
    ensure!(
        code == 200 || code == "200",
        "JM {code}: {}",
        envelope["errorMsg"]
            .as_str()
            .or_else(|| envelope["msg"].as_str())
            .unwrap_or("request failed")
    );
    if let Some(msg) = envelope["errorMsg"].as_str() {
        ensure!(
            !msg.contains("失败")
                && !msg.contains("失敗")
                && !msg.to_ascii_lowercase().contains("failed"),
            "{msg}"
        );
    }
    let data = envelope
        .get_mut("data")
        .context("JM response missing data")?
        .take();
    let value = match data {
        Value::String(s) if s.is_ascii() && !s.is_empty() => decrypt(&s, digest(ts, DATA_KEY))?,
        other => other,
    };
    if requires_login(&value) {
        return Err(LoginRequired.into());
    }
    if let Some(msg) = value["errorMsg"].as_str().filter(|s| !s.is_empty()) {
        bail!("JM: {msg}");
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;
    use aes::cipher::BlockEncryptMut;
    use serde_json::json;

    #[test]
    fn wire_variants() {
        let ts = 1700566805;
        let java = Protocol::Java.headers(ts, "2.1.15", false, false);
        let python = Protocol::Python.headers(ts, "2.1.15", false, false);
        assert_eq!(java.1, "1700566805,");
        assert_eq!(python.1, "1700566805,2.1.15");
        assert_eq!(
            Protocol::Java.headers(ts, "2.1.15", true, false).1,
            python.1
        );
        assert_ne!(python.0, java.0);
        assert_ne!(java.0, Protocol::Java.headers(ts, "2.1.15", false, true).0);
    }

    #[test]
    fn mixed_wire_payloads() {
        for data in [
            json!(true),
            json!(false),
            json!("已追蹤"),
            json!({"status":"ok"}),
            json!(null),
            json!(""),
        ] {
            assert_eq!(decode(1, json!({"code":200,"data":data})).unwrap(), data);
        }
        for raw in [
            json!({"code":"401"}),
            json!({"code":200,"data":{"status":"fail","msg":"請先登入會員"}}),
        ] {
            assert!(decode(1, raw).unwrap_err().is::<LoginRequired>());
        }
        assert!(decode(1, json!({"code":200,"errorMsg":"修改失败","data":null})).is_err());
    }

    #[test]
    fn encrypted_payload_and_empty_list() {
        let key = digest(42, DATA_KEY);
        let cipher = ecb::Encryptor::<aes::Aes256>::new_from_slice(key.as_bytes()).unwrap();
        let mut buf = [0; 32];
        let plain = br#"{"id":"123"}"#;
        buf[..plain.len()].copy_from_slice(plain);
        let encrypted = cipher
            .encrypt_padded_mut::<Pkcs7>(&mut buf, plain.len())
            .unwrap();
        let envelope = json!({"code":200,"data":STANDARD.encode(encrypted)});
        assert_eq!(decode(42, envelope.clone()).unwrap()["id"], "123");
        assert!(decode(43, envelope).is_err());
        assert_eq!(
            decode(42, json!({"code":200,"data":[]})).unwrap(),
            json!([])
        );
        assert!(decode(42, json!({"code":401,"msg":"login"})).is_err());
    }
}
