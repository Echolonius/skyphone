use std::sync::Arc;

#[cfg(target_os = "macos")]
use tauri::image::Image;
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Manager, Wry};

use crate::session::AppController;
use crate::view::DesktopState;

const TRAY_ID: &str = "skyphone-tray";
const MENU_SHOW: &str = "tray_show";
const MENU_STATUS: &str = "tray_status";
const MENU_TOGGLE: &str = "tray_toggle";
const MENU_QUIT: &str = "tray_quit";

#[cfg(target_os = "macos")]
const TRAY_TEMPLATE: &[u8] = include_bytes!("../icons/tray-template.png");

pub struct TrayItems {
    show: MenuItem<Wry>,
    status: MenuItem<Wry>,
    toggle: MenuItem<Wry>,
    quit: MenuItem<Wry>,
}

pub fn setup_tray(app: &AppHandle<Wry>, controller: &Arc<AppController>) -> tauri::Result<()> {
    let bundle = controller.i18n();
    let show = MenuItem::with_id(
        app,
        MENU_SHOW,
        bundle.t("status.tray.show"),
        true,
        None::<&str>,
    )?;
    let status = MenuItem::with_id(
        app,
        MENU_STATUS,
        bundle.t("status.tray.notConnected"),
        false,
        None::<&str>,
    )?;
    let toggle = MenuItem::with_id(
        app,
        MENU_TOGGLE,
        bundle.t("status.tray.connect"),
        false,
        None::<&str>,
    )?;
    let sep1 = PredefinedMenuItem::separator(app)?;
    let sep2 = PredefinedMenuItem::separator(app)?;
    let quit = MenuItem::with_id(
        app,
        MENU_QUIT,
        bundle.t("status.tray.quit"),
        true,
        Some("CmdOrCtrl+Q"),
    )?;
    let menu = Menu::with_items(app, &[&show, &status, &sep1, &toggle, &sep2, &quit])?;

    #[cfg(target_os = "macos")]
    let icon = Image::from_bytes(TRAY_TEMPLATE)?;
    #[cfg(not(target_os = "macos"))]
    let icon = app
        .default_window_icon()
        .cloned()
        .ok_or_else(|| anyhow::anyhow!("default window icon missing"))?;

    let _tray = TrayIconBuilder::with_id(TRAY_ID)
        .icon_templated(icon)
        .tooltip("skyphone")
        .menu(&menu)
        .show_menu_on_left_click(cfg!(target_os = "macos"))
        .on_menu_event(move |app, event| {
            let Some(ctrl) = app
                .try_state::<Arc<AppController>>()
                .map(|s| Arc::clone(&s))
            else {
                return;
            };
            match event.id().as_ref() {
                MENU_SHOW => show_main_window(app),
                MENU_TOGGLE => {
                    tauri::async_runtime::spawn(async move {
                        if ctrl.snapshot().phase.is_session_active() {
                            ctrl.disconnect().await;
                        } else {
                            let _ = ctrl.connect_device(None).await;
                        }
                    });
                }
                MENU_QUIT => {
                    crate::quit_app(app, &ctrl);
                }
                _ => {}
            }
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                #[cfg(not(target_os = "macos"))]
                show_main_window(tray.app_handle());
                #[cfg(target_os = "macos")]
                let _ = tray;
            }
        })
        .build(app)?;

    app.manage(TrayItems {
        show,
        status,
        toggle,
        quit,
    });
    sync_tray(app, &controller.desktop_state());
    Ok(())
}

pub fn show_main_window(app: &AppHandle<Wry>) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

pub fn sync_tray(app: &AppHandle<Wry>, state: &DesktopState) {
    let snapshot = &state.snapshot;
    if let Some(tray) = app.tray_by_id(TRAY_ID) {
        let title = if snapshot.tray_title.is_empty() {
            None
        } else {
            Some(snapshot.tray_title.as_str())
        };
        let _ = tray.set_title(title);
        let _ = tray.set_tooltip(Some(format!("skyphone — {}", snapshot.status_line)));
    }
    if let Some(items) = app.try_state::<TrayItems>() {
        let _ = items.show.set_text(state.i18n.t("status.tray.show"));
        let _ = items.quit.set_text(state.i18n.t("status.tray.quit"));
        let _ = items.status.set_text(&snapshot.status_line);
        let connected = snapshot.phase.is_session_active();
        let toggle_label = if connected {
            state.i18n.t("status.tray.disconnect")
        } else {
            state.i18n.t("status.tray.connect")
        };
        let _ = items.toggle.set_text(toggle_label);
        let can_connect = state.view.can_preview || snapshot.devices.iter().any(|d| d.is_online());
        let _ = items
            .toggle
            .set_enabled(if connected { true } else { can_connect });
    }
}
