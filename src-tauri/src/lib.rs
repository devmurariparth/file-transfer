use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::Mutex;
use tauri::{
    menu::{MenuBuilder, MenuItemBuilder},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, LogicalPosition, LogicalSize, Manager, State, WindowEvent,
};

struct ActiveSink {
    path: PathBuf,
    file: File,
}

#[derive(Default)]
struct AppState {
    sinks: Mutex<HashMap<String, ActiveSink>>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct DesktopSettings {
    save_dir: Option<String>,
}

#[derive(Debug, Serialize)]
struct DiskSinkInfo {
    #[serde(rename = "filePath")]
    file_path: String,
}

fn settings_file(app: &AppHandle) -> Result<PathBuf, String> {
    let dir = app
        .path()
        .app_config_dir()
        .map_err(|e| format!("Failed to resolve config dir: {e}"))?;
    fs::create_dir_all(&dir).map_err(|e| format!("Failed to create config dir: {e}"))?;
    Ok(dir.join("settings.json"))
}

fn resolve_save_dir(app: &AppHandle) -> Result<PathBuf, String> {
    if let Ok(path) = settings_file(app) {
        if let Ok(raw) = fs::read_to_string(path) {
            if let Ok(cfg) = serde_json::from_str::<DesktopSettings>(&raw) {
                if let Some(custom) = cfg.save_dir {
                    let p = PathBuf::from(custom.trim());
                    if !custom.trim().is_empty() && fs::create_dir_all(&p).is_ok() {
                        return Ok(p);
                    }
                }
            }
        }
    }
    let base = app
        .path()
        .download_dir()
        .map_err(|e| format!("Failed to locate Downloads folder: {e}"))?;
    let target = base.join("FileTransfer");
    fs::create_dir_all(&target)
        .map_err(|e| format!("Failed to create FileTransfer folder: {e}"))?;
    Ok(target)
}

fn sanitize_filename(name: &str) -> String {
    let leaf = Path::new(name)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("download.bin");
    let cleaned: String = leaf
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' | '\0'..='\x1F' => '_',
            _ => c,
        })
        .collect();
    if cleaned.trim().is_empty() {
        "download.bin".to_string()
    } else {
        cleaned
    }
}

fn unique_path_in_dir(dir: &Path, filename: &str) -> PathBuf {
    let clean = sanitize_filename(filename);
    let path = Path::new(&clean);
    let stem = path.file_stem().and_then(|s| s.to_str()).unwrap_or("file");
    let ext = path.extension().and_then(|s| s.to_str()).unwrap_or("");
    for i in 0..200 {
        let candidate = if i == 0 {
            clean.clone()
        } else if ext.is_empty() {
            format!("{stem} ({i})")
        } else {
            format!("{stem} ({i}).{ext}")
        };
        let full = dir.join(candidate);
        if !full.exists() {
            return full;
        }
    }
    dir.join(format!(
        "{stem}_{}",
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0)
    ))
}

fn span_overlay_to_primary_monitor(app: &AppHandle) {
    let Some(win) = app.get_webview_window("bubble-overlay") else {
        return;
    };
    if let Ok(Some(monitor)) = app.primary_monitor() {
        let scale = monitor.scale_factor();
        let pos = monitor.position();
        let size = monitor.size();
        let _ = win.set_position(LogicalPosition::new(
            pos.x as f64 / scale,
            pos.y as f64 / scale,
        ));
        let _ = win.set_size(LogicalSize::new(
            size.width as f64 / scale,
            size.height as f64 / scale,
        ));
    }
}

#[tauri::command]
fn get_save_dir(app: AppHandle) -> Result<String, String> {
    Ok(resolve_save_dir(&app)?.to_string_lossy().to_string())
}

