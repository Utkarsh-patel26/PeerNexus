// The shell: a window around the web interface (ui/), and the native daemon (`peernexus serve`) started beside it as
// a sidecar. The daemon serves the interface itself, so the window is pointed at the daemon's own address: the page and
// the API then share one origin, which is what the daemon requires of a page. The shell holds no torrent logic.
//
// Also here: one running copy (a second start hands its links to the first), the links the system opens
// (peernexus://, magnet: and .torrent files; the daemon's own hand-off shows them in the page), a tray icon, and closing
// the window leaves the app running in the tray (downloads and seeding go on; "Quit" in the tray menu ends it).
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

mod engine_log;
use engine_log::EngineLog;

use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Manager, RunEvent, WebviewUrl, WebviewWindowBuilder};
use tauri_plugin_deep_link::DeepLinkExt;
use tauri_plugin_shell::process::{CommandChild, CommandEvent};
use tauri_plugin_shell::ShellExt;

/// The running daemon and the folder its settings are in (the folder links are handed over from).
struct Daemon {
    engine: Mutex<Engine>,
    log: Arc<Mutex<EngineLog>>,
    data: PathBuf,
}

/// The engine is started again when it ends by itself, but not for ever: an engine that cannot run (its port is taken, its
/// settings are broken) would otherwise start and end all day.
#[derive(Default)]
struct Engine {
    child: Option<CommandChild>,
    /// From the start until the system says that the process is gone. A second engine never starts before that.
    running: bool,
    /// The app is ending, so the engine is meant to end too.
    quitting: bool,
    crashes: Vec<Instant>,
}

const CRASH_WINDOW: Duration = Duration::from_secs(600);
const RESTARTS: usize = 3;

/// How long to wait before the engine starts again, or None when it has ended too often lately.
fn restart_delay(crashes: &mut Vec<Instant>, now: Instant) -> Option<Duration> {
    crashes.retain(|crash| now.duration_since(*crash) < CRASH_WINDOW);
    crashes.push(now);
    (crashes.len() <= RESTARTS).then(|| Duration::from_secs(1 << (crashes.len() - 1)))
}

/// Whether the system gave us something to open: a peernexus:// or magnet: link, or a .torrent file.
fn openable(argument: &str) -> bool {
    let lower = argument.to_ascii_lowercase();
    lower.starts_with("peernexus:") || lower.starts_with("magnet:") || lower.ends_with(".torrent")
}

/// Which engine to start. The installers for x86-64 carry two builds of the same engine: `peernexus-sha`, made for CPUs
/// that have the SHA instructions (it checks every piece of a download several times faster), and `peernexus`, which runs
/// on any x86-64 CPU. The CPU is asked here, so the fast one never starts where it would stop with an illegal instruction.
/// Where there is only one (the Arm build is the fast one already: every Apple silicon chip has the instructions) this
/// is just "peernexus".
fn engine_name(app: &AppHandle) -> &'static str {
    #[cfg(target_arch = "x86_64")]
    {
        let capable = std::arch::is_x86_feature_detected!("sha")
            && std::arch::is_x86_feature_detected!("sse4.2")
            && std::arch::is_x86_feature_detected!("ssse3");
        // a sidecar sits beside the shell's own executable (without its target triple in the name)
        let beside = std::env::current_exe().ok().and_then(|exe| {
            let name = if cfg!(windows) {
                "peernexus-sha.exe"
            } else {
                "peernexus-sha"
            };
            exe.parent().map(|dir| dir.join(name))
        });
        if capable && beside.map(|path| path.exists()).unwrap_or(false) {
            return "peernexus-sha";
        }
    }
    let _ = app;
    "peernexus"
}

/// The password of this run, kept to give the page when the window is made again after it was closed to the tray.
struct Password(String);

/// The window and its web view. The page is the one the daemon serves, so that the page and the API share one origin; it
/// shows "reconnecting" until the daemon is up. The page keeps its password in sessionStorage: put it there before it runs.
/// Percent-encodes a link for the page's address.
fn encode(link: &str) -> String {
    link.bytes()
        .map(|b| {
            if b.is_ascii_alphanumeric() || b"-_.~".contains(&b) {
                (b as char).to_string()
            } else {
                format!("%{:02X}", b)
            }
        })
        .collect()
}

