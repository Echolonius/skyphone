//! Generates a deterministic browser-harness fixture directly from the Rust core
//! (`LocaleBundle` + `derive_view`) when `SKYPHONE_WRITE_UI_FIXTURE=1`.
//! Never contacts ChatGPT/Skydive or real accounts.

use std::collections::BTreeMap;
use std::fs;
use std::path::PathBuf;

use serde_json::json;
use skyphone::i18n::{LocaleBundle, SUPPORTED_LOCALES};

use crate::config::Preferences;
use crate::error::AppError;
use crate::state::{
    ActionEvent, AppPhase, AppSnapshot, AuthSnapshot, DeviceSummary, TelemetrySnapshot,
};
use crate::view::derive_view;

const FIXED_NOW_MS: f64 = 1_800_000_000_000.0;

fn android_device() -> DeviceSummary {
    DeviceSummary {
        id: "cd198c0".to_owned(),
        platform: "android".to_owned(),
        name: "PHY110".to_owned(),
        detail: "Android 15 · USB".to_owned(),
        os_version: Some("15".to_owned()),
        is_simulator: false,
        width: 480,
        height: 1056,
        status: "online".to_owned(),
        connection: "usb".to_owned(),
    }
}

fn localize_devices(devices: &mut [DeviceSummary], bundle: &LocaleBundle) {
    for d in devices {
        d.detail = d.localized_detail(&bundle.locale);
    }
}

fn unauthorized_device() -> DeviceSummary {
    DeviceSummary {
        id: "R58M-unauth".to_owned(),
        platform: "android".to_owned(),
        name: "Pixel 9 Pro".to_owned(),
        status: "unauthorized".to_owned(),
        connection: "usb".to_owned(),
        ..DeviceSummary::default()
    }
}