#[tauri::command]
fn set_save_dir(app: AppHandle, dir: String) -> Result<String, String> {
    let trimmed = dir.trim();
    let cfg_path = settings_file(&app)?;
    if trimmed.is_empty() {
        let cfg = DesktopSettings { save_dir: None };
        fs::write(&cfg_path, serde_json::to_string_pretty(&cfg).map_err(|e| e.to_string())?)
            .map_err(|e| e.to_string())?;
        return get_save_dir(app);
    }
    let p = PathBuf::from(trimmed);
    fs::create_dir_all(&p).map_err(|e| format!("Cannot use folder: {e}"))?;
    let cfg = DesktopSettings {
        save_dir: Some(p.to_string_lossy().to_string()),
    };
    fs::write(&cfg_path, serde_json::to_string_pretty(&cfg).map_err(|e| e.to_string())?)
        .map_err(|e| e.to_string())?;
    Ok(p.to_string_lossy().to_string())
}

#[tauri::command]
fn get_drag_icon_path(app: AppHandle) -> Result<String, String> {
    let resource_dir = app
        .path()
        .resource_dir()
        .map_err(|e| e.to_string())?;
    let candidate = resource_dir.join("icons").join("128x128.png");
    if candidate.exists() {
        return Ok(candidate.to_string_lossy().to_string());
    }
    Ok(String::new())
}

#[tauri::command]
fn open_disk_sink(
    app: AppHandle,
    state: State<'_, AppState>,
    file_id: String,
    file_name: String,
) -> Result<DiskSinkInfo, String> {
    let dir = resolve_save_dir(&app)?;
    let full_path = unique_path_in_dir(&dir, &file_name);
    let file = File::create(&full_path).map_err(|e| format!("Failed to create file: {e}"))?;
    let path_str = full_path.to_string_lossy().to_string();
    let mut sinks = state.sinks.lock().map_err(|_| "Sink lock poisoned".to_string())?;
    sinks.insert(file_id, ActiveSink { path: full_path, file });
    Ok(DiskSinkInfo { file_path: path_str })
}

#[tauri::command]
fn write_disk_chunk(
    state: State<'_, AppState>,
    file_id: String,
    bytes: Vec<u8>,
) -> Result<(), String> {
    let mut sinks = state.sinks.lock().map_err(|_| "Sink lock poisoned".to_string())?;
    let sink = sinks
        .get_mut(&file_id)
        .ok_or_else(|| "Active disk sink not found".to_string())?;
    sink.file
        .write_all(&bytes)
        .map_err(|e| format!("Disk write error: {e}"))?;
    Ok(())
}

#[tauri::command]
fn close_disk_sink(state: State<'_, AppState>, file_id: String) -> Result<String, String> {
    let mut sinks = state.sinks.lock().map_err(|_| "Sink lock poisoned".to_string())?;
    if let Some(mut sink) = sinks.remove(&file_id) {
        let _ = sink.file.flush();
        return Ok(sink.path.to_string_lossy().to_string());
    }
    Ok(String::new())
}

#[tauri::command]
fn abort_disk_sink(state: State<'_, AppState>, file_id: String) -> Result<(), String> {
    let mut sinks = state.sinks.lock().map_err(|_| "Sink lock poisoned".to_string())?;
    if let Some(sink) = sinks.remove(&file_id) {
        drop(sink.file);
        let _ = fs::remove_file(&sink.path);
    }
    Ok(())
}

#[tauri::command]
fn toggle_bubble_overlay(app: AppHandle, enabled: bool) -> Result<bool, String> {
    let Some(win) = app.get_webview_window("bubble-overlay") else {
        return Err("bubble-overlay window not found".to_string());
    };
    if enabled {
        span_overlay_to_primary_monitor(&app);
        let _ = win.set_always_on_top(true);
        let _ = win.set_ignore_cursor_events(true);
        win.show().map_err(|e| e.to_string())?;
        Ok(true)
    } else {
        win.hide().map_err(|e| e.to_string())?;
        Ok(false)
    }
}

