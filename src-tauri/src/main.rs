// The shell: a window around the web interface (ui/), and the native daemon (`peernexus serve`) started beside it as
// a sidecar. The daemon serves the interface itself, so the window is pointed at the daemon's own address: the page and
// the API then share one origin, which is what the daemon requires of a page. The shell holds no torrent logic.
// (Not compiled on the machine this was written on: no Rust there.)
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use tauri::Manager;
use tauri_plugin_shell::ShellExt;

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_shell::init())
        .setup(|app| {
            // start the daemon; it is stopped with the window
            let ui = app
                .path()
                .resource_dir()
                .expect("the resource folder exists")
                .join("ui");
            let sidecar = app
                .shell()
                .sidecar("peernexus")
                .expect("the peernexus sidecar is declared in tauri.conf.json")
                .args(["serve", "--bind", "127.0.0.1", "--ui-dir", ui.to_string_lossy().as_ref()]);
            let (_events, child) = sidecar.spawn().expect("the daemon starts");
            app.manage(std::sync::Mutex::new(Some(child)));
            // the page the daemon serves; it shows "reconnecting" until the daemon is up
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.navigate("http://127.0.0.1:8080/".parse().expect("a valid address"));
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::Destroyed = event {
                if let Some(state) = window.try_state::<std::sync::Mutex<Option<tauri_plugin_shell::process::CommandChild>>>() {
                    if let Some(child) = state.lock().unwrap().take() {
                        let _ = child.kill();
                    }
                }
            }
        })
        .run(tauri::generate_context!())
        .expect("the application runs");
}
