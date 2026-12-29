//! Scripted loopback responses exercise request ordering without a live account.
use super::*;
use serde_json::json;
use std::io::{BufRead, BufReader, Cursor, Read, Write};
use std::net::TcpListener;

fn fixture(
    script: impl FnOnce(&str) -> Vec<(&'static str, Vec<u8>)>,
) -> (Client, std::thread::JoinHandle<Vec<String>>) {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let origin = format!("http://{}", listener.local_addr().unwrap());
    let replies = script(&origin);
    let worker = std::thread::spawn(move || {
        let mut requests = vec![];
        for (expected, body) in replies {
            let (mut socket, _) = listener.accept().unwrap();
            socket
                .set_read_timeout(Some(Duration::from_secs(3)))
                .unwrap();
            let mut reader = BufReader::new(&socket);
            let mut request = String::new();
            while !request.ends_with("\r\n\r\n") {
                assert!(reader.read_line(&mut request).unwrap() > 0);
            }
            assert!(
                request.starts_with(expected),
                "unexpected request: {request}"
            );
            let len = request
                .lines()
                .find_map(|s| s.strip_prefix("content-length: "))
                .unwrap_or("0")
                .parse()
                .unwrap();
            let mut form = vec![0; len];
            reader.read_exact(&mut form).unwrap();
            request.push_str(&String::from_utf8(form).unwrap());
            requests.push(request);
            write!(
                socket,
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            )
            .unwrap();
            socket.write_all(&body).unwrap();
        }
        requests
    });
    let http = reqwest::Client::builder().no_proxy().build().unwrap();
    let mut client = Client::new(http, origin, Protocol::Java);
    client.image_http.set(client.http.clone()).unwrap();
    client.image_hosts = vec!["127.0.0.1".into()];
    (client, worker)
}

fn ok(data: Value) -> Vec<u8> {
    json!({"code":200,"data":data}).to_string().into_bytes()
}

#[tokio::test]
async fn profile_is_not_a_write_receipt() -> Result<()> {
    let (client, worker) = fixture(|_| {
        vec![
            (
                "GET /useredit/7",
                ok(
                    json!({"nickName":"test","status":"0","password":"hidden","password_confirm":"hidden"}),
                ),
            ),
            (
                "GET /useredit/7",
                ok(json!({"status":"fail","msg":"unavailable"})),
            ),
        ]
    });
    let profile = client.user_profile(7).await?;
    assert_eq!(profile["status"], "0");
    assert_eq!(profile["nickName"], "test");
    assert!(profile.get("password_confirm").is_none());
    assert!(profile.get("password").is_none());
    assert!(client.user_profile(7).await.is_err());
    worker.join().unwrap();
    Ok(())
}

#[tokio::test]
async fn concurrent_page_reads_share_metadata_and_logout_invalidates_it() -> Result<()> {
    let (client, worker) = fixture(|_| {
        vec![
            (
                "GET /chapter?id=9",
                ok(json!({"scramble_id":220980,"images":["one.png","two.png"]})),
            ),
            (
                "GET /chapter?id=9",
                ok(json!({"scramble_id":220980,"images":["new.png"]})),
            ),
        ]
    });
    let (left, right) = tokio::try_join!(client.page_at(9, 0), client.page_at(9, 1))?;
    assert!(left.url.ends_with("/one.png") && right.url.ends_with("/two.png"));
    assert!(client.page_at(9, 2).await.is_err());
    client.logout_local().await;
    assert!(client.page_at(9, 0).await?.url.ends_with("/new.png"));
    worker.join().unwrap();
    Ok(())
}

#[tokio::test]
async fn incomplete_chapter_uses_an_independent_guest_route() -> Result<()> {
    let (mut client, first) =
        fixture(|_| vec![("GET /chapter?id=12", ok(json!({"name":"book","images":[]})))]);
    let (backup, second) = fixture(|_| {
        vec![(
            "GET /chapter?id=12",
            ok(json!({"scramble_id":220980,"images":["good.jpg"]})),
        )]
    });
    client
        .state
        .write()
        .await
        .cookies
        .insert("route".into(), "first".into());
    client.alternate = Some(OnceCell::new_with(Some(Box::new(backup))));
    assert!(client.page_at(12, 0).await?.url.ends_with("/good.jpg"));
    assert!(first.join().unwrap()[0].contains("route=first"));
    assert!(!second.join().unwrap()[0].contains("route=first"));
    Ok(())
}

#[tokio::test]
async fn renew_reads_only_and_clear_session_on_logout_failure() -> Result<()> {
    let expired = json!({"code":401}).to_string().into_bytes();
    let (client, worker) = fixture(|_| {
        vec![
            (
                "POST /login",
                ok(json!({"username":"test","uid":7,"s":"one","jwttoken":"first"})),
            ),
            ("GET /album_sertracking?id=9", expired.clone()),
            (
                "POST /login",
                ok(json!({"username":"test","uid":"7","s":"two","jwttoken":"next"})),
            ),
            ("GET /album_sertracking?id=9", ok(json!(true))),
            ("POST /tag_block", ok(json!({"status":"ok"}))),
            ("POST /favorite ", expired.clone()),
            ("POST /logout", expired),
        ]
    });
    client.login("test", "local-only").await?;
    assert!(client.is_album_tracked(9).await?);
    assert_eq!(client.user_id().await, Some(7));
    assert!(!serde_json::to_string(&client.session().await)?.contains("local-only"));
    client.set_blocked_tags(&["A", "B"]).await?;
    assert!(client
        .toggle_favorite(9)
        .await
        .unwrap_err()
        .is::<LoginRequired>());
    assert!(client.logout().await.is_err());
    assert!(client.user_id().await.is_none());
    let req = worker.join().unwrap();
    assert!(req[1].contains("AVS=one"));
    assert!(!req[2].contains("AVS="));
    assert!(req[3].contains("AVS=two") && req[3].contains("Bearer next"));
    assert!(req[4].contains("application/json") && req[4].ends_with(r#"{"tags":["A","B"]}"#));
    assert!(req[6].contains("AVS=two"));
    Ok(())
}

#[cfg(feature = "files")]
#[tokio::test]
async fn resume_after_interrupted_chapter() -> Result<()> {
    let mut image = Cursor::new(Vec::new());
    image::RgbaImage::new(2, 2).write_to(&mut image, image::ImageFormat::Png)?;
    let png = image.into_inner();
    let (client, worker) = fixture(|origin| {
        let meta = ok(
            json!({"scramble_id":220980,"images":[format!("{origin}/1.png"),format!("{origin}/2.png")]}),
        );
        vec![
            (
                "GET /chapter?id=12",
                ok(
                    json!({"scramble_id":220980,"images":[format!("{origin}/1.png"),"https://127.0.0.1:0/2.png"]}),
                ),
            ),
            ("GET /1.png", png.clone()),
            ("GET /chapter?id=12", meta),
            ("GET /2.png", png),
        ]
    });
    let dir = tempfile::tempdir()?;
    let options = images::DownloadOptions {
        resume: true,
        concurrency: 1,
    };
    assert!(client
        .download_chapter_with(12, dir.path(), options, |_| {})
        .await
        .is_err());
    assert!(!dir.path().join("00002.png").exists());
    let mut progress = vec![];
    let paths = client
        .download_chapter_with(12, dir.path(), options, |p| {
            progress.push((p.page, p.reused))
        })
        .await?;
    assert_eq!(progress, [(1, true), (2, false)]);
    assert_eq!(paths.len(), 2);
    assert!(paths.iter().all(|p| p.is_file()));
    worker.join().unwrap();
    Ok(())
}

#[tokio::test]
async fn account_writes_use_expected_forms() -> Result<()> {
    let (client, worker) = fixture(|_| {
        vec![
            ("POST /comment ", ok(json!({"status":"ok","cid":"23"}))),
            ("POST /comment ", ok(json!({"status":"ok","cid":"24"}))),
            ("POST /comment_vote ", ok(json!({"status":"ok"}))),
            ("POST /comment_vote ", ok(json!({"status":"ok"}))),
            ("POST /comment_delete ", ok(json!({"status":"ok"}))),
            ("POST /watch_list ", ok(json!(null))),
            ("POST /daily_chk ", ok(json!({"msg":"補簽成功"}))),
            ("POST /like ", ok(json!({"code":200,"status":"success"}))),
            ("POST /useredit/7 ", ok(json!({"status":"ok"}))),
            (
                "GET /useredit/7",
                ok(json!({"username":"test","nickName":"B"})),
            ),
        ]
    });
    client.post_comment(9, "a & b", None).await?;
    client.post_comment(9, "reply", Some(23)).await?;
    client.like_comment(23).await?;
    client.vote_comment(23, false).await?;
    client.delete_comment(24, Some(9)).await?;
    client.delete_history(9).await?;
    client.makeup_sign_in(7, 4, "2026-12-01").await?;
    client.toggle_like(9).await?;
    let p = client
        .edit_user_profile(7, &[("nickname", "B".into())])
        .await?;
    assert_eq!(p["nickName"], "B");
    let requests = worker.join().unwrap();
    let expected = [
        "aid=9&comment=a+%26+b&comment_id=0",
        "aid=9&comment=reply&comment_id=23",
        "comment_id=23&vote_type=up",
        "comment_id=23&vote_type=down",
        "comment_id=24&aid=9",
        "id=9",
        "user_id=7&daily_id=4&date=2026-12-01",
        "id=9",
        "nickname=B",
    ];
    for (req, form) in requests.iter().zip(expected) {
        assert_eq!(req.split_once("\r\n\r\n").unwrap().1, form);
    }
    Ok(())
}

#[tokio::test]
async fn notification_receipts_match_the_requested_state() -> Result<()> {
    let (client, worker) = fixture(|_| {
        vec![
            ("POST /notifications ", ok(json!("改成未讀"))),
            ("POST /notifications ", ok(json!("改成已讀"))),
            ("POST /notifications ", ok(json!("改成未讀"))),
            ("POST /notifications ", ok(json!({"status":"fail"}))),
        ]
    });
    client.mark_notification("1", false).await?;
    client.mark_notification("1", true).await?;
    assert!(client.mark_notification("1", true).await.is_err());
    assert!(client.mark_notification("1", false).await.is_err());
    let requests = worker.join().unwrap();
    assert!(requests[0].ends_with("id=1&read=0"));
    assert!(requests[1].ends_with("id=1&read=1"));
    Ok(())
}