/// `start` is a link to show on arrival: the page then opens on the prompt that says what the link is.
fn open_window(app: &AppHandle, password: &str, start: Option<&str>) -> tauri::Result<()> {
    let address = match start {
        Some(link) => format!("http://127.0.0.1:8080/#/incoming?link={}", encode(link)),
        None => "http://127.0.0.1:8080/".to_string(),
    };
    let builder = WebviewWindowBuilder::new(
        app,
        "main",
        WebviewUrl::External(address.parse().expect("a valid address")),
    )
    .title("PeerNexus")
    .on_document_title_changed(|window, title| {
        // Windows clears the taskbar flash on activation. Never steal focus for metadata.
        if title == "Choose files | PeerNexus" && !window.is_focused().unwrap_or(true) {
            let _ = window.request_user_attention(Some(tauri::UserAttentionType::Informational));
        }
    })
    .inner_size(1280.0, 820.0)
    .min_inner_size(900.0, 600.0)
    .initialization_script(format!(
        "try {{ sessionStorage.setItem('peernexus.pw', '{}'); }} catch (e) {{}}",
        password
    ));
    // WebView2 (Windows) starts a browser, a GPU, a network, a storage and a renderer process by default. These flags keep
    // the GPU work in the browser process, give the page one renderer, and switch off what a page of ours never uses
    // (background networking, extensions, pings); the first one is the default argument of Tauri, kept.
    #[cfg(windows)]
    let builder = builder.additional_browser_args(
        "--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection --in-process-gpu --renderer-process-limit=1 \
         --disable-background-networking --disable-extensions --no-pings --disable-component-update",
    );
    // the shell check in CI drives the real window through the web view's debugging port; a test-only variable, like
    // PEERNEXUS_PASSWORD, and never set by a person
    #[cfg(windows)]
    let builder = match std::env::var("PEERNEXUS_DEBUG_PORT") {
        Ok(port) if port.chars().all(|c| c.is_ascii_digit()) && !port.is_empty() => builder.additional_browser_args(&format!(
            "--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection --in-process-gpu --renderer-process-limit=1 \
             --disable-background-networking --disable-extensions --no-pings --disable-component-update --remote-debugging-port={port}"
        )),
        _ => builder,
    };
    let window = builder.build()?;
    #[cfg(windows)]
    low_memory(&window);
    let _ = window;
    Ok(())
}

/// Ask WebView2 to hold less memory (it trims its caches; the page is light, so nothing is noticeable).
#[cfg(windows)]
fn low_memory(window: &tauri::WebviewWindow) {
    let _ = window.with_webview(|webview| unsafe {
        use webview2_com::Microsoft::Web::WebView2::Win32::{
            ICoreWebView2_19, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW,
        };
        use windows::core::Interface;
        if let Ok(core) = webview.controller().CoreWebView2() {
            if let Ok(core19) = core.cast::<ICoreWebView2_19>() {
                let _ =
                    core19.SetMemoryUsageTargetLevel(COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW);
            }
        }
    });
}

fn show_window(app: &AppHandle) {
    // an engine that was given up on gets another chance when the person comes back to the app
    if let Some(daemon) = app.try_state::<Daemon>() {
        let mut engine = daemon.engine.lock().unwrap();
        if !engine.running {
            engine.crashes.clear();
        }
    }
    start_if_stopped(app);
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    } else if let Some(password) = app.try_state::<Password>() {
        // closed to the tray: the web view (most of the app's memory) is gone, so this makes it again
        // on its own thread: building a window from the thread that handles an event (a click, a second start) can deadlock on Windows
        let (app, password) = (app.clone(), password.0.clone());
        std::thread::spawn(move || {
            if let Err(e) = open_window(&app, &password, None) {
                eprintln!("the window could not be opened: {e}");
            }
        });
    }
}

/// Give the links to the daemon, which shows them in the page. `peernexus get <link>`, started in the settings folder,
/// finds the running daemon there (its instance.lock) and hands the link over.
fn open_links(app: &AppHandle, arguments: Vec<String>) {
    let Some(daemon) = app.try_state::<Daemon>() else {
        return;
    };
    let mut links: Vec<String> = arguments.into_iter().filter(|a| openable(a)).collect();
    let links_were_none = links.is_empty();
    // closed to the tray: nobody is listening in the page, so the window comes back on the first link itself
    let had_window = app.get_webview_window("main").is_some();
    if !links.is_empty() && !had_window {
        if let Some(password) = app.try_state::<Password>() {
            let (app, password, first) = (app.clone(), password.0.clone(), links.remove(0));
            std::thread::spawn(move || {
                if let Err(e) = open_window(&app, &password, Some(&first)) {
                    eprintln!("the window could not be opened: {e}");
                }
            });
        }
    }
    for argument in links {
        match app.shell().sidecar("peernexus") {
            Ok(command) => {
                if let Err(e) = command
                    .args(["get", argument.as_str()])
                    .current_dir(&daemon.data)
                    .spawn()
                {
                    eprintln!("could not hand over a link: {e}");
                }
            }
            Err(e) => eprintln!("the daemon is not there: {e}"),
        }
    }
    if had_window || links_were_none {
        show_window(app);
    }
}

