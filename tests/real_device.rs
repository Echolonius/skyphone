//! Opt-in safe real-device test (ignored by default in CI):
//! `SKYPHONE_TEST_SERIAL=cd198c0 cargo test --test real_device -- --ignored --nocapture`
//!
//! Uses a local mock `/realtime/sd` WebRTC answerer and synthetic credentials only.
//! Simulates a stream drop by removing `adb forward` (never unplugs USB).

#![cfg(unix)]

use std::sync::Arc;
use std::time::Duration;

use axum::http::StatusCode;
use axum::routing::post;
use axum::{Json, Router};
use serde_json::{json, Value};
use skyphone::adb::Adb;
use skyphone::auth::AuthCredentials;
use skyphone::reconnect::ReconnectPolicy;
use skyphone::scrcpy::ScrcpyConfig;
use skyphone::skydive::{run_session, SessionOptions};
use tokio::sync::{mpsc, Mutex};
use webrtc::api::interceptor_registry::register_default_interceptors;
use webrtc::api::APIBuilder;
use webrtc::data_channel::RTCDataChannel;
use webrtc::interceptor::registry::Registry;
use webrtc::peer_connection::configuration::RTCConfiguration;
use webrtc::rtp_transceiver::rtp_codec::RTPCodecType;

#[tokio::test]
#[ignore = "requires SKYPHONE_TEST_SERIAL and a connected test device"]
async fn real_device_scrcpy_reconnects_after_forward_removal() {
    let _ = tracing_subscriber::fmt()
        .with_env_filter("skyphone=debug")
        .with_test_writer()
        .try_init();
    let Ok(serial) = std::env::var("SKYPHONE_TEST_SERIAL") else {
        eprintln!("SKYPHONE_TEST_SERIAL not set; skipping");
        return;
    };
    let adb = Adb::discover(None).expect("adb discovery");
    let tmp = tempfile::tempdir().unwrap();
    let auth_file = tmp.path().join("auth.json");
    skyphone::auth::save_credentials(
        &auth_file,
        &AuthCredentials {
            access_token: "synthetic-local-test-token".to_owned(),
            refresh_token: None,
            account_id: "local-test-account".to_owned(),
            expires_at: 4_102_444_800,
            plan_type: None,
            email: None,
        },
    )
    .unwrap();

    let forwards_before_drop = Arc::new(Mutex::new(Vec::<String>::new()));
    let forwards_snapshot = Arc::clone(&forwards_before_drop);

    let app = Router::new().route(
        "/realtime/sd",
        post(move |Json(body): Json<Value>| {
            let forwards_snapshot = Arc::clone(&forwards_snapshot);
            async move {
                let offer = body["transport"]["sdp"].as_str().unwrap().to_owned();
                match answer_once(offer, forwards_snapshot).await {
                    Ok(sdp) => (
                        StatusCode::CREATED,
                        Json(json!({"session":{"id":"real-local-mock"},"transport":{"sdp":sdp}})),
                    ),
                    Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({"err": e}))),
                }
            }
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let sd_url = format!("http://{}/realtime/sd", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });

    // Remove all skyphone adb forwards once at t=1.5s to force scrcpy video EOF safely.
    let adb_killer = adb.clone();
    let serial_killer = serial.clone();
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_millis(1500)).await;
        if let Ok(list) = adb_killer
            .output(&["-s", &serial_killer, "forward", "--list"])
            .await
        {
            for line in list.lines() {
                let mut cols = line.split_whitespace();
                let _s = cols.next();
                if let Some(local) = cols.next() {
                    if local.starts_with("tcp:") {
                        println!("[test] removing {local} to simulate stream drop");
                        let _ = adb_killer
                            .output(&["-s", &serial_killer, "forward", "--remove", local])
                            .await;
                    }
                }
            }
        }
    });

    let summary = tokio::time::timeout(
        Duration::from_secs(20),
        run_session(SessionOptions {
            text: Some("test reconnect".to_owned()),
            max_duration: Some(5.5),
            reconnect_policy: ReconnectPolicy::ScrcpyOnly,
            max_retries: 3,
            adaptive_bitrate: false,
            ..SessionOptions::for_device(
                adb.clone(),
                serial.clone(),
                ScrcpyConfig::default(),
                auth_file,
                sd_url,
            )
        }),
    )
    .await
    .expect("timed out")
    .expect("session failed");

    println!("[test] summary: {summary:?}");
    assert_eq!(summary.stop_reason, "max_duration");
    let forwards_after = adb
        .output(&["-s", &serial, "forward", "--list"])
        .await
        .unwrap();
    assert!(
        forwards_after.trim().is_empty(),
        "leftover forwards: {forwards_after}"
    );
    let procs = adb
        .shell(
            &serial,
            "for p in $(pidof app_process app_process32 app_process64 2>/dev/null); do grep -a -q 'scrcpy' /proc/$p/cmdline 2>/dev/null && echo $p; done",
        )
        .await
        .unwrap();
    assert!(
        procs.trim().is_empty(),
        "leftover scrcpy processes: {procs}"
    );
}