fn build_state(scenario: &str, bundle: &LocaleBundle) -> crate::view::DesktopState {
    let signed_out = scenario.starts_with("signed_out") || scenario == "waiting";
    let mut prefs = Preferences {
        language: Some(bundle.locale.clone()),
        ..Preferences::default()
    };
    if scenario == "ultrafast" {
        prefs.speed = "ultrafast".to_owned();
        prefs.reasoning = "high".to_owned();
    }
    let mut snap = AppSnapshot {
        phase: if signed_out {
            AppPhase::SignedOut
        } else {
            AppPhase::Idle
        },
        auth: AuthSnapshot {
            signed_in: !signed_out,
            email: (!signed_out).then(|| "alex@skyphone.dev".to_owned()),
            account_id: (!signed_out).then(|| "acct-demo".to_owned()),
            plan: (!signed_out).then(|| "pro".to_owned()),
            is_paid: !signed_out,
            expires_at: (!signed_out).then(|| {
                skyphone::i18n::format_expiry_localized(
                    bundle,
                    1_800_000_000 + 30 * 86_400,
                    1_800_000_000,
                )
            }),
            codex_available: true,
            oauth_waiting: scenario == "waiting",
            ..AuthSnapshot::default()
        },
        preferences: prefs,
        ..AppSnapshot::default()
    };

    if matches!(
        scenario,
        "devices" | "signed_out_devices" | "acting" | "connected" | "voice" | "reconnecting"
    ) {
        let mut devices = vec![
            android_device(),
            unauthorized_device(),
            DeviceSummary {
                id: "ios-sim-1".to_owned(),
                platform: "ios".to_owned(),
                name: "iPhone 16 Pro".to_owned(),
                os_version: Some("18.2".to_owned()),
                is_simulator: true,
                width: 393,
                height: 852,
                status: "online".to_owned(),
                connection: "simulator".to_owned(),
                ..DeviceSummary::default()
            },
        ];
        localize_devices(&mut devices, bundle);
        snap.devices = devices;
        snap.selected_device = Some("cd198c0".to_owned());
        snap.phase = if signed_out {
            AppPhase::SignedOut
        } else {
            AppPhase::DeviceFound
        };
    }

    match scenario {
        "signed_out_unauthorized" => {
            let mut dev = unauthorized_device();
            dev.detail = dev.localized_detail(&bundle.locale);
            snap.devices = vec![dev.clone()];
            snap.selected_device = Some(dev.id.clone());
            snap.phase = AppPhase::SignedOut;
        }
        "signed_out_preview" => {
            let mut dev = android_device();
            dev.detail = dev.localized_detail(&bundle.locale);
            snap.devices = vec![dev.clone()];
            snap.selected_device = Some(dev.id.clone());
            snap.active_device = Some(dev);
            snap.phase = AppPhase::PreviewOnly;
            snap.telemetry = TelemetrySnapshot {
                fps: 24.0,
                bitrate_kbps: 4000,
                rtt_ms: None,
                width: 480,
                height: 1056,
                actions_executed: 0,
                frames_received: 96,
            };
            snap.activity_log = vec![bundle.t("status.log.localPreview")];
        }
        "connecting" | "preview_only" | "error_403" | "error_401" | "connected" | "acting"
        | "voice" | "reconnecting" | "landscape" => {
            let mut dev = android_device();
            if scenario == "landscape" {
                dev.width = 1056;
                dev.height = 480;
            }
            dev.detail = dev.localized_detail(&bundle.locale);
            snap.devices = vec![dev.clone()];
            snap.selected_device = Some(dev.id.clone());
            snap.phase = match scenario {
                "connecting" => AppPhase::Connecting,
                "preview_only" => AppPhase::PreviewOnly,
                "error_403" | "error_401" => AppPhase::Error,
                "acting" => AppPhase::Controlling,
                "reconnecting" => AppPhase::Reconnecting,
                _ => AppPhase::Streaming,
            };
            if snap.phase.is_session_active() {
                snap.active_device = Some(dev);
                snap.telemetry = TelemetrySnapshot {
                    fps: 23.8,
                    bitrate_kbps: 4100,
                    rtt_ms: Some(36.4),
                    width: snap.active_device.as_ref().unwrap().width,
                    height: snap.active_device.as_ref().unwrap().height,
                    actions_executed: 4,
                    frames_received: 512,
                };
            }
            if scenario == "preview_only" {
                snap.error = Some(AppError::new("access_denied"));
            }
            if scenario == "error_403" {
                snap.error = Some(AppError::new("access_denied"));
            }
            if scenario == "error_401" {
                snap.error = Some(AppError::new("auth_expired"));
            }
            if scenario == "acting" {
                snap.current_instruction = Some(bundle.t("composer.quick.wechat.prompt"));
                snap.instruction_sent_ms = Some(FIXED_NOW_MS - 5_000.0);
                snap.actions = vec![
                    ("a1", "launch_app", 4_200.0),
                    ("a2", "wait", 3_100.0),
                    ("a3", "tap_text", 1_600.0),
                    ("a4", "text", 400.0),
                ]
                .into_iter()
                .map(|(id, kind, ago)| ActionEvent {
                    id: id.to_owned(),
                    kind: kind.to_owned(),
                    raw_type: format!("computer.{kind}"),
                    status: "succeeded".to_owned(),
                    timestamp_ms: FIXED_NOW_MS - ago,
                })
                .collect();
                snap.activity_log = vec![
                    bundle.t("status.log.streamConnected"),
                    bundle.format(
                        "status.log.instruction",
                        &skyphone::i18n::params(&[(
                            "text",
                            snap.current_instruction.as_deref().unwrap_or(""),
                        )]),
                    ),
                    "launch_app · succeeded".to_owned(),
                    "tap_text · succeeded".to_owned(),
                ];
            }
            if scenario == "voice" {
                snap.voice_enabled = true;
            }
            if scenario == "reconnecting" {
                snap.activity_log = vec![
                    bundle.t("status.log.streamConnected"),
                    bundle.t("status.log.streamInterrupted"),
                ];
            }
        }
        _ => {}
    }

    let view = derive_view(&snap, bundle, FIXED_NOW_MS);
    crate::view::DesktopState {
        snapshot: snap,
        i18n: bundle.clone(),
        view,
    }
}

#[test]
fn write_ui_preview_fixture_when_requested() {
    if std::env::var("SKYPHONE_WRITE_UI_FIXTURE").as_deref() != Ok("1") {
        return;
    }
    let mut catalogs = BTreeMap::new();
    let mut scenarios: BTreeMap<String, BTreeMap<String, serde_json::Value>> = BTreeMap::new();
    let names = [
        "signed_out",
        "signed_out_devices",
        "signed_out_unauthorized",
        "signed_out_preview",
        "waiting",
        "idle",
        "devices",
        "connecting",
        "connected",
        "acting",
        "voice",
        "reconnecting",
        "preview_only",
        "error_403",
        "error_401",
        "landscape",
    ];
    for loc in SUPPORTED_LOCALES {
        let bundle = LocaleBundle::with_system_locale(Some(loc.code), Some(loc.bcp47));
        catalogs.insert(loc.code, serde_json::to_value(&bundle).unwrap());
        let mut by_scenario = BTreeMap::new();
        for name in names {
            let state = build_state(name, &bundle);
            by_scenario.insert(name.to_owned(), serde_json::to_value(state).unwrap());
        }
        scenarios.insert(loc.code.to_owned(), by_scenario);
    }
    let payload = json!({
        "generatedBy": "skyphone-app Rust core (SKYPHONE_WRITE_UI_FIXTURE=1 cargo test)",
        "nowMs": FIXED_NOW_MS,
        "catalogs": catalogs,
        "scenarios": scenarios,
    });
    let out =
        PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../ui/src/lib/rust-preview-fixture.json");
    fs::write(&out, serde_json::to_vec(&payload).unwrap()).unwrap();
}