fn stop_daemon(app: &AppHandle) {
    if let Some(daemon) = app.try_state::<Daemon>() {
        let mut engine = daemon.engine.lock().unwrap();
        engine.quitting = true;
        if let Some(child) = engine.child.take() {
            let _ = child.kill();
        }
    }
}

/// Asked for by the person: forget the earlier crashes and start the engine, or end the one that runs, which brings a new
/// one. Downloads go on from their last saved state.
fn restart_engine(app: &AppHandle) {
    let Some(daemon) = app.try_state::<Daemon>() else {
        return;
    };
    {
        let mut engine = daemon.engine.lock().unwrap();
        engine.crashes.clear();
        if let Some(child) = engine.child.take() {
            let _ = child.kill();
        }
    }
    start_if_stopped(app);
}

fn start_if_stopped(app: &AppHandle) {
    if let Err(e) = start_engine(app) {
        if let Some(daemon) = app.try_state::<Daemon>() {
            log_line(
                &daemon.log,
                &format!("the daemon could not be started: {e}"),
            );
        }
    }
}

fn log_line(log: &Mutex<EngineLog>, line: &str) {
    if let Ok(mut log) = log.lock() {
        log.line(line.as_bytes());
    }
}

/// Start the daemon unless it runs. It is stopped with the app.
fn start_engine(app: &AppHandle) -> Result<(), Box<dyn std::error::Error>> {
    let daemon = app.state::<Daemon>();
    let mut engine = daemon.engine.lock().unwrap();
    if engine.running || engine.quitting {
        return Ok(());
    }
    let ui = app.path().resource_dir()?.join("ui");
    let config = daemon.data.join("config.json");
    let mut sidecar = app
        .shell()
        .sidecar(engine_name(app))?
        .env("PEERNEXUS_PASSWORD", &app.state::<Password>().0)
        // the daemon's relative folders (./state, ./downloads) are the app's data folder, the same place the links are
        // handed over from (`peernexus get` runs there): a link finds the running daemon by the state folder
        .current_dir(&daemon.data);
    // the players and the converter that the installer carries; the Linux packages use the system's
    let (mpv, ffmpeg) = if cfg!(target_os = "macos") {
        (
            bundled(app, "tools/mpv/mpv.app/Contents/MacOS/mpv"),
            bundled(app, "tools/ffmpeg/ffmpeg"),
        )
    } else if cfg!(windows) {
        (
            bundled(app, "tools/mpv/mpv.exe"),
            bundled(app, "tools/ffmpeg/ffmpeg.exe"),
        )
    } else {
        (
            bundled(app, "tools/mpv/mpv"),
            bundled(app, "tools/ffmpeg/ffmpeg"),
        )
    };
    if let Some(path) = mpv {
        sidecar = sidecar.env("PEERNEXUS_MPV", path);
    }
    if let Some(path) = ffmpeg {
        sidecar = sidecar.env("PEERNEXUS_FFMPEG", path);
    }
    let (mut events, child) = sidecar
        .args([
            "serve",
            "--bind",
            "127.0.0.1",
            "--ui-dir",
            plain(&ui).as_str(),
            "--config",
            plain(&config).as_str(),
        ])
        .spawn()?;
    engine.child = Some(child);
    engine.running = true;
    // what the daemon says goes to a file in the data folder (the window has no console to show it on), and how it
    // ended: the first thing to read when the page does not come up
    let log = Arc::clone(&daemon.log);
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        while let Some(event) = events.recv().await {
            match event {
                CommandEvent::Stdout(line) | CommandEvent::Stderr(line) => {
                    if let Ok(mut log) = log.lock() {
                        log.line(&line);
                    }
                }
                CommandEvent::Terminated(payload) => {
                    log_line(
                        &log,
                        &format!(
                            "the daemon ended: code {:?}, signal {:?}",
                            payload.code, payload.signal
                        ),
                    );
                    engine_ended(&app);
                }
                CommandEvent::Error(message) => {
                    log_line(&log, &format!("the daemon could not be read: {message}"));
                }
                _ => {}
            }
        }
    });
    Ok(())
}