async fn answer_once(
    offer_sdp: String,
    forwards: Arc<Mutex<Vec<String>>>,
) -> Result<String, String> {
    let mut m = skyphone::media::webrtc::configure_media_engine().map_err(|e| e.to_string())?;
    let mut reg = Registry::new();
    reg = register_default_interceptors(reg, &mut m).map_err(|e| e.to_string())?;
    let api = APIBuilder::new()
        .with_media_engine(m)
        .with_interceptor_registry(reg)
        .build();
    let pc = Arc::new(
        api.new_peer_connection(RTCConfiguration::default())
            .await
            .map_err(|e| e.to_string())?,
    );
    let (dc_tx, mut dc_rx) = mpsc::unbounded_channel::<Arc<RTCDataChannel>>();
    pc.on_data_channel(Box::new(move |dc| {
        let dc_tx = dc_tx.clone();
        Box::pin(async move {
            let _ = dc_tx.send(dc);
        })
    }));
    pc.on_track(Box::new(move |track, _, _| {
        tokio::spawn(async move {
            let is_video = track.kind() == RTPCodecType::Video;
            let mut count = 0u64;
            let mut buf = vec![0u8; 1500];
            while track.read(&mut buf).await.is_ok() {
                if is_video {
                    count += 1;
                }
            }
            println!("[test] remote track ended (video_packets={count})");
        });
        Box::pin(async move {})
    }));
    pc.set_remote_description(
        webrtc::peer_connection::sdp::session_description::RTCSessionDescription::offer(offer_sdp)
            .map_err(|e| e.to_string())?,
    )
    .await
    .map_err(|e| e.to_string())?;
    let answer = pc.create_answer(None).await.map_err(|e| e.to_string())?;
    let mut gather = pc.gathering_complete_promise().await;
    pc.set_local_description(answer)
        .await
        .map_err(|e| e.to_string())?;
    let _ = tokio::time::timeout(Duration::from_secs(3), gather.recv()).await;
    let sdp = pc.local_description().await.unwrap().sdp;
    tokio::spawn(async move {
        let _ = &forwards;
        if let Some(dc) = dc_rx.recv().await {
            let (tx, mut rx) = mpsc::unbounded_channel::<()>();
            dc.on_open(Box::new(move || {
                let tx = tx.clone();
                Box::pin(async move {
                    let _ = tx.send(());
                })
            }));
            if rx.recv().await.is_some() {
                let _ = dc
                    .send_text(
                        json!({"type":"session.created","session":{"id":"real-local-mock"}})
                            .to_string(),
                    )
                    .await;
            }
        }
    });
    Ok(sdp)
}