#[tauri::command]
fn set_overlay_interactive(app: AppHandle, active: bool) -> Result<(), String> {
    if let Some(win) = app.get_webview_window("bubble-overlay") {
        win.set_ignore_cursor_events(!active)
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
fn send_bubble_event(app: AppHandle, payload: serde_json::Value) -> Result<(), String> {
    if let Some(win) = app.get_webview_window("bubble-overlay") {
        win.emit("bubble-event", payload)
            .map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
fn open_downloads_folder(app: AppHandle, file_path: Option<String>) -> Result<String, String> {
    let dir = resolve_save_dir(&app)?;
    let selected = file_path
        .as_deref()
        .map(PathBuf::from)
        .filter(|p| p.exists());

    #[cfg(target_os = "windows")]
    {
        if let Some(ref target_file) = selected {
            Command::new("explorer")
                .arg(format!("/select,{}", target_file.display()))
                .spawn()
                .map_err(|e| format!("Failed to reveal file in Explorer: {e}"))?;
        } else {
            Command::new("explorer")
                .arg(&dir)
                .spawn()
                .map_err(|e| format!("Failed to open Explorer: {e}"))?;
        }
    }
    #[cfg(target_os = "macos")]
    {
        if let Some(ref target_file) = selected {
            Command::new("open")
                .args(["-R", &target_file.to_string_lossy()])
                .spawn()
                .map_err(|e| format!("Failed to reveal in Finder: {e}"))?;
        } else {
            Command::new("open")
                .arg(&dir)
                .spawn()
                .map_err(|e| format!("Failed to open Finder: {e}"))?;
        }
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        Command::new("xdg-open")
            .arg(&dir)
            .spawn()
            .map_err(|e| format!("Failed to open folder: {e}"))?;
    }
    Ok(selected
        .unwrap_or(dir)
        .to_string_lossy()
        .to_string())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .manage(AppState::default())
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_drag::init())
        .setup(|app| {
            span_overlay_to_primary_monitor(app.handle());
            if let Some(overlay) = app.get_webview_window("bubble-overlay") {
                let _ = overlay.set_ignore_cursor_events(true);
            }

            // System tray so main app can minimize cleanly while Bubble Share overlay stays active
            let show_item = MenuItemBuilder::with_id("show", "Show FILE TRANSFER").build(app)?;
            let overlay_item = MenuItemBuilder::with_id("toggle-overlay", "Toggle Bubble Overlay").build(app)?;
            let folder_item = MenuItemBuilder::with_id("open-downloads", "Open Downloads").build(app)?;
            let quit_item = MenuItemBuilder::with_id("quit", "Quit").build(app)?;
            let menu = MenuBuilder::new(app)
                .items(&[&show_item, &overlay_item, &folder_item, &quit_item])
                .build()?;

            let icon = app.default_window_icon().cloned();
            let mut tray_builder = TrayIconBuilder::with_id("main-tray")
                .menu(&menu)
                .show_menu_on_left_click(false)
                .on_menu_event(|app_handle, event| match event.id().as_ref() {
                    "show" => {
                        if let Some(win) = app_handle.get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                    "toggle-overlay" => {
                        if let Some(win) = app_handle.get_webview_window("bubble-overlay") {
                            let visible = win.is_visible().unwrap_or(false);
                            if visible {
                                let _ = win.hide();
                            } else {
                                span_overlay_to_primary_monitor(app_handle);
                                let _ = win.set_ignore_cursor_events(true);
                                let _ = win.show();
                            }
                        }
                    }
                    "open-downloads" => {
                        let _ = open_downloads_folder(app_handle.clone(), None);
                    }
                    "quit" => {
                        app_handle.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        if let Some(win) = tray.app_handle().get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                });
            if let Some(ic) = icon {
                tray_builder = tray_builder.icon(ic);
            }
            let _tray = tray_builder.build(app)?;
            Ok(())
        })
        .on_window_event(|window, event| {
            // Minimize main window to system tray instead of exiting so Bubble Share stays ready
            if window.label() == "main" {
                if let WindowEvent::CloseRequested { api, .. } = event {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            get_save_dir,
            set_save_dir,
            get_drag_icon_path,
            open_disk_sink,
            write_disk_chunk,
            close_disk_sink,
            abort_disk_sink,
            toggle_bubble_overlay,
            set_overlay_interactive,
            send_bubble_event,
            open_downloads_folder
        ])
        .run(tauri::generate_context!())
        .expect("error while running FILE TRANSFER Tauri application");
}