/// The daemon is gone. Unless the app is ending, start it again: it restores its downloads, and the page finds it by itself.
fn engine_ended(app: &AppHandle) {
    let daemon = app.state::<Daemon>();
    let delay = {
        let mut engine = daemon.engine.lock().unwrap();
        engine.child = None;
        engine.running = false;
        if engine.quitting {
            return;
        }
        restart_delay(&mut engine.crashes, Instant::now())
    };
    let Some(delay) = delay else {
        log_line(
            &daemon.log,
            "the daemon ended too often and is not started again; use Restart engine in the tray menu",
        );
        return;
    };
    let app = app.clone();
    std::thread::spawn(move || {
        std::thread::sleep(delay);
        start_if_stopped(&app);
    });
}

/// A path as a program that is not Windows-aware wants it: Tauri gives folders as `\\?\C:\...` on Windows, which the native
/// engine reads as a network path ("UNC path is missing sharename"), so the prefix is taken off.
fn plain(path: &std::path::Path) -> String {
    let text = path.to_string_lossy().into_owned();
    text.strip_prefix(r"\\?\")
        .map(str::to_owned)
        .unwrap_or(text)
}

/// A program shipped beside the app (src-tauri/tools, filled by the installer build), if it is there.
fn bundled(app: &AppHandle, relative: &str) -> Option<String> {
    let path = app.path().resource_dir().ok()?.join(relative);
    path.exists().then(|| plain(&path))
}

/// Linux: WebKitGTK's DMA-BUF renderer keeps the page's buffers in the web process and the browser process twice over. The
/// memory trials of the desktop check (docs/native/app-memory.md) measured the app at 524 MB private as shipped and 242 MB
/// with this renderer off, on a runner with software GL; a computer with a GPU was not measured. A value the user has set
/// stays.
#[cfg(target_os = "linux")]
fn lean_web_view() {
    if std::env::var_os("WEBKIT_DISABLE_DMABUF_RENDERER").is_none() {
        std::env::set_var("WEBKIT_DISABLE_DMABUF_RENDERER", "1");
    }
}

#[cfg(not(target_os = "linux"))]
fn lean_web_view() {}

fn main() {
    lean_web_view();
    let app = tauri::Builder::default()
        // first: a second start of the app ends here and gives its arguments (the links) to the first
        .plugin(tauri_plugin_single_instance::init(
            |app, arguments, _cwd| {
                open_links(app, arguments.into_iter().skip(1).collect());
            },
        ))
        .plugin(tauri_plugin_deep_link::init())
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .setup(|app| {
            // the daemon keeps its settings in the app's own data folder, not in whatever folder the shell was started in
            // (PEERNEXUS_DATA_DIR and PEERNEXUS_PASSWORD are for the desktop check in CI, which starts the app, adds a
            // download over the API and measures the memory of everything the app runs; they are not settings)
            let data = match std::env::var("PEERNEXUS_DATA_DIR") {
                Ok(dir) if !dir.is_empty() => PathBuf::from(dir),
                _ => app
                    .path()
                    .app_data_dir()
                    .expect("the app data folder exists"),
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
            app.manage(Daemon {
                engine: Mutex::default(),
                log: Arc::new(Mutex::new(EngineLog::new(data.join("engine.log")))),
                data,
            });
            app.manage(Password(password.clone()));
            start_engine(app.handle()).expect("the daemon starts");
            check_for_update_if_asked(
                app.handle().clone(),
                config,
                Arc::clone(&app.state::<Daemon>().log),
            );
            open_window(app.handle(), &password, None)?;

            // links that opened this start (Windows and Linux give them as arguments), and, on macOS, the system's own event
            open_links(app.handle(), std::env::args().skip(1).collect());
            let handle = app.handle().clone();
            app.deep_link().on_open_url(move |event| {
                open_links(
                    &handle,
                    event.urls().iter().map(|u| u.to_string()).collect(),
                );
            });
            // the schemes are in the installer; a copy that runs from a build folder registers itself (Windows, Linux)
            #[cfg(any(windows, target_os = "linux"))]
            if std::env::var_os("PEERNEXUS_SKIP_PROTOCOL_REGISTRATION").is_none() {
                let _ = app.deep_link().register_all();
            }

            // the tray; a system with no tray (some Linux desktops) goes on without it, and the window then closes normally
            let tray = (|| -> tauri::Result<()> {
                let open = MenuItem::with_id(app, "open", "Open PeerNexus", true, None::<&str>)?;
                let restart =
                    MenuItem::with_id(app, "restart", "Restart engine", true, None::<&str>)?;
                let quit = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
                let menu = Menu::with_items(app, &[&open, &restart, &quit])?;
                let mut builder = TrayIconBuilder::new()
                    .tooltip("PeerNexus")
                    .menu(&menu)
                    .show_menu_on_left_click(false);
                if let Some(icon) = app.default_window_icon() {
                    builder = builder.icon(icon.clone());
                }
                builder
                    .on_menu_event(|app, event| match event.id.as_ref() {
                        "open" => show_window(app),
                        "restart" => restart_engine(app),
                        "quit" => {
                            stop_daemon(app);
                            app.exit(0);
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
                            show_window(tray.app_handle());
                        }
                    })
                    .build(app)?;
                Ok(())
            })();
            if let Err(e) = tray {
                eprintln!("no tray icon: {e}");
                app.manage(NoTray);
            }
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("the application builds");

    app.run(|app, event| {
        match event {
            // the last window closed: with a tray the app goes on without a window; the tray's Quit calls exit(0)
            RunEvent::ExitRequested { api, code, .. }
                if code.is_none() && app.try_state::<NoTray>().is_none() =>
            {
                api.prevent_exit();
            }
            RunEvent::Exit => stop_daemon(app),
            _ => {}
        }
    });
}

/// "checkForUpdates" in the daemon's settings file (off unless the person turned it on in Settings).
fn updates_wanted(config: &std::path::Path) -> bool {
    std::fs::read_to_string(config)
        .ok()
        .and_then(|text| serde_json::from_str::<serde_json::Value>(&text).ok())
        .and_then(|value| value.get("checkForUpdates").and_then(|v| v.as_bool()))
        .unwrap_or(false)
}

/// At start, when the person asked for it: ask the release page for a newer version, check its signature against the
/// key built into this app, install it and restart. Nothing is sent when the setting is off; a failure is only logged.
/// PEERNEXUS_UPDATE_URL points the check at another manifest (the update test uses it); the signature is still checked.
fn check_for_update_if_asked(app: AppHandle, config: PathBuf, engine_log: Arc<Mutex<EngineLog>>) {
    if !updates_wanted(&config) {
        return;
    }
    tauri::async_runtime::spawn(async move {
        use tauri_plugin_updater::UpdaterExt;
        let log = |line: String| {
            if let Ok(mut writer) = engine_log.lock() {
                writer.line(line.as_bytes());
            }
        };
        let mut builder = app.updater_builder();
        if let Ok(url) = std::env::var("PEERNEXUS_UPDATE_URL") {
            if let Ok(parsed) = url.parse() {
                builder = match builder.endpoints(vec![parsed]) {
                    Ok(b) => b,
                    Err(e) => {
                        log(format!("update: bad address: {e}"));
                        return;
                    }
                };
            }
        }
        let updater = match builder.build() {
            Ok(u) => u,
            Err(e) => {
                log(format!("update: not set up: {e}"));
                return;
            }
        };
        match updater.check().await {
            Ok(Some(update)) => {
                log(format!(
                    "update: {} is available (this is {})",
                    update.version, update.current_version
                ));
                match update.download_and_install(|_, _| {}, || {}).await {
                    Ok(()) => {
                        log("update: installed, restarting".to_string());
                        stop_daemon(&app);
                        app.restart();
                    }
                    Err(e) => log(format!("update: not installed: {e}")),
                }
            }
            Ok(None) => log("update: this is the newest version".to_string()),
            Err(e) => log(format!("update: could not ask: {e}")),
        }
    });
}

/// Marks a start where the system gave no tray icon.
struct NoTray;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_crashing_engine_is_restarted_a_few_times_and_then_left_alone_until_the_window_has_passed()
    {
        let start = Instant::now();
        let mut crashes = Vec::new();
        let seconds: Vec<_> = (0..4)
            .map(|i| restart_delay(&mut crashes, start + Duration::from_secs(i * 10)))
            .collect();
        assert_eq!(
            seconds,
            [
                Some(Duration::from_secs(1)),
                Some(Duration::from_secs(2)),
                Some(Duration::from_secs(4)),
                None
            ]
        );
        assert_eq!(
            restart_delay(&mut crashes, start + CRASH_WINDOW * 2),
            Some(Duration::from_secs(1))
        );
    }
}
