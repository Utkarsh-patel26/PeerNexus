// The shell: a window around the web interface (ui/), and the native daemon (`peernexus serve`) started beside it as
// a sidecar. The interface talks to the daemon over its REST and WebSocket API on the loopback; the shell itself holds
// no torrent logic.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use tauri::Manager;
use tauri_plugin_shell::ShellExt;

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_shell::init())
        .setup(|app| {
            // start the daemon; it is stopped with the window
            let sidecar = app
                .shell()
                .sidecar("peernexus")
                .expect("the peernexus sidecar is declared in tauri.conf.json")
                .args(["serve"]);
            let (_events, child) = sidecar.spawn().expect("the daemon starts");
            app.manage(std::sync::Mutex::new(Some(child)));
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
