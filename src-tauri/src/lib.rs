use std::fs;
use std::path::PathBuf;
use std::process::Command;
use tauri::{AppHandle, Emitter, Manager};

fn resolve_downloads_dir(app: &AppHandle) -> Result<PathBuf, String> {
    let base = app
        .path()
        .download_dir()
        .map_err(|e| format!("Failed to locate Downloads folder: {e}"))?;
    let target = base.join("FILE TRANSFER");
    fs::create_dir_all(&target)
        .map_err(|e| format!("Failed to create FILE TRANSFER folder: {e}"))?;
    Ok(target)
}

#[tauri::command]
fn toggle_bubble_overlay(app: AppHandle, enabled: bool) -> Result<bool, String> {
    let Some(win) = app.get_webview_window("bubble-overlay") else {
        return Err("bubble-overlay window not found".to_string());
    };
    if enabled {
        let _ = win.set_always_on_top(true);
        let _ = win.set_ignore_cursor_events(true);
        let _ = win.maximize();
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
fn open_downloads_folder(app: AppHandle) -> Result<String, String> {
    let dir = resolve_downloads_dir(&app)?;
    #[cfg(target_os = "windows")]
    {
        Command::new("explorer")
            .arg(&dir)
            .spawn()
            .map_err(|e| format!("Failed to open Explorer: {e}"))?;
    }
    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(&dir)
            .spawn()
            .map_err(|e| format!("Failed to open Finder: {e}"))?;
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        Command::new("xdg-open")
            .arg(&dir)
            .spawn()
            .map_err(|e| format!("Failed to open folder: {e}"))?;
    }
    Ok(dir.to_string_lossy().to_string())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_shell::init())
        .setup(|app| {
            if let Some(overlay) = app.get_webview_window("bubble-overlay") {
                let _ = overlay.set_ignore_cursor_events(true);
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            toggle_bubble_overlay,
            set_overlay_interactive,
            send_bubble_event,
            open_downloads_folder
        ])
        .run(tauri::generate_context!())
        .expect("error while running FILE TRANSFER Tauri application");
}
