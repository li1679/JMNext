//! Account transitions commit a fully authenticated candidate. Android persists
//! the returned identity, and supplies its local date so midnight follows the
//! device's time zone rather than the native runtime's UTC day.
use super::{connect, encode, info, model, Instance, CURRENT, TRANSITION};
use crate::store::DB;
use anyhow::{ensure, Context, Result};
use bytes::Bytes;
use jm_source::{account::CheckIn, Client, Session};
use rusqlite::{params, Connection, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::sync::Mutex;

#[derive(Clone, Default)]
pub(super) struct Account {
    // A route refresh for the same UID may share this one-day receipt. None
    // of the client, image, home or shelf caches are inherited on a swap.
    calendar: Arc<Mutex<Option<Day>>>,
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub(super) enum Command {
    Login {
        username: String,
        password: String,
    },
    Restore {
        uid: u64,
        username: String,
        password: String,
        session: Option<Session>,
    },
    Reconnect,
    Logout,
    Daily {
        db: String,
        uid: u64,
        today: String,
    },
    CheckIn {
        db: String,
        uid: u64,
        daily: u64,
        today: String,
        midnight: u64,
        automatic: bool,
    },
}

pub(super) async fn execute(command: Command) -> Result<Bytes> {
    match command {
        Command::Login { username, password } => {
            let _swap = TRANSITION.lock().await;
            login(username, password, None).await
        }
        Command::Restore {
            uid,
            username,
            password,
            session,
        } => {
            let _swap = TRANSITION.lock().await;
            ensure!(uid > 0, "缺少登录账号");
            if let Some(session) = session {
                let resume = Client::resume_user(session, uid, username.clone(), password.clone());
                if let Ok(Ok(client)) = tokio::time::timeout(Duration::from_secs(12), resume).await
                {
                    return publish(client, None).await;
                }
            }
            // The previous route or session may expire. Try credentials once;
            // never replace an existing identity with an unverified candidate.
            login(username, password, Some(uid)).await
        }
        Command::Reconnect => {
            let _swap = TRANSITION.lock().await;
            let previous = CURRENT.lock().await.clone();
            let next = match previous {
                Some(active) => active.client.reselect().await?,
                None => Client::connect().await?,
            };
            publish(next, None).await
        }
        Command::Logout => {
            let old = {
                let _swap = TRANSITION.lock().await;
                CURRENT.lock().await.take()
            };
            if let Some(old) = old {
                old.client.logout().await?;
            }
            encode(())
        }
        Command::Daily { db, uid, today } => {
            let instance = owner(uid).await?;
            let started = Instant::now();
            let mut calendar = instance.account.calendar.lock().await;
            if let Some(day) = calendar.as_ref() {
                // Coalesce reads waiting for the same response. A successful
                // POST also publishes its calendar without waiting for replicas.
                let new_receipt = matches!(day.status, Status::Signed(Some(_)))
                    && day.updated.elapsed() < Duration::from_secs(2);
                if day.date == today && (day.updated >= started || new_receipt) {
                    ensure_current(CURRENT.lock().await.as_ref(), &instance)?;
                    return day.view(uid);
                }
            }
            let raw = instance.client.sign_in_data(uid).await?;
            let mut day = Day::read(raw, today, calendar.as_ref())?;
            let key = day.key(uid)?;
            let previous = DB.run(db, move |db| key.lookup(db)).await?;
            day.merge(previous);
            let result = day.view(uid)?;
            let active = CURRENT.lock().await;
            ensure_current(active.as_ref(), &instance)?;
            *calendar = Some(day);
            Ok(result)
        }
        Command::CheckIn {
            db,
            uid,
            daily,
            today,
            midnight,
            automatic,
        } => {
            let instance = owner(uid).await?;
            let mut calendar = instance.account.calendar.lock().await;
            let day = calendar.as_mut().context("请先刷新签到日历")?;
            // A swap can occur while waiting for a GET. Acquire the transition
            // lock only for a write; re-check the instance after acquiring it.
            let _swap = TRANSITION.lock().await;
            ensure_current(CURRENT.lock().await.as_ref(), &instance)?;
            ensure!(
                SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs() < midnight,
                "签到日期已变更，请刷新日历"
            );
            if let Some(receipt) = day.begin(&today, daily, automatic)? {
                return encode(receipt);
            }
            // Commit intent before the socket write. A process death after
            // POST leaves a manual-only receipt, not an automatic retry.
            let key = day.key(uid)?;
            DB.run(db, move |db| key.reserve(db, automatic)).await?;
            ensure!(
                SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs() < midnight,
                "签到日期已变更，请刷新日历"
            );
            let response = instance.client.sign_in(uid, daily).await?;
            let message = day.confirm(response);
            let key = day.key(uid)?;
            let copy = message.clone();
            if DB.run_open(move |db| key.confirm(db, &copy)).await.is_err() {
                return encode(format!("{message}，本机未能保存回执"));
            }
            encode(message)
        }
    }
}

async fn login(username: String, password: String, expected: Option<u64>) -> Result<Bytes> {
    let previous = CURRENT.lock().await.clone();
    let client = match previous {
        Some(active) => active.client.for_login().await,
        None => connect().await?,
    };
    let profile = client.login(&username, &password).await?;
    if let Some(uid) = expected {
        ensure!(
            client.user_id().await == Some(uid),
            "登录账号与本地记录不符"
        );
    }
    publish(client, Some(model::user(&profile))).await
}

// Called only under TRANSITION. The UI must be able to represent the returned
// UID before the candidate is installed; model::user maps IDs to Kotlin Int.
async fn publish(client: Client, profile: Option<Value>) -> Result<Bytes> {
    let uid = client.user_id().await.unwrap_or(0);
    ensure!(uid <= i32::MAX as u64, "账号编号超出范围");
    let reply = encode(json!({
        "profile":profile, "uid":uid, "session":client.session().await,
        "host":format!("https://{}",client.image_hosts()[0]), "info":info(&client)
    }))?;
    let mut next = Instance::new(client);
    let previous = CURRENT.lock().await.clone();
    if let Some(old) = previous {
        if uid > 0 && old.client.user_id().await == Some(uid) {
            Arc::get_mut(&mut next).expect("fresh instance").account = old.account.clone();
        }
    }
    *CURRENT.lock().await = Some(next);
    Ok(reply)
}

async fn owner(uid: u64) -> Result<Arc<Instance>> {
    let instance = CURRENT.lock().await.clone().context("请先登录")?;
    ensure!(
        uid > 0 && instance.client.user_id().await == Some(uid),
        "账号已切换"
    );
    Ok(instance)
}

fn ensure_current(active: Option<&Arc<Instance>>, instance: &Arc<Instance>) -> Result<()> {
    ensure!(
        active.is_some_and(|active| Arc::ptr_eq(active, instance)),
        "会话已切换"
    );
    Ok(())
}

struct Key {
    uid: u64,
    event: u64,
    date: String,
}

impl Key {
    fn lookup(&self, db: &Connection) -> Result<Option<Status>> {
        db.execute_batch(
            "CREATE TABLE IF NOT EXISTS checkin (
            uid INTEGER NOT NULL, event INTEGER NOT NULL, day TEXT NOT NULL, receipt TEXT,
            PRIMARY KEY(uid,event,day)
        ) WITHOUT ROWID;",
        )?;
        Ok(db
            .query_row(
                "SELECT receipt FROM checkin WHERE uid=? AND event=? AND day=?",
                params![self.uid, self.event, self.date],
                |r| {
                    Ok(match r.get::<_, Option<String>>(0)? {
                        Some(text) => Status::Signed(Some(text)),
                        None => Status::ManualOnly,
                    })
                },
            )
            .optional()?)
    }

    fn reserve(&self, db: &Connection, automatic: bool) -> Result<()> {
        let changed = db.execute(
            "INSERT INTO checkin(uid,event,day) VALUES(?,?,?)
            ON CONFLICT(uid,event,day) DO NOTHING",
            params![self.uid, self.event, self.date],
        )?;
        if changed == 0 {
            ensure!(
                !automatic && matches!(self.lookup(db)?, Some(Status::ManualOnly)),
                "签到状态已变更，请刷新日历"
            );
        }
        Ok(())
    }

    fn confirm(&self, db: &Connection, receipt: &str) -> Result<()> {
        let changed = db.execute(
            "UPDATE checkin SET receipt=? WHERE uid=? AND event=? AND day=?",
            params![receipt, self.uid, self.event, self.date],
        )?;
        ensure!(changed == 1, "缺少签到记录");
        Ok(())
    }
}

enum Status {
    Ready,
    // Set *before* POST: cancellation or a missing receipt cannot turn an
    // unknown write back into an automatic retry.
    Unconfirmed,
    ManualOnly,
    Signed(Option<String>),
}

struct Day {
    date: String,
    number: u32,
    calendar: Value,
    status: Status,
    updated: Instant,
}

impl Day {
    fn read(raw: Value, date: String, previous: Option<&Self>) -> Result<Self> {
        let (month, day) = date.rsplit_once('-').context("日期无效")?;
        let number = day.parse::<u32>()?;
        ensure!((1..=31).contains(&number), "日期无效");
        let calendar = model::daily(raw, month);
        let known = &calendar["dateMap"][number.to_string()]["isSign"];
        let previous = previous
            .filter(|d| d.date == date && d.calendar["dailyId"] == calendar["dailyId"])
            .map(|d| &d.status);
        let status = match previous {
            Some(Status::Signed(text)) => Status::Signed(text.clone()),
            _ if known.as_bool() == Some(true) => Status::Signed(None),
            Some(Status::ManualOnly | Status::Unconfirmed) => Status::ManualOnly,
            _ => Status::Ready,
        };
        Ok(Self {
            date,
            number,
            calendar,
            status,
            updated: Instant::now(),
        })
    }

    fn key(&self, uid: u64) -> Result<Key> {
        let event = self.calendar["dailyId"]
            .as_u64()
            .context("签到活动编号无效")?;
        Ok(Key {
            uid,
            event,
            date: self.date.clone(),
        })
    }

    fn merge(&mut self, persisted: Option<Status>) {
        match persisted {
            Some(Status::Signed(receipt)) => self.status = Status::Signed(receipt),
            Some(Status::ManualOnly) if matches!(self.status, Status::Ready) => {
                self.status = Status::ManualOnly
            }
            _ => (),
        }
    }

    fn auto_allowed(&self) -> bool {
        matches!(self.status, Status::Ready)
            && self.calendar["dateMap"][self.number.to_string()]["isSign"].as_bool() == Some(false)
    }

    fn begin(&mut self, date: &str, daily: u64, automatic: bool) -> Result<Option<String>> {
        ensure!(
            self.date == date && self.calendar["dailyId"] == daily,
            "签到日期已变更，请刷新日历"
        );
        if let Status::Signed(text) = &self.status {
            return Ok(Some(text.clone().unwrap_or_else(|| "已签到".to_owned())));
        }
        ensure!(
            !matches!(self.status, Status::Unconfirmed),
            "签到结果待确认，请先刷新日历"
        );
        ensure!(
            !automatic || self.auto_allowed(),
            "无法确认今日签到状态，请手动签到"
        );
        self.status = Status::Unconfirmed;
        Ok(None)
    }

    fn confirm(&mut self, response: CheckIn) -> String {
        let message = match response {
            CheckIn::AlreadySigned => "已签到".to_owned(),
            CheckIn::Signed {
                coins: Some(coins),
                exp: Some(exp),
            } => format!("签到成功 · +{coins} 币  +{exp} 经验"),
            CheckIn::Signed { .. } => "签到成功".to_owned(),
        };
        self.status = Status::Signed(Some(message.clone()));
        self.updated = Instant::now();
        message
    }

    fn view(&self, uid: u64) -> Result<Bytes> {
        let mut data = self.calendar.clone();
        data["owner"] = uid.into();
        data["asOf"] = self.date.clone().into();
        data["autoAllowed"] = self.auto_allowed().into();
        let signed = matches!(self.status, Status::Signed(_));
        data["signedToday"] = signed.into();
        if let Status::Signed(text) = &self.status {
            data["receipt"] = json!(text);
            let entry = &mut data["dateMap"][self.number.to_string()];
            if entry.is_null() {
                *entry = json!({"date":self.date, "hasExtraBonus":false});
            }
            entry["isSign"] = true.into();
        }
        let end = if signed { self.number } else { self.number - 1 };
        let streak = (1..=end)
            .rev()
            .take_while(|n| data["dateMap"][n.to_string()]["isSign"] == true)
            .count();
        data["monthlyStreak"] = streak.into();
        encode(data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn restart_keeps_pending_or_confirmed_receipts_scoped_to_uid_event_and_day() -> Result<()> {
        let db = Connection::open_in_memory()?;
        let date = "2026-12-02";
        let raw = json!({"daily_id":3,"record":[[{"date":date,"signed":false}]]});
        let day = Day::read(raw.clone(), date.into(), None)?;
        let key = day.key(8)?;
        assert!(key.lookup(&db)?.is_none());
        key.reserve(&db, true)?;
        let mut fresh = Day::read(raw.clone(), date.into(), None)?;
        fresh.merge(key.lookup(&db)?);
        assert!(!fresh.auto_allowed());
        assert!(key.reserve(&db, true).is_err());
        key.reserve(&db, false)?;
        key.confirm(&db, "成功")?;
        let mut restored = Day::read(raw, date.into(), None)?;
        restored.merge(key.lookup(&db)?);
        assert_eq!(restored.begin(date, 3, true)?.as_deref(), Some("成功"));
        assert!(restored.key(9)?.lookup(&db)?.is_none());
        let other = Day::read(
            json!({"daily_id":4,"record":[[{"date":date,"signed":false}]]}),
            date.into(),
            Some(&restored),
        )?;
        assert!(other.auto_allowed());
        assert!(other.key(8)?.lookup(&db)?.is_none());
        assert!(Key {
            date: "2026-12-03".into(),
            ..key
        }
        .lookup(&db)?
        .is_none());
        Ok(())
    }

    #[test]
    fn receipt_overrides_a_lagging_calendar_only_for_its_day() -> Result<()> {
        let today = "2026-12-29";
        let raw = json!({"daily_id":5,"record":[[
            {"date":"2026-12-26","signed":true},
            {"date":"2026-12-28","signed":true},
            {"date":today,"signed":false,"bonus":true},
            {"date":"2026-12-30","signed":false}
        ]]});
        let mut day = Day::read(raw.clone(), today.into(), None)?;
        assert!(day.auto_allowed());
        assert!(day.begin(today, 5, true)?.is_none());
        assert!(day.begin(today, 5, false).is_err());
        let receipt = day.confirm(CheckIn::Signed {
            coins: Some(6),
            exp: Some(9),
        });
        let mut lag = Day::read(raw.clone(), today.into(), Some(&day))?;
        assert_eq!(lag.begin(today, 5, false)?, Some(receipt.clone()));
        let view: Value = serde_json::from_slice(&lag.view(42)?)?;
        assert_eq!(view["owner"], 42);
        assert_eq!(view["asOf"], today);
        assert_eq!(view["dateMap"]["29"]["isSign"], true);
        assert_eq!(view["dateMap"]["29"]["hasExtraBonus"], true);
        assert_eq!(view["monthlyStreak"], 2);
        assert_eq!(view["receipt"], receipt);
        assert_eq!(view["autoAllowed"], false);
        assert!(lag.begin("2026-12-30", 5, true).is_err());
        let next = Day::read(raw, "2026-12-30".into(), Some(&lag))?;
        assert!(next.auto_allowed());
        Ok(())
    }

    #[test]
    fn uncertain_writes_need_a_fresh_calendar_and_manual_action() -> Result<()> {
        let today = "2026-12-01";
        let missing = Day::read(json!({"daily_id":3}), today.into(), None)?;
        assert!(!missing.auto_allowed());
        let raw = json!({"daily_id":3,"record":[[{"date":today,"signed":false}]]});
        let mut day = Day::read(raw.clone(), today.into(), None)?;
        assert!(day.begin(today, 4, true).is_err());
        assert!(day.begin(today, 3, false)?.is_none());
        assert!(day.begin(today, 3, true).is_err());
        let mut refreshed = Day::read(raw, today.into(), Some(&day))?;
        assert!(!refreshed.auto_allowed());
        assert!(refreshed.begin(today, 3, true).is_err());
        assert!(refreshed.begin(today, 3, false)?.is_none());
        assert_eq!(refreshed.confirm(CheckIn::AlreadySigned), "已签到");
        Ok(())
    }
}
