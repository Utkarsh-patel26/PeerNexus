// The shell: a window around the web interface (ui/), and the native daemon (`peernexus serve`) started beside it as
// a sidecar. The daemon serves the interface itself, so the window is pointed at the daemon's own address: the page and
// the API then share one origin, which is what the daemon requires of a page. The shell holds no torrent logic.
// (Not compiled on the machine this was written on: no Rust there.)
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use tauri::{Manager, WebviewUrl, WebviewWindowBuilder};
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
            // the daemon keeps its settings in the app's own data folder, not in whatever folder the shell was started in
            // (PEERNEXUS_DATA_DIR and PEERNEXUS_PASSWORD are for the desktop check in CI, which starts the app, adds a
            // download over the API and measures the memory of everything the app runs; they are not settings)
            let data = match std::env::var("PEERNEXUS_DATA_DIR") {
                Ok(dir) if !dir.is_empty() => std::path::PathBuf::from(dir),
                _ => app.path().app_data_dir().expect("the app data folder exists"),
            };
            std::fs::create_dir_all(&data).expect("the app data folder can be made");
            let config = data.join("config.json");
            // a password for this run only, given to the daemon through its environment (not the command line, which
            // other programs can read) and to the page through the window, so nobody has to type or see it
            let password: String = match std::env::var("PEERNEXUS_PASSWORD") {
                Ok(given) if !given.is_empty() => given,
                _ => {
                    let mut bytes = [0u8; 24];
                    getrandom::fill(&mut bytes).expect("the system has random numbers");
                    bytes.iter().map(|b| format!("{:02x}", b)).collect()
                }
            };
            let sidecar = app
                .shell()
                .sidecar("peernexus")
                .expect("the peernexus sidecar is declared in tauri.conf.json")
                .env("PEERNEXUS_PASSWORD", &password)
                .args([
                    "serve",
                    "--bind",
                    "127.0.0.1",
                    "--ui-dir",
                    ui.to_string_lossy().as_ref(),
                    "--config",
                    config.to_string_lossy().as_ref(),
                ]);
            let (_events, child) = sidecar.spawn().expect("the daemon starts");
            app.manage(std::sync::Mutex::new(Some(child)));
            // the page the daemon serves, so that the page and the API share one origin; it shows "reconnecting"
            // until the daemon is up. The page keeps its password in sessionStorage: put it there before the page runs.
            WebviewWindowBuilder::new(app, "main", WebviewUrl::External("http://127.0.0.1:8080/".parse().expect("a valid address")))
                .title("PeerNexus")
                .inner_size(1280.0, 820.0)
                .min_inner_size(900.0, 600.0)
                .initialization_script(format!("try {{ sessionStorage.setItem('peernexus.pw', '{}'); }} catch (e) {{}}", password))
                .build()?;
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