#[tokio::test]
#[ignore = "requires SKYPHONE_TEST_SERIAL and a connected test device"]
async fn real_device_uiautomator_dumps_launcher_and_enriches_instruction() {
    let Ok(serial) = std::env::var("SKYPHONE_TEST_SERIAL") else {
        eprintln!("SKYPHONE_TEST_SERIAL not set; skipping");
        return;
    };
    let adb = Adb::discover(None).expect("adb discovery");
    let els = skyphone::uiautomator::dump_elements(&adb, &serial, 1440, 3168)
        .await
        .expect("uiautomator dump");
    assert!(!els.is_empty(), "expected launcher UI elements");
    println!("[test] parsed {} launcher elements", els.len());

    let tmp = tempfile::tempdir().unwrap();
    let auth_file = tmp.path().join("auth.json");
    skyphone::auth::save_credentials(
        &auth_file,
        &AuthCredentials {
            access_token: "synthetic-local-test-token".to_owned(),
            refresh_token: None,
            account_id: "local-test-account".to_owned(),
            expires_at: 4_102_444_800,
            plan_type: None,
            email: None,
        },
    )
    .unwrap();

    let captured_text = Arc::new(Mutex::new(String::new()));
    let captured_clone = Arc::clone(&captured_text);
    let app = Router::new().route(
        "/realtime/sd",
        post(move |Json(body): Json<Value>| {
            let captured = Arc::clone(&captured_clone);
            async move {
                let offer = body["transport"]["sdp"].as_str().unwrap().to_owned();
                let mut m = skyphone::media::webrtc::configure_media_engine().unwrap();
                let mut reg = Registry::new();
                reg = register_default_interceptors(reg, &mut m).unwrap();
                let api = APIBuilder::new()
                    .with_media_engine(m)
                    .with_interceptor_registry(reg)
                    .build();
                let pc = Arc::new(api.new_peer_connection(RTCConfiguration::default()).await.unwrap());
                let (dc_tx, mut dc_rx) = mpsc::unbounded_channel::<Arc<RTCDataChannel>>();
                pc.on_data_channel(Box::new(move |dc| {
                    let dc_tx = dc_tx.clone();
                    Box::pin(async move {
                        let _ = dc_tx.send(dc);
                    })
                }));
                pc.on_track(Box::new(move |track, _, _| {
                    tokio::spawn(async move {
                        let mut buf = vec![0u8; 1500];
                        while track.read(&mut buf).await.is_ok() {}
                    });
                    Box::pin(async move {})
                }));
                pc.set_remote_description(
                    webrtc::peer_connection::sdp::session_description::RTCSessionDescription::offer(offer).unwrap(),
                )
                .await
                .unwrap();
                let answer = pc.create_answer(None).await.unwrap();
                let mut gather = pc.gathering_complete_promise().await;
                pc.set_local_description(answer).await.unwrap();
                let _ = tokio::time::timeout(Duration::from_secs(3), gather.recv()).await;
                let sdp = pc.local_description().await.unwrap().sdp;
                tokio::spawn(async move {
                    let Some(dc) = dc_rx.recv().await else { return };
                    let (open_tx, mut open_rx) = mpsc::unbounded_channel::<()>();
                    dc.on_open(Box::new(move || {
                        let open_tx = open_tx.clone();
                        Box::pin(async move {
                            let _ = open_tx.send(());
                        })
                    }));
                    let dc_cb = Arc::clone(&dc);
                    let captured_for_msg = Arc::clone(&captured);
                    dc.on_message(Box::new(move |msg| {
                        let captured = Arc::clone(&captured_for_msg);
                        let dc = Arc::clone(&dc_cb);
                        Box::pin(async move {
                            if let Ok(v) = serde_json::from_slice::<Value>(&msg.data) {
                                if v["type"] == "input.text.append" {
                                    *captured.lock().await = v["text"].as_str().unwrap_or("").to_owned();
                                    let stop = json!({
                                        "type": "computer.commands",
                                        "batch_seq": 1,
                                        "updates": [{"op":"ready","command_id":"stop1","command":{"type":"computer.stop"}}]
                                    });
                                    let _ = dc.send_text(stop.to_string()).await;
                                }
                            }
                        })
                    }));
                    open_rx.recv().await;
                    let _ = dc.send_text(json!({"type":"session.created","session":{"id":"uia"}}).to_string()).await;
                    let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
                    while tokio::time::Instant::now() < deadline {
                        if captured.lock().await.is_empty() {
                            tokio::time::sleep(Duration::from_millis(50)).await;
                        } else {
                            break;
                        }
                    }
                    tokio::time::sleep(Duration::from_millis(300)).await;
                    let _ = pc.close().await;
                });
                (
                    StatusCode::CREATED,
                    Json(json!({"session":{"id":"uia"},"transport":{"sdp":sdp}})),
                )
            }
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let sd_url = format!("http://{}/realtime/sd", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });

    let summary = tokio::time::timeout(
        Duration::from_secs(15),
        run_session(SessionOptions {
            text: Some("inspect screen".to_owned()),
            uiautomator: true,
            ..SessionOptions::for_device(
                adb.clone(),
                serial.clone(),
                ScrcpyConfig::default(),
                auth_file,
                sd_url,
            )
        }),
    )
    .await
    .expect("timed out")
    .expect("session failed");
    assert_eq!(summary.stop_reason, "computer_stop");
    let text = captured_text.lock().await.clone();
    assert!(
        text.contains("[UIAutomator clickable elements"),
        "missing UIAutomator context: {text}"
    );
    println!(
        "[test] enriched instruction preview:\n{}",
        text.chars().take(400).collect::<String>()
    );
}

static CLI_REAL_DEVICE_LOCK: Mutex<()> = Mutex::const_new(());

#[tokio::test]
#[ignore = "spawns the real skyphone CLI binary (-s <serial>) against local mock_sd on harmless system apps"]
async fn real_device_cli_subprocess_controls_calculator_and_settings_with_short_s() {
    let Ok(serial) = std::env::var("SKYPHONE_TEST_SERIAL") else {
        eprintln!("SKYPHONE_TEST_SERIAL not set; skipping");
        return;
    };
    let _guard = CLI_REAL_DEVICE_LOCK.lock().await;
    let bin = env!("CARGO_BIN_EXE_skyphone");
    let adb = Adb::discover(None).unwrap();
    let is_oppo = serial == "cd198c0";

    let ver = tokio::process::Command::new(bin)
        .arg("--version")
        .output()
        .await
        .unwrap();
    assert!(ver.status.success());
    println!(
        "[cli] version: {}",
        String::from_utf8_lossy(&ver.stdout).trim()
    );

    let doc = tokio::process::Command::new(bin)
        .args(["doctor", "--json", "-s", &serial])
        .env("HTTPS_PROXY", "http://127.0.0.1:7890")
        .output()
        .await
        .unwrap();
    let doc_json: Value = serde_json::from_slice(&doc.stdout).expect("doctor --json stdout");
    let dev_check = doc_json["checks"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["id"] == "devices")
        .unwrap();
    assert_eq!(dev_check["status"], "ok", "{dev_check}");
    println!("[cli] doctor -s {serial}: {}", dev_check["message"]);

    let _ = adb.shell(&serial, "input keyevent 3").await;
    tokio::time::sleep(Duration::from_millis(500)).await;

    let dry = tokio::process::Command::new(bin)
        .args(["run", "-s", &serial, "--dry-run", "--dry-run-secs", "2"])
        .output()
        .await
        .unwrap();
    assert!(
        dry.status.success(),
        "dry-run failed: {}",
        String::from_utf8_lossy(&dry.stderr)
    );
    let dry_stdout = String::from_utf8_lossy(&dry.stdout);
    let dry_report: Value = serde_json::from_str(dry_stdout.lines().last().unwrap()).unwrap();
    assert!(dry_report["frames"].as_u64().unwrap() > 0);
    println!("[cli] dry-run -s {serial}: {dry_report}");

    let tmp = tempfile::tempdir().unwrap();
    let auth_file = tmp.path().join("auth.json");
    skyphone::auth::save_credentials(
        &auth_file,
        &AuthCredentials {
            access_token: "synthetic-cli-token".to_owned(),
            refresh_token: None,
            account_id: "local-cli-acct".to_owned(),
            expires_at: 4_102_444_800,
            plan_type: Some("pro".to_owned()),
            email: None,
        },
    )
    .unwrap();

    let info = adb.device_info(&serial, 1056).await.unwrap();
    let phys = info.size.effective().unwrap();
    let snap =
        skyphone::geometry::GeometrySnapshot::passthrough(info.stream_width, info.stream_height);

    // Phase 1: Calculator 7 x 8 = 56 via CLI `run -s <serial>` + local mock_sd.
    if is_oppo {
        let out = tokio::process::Command::new(bin)
            .args(["open", "com.coloros.calculator", "-s", &serial])
            .output()
            .await
            .unwrap();
        assert!(out.status.success());
        tokio::time::sleep(Duration::from_millis(1500)).await;
        let els = skyphone::uiautomator::dump_elements(&adb, &serial, phys.0, phys.1)
            .await
            .unwrap();
        let mut clicks = Vec::new();
        for (id, label) in [
            ("c_clear", "清除"),
            ("c_7", "7"),
            ("c_mul", "乘"),
            ("c_8", "8"),
            ("c_eq", "等于"),
        ] {
            let el = skyphone::uiautomator::find_element(&els, label).unwrap();
            let (wx, wy) = el.center_wire(phys.0, phys.1, &snap);
            clicks.push(json!({"op":"ready","command_id":id,"command":{
                "type":"computer.click","x":{"absolute":wx},"y":{"absolute":wy}
            }}));
        }
        clicks.push(json!({"op":"ready","command_id":"c_stop","command":{"type":"computer.stop"}}));
        let acks = run_cli_with_mock_sd(bin, &serial, &auth_file, "cli calc 7*8", clicks).await;
        println!(
            "[cli] calculator ACKs: {}",
            serde_json::to_string(&acks).unwrap()
        );
        let after = skyphone::uiautomator::dump_elements(&adb, &serial, phys.0, phys.1)
            .await
            .unwrap();
        assert!(
            after
                .iter()
                .any(|e| e.resource_id.contains("result") && e.text.contains("56")),
            "expected calculator result 56 via CLI: {after:?}"
        );
        println!("[cli] calculator result verified on foreground UI: 7×8 = 56");
    }

    // Phase 2: Settings search focus + ASCII & Chinese text + swipe via CLI subprocess.
    let out = tokio::process::Command::new(bin)
        .args(["open", "settings", "-s", &serial])
        .output()
        .await
        .unwrap();
    assert!(out.status.success());
    tokio::time::sleep(Duration::from_millis(1500)).await;
    let els = skyphone::uiautomator::dump_elements(&adb, &serial, phys.0, phys.1)
        .await
        .unwrap();
    let search_label = if is_oppo { "搜索" } else { "Search settings" };
    if let Some(el) = skyphone::uiautomator::find_element(&els, search_label) {
        let (wx, wy) = el.center_wire(phys.0, phys.1, &snap);
        let cmds = vec![
            json!({"op":"ready","command_id":"s_focus","command":{"type":"computer.click","x":{"absolute":wx},"y":{"absolute":wy}}}),
            json!({"op":"ready","command_id":"s_ascii","command":{"type":"computer.text","text":"SkyCLI"}}),
            json!({"op":"ready","command_id":"s_zh","command":{"type":"computer.text","text":"测试"}}),
            json!({"op":"ready","command_id":"s_swipe_down","command":{"type":"computer.scroll","x":{"absolute":240},"y":{"absolute":700},"dx":{"absolute":0},"dy":{"absolute":250}}}),
            json!({"op":"ready","command_id":"s_stop","command":{"type":"computer.stop"}}),
        ];
        let acks = run_cli_with_mock_sd(bin, &serial, &auth_file, "cli settings input", cmds).await;
        println!(
            "[cli] settings ACKs: {}",
            serde_json::to_string(&acks).unwrap()
        );
        let after = skyphone::uiautomator::dump_elements(&adb, &serial, phys.0, phys.1)
            .await
            .unwrap();
        let edit_texts: Vec<&str> = after
            .iter()
            .filter(|e| e.class.contains("EditText") && !e.text.is_empty())
            .map(|e| e.text.as_str())
            .collect();
        println!("[cli] settings EditText after CLI input: {edit_texts:?}");
        assert!(
            edit_texts
                .iter()
                .any(|t| t.contains("SkyCLI") && t.contains("测试")),
            "expected CLI-injected ASCII+Chinese in search box: {edit_texts:?}"
        );
    }

    // Restore launcher and verify zero residue.
    let _ = adb
        .shell(&serial, "input keyevent 4; input keyevent 3")
        .await;
    tokio::time::sleep(Duration::from_millis(500)).await;
    let fwds = adb
        .output(&["-s", &serial, "forward", "--list"])
        .await
        .unwrap();
    assert!(
        !fwds
            .lines()
            .any(|l| l.starts_with(&serial) && l.contains("localabstract:scrcpy_")),
        "leftover forwards: {fwds}"
    );
    let procs = adb.shell(&serial, "for p in $(pidof app_process app_process32 app_process64 2>/dev/null); do grep -a -q 'scrcpy' /proc/$p/cmdline 2>/dev/null && echo $p; done").await.unwrap();
    assert!(procs.trim().is_empty(), "leftover scrcpy pids: {procs}");
}

async fn run_cli_with_mock_sd(
    bin: &str,
    serial: &str,
    auth_file: &std::path::Path,
    prompt: &str,
    commands: Vec<Value>,
) -> Vec<Value> {
    let acks = Arc::new(Mutex::new(Vec::<Value>::new()));
    let acks_srv = Arc::clone(&acks);
    let app = Router::new().route(
        "/realtime/sd",
        post(move |Json(body): Json<Value>| {
            let acks = Arc::clone(&acks_srv);
            let commands = commands.clone();
            async move {
                assert_eq!(body["session"]["computer"]["platform"], "macos");
                let offer = body["transport"]["sdp"].as_str().unwrap().to_owned();
                let mut m = skyphone::media::webrtc::configure_media_engine_for_codec(
                    skyphone::scrcpy::VideoCodec::H264,
                )
                .unwrap();
                let mut reg = Registry::new();
                reg = register_default_interceptors(reg, &mut m).unwrap();
                let api = APIBuilder::new()
                    .with_media_engine(m)
                    .with_interceptor_registry(reg)
                    .build();
                let pc = Arc::new(api.new_peer_connection(RTCConfiguration::default()).await.unwrap());
                let (dc_tx, mut dc_rx) = mpsc::unbounded_channel::<Arc<RTCDataChannel>>();
                pc.on_data_channel(Box::new(move |dc| {
                    let dc_tx = dc_tx.clone();
                    Box::pin(async move {
                        let _ = dc_tx.send(dc);
                    })
                }));
                pc.on_track(Box::new(move |track, _, _| {
                    tokio::spawn(async move {
                        let is_video = track.kind() == RTPCodecType::Video;
                        let mut count = 0u64;
                        let mut buf = vec![0u8; 1500];
                        while track.read(&mut buf).await.is_ok() {
                            if is_video {
                                count += 1;
                            }
                        }
                        if is_video {
                            println!("[cli-mock_sd] remote video track ended (rtp_packets={count})");
                        }
                    });
                    Box::pin(async move {})
                }));
                pc.set_remote_description(
                    webrtc::peer_connection::sdp::session_description::RTCSessionDescription::offer(offer).unwrap(),
                )
                .await
                .unwrap();
                let answer = pc.create_answer(None).await.unwrap();
                let mut gather = pc.gathering_complete_promise().await;
                pc.set_local_description(answer).await.unwrap();
                let _ = tokio::time::timeout(Duration::from_secs(3), gather.recv()).await;
                let sdp = pc.local_description().await.unwrap().sdp;
                tokio::spawn(async move {
                    let Some(dc) = dc_rx.recv().await else { return };
                    let (open_tx, mut open_rx) = mpsc::unbounded_channel::<()>();
                    dc.on_open(Box::new(move || {
                        let open_tx = open_tx.clone();
                        Box::pin(async move {
                            let _ = open_tx.send(());
                        })
                    }));
                    let (ack_tx, mut ack_rx) = mpsc::unbounded_channel::<Value>();
                    dc.on_message(Box::new(move |msg| {
                        let ack_tx = ack_tx.clone();
                        Box::pin(async move {
                            if let Ok(v) = serde_json::from_slice::<Value>(&msg.data) {
                                if v["type"] == "computer.command.results" {
                                    let _ = ack_tx.send(v);
                                }
                            }
                        })
                    }));
                    if open_rx.recv().await.is_none() {
                        return;
                    }
                    let _ = dc.send_text(json!({"type":"session.created","session":{"id":"cli-mock"}}).to_string()).await;
                    tokio::time::sleep(Duration::from_millis(800)).await;
                    let msg = json!({
                        "type": "computer.commands",
                        "batch_seq": 1,
                        "updates": commands,
                    });
                    let _ = dc.send_text(msg.to_string()).await;
                    if let Ok(Some(ack)) = tokio::time::timeout(Duration::from_secs(6), ack_rx.recv()).await {
                        acks.lock().await.push(ack);
                    }
                    tokio::time::sleep(Duration::from_millis(300)).await;
                    let _ = pc.close().await;
                });
                (
                    StatusCode::CREATED,
                    Json(json!({"session":{"id":"cli-mock"},"transport":{"sdp":sdp}})),
                )
            }
        }),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let sd_url = format!("http://{}/realtime/sd", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });

    let out = tokio::time::timeout(
        Duration::from_secs(25),
        tokio::process::Command::new(bin)
            .args([
                "--auth-file",
                auth_file.to_str().unwrap(),
                "--sd-url",
                &sd_url,
                "run",
                "-s",
                serial,
                "--text",
                prompt,
                "--once",
                "--max-duration",
                "18",
                "--no-adaptive-bitrate",
            ])
            .env("NO_PROXY", "127.0.0.1,localhost")
            .kill_on_drop(true)
            .output(),
    )
    .await
    .expect("CLI subprocess timed out")
    .unwrap();
    let stdout = String::from_utf8_lossy(&out.stdout);
    let stderr = String::from_utf8_lossy(&out.stderr);
    println!(
        "[cli] exit={} stdout:\n{stdout}\nstderr:\n{stderr}",
        out.status
    );
    assert!(out.status.success(), "CLI failed: {stderr}");
    assert!(
        stdout.contains("Session ended (computer_stop)"),
        "expected clean computer_stop exit: {stdout}"
    );
    let captured = acks.lock().await.clone();
    assert_eq!(captured.len(), 1, "expected one ACK batch");
    let results = captured[0]["results"].as_array().unwrap();
    assert!(results
        .iter()
        .all(|r| r["status"] == "succeeded" && r["timestamp"].is_number()));
    assert!(captured[0].get("batch_seq").is_none());
    captured
}
