use crate::book::BookEntry;
use crate::config::{AppTheme, Config, ReaderFont, ReaderTheme, ReaderWidth};
use crate::cover;
use crate::epub_reader::ParagraphStyle;
use crate::layout::Viewport;
use crate::library::{self, Library, LibraryFilter, SortMode};
use crate::library_ops;
use crate::reader::ReaderSession;
use crate::zlib::{SearchBook, ZlibClient};
use dioxus::prelude::*;
use std::sync::atomic::{AtomicU64, Ordering};
use uuid::Uuid;

/// The desktop asset protocol is not available when the binary is built with
/// plain `cargo build`, so the stylesheet is embedded in the app itself.
pub const APP_CSS: &str = concat!(
    include_str!("../assets/fonts.css"),
    include_str!("../assets/style.css")
);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum View {
    Library,
    Search,
    Downloads,
    Settings,
    Reader,
}

// ---- Toasts ----

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ToastKind {
    Success,
    Error,
    Info,
}

impl ToastKind {
    fn class(self) -> &'static str {
        match self {
            ToastKind::Success => "success",
            ToastKind::Error => "error",
            ToastKind::Info => "info",
        }
    }

    fn icon(self) -> &'static str {
        match self {
            ToastKind::Success => "check",
            ToastKind::Error => "alert",
            ToastKind::Info => "info",
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
struct Toast {
    id: u64,
    kind: ToastKind,
    message: String,
    /// The removed book an “Undo” button would restore, if any.
    undo: Option<BookEntry>,
}

static TOAST_SEQ: AtomicU64 = AtomicU64::new(1);

/// Push a toast and auto-dismiss it after a few seconds.
fn push_toast(toasts: Signal<Vec<Toast>>, kind: ToastKind, message: impl Into<String>) {
    push_toast_with(toasts, kind, message, None);
}

/// Push a toast with an optional undo action. Actionable toasts stay up a
/// little longer so the reader has time to use them.
fn push_toast_with(
    mut toasts: Signal<Vec<Toast>>,
    kind: ToastKind,
    message: impl Into<String>,
    undo: Option<BookEntry>,
) {
    let id = TOAST_SEQ.fetch_add(1, Ordering::Relaxed);
    let lifetime = if undo.is_some() { 7 } else { 4 };
    toasts.write().push(Toast {
        id,
        kind,
        message: message.into(),
        undo,
    });
    spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(lifetime)).await;
        toasts.write().retain(|toast| toast.id != id);
    });
}

/// Push an informational toast that stays up for a caller-chosen number of
/// seconds. Used for slow operations (e.g. opening a PDF) so the “working…”
/// notice does not vanish before the work finishes.
fn push_toast_for(mut toasts: Signal<Vec<Toast>>, message: impl Into<String>, seconds: u64) {
    let id = TOAST_SEQ.fetch_add(1, Ordering::Relaxed);
    toasts.write().push(Toast {
        id,
        kind: ToastKind::Info,
        message: message.into(),
        undo: None,
    });
    spawn(async move {
        tokio::time::sleep(std::time::Duration::from_secs(seconds)).await;
        toasts.write().retain(|toast| toast.id != id);
    });
}

// ---- Downloads ----

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DownloadPhase {
    Downloading,
    Done,
    Error,
}

impl DownloadPhase {
    fn is_active(self) -> bool {
        matches!(self, DownloadPhase::Downloading)
    }
}

/// One tracked download. The queue is owned by `App`, so progress and results
/// stay visible when the reader leaves the “Get books” page.
#[derive(Debug, Clone, PartialEq)]
struct DownloadTask {
    key: String,
    title: String,
    author: String,
    book: SearchBook,
    progress: f32,
    phase: DownloadPhase,
    error: Option<String>,
    book_id: Option<Uuid>,
}

impl DownloadTask {
    fn percent(&self) -> u32 {
        (self.progress.clamp(0.0, 1.0) * 100.0).round() as u32
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
struct DownloadStats {
    total: usize,
    active: usize,
    failed: usize,
    done: usize,
}

fn download_stats(tasks: &[DownloadTask]) -> DownloadStats {
    let mut stats = DownloadStats {
        total: tasks.len(),
        ..Default::default()
    };
    for task in tasks {
        match task.phase {
            DownloadPhase::Downloading => stats.active += 1,
            DownloadPhase::Error => stats.failed += 1,
            DownloadPhase::Done => stats.done += 1,
        }
    }
    stats
}

fn download_summary(stats: DownloadStats) -> String {
    let mut parts = Vec::new();
    if stats.active > 0 {
        parts.push(format!("{} downloading", stats.active));
    }
    if stats.failed > 0 {
        parts.push(format!("{} failed", stats.failed));
    }
    if stats.done > 0 {
        parts.push(format!("{} finished", stats.done));
    }
    parts.join(" · ")
}

/// Sidebar entry for the download queue. It reads the queue itself so a
/// progress update only repaints this badge, not the whole app shell.
#[component]
fn DownloadsNav(
    downloads: Signal<Vec<DownloadTask>>,
    mut view: Signal<View>,
) -> Element {
    let stats = {
        let tasks = downloads.read();
        download_stats(tasks.as_slice())
    };
    let title = if stats.total == 0 {
        "Downloads".to_string()
    } else {
        format!("Downloads — {}", download_summary(stats))
    };

    rsx! {
        button {
            class: if view() == View::Downloads { "nav-item active" } else { "nav-item" },
            title: "{title}",
            aria_label: "Downloads",
            aria_current: if view() == View::Downloads { "page" } else { "false" },
            onclick: move |_| view.set(View::Downloads),
            span { class: "nav-icon", {icon("list", 18)} }
            span { class: "nav-label", "Downloads" }
            if stats.total > 0 {
                span {
                    class: if stats.failed > 0 { "nav-badge error" } else { "nav-badge" },
                    "{stats.total}"
                }
            }
        }
    }
}

fn upsert_download(mut downloads: Signal<Vec<DownloadTask>>, task: DownloadTask) {
    let mut list = downloads.write();
    if let Some(existing) = list.iter_mut().find(|item| item.key == task.key) {
        *existing = task;
    } else {
        list.push(task);
    }
}

fn update_download(
    mut downloads: Signal<Vec<DownloadTask>>,
    key: &str,
    update: impl FnOnce(&mut DownloadTask),
) {
    let mut list = downloads.write();
    if let Some(task) = list.iter_mut().find(|item| item.key == key) {
        update(task);
    }
}

/// Build a client from the saved account *and* the saved session, so a
/// download or search never triggers another sign-in.
fn zlib_client(config: &Config) -> ZlibClient {
    ZlibClient::with_session(
        config.zlib_domain.clone(),
        config.zlib_email.clone(),
        config.zlib_password.clone(),
        config.zlib_user_id.clone(),
        config.zlib_user_key.clone(),
    )
}

fn has_saved_session(config: &Config) -> bool {
    !config.zlib_user_id.trim().is_empty() && !config.zlib_user_key.trim().is_empty()
}

fn remember_zlib_session(mut config: Signal<Config>, client: &ZlibClient) {
    let Some((user_id, user_key)) = client.session() else {
        return;
    };
    let mut saved = config.write();
    if saved.zlib_user_id != user_id || saved.zlib_user_key != user_key {
        saved.zlib_user_id = user_id;
        saved.zlib_user_key = user_key;
        saved.save();
    }
}

fn forget_zlib_session(mut config: Signal<Config>) {
    let mut saved = config.write();
    saved.zlib_user_id.clear();
    saved.zlib_user_key.clear();
    // Signing out is a deliberate choice; do not silently sign back in on the
    // next launch.
    saved.zlib_auto_sign_in = false;
    saved.save();
}

#[component]
pub fn App() -> Element {
    use_hook(|| {
        let _ = document::eval(
            "document.title = 'Estante'; document.documentElement.lang = 'en';",
        );
    });

    let mut library = use_signal(Library::load);
    let mut config = use_signal(Config::load);

    // tao's window builder does not reliably apply `with_maximized` on Windows,
    // so re-apply the saved preference to the live window once it exists.
    let desktop = dioxus::desktop::use_window();
    use_hook(move || {
        if config.peek().open_maximized {
            desktop.window.set_maximized(true);
        }
    });

    // QA hook, alongside ESTANTE_DATA_DIR: lets screenshot and end-to-end
    // tooling open a specific screen without driving the native window.
    let startup_view = match std::env::var("ESTANTE_START_VIEW").as_deref() {
        Ok("search") => View::Search,
        Ok("downloads") => View::Downloads,
        Ok("settings") => View::Settings,
        _ => View::Library,
    };
    let mut view = use_signal(|| startup_view);
    let filter = use_signal(String::new);
    let library_filter = use_signal(LibraryFilter::default);
    let sort_mode = use_signal(|| config.read().default_sort);
    let open_error = use_signal(|| None::<String>);
    let reader = use_signal(|| None::<ReaderSession>);
    let toc_open = use_signal(|| false);
    let reader_settings_open = use_signal(|| false);

    let zlib_query = use_signal(String::new);
    let zlib_ext = use_signal(String::new);
    let zlib_lang = use_signal(|| "english".to_string());
    let zlib_results = use_signal(Vec::<SearchBook>::new);
    let zlib_status = use_signal(String::new);
    let zlib_searched = use_signal(|| false);
    let login_status = use_signal(String::new);
    let busy = use_signal(|| false);
    let opening = use_signal(|| false);
    let update_state = use_signal(UpdateState::default);
    let zlib_page = use_signal(|| 1u32);
    let zlib_pages = use_signal(|| 0u32);
    let mut toasts = use_signal(Vec::<Toast>::new);
    let downloads = use_signal(Vec::<DownloadTask>::new);

    // Scrolling the reader updates the saved position; one listener covers
    // every book opened for the rest of the run.
    use_hook(move || watch_reader_scroll(library, reader));

    // Sign in once: restore the session saved by a previous launch, or quietly
    // use the saved credentials when there is no session yet.
    use_hook(move || {
        let saved = config.peek().clone();
        if has_saved_session(&saved)
            || !saved.zlib_auto_sign_in
            || saved.zlib_email.trim().is_empty()
            || saved.zlib_password.is_empty()
        {
            return;
        }
        let config = config;
        spawn(async move {
            let mut client = zlib_client(&saved);
            if client.login().await.is_ok() {
                remember_zlib_session(config, &client);
            }
        });
    });

    // The webview is resizable in any direction. Track the logical window size
    // and derive the shell, grid and reader geometry from it.
    let window = dioxus::desktop::use_window();
    // Keep the native title bar in step with the in-app theme.
    let theme_window = window.clone();
    use_effect(move || {
        let desired = if config.read().theme == AppTheme::Dark {
            dioxus::desktop::tao::window::Theme::Dark
        } else {
            dioxus::desktop::tao::window::Theme::Light
        };
        if theme_window.theme() != desired {
            theme_window.set_theme(Some(desired));
        }
    });

    // Some desktop sessions open the window behind other windows, minimized or
    // on another virtual desktop. Make sure it is shown and given focus.
    let focus_window = window.clone();
    use_effect(move || {
        focus_window.set_visible(true);
        // Windows parks minimised/restored windows at (-32000, -32000). If the
        // window ended up off-screen, pull it back onto the primary display so
        // it is actually reachable.
        if let Ok(position) = focus_window.outer_position() {
            if position.x < -1000 || position.y < -1000 {
                focus_window.set_outer_position(
                    dioxus::desktop::tao::dpi::LogicalPosition::new(80.0, 80.0),
                );
            }
        }
        focus_window.set_focus();
    });

    let mut viewport = use_signal(|| {
        let size = window.inner_size();
        let scale = window.scale_factor() as f32;
        Viewport::from_physical(size.width as f32, size.height as f32, scale)
            .unwrap_or_default()
    });
    let resize_window = window.clone();
    dioxus::desktop::use_wry_event_handler(move |event, _| {
        if let dioxus::desktop::tao::event::Event::WindowEvent {
            event: dioxus::desktop::WindowEvent::Resized(event_size),
            ..
        } = event
        {
            // Prefer the live window size, but fall back to the event payload
            // if the window cannot report one yet. Zero-sized events are ignored.
            let live = resize_window.inner_size();
            let scale = resize_window.scale_factor() as f32;
            let next = Viewport::from_physical(live.width as f32, live.height as f32, scale)
                .or_else(|| {
                    Viewport::from_physical(
                        event_size.width as f32,
                        event_size.height as f32,
                        scale,
                    )
                });
            if let Some(next) = next {
                if *viewport.peek() != next {
                    viewport.set(next);
                }
            }
        }
    });

    let vp = viewport();
    let dark = config.read().theme == AppTheme::Dark;
    let reading = view() == View::Reader;
    let root_class = format!(
        "app {} {}{}",
        if dark { "dark" } else { "light" },
        vp.shell().class(),
        if reading { " reading" } else { "" }
    );
    let toast_items = toasts.read().clone();

    rsx! {
        div { class: "{root_class}",
            aside { class: "sidebar",
                div { class: "brand",
                    div { class: "logo", aria_hidden: "true",
                        svg {
                            width: "24",
                            height: "24",
                            view_box: "0 0 24 24",
                            fill: "none",
                            stroke: "currentColor",
                            stroke_width: "1.6",
                            stroke_linecap: "round",
                            stroke_linejoin: "round",
                            path { d: "M3.5 4h17" }
                            path { d: "M3.5 12h17" }
                            path { d: "M3.5 20h17" }
                            path { d: "M6.5 12V6.5" }
                            path { d: "M9.5 12V5" }
                            path { d: "M12.5 12V7" }
                            path { d: "M15.5 12V5.8" }
                            path { d: "M7.5 20V13.5" }
                            path { d: "M10.5 20V12.8" }
                            path { d: "M13.5 20V15" }
                            path { d: "M16.5 20V14.2" }
                        }
                    }
                    div { class: "brand-text",
                        div { class: "brand-name", "Estante" }
                        div { class: "brand-sub", "ebook hub & reader" }
                    }
                }
                nav { class: "nav", aria_label: "Primary",
                    button {
                        class: if view() == View::Library { "nav-item active" } else { "nav-item" },
                        title: "Library",
                        aria_label: "Library",
                        aria_current: if view() == View::Library { "page" } else { "false" },
                        onclick: move |_| view.set(View::Library),
                        span { class: "nav-icon", {icon("library", 18)} }
                        span { class: "nav-label", "Library" }
                    }
                    button {
                        class: if view() == View::Search { "nav-item active" } else { "nav-item" },
                        title: "Get books",
                        aria_label: "Get books",
                        aria_current: if view() == View::Search { "page" } else { "false" },
                        onclick: move |_| view.set(View::Search),
                        span { class: "nav-icon", {icon("download", 18)} }
                        span { class: "nav-label", "Get books" }
                    }
                    DownloadsNav { downloads, view }
                    button {
                        class: if view() == View::Settings { "nav-item active" } else { "nav-item" },
                        title: "Settings",
                        aria_label: "Settings",
                        aria_current: if view() == View::Settings { "page" } else { "false" },
                        onclick: move |_| view.set(View::Settings),
                        span { class: "nav-icon", {icon("sliders", 18)} }
                        span { class: "nav-label", "Settings" }
                    }
                }
                div { class: "sidebar-footer",
                    button {
                        class: "nav-item theme-btn",
                        title: if dark { "Switch to light mode" } else { "Switch to dark mode" },
                        aria_label: if dark { "Switch to light mode" } else { "Switch to dark mode" },
                        onclick: move |_| {
                            let next = if config.read().theme == AppTheme::Dark {
                                AppTheme::Light
                            } else {
                                AppTheme::Dark
                            };
                            config.write().theme = next;
                            config.write().save();
                        },
                        span { class: "nav-icon", {icon(if dark { "sun" } else { "moon" }, 18)} }
                        span { class: "nav-label", if dark { "Light mode" } else { "Dark mode" } }
                    }
                    button {
                        class: "btn-accent add-btn",
                        title: "Add books",
                        aria_label: "Add books",
                        onclick: move |_| pick_and_import(library, open_error, toasts),
                        {icon("plus", 16)}
                        span { class: "btn-label", "Add books" }
                    }
                }
            }
            main { class: "content",
                if reading {
                    { reader_view(
                        reader, config, library, view, toc_open, reader_settings_open, vp,
                    ) }
                } else if view() == View::Search {
                    { search_view(
                        app_zlib(
                            zlib_query, zlib_ext, zlib_lang, zlib_results, zlib_status, zlib_searched,
                            login_status, busy, zlib_page, zlib_pages, opening,
                        ),
                        config,
                        library,
                        reader,
                        view,
                        open_error,
                        toc_open,
                        opening,
                        toasts,
                        downloads,
                    ) }
                } else if view() == View::Downloads {
                    { downloads_view(
                        downloads, library, reader, config, view, open_error, toc_open, opening, toasts,
                    ) }
                } else if view() == View::Settings {
                    { settings_view(config, sort_mode, library, update_state, toasts) }
                } else {
                    { library_view(
                        library, filter, library_filter, sort_mode, reader, view, open_error, toc_open,
                        opening, vp, toasts,
                    ) }
                }
            }
            if opening() {
                div {
                    class: "app-loading",
                    role: "status",
                    aria_label: "Opening your book",
                    div { class: "app-loading-card",
                        div { class: "spinner", aria_hidden: "true" }
                        span { class: "app-loading-text", "Opening your book…" }
                    }
                }
            }
            div { class: "toast-stack", role: "region", aria_label: "Notifications", aria_live: "polite",
                for toast in toast_items {
                    div { key: "{toast.id}", class: "toast {toast.kind.class()}",
                        span { class: "toast-icon", {icon(toast.kind.icon(), 18)} }
                        span { class: "toast-message", "{toast.message}" }
                        if let Some(book) = toast.undo.clone() {
                            button {
                                class: "toast-action",
                                onclick: move |_| {
                                    library.write().add(book.clone());
                                    library.write().save();
                                    push_toast(
                                        toasts,
                                        ToastKind::Success,
                                        format!("Restored “{}” to your library.", book.title),
                                    );
                                    toasts.write().retain(|item| item.id != toast.id);
                                },
                                "Undo"
                            }
                        }
                        button {
                            class: "toast-close",
                            aria_label: "Dismiss notification",
                            onclick: move |_| toasts.write().retain(|item| item.id != toast.id),
                            {icon("close", 14)}
                        }
                    }
                }
            }
        }
    }
}

fn pick_and_import(
    mut library: Signal<Library>,
    mut open_error: Signal<Option<String>>,
    toasts: Signal<Vec<Toast>>,
) {
    let Some(paths) = rfd::FileDialog::new()
        .add_filter("Books", &["epub", "pdf", "mobi", "azw3", "fb2", "txt"])
        .pick_files()
    else {
        return;
    };

    let mut imported = 0usize;
    let mut failures = Vec::new();
    for path in paths {
        match library_ops::import_file(&path) {
            Ok(entry) => {
                library.write().add(entry);
                imported += 1;
            }
            Err(error) => {
                let name = path
                    .file_name()
                    .map(|name| name.to_string_lossy().to_string())
                    .unwrap_or_else(|| path.display().to_string());
                failures.push(format!("{name}: {error}"));
            }
        }
    }

    if imported > 0 {
        library.write().save();
        push_toast(
            toasts,
            ToastKind::Success,
            format!("Imported {imported} book{}.", if imported == 1 { "" } else { "s" }),
        );
    }
    if failures.is_empty() {
        open_error.set(None);
    } else {
        let message = failures.join(" · ");
        open_error.set(Some(message.clone()));
        push_toast(toasts, ToastKind::Error, message);
    }
}

// ---- Library ----

/// Open a library book in the reader, recording progress and moving focus to
/// the reading surface. Shared by the library grid and the search results so a
/// downloaded book can be opened straight from "Get books".
#[allow(clippy::too_many_arguments)]
fn open_book_in_reader(
    id: Uuid,
    mut library: Signal<Library>,
    mut reader: Signal<Option<ReaderSession>>,
    mut view: Signal<View>,
    mut open_error: Signal<Option<String>>,
    mut toc_open: Signal<bool>,
    mut opening: Signal<bool>,
    toasts: Signal<Vec<Toast>>,
) {
    let entry = library.read().books.iter().find(|b| b.id == id).cloned();
    let Some(entry) = entry else {
        return;
    };
    let entry_id = entry.id;
    let title = entry.title.clone();
    open_error.set(None);
    // The window is busy until the parse finishes: the overlay below covers the
    // whole shell so a second click cannot start another open behind this one.
    opening.set(true);
    spawn(async move {
        // Opening a book parses it (PDF text extraction especially is slow and
        // IO heavy). Doing that on the UI thread freezes the whole window, so
        // run it on a blocking worker and only touch the UI once it finishes.
        let opened = tokio::task::spawn_blocking(move || ReaderSession::open(&entry)).await;
        match opened {
            Ok(Ok(session)) => {
                let resumed_at = session.chapter_offset;
                {
                    let mut lib = library.write();
                    lib.record_position(
                        entry_id,
                        session.chapter,
                        session.total(),
                        resumed_at,
                    );
                    lib.save();
                }
                reader.set(Some(session));
                toc_open.set(false);
                view.set(View::Reader);
                open_error.set(None);
                // Reopen on the line the reader left off at, then give the new
                // reading surface keyboard focus so ←/→ work immediately.
                focus_reader_root(resumed_at);
            }
            Ok(Err(error)) => {
                let message = error.to_string();
                open_error.set(Some(message.clone()));
                push_toast(toasts, ToastKind::Error, message);
            }
            Err(error) => {
                let message = format!("Could not open the book: {error}");
                open_error.set(Some(message.clone()));
                push_toast(toasts, ToastKind::Error, message);
            }
        }
        opening.set(false);
    });
}

#[allow(clippy::too_many_arguments)]
fn library_view(
    mut library: Signal<Library>,
    mut filter: Signal<String>,
    mut library_filter: Signal<LibraryFilter>,
    mut sort_mode: Signal<SortMode>,
    reader: Signal<Option<ReaderSession>>,
    mut view: Signal<View>,
    mut open_error: Signal<Option<String>>,
    toc_open: Signal<bool>,
    opening: Signal<bool>,
    viewport: Viewport,
    toasts: Signal<Vec<Toast>>,
) -> Element {
    let query = filter();
    let active_filter = library_filter();
    let all_books = library.read().books.clone();
    let books = library::filtered_books(&all_books, &query, active_filter, sort_mode());
    let total = all_books.len();
    let favorite_count = all_books.iter().filter(|b| b.favorite).count();
    let in_progress = all_books
        .iter()
        .filter(|b| b.progress > 0.0 && b.progress < library::FINISHED_THRESHOLD)
        .count();
    let finished = all_books
        .iter()
        .filter(|b| b.progress >= library::FINISHED_THRESHOLD)
        .count();
    let hero = if query.trim().is_empty() && active_filter == LibraryFilter::All {
        library::continue_reading(&all_books).cloned()
    } else {
        None
    };
    let section_title = match active_filter {
        LibraryFilter::All => "All books",
        LibraryFilter::Reading => "Currently reading",
        LibraryFilter::Finished => "Finished books",
        LibraryFilter::Favorites => "Favorites",
    };
    let filter_counts = [
        (LibraryFilter::All, total),
        (LibraryFilter::Reading, in_progress),
        (LibraryFilter::Finished, finished),
        (LibraryFilter::Favorites, favorite_count),
    ];
    let empty_heading = if active_filter == LibraryFilter::All {
        "No books match"
    } else {
        "Nothing on this shelf yet"
    };
    let empty_copy = if active_filter == LibraryFilter::All {
        "Try a different title or author, or clear the filters to see your whole shelf."
    } else {
        "Books appear here as you read, finish, or favorite them. Try another shelf or clear the filters."
    };

    let mut subtitle = format!("{} book{}", total, if total == 1 { "" } else { "s" });
    if in_progress > 0 {
        subtitle.push_str(&format!(" · {in_progress} in progress"));
    }
    if finished > 0 {
        subtitle.push_str(&format!(" · {finished} finished"));
    }

    let open_book = move |id: Uuid| {
        open_book_in_reader(id, library, reader, view, open_error, toc_open, opening, toasts);
    };

    let toggle_favorite = move |id: Uuid| {
        let mut lib = library.write();
        lib.toggle_favorite(id);
        lib.save();
    };

    let remove_book = move |id: Uuid| {
        let removed = {
            let mut lib = library.write();
            let removed = lib.remove(id);
            if removed.is_some() {
                lib.save();
            }
            removed
        };
        if let Some(book) = removed {
            push_toast_with(
                toasts,
                ToastKind::Info,
                format!("Removed “{}” from your library.", book.title),
                Some(book),
            );
        }
    };

    let columns = viewport.library_columns();

    rsx! {
        div { class: "page",
            div { class: "page-header",
                div { class: "heading-group",
                    h1 { class: "page-title", "Your library" }
                    p { class: "page-subtitle", "{subtitle}" }
                }
                div { class: "page-actions",
                    button { class: "btn-ghost", onclick: move |_| view.set(View::Search),
                        {icon("download", 16)}
                        span { "Get books" }
                    }
                    button {
                        class: "btn-accent",
                        aria_label: "Add books",
                        onclick: move |_| pick_and_import(library, open_error, toasts),
                        {icon("plus", 16)}
                        span { "Add books" }
                    }
                }
            }

            if let Some(error) = open_error() {
                div { class: "banner error", role: "alert",
                    span { class: "banner-icon", {icon("alert", 18)} }
                    span { class: "banner-text", "{error}" }
                    button {
                        class: "banner-close",
                        aria_label: "Dismiss",
                        onclick: move |_| open_error.set(None),
                        {icon("close", 16)}
                    }
                }
            }

            if let Some(book) = hero {
                ContinueCard { book, on_open: open_book }
            }

            if total > 0 {
                div { class: "toolbar",
                    div { class: "search-field",
                        {icon("search", 17)}
                        input {
                            class: "input search-input",
                            r#type: "text",
                            value: "{filter()}",
                            placeholder: "Search by title or author…",
                            aria_label: "Search your library",
                            oninput: move |event| filter.set(event.value()),
                        }
                        if !query.is_empty() {
                            button {
                                class: "search-clear",
                                aria_label: "Clear search",
                                onclick: move |_| filter.set(String::new()),
                                {icon("close", 14)}
                            }
                        }
                    }
                    div { class: "segmented shelf-filters", role: "group", aria_label: "Filter library",
                        for (option, count) in filter_counts {
                            button {
                                class: if active_filter == option { "segment active" } else { "segment" },
                                aria_pressed: if active_filter == option { "true" } else { "false" },
                                onclick: move |_| library_filter.set(option),
                                span { "{option.label()}" }
                                if count > 0 {
                                    span { class: "chip-count", "{count}" }
                                }
                            }
                        }
                    }
                    div { class: "segmented", role: "group", aria_label: "Sort books",
                        for mode in [SortMode::Recent, SortMode::Title, SortMode::Author].into_iter() {
                            button {
                                class: if sort_mode() == mode { "segment active" } else { "segment" },
                                aria_pressed: if sort_mode() == mode { "true" } else { "false" },
                                onclick: move |_| sort_mode.set(mode),
                                "{mode.label()}"
                            }
                        }
                    }
                }

                div { class: "section-head",
                    h2 { class: "section-title", "{section_title}" }
                    span { class: "section-count", "{books.len()}" }
                    if !query.trim().is_empty() {
                        span { class: "section-note", "matching “{query.trim()}”" }
                    }
                }

                if books.is_empty() {
                    div { class: "empty",
                        div { class: "empty-icon-wrap", {icon("search", 26)} }
                        h2 { "{empty_heading}" }
                        p { "{empty_copy}" }
                        div { class: "empty-actions",
                            button {
                                class: "btn-ghost",
                                onclick: move |_| {
                                    filter.set(String::new());
                                    library_filter.set(LibraryFilter::All);
                                },
                                "Clear filters"
                            }
                        }
                    }
                } else {
                    div {
                        class: "book-grid",
                        style: "grid-template-columns: repeat({columns}, minmax(0, 1fr));",
                        for book in books {
                            BookCard {
                                key: "{book.id}",
                                book: book.clone(),
                                on_open: open_book,
                                on_toggle_favorite: toggle_favorite,
                                on_remove: remove_book,
                            }
                        }
                    }
                }
            } else {
                div { class: "empty",
                    div { class: "empty-icon-wrap", {icon("library", 28)} }
                    h2 { "Your shelf is empty" }
                    p { "Add EPUB files from your computer, or find something new from Z-Library." }
                    div { class: "empty-actions",
                        button { class: "btn-accent", onclick: move |_| pick_and_import(library, open_error, toasts),
                            {icon("plus", 16)}
                            span { "Add books" }
                        }
                        button { class: "btn-ghost", onclick: move |_| view.set(View::Search), "Get books" }
                    }
                }
            }
        }
    }
}

#[component]
fn BookCard(
    book: BookEntry,
    on_open: EventHandler<Uuid>,
    on_toggle_favorite: EventHandler<Uuid>,
    on_remove: EventHandler<Uuid>,
) -> Element {
    let mut confirming_remove = use_signal(|| false);
    let id = book.id;
    let pct = book.progress_percent();
    let cover = book.cover_path.as_deref().and_then(cover::data_uri);
    let (g1, g2) = cover::gradient_hex(&book.title);
    let monogram: String = book
        .title
        .split_whitespace()
        .take(2)
        .filter_map(|word| word.chars().next())
        .collect::<String>()
        .to_uppercase();
    let read_label = if book.progress >= library::FINISHED_THRESHOLD {
        "Read again"
    } else if book.progress > 0.0 {
        "Continue"
    } else {
        "Read"
    };
    let favorite = book.favorite;
    let title = book.title.clone();
    let author = book.author.clone();
    let format = book.format.clone();
    let favorite_title = if favorite {
        "Remove from favorites"
    } else {
        "Add to favorites"
    };
    let percent_label = if pct == 0 {
        "New".to_string()
    } else {
        format!("{pct}%")
    };

    rsx! {
        article {
            class: "book-card",
            onclick: move |_| on_open.call(id),
            div { class: "book-cover",
                if let Some(uri) = cover {
                    img { class: "cover-img", src: "{uri}", alt: "{title}", loading: "lazy" }
                } else {
                    div {
                        class: "cover-fallback",
                        style: "background: linear-gradient(160deg, {g1}, {g2});",
                        span { class: "monogram", "{monogram}" }
                    }
                }
                if !format.is_empty() {
                    span { class: "format-pill", "{format}" }
                }
                button {
                    class: if favorite { "favorite-btn active" } else { "favorite-btn" },
                    title: "{favorite_title}",
                    aria_label: "{favorite_title}",
                    aria_pressed: if favorite { "true" } else { "false" },
                    onclick: move |event| {
                        event.stop_propagation();
                        on_toggle_favorite.call(id);
                    },
                    {icon("star", 16)}
                }
                button {
                    class: "remove-btn",
                    title: "Remove from library",
                    aria_label: "Remove {title} from library",
                    onclick: move |event| {
                        event.stop_propagation();
                        confirming_remove.set(true);
                    },
                    {icon("trash", 15)}
                }
            }
            if confirming_remove() {
                div {
                    class: "card-confirm",
                    role: "alertdialog",
                    aria_label: "Remove book from library",
                    onclick: move |event| event.stop_propagation(),
                    div { class: "card-confirm-title", "Remove from library?" }
                    p { class: "card-confirm-text", "“{title}” will be removed from your shelf. The file stays on your computer, and you can undo this from the notification." }
                    div { class: "card-confirm-actions",
                        button {
                            class: "btn-ghost",
                            onclick: move |event| {
                                event.stop_propagation();
                                confirming_remove.set(false);
                            },
                            "Cancel"
                        }
                        button {
                            class: "btn-danger",
                            onclick: move |event| {
                                event.stop_propagation();
                                confirming_remove.set(false);
                                on_remove.call(id);
                            },
                            "Remove"
                        }
                    }
                }
            }
            div { class: "book-info",
                h3 { class: "book-title", title: "{title}", "{title}" }
                p { class: "book-author", title: "{author}", "{author}" }
                div { class: "book-meta",
                    div { class: "progress",
                        div { class: "progress-bar", style: "width: {pct}%;" }
                    }
                    span { class: "book-percent", "{percent_label}" }
                }
                button {
                    class: "btn-read",
                    onclick: move |event| {
                        event.stop_propagation();
                        on_open.call(id);
                    },
                    "{read_label}"
                }
            }
        }
    }
}

#[component]
fn ContinueCard(book: BookEntry, on_open: EventHandler<Uuid>) -> Element {
    let id = book.id;
    let pct = book.progress_percent();
    let cover = book.cover_path.as_deref().and_then(cover::data_uri);
    let (g1, g2) = cover::gradient_hex(&book.title);
    let monogram: String = book
        .title
        .split_whitespace()
        .take(2)
        .filter_map(|word| word.chars().next())
        .collect::<String>()
        .to_uppercase();

    rsx! {
        section {
            class: "continue-card",
            onclick: move |_| on_open.call(id),
            div { class: "continue-cover",
                if let Some(uri) = cover {
                    img { class: "cover-img", src: "{uri}", alt: "{book.title}" }
                } else {
                    div {
                        class: "cover-fallback",
                        style: "background: linear-gradient(160deg, {g1}, {g2});",
                        span { class: "monogram", "{monogram}" }
                    }
                }
            }
            div { class: "continue-info",
                span { class: "continue-eyebrow", "Continue reading" }
                h2 { class: "continue-title", title: "{book.title}", "{book.title}" }
                p { class: "continue-author", "{book.author}" }
                div { class: "continue-progress",
                    div { class: "progress",
                        div { class: "progress-bar", style: "width: {pct}%;" }
                    }
                    span { class: "continue-pct", "{pct}% complete" }
                }
            }
            div { class: "continue-actions",
                button {
                    class: "btn-accent",
                    onclick: move |event| {
                        event.stop_propagation();
                        on_open.call(id);
                    },
                    "Resume"
                }
            }
        }
    }
}

// ---- Search / Z-Library ----

#[derive(Clone, Copy)]
struct ZlibBag {
    query: Signal<String>,
    ext: Signal<String>,
    lang: Signal<String>,
    results: Signal<Vec<SearchBook>>,
    status: Signal<String>,
    searched: Signal<bool>,
    login_status: Signal<String>,
    busy: Signal<bool>,
    page: Signal<u32>,
    pages: Signal<u32>,
}

#[allow(clippy::too_many_arguments)]
fn app_zlib(
    query: Signal<String>,
    ext: Signal<String>,
    lang: Signal<String>,
    results: Signal<Vec<SearchBook>>,
    status: Signal<String>,
    searched: Signal<bool>,
    login_status: Signal<String>,
    busy: Signal<bool>,
    page: Signal<u32>,
    pages: Signal<u32>,
    opening: Signal<bool>,
) -> ZlibBag {
    ZlibBag {
        query,
        ext,
        lang,
        results,
        status,
        searched,
        login_status,
        busy,
        page,
        pages,
    }
}

/// A single logical book that may be available in several file formats. The
/// Z-Library API returns one row per file, so identical titles/authors are
/// grouped here to power the per-book format picker.
#[derive(Clone, PartialEq)]
struct SearchGroup {
    key: String,
    title: String,
    author: String,
    year: String,
    language: String,
    cover: String,
    formats: Vec<SearchBook>,
}

fn group_results(books: &[SearchBook]) -> Vec<SearchGroup> {
    let mut groups: Vec<SearchGroup> = Vec::new();
    for book in books {
        let key = format!(
            "{}|{}",
            book.title.trim().to_lowercase(),
            book.author.trim().to_lowercase()
        );
        if let Some(group) = groups.iter_mut().find(|g| g.key == key) {
            if group.cover.is_empty() && !book.cover.is_empty() {
                group.cover = book.cover.clone();
            }
            group.formats.push(book.clone());
        } else {
            groups.push(SearchGroup {
                key,
                title: book.title.clone(),
                author: book.author.clone(),
                year: book.year.clone(),
                language: book.language.clone(),
                cover: book.cover.clone(),
                formats: vec![book.clone()],
            });
        }
    }
    // Prefer EPUB when a book exists in several formats; it is the most
    // readable format Estante supports.
    for group in &mut groups {
        group.formats.sort_by_key(|book| format_rank(&book.extension));
    }
    groups
}

fn format_rank(extension: &str) -> u8 {
    match extension.trim().to_lowercase().as_str() {
        "epub" => 0,
        "pdf" => 1,
        "mobi" => 2,
        "azw3" => 3,
        "fb2" => 4,
        "txt" => 5,
        _ => 6,
    }
}

fn monogram(title: &str) -> String {
    title
        .split_whitespace()
        .take(2)
        .filter_map(|word| word.chars().next())
        .collect::<String>()
        .to_uppercase()
}

/// Curated starter picks shown before the first search. Selecting one runs a
/// live search so the reader gets real, downloadable results with covers.
fn recommended_books() -> Vec<SearchBook> {
    let data = [
        ("The Great Gatsby", "F. Scott Fitzgerald", "1925"),
        ("Pride and Prejudice", "Jane Austen", "1813"),
        ("Nineteen Eighty-Four", "George Orwell", "1949"),
        ("To Kill a Mockingbird", "Harper Lee", "1960"),
        ("The Hobbit", "J. R. R. Tolkien", "1937"),
        ("Dune", "Frank Herbert", "1965"),
        ("The Odyssey", "Homer", ""),
        ("Jane Eyre", "Charlotte Brontë", "1847"),
        ("The Brothers Karamazov", "Fyodor Dostoevsky", "1880"),
        ("Moby-Dick", "Herman Melville", "1851"),
        ("Frankenstein", "Mary Shelley", "1818"),
        ("The Picture of Dorian Gray", "Oscar Wilde", "1890"),
    ];
    data.iter()
        .map(|(title, author, year)| SearchBook {
            id: String::new(),
            hash: String::new(),
            title: (*title).to_string(),
            author: (*author).to_string(),
            year: (*year).to_string(),
            language: "English".to_string(),
            cover: String::new(),
            extension: "epub".to_string(),
            size: String::new(),
            download_url: String::new(),
        })
        .collect()
}

/// Run a search for one page of the mirror's results.
///
/// The mirror pages its results, so the page is part of the query: a filtered
/// search starts again at page one, and the arrows move through the rest.
#[allow(clippy::too_many_arguments)]
fn perform_search(query: String, ext: String, lang: String, page: u32, config: Signal<Config>, z: ZlibBag) {
    let query = query.trim().to_string();
    if query.is_empty() {
        return;
    }
    let mut status = z.status;
    let mut busy = z.busy;
    let mut searched = z.searched;
    let mut results = z.results;
    let mut current_page = z.page;
    let mut pages = z.pages;

    searched.set(true);
    busy.set(true);
    status.set("Searching…".into());
    let page = page.max(1);
    spawn(async move {
        let cfg = config.read().clone();
        let mut client = zlib_client(&cfg);
        let options = crate::zlib::SearchOptions {
            page: page as i32,
            count: 20,
            extensions: if ext.is_empty() { vec![] } else { vec![ext] },
            languages: if lang.is_empty() { vec![] } else { vec![lang] },
            exact: false,
        };
        let outcome = async {
            client.ensure_login().await?;
            client.search(&query, &options).await
        }
        .await;
        // A fresh login has a new session worth keeping for next launch.
        remember_zlib_session(config, &client);
        match outcome {
            Ok(result) => {
                results.set(result.books);
                current_page.set(result.page.max(1) as u32);
                pages.set(result.total_pages.max(0) as u32);
                // The grouped result list shows the authoritative count; a raw
                // row count here would disagree with it when one book has
                // several formats.
                status.set(String::new());
            }
            Err(error) => status.set(format!("{error}")),
        }
        busy.set(false);
    });
}

/// Sign in (or reuse the saved session) and keep the resulting cookies so the
/// reader never has to sign in again on this computer.
fn login_zlib(
    config: Signal<Config>,
    busy: Signal<bool>,
    login_status: Signal<String>,
    toasts: Signal<Vec<Toast>>,
) {
    if busy() {
        return;
    }
    let cfg = config.read().clone();
    let mut config = config;
    let mut busy = busy;
    let mut login_status = login_status;
    config.write().save();
    busy.set(true);
    login_status.set("Signing in…".into());
    spawn(async move {
        let mut client = zlib_client(&cfg);
        let result = client.login().await;
        busy.set(false);
        match result {
            Ok(()) => {
                remember_zlib_session(config, &client);
                {
                    let mut saved = config.write();
                    saved.zlib_auto_sign_in = true;
                    saved.save();
                }
                login_status.set("Signed in.".into());
                push_toast(
                    toasts,
                    ToastKind::Success,
                    "Signed in to Z-Library. You won’t need to sign in again on this computer.",
                );
            }
            Err(error) => {
                let message = format!("{error}");
                login_status.set(message.clone());
                push_toast(toasts, ToastKind::Error, message);
            }
        }
    });
}

/// Queue a download in the app-wide tracker and add the finished book to the
/// library. Progress keeps updating even if the reader changes pages.
fn start_download(
    downloads: Signal<Vec<DownloadTask>>,
    library: Signal<Library>,
    config: Signal<Config>,
    toasts: Signal<Vec<Toast>>,
    key: String,
    book: SearchBook,
) {
    upsert_download(
        downloads,
        DownloadTask {
            key: key.clone(),
            title: book.title.clone(),
            author: book.author.clone(),
            book: book.clone(),
            progress: 0.0,
            phase: DownloadPhase::Downloading,
            error: None,
            book_id: None,
        },
    );
    let cfg = config.read().clone();
    let title = book.title.clone();
    spawn(async move {
        let mut library = library;
        let outcome: Result<Uuid, String> = async {
            let mut client = zlib_client(&cfg);
            client.ensure_login().await.map_err(|e| e.to_string())?;
            remember_zlib_session(config, &client);
            let tmp = std::env::temp_dir();
            let progress_downloads = downloads;
            let progress_key = key.clone();
            let path = client
                .download_stream(&book, &tmp, move |progress| {
                    update_download(progress_downloads, &progress_key, |task| {
                        task.progress = progress.clamp(0.0, 1.0);
                    });
                })
                .await
                .map_err(|e| e.to_string())?;
            let mut entry = library_ops::import_downloaded(
                &path,
                &book.title,
                &book.author,
                &book.extension,
            )
            .map_err(|e| e.to_string())?;
            let _ = std::fs::remove_file(&path);
            if !book.cover.is_empty() {
                if let Ok(bytes) = client.fetch_bytes(&book.cover).await {
                    if let Some(cover_path) = cover::save_cover(entry.id, &bytes) {
                        entry.cover_path = Some(cover_path.to_string_lossy().to_string());
                    }
                }
            }
            let id = entry.id;
            library.write().add(entry);
            library.write().save();
            Ok(id)
        }
        .await;
        match outcome {
            Ok(id) => {
                update_download(downloads, &key, |task| {
                    task.phase = DownloadPhase::Done;
                    task.progress = 1.0;
                    task.error = None;
                    task.book_id = Some(id);
                });
                push_toast(
                    toasts,
                    ToastKind::Success,
                    format!("Added “{title}” to your library."),
                );
            }
            Err(error) => {
                update_download(downloads, &key, |task| {
                    task.phase = DownloadPhase::Error;
                    task.progress = 0.0;
                    task.error = Some(error.clone());
                });
                push_toast(
                    toasts,
                    ToastKind::Error,
                    format!("Couldn’t download “{title}”: {error}"),
                );
            }
        }
    });
}

#[allow(clippy::too_many_arguments)]
fn search_view(
    mut z: ZlibBag,
    mut config: Signal<Config>,
    library: Signal<Library>,
    reader: Signal<Option<ReaderSession>>,
    view: Signal<View>,
    mut open_error: Signal<Option<String>>,
    toc_open: Signal<bool>,
    opening: Signal<bool>,
    toasts: Signal<Vec<Toast>>,
    downloads: Signal<Vec<DownloadTask>>,
) -> Element {
    let has_downloads = !downloads.read().is_empty();
    let open_book = move |id: Uuid| {
        open_book_in_reader(id, library, reader, view, open_error, toc_open, opening, toasts);
    };
    if !has_saved_session(&config.read()) {
        return rsx! {
            div { class: "page search-page",
                div { class: "page-header",
                    div { class: "heading-group",
                        h1 { class: "page-title", "Get books" }
                        p { class: "page-subtitle", "Sign in once, then search Z-Library and send books straight to your shelf." }
                    }
                }
                if has_downloads {
                    { download_tracker(
                        downloads, library, reader, config, view, open_error, toc_open, opening, toasts,
                    ) }
                }
                div { class: "panel login-card",
                    h2 { "Sign in to Z-Library" }
                    p { class: "muted", "Estante remembers your session, so you only need to sign in once on this computer." }
                    div { class: "field",
                        label { "Email" }
                        input {
                            class: "input",
                            r#type: "text",
                            value: "{config.read().zlib_email.clone()}",
                            placeholder: "you@example.com",
                            aria_label: "Email",
                            autocomplete: "email",
                            oninput: move |event| config.write().zlib_email = event.value(),
                            onkeydown: move |event| {
                                if event.key() == Key::Enter {
                                    login_zlib(config, z.busy, z.login_status, toasts);
                                }
                            },
                        }
                    }
                    div { class: "field",
                        label { "Password" }
                        input {
                            class: "input",
                            r#type: "password",
                            value: "{config.read().zlib_password.clone()}",
                            placeholder: "Password",
                            aria_label: "Password",
                            autocomplete: "current-password",
                            oninput: move |event| config.write().zlib_password = event.value(),
                            onkeydown: move |event| {
                                if event.key() == Key::Enter {
                                    login_zlib(config, z.busy, z.login_status, toasts);
                                }
                            },
                        }
                    }
                    div { class: "row",
                        button {
                            class: "btn-accent",
                            disabled: (z.busy)(),
                            onclick: move |_| login_zlib(config, z.busy, z.login_status, toasts),
                            if (z.busy)() { "Signing in…" } else { "Sign in" }
                        }
                    }
                    if !(z.login_status)().is_empty() {
                        p { class: "muted small", role: "status", aria_live: "polite", "{(z.login_status)()}" }
                    }
                    hr {}
                    p { class: "muted small",
                        "New to Z-Library? Create an account at {config.read().zlib_domain.clone()}, then sign in. You can change the domain in Settings."
                    }
                }
            }
        };
    }

    let searched = (z.searched)();
    let snapshot = z.results.read().clone();
    let groups = group_results(&snapshot);
    let lib_books = library.read().books.clone();
    let dl_map = downloads.read().clone();
    let has_groups = !groups.is_empty();
    let rows: Vec<(SearchGroup, Option<BookEntry>, Option<DownloadTask>)> = groups
        .into_iter()
        .map(|group| {
            let download = dl_map.iter().find(|task| task.key == group.key).cloned();
            let mut existing = lib_books
                .iter()
                .find(|b| {
                    b.title.trim().to_lowercase() == group.title.trim().to_lowercase()
                        && (b.author.trim().to_lowercase() == group.author.trim().to_lowercase()
                            || b.author.trim().to_lowercase().is_empty()
                            || group.author.trim().to_lowercase().is_empty())
                })
                .cloned();
            // A finished download knows the exact library entry it created. The
            // stored title/author can differ from the search result (EPUBs keep
            // their internal metadata), so fall back to that id before showing
            // the row as still needing a download.
            if existing.is_none() {
                if let Some(id) = download
                    .as_ref()
                    .filter(|task| task.phase == DownloadPhase::Done)
                    .and_then(|task| task.book_id)
                {
                    existing = lib_books.iter().find(|book| book.id == id).cloned();
                }
            }
            (group, existing, download)
        })
        .collect();
    let recs: Vec<(SearchBook, String, String, String, String)> = recommended_books()
        .into_iter()
        .map(|book| {
            let (g1, g2) = cover::gradient_hex(&book.title);
            let mono = monogram(&book.title);
            let search_title = book.title.clone();
            (book, g1, g2, mono, search_title)
        })
        .collect();

    let on_download = move |(key, book): (String, SearchBook)| {
        start_download(downloads, library, config, toasts, key, book);
    };
    let account_label = {
        let cfg = config.read();
        if cfg.zlib_email.trim().is_empty() {
            cfg.zlib_domain.clone()
        } else {
            cfg.zlib_email.clone()
        }
    };

    rsx! {
        div { class: "page search-page",
            div { class: "page-header",
                div { class: "heading-group",
                    h1 { class: "page-title", "Get books" }
                    p { class: "page-subtitle", "Search Z-Library, pick a format, and download straight to your shelf." }
                }
                div { class: "page-actions",
                    span { class: "account-chip", title: "Signed in to Z-Library",
                        {icon("user", 15)}
                        span { class: "account-email", "{account_label}" }
                    }
                    button {
                        class: "btn-ghost",
                        onclick: move |_| {
                            forget_zlib_session(config);
                            z.results.set(Vec::new());
                            z.searched.set(false);
                            z.status.set(String::new());
                            z.login_status.set(String::new());
                            push_toast(toasts, ToastKind::Info, "Signed out of Z-Library.");
                        },
                        "Sign out"
                    }
                }
            }
            if has_downloads {
                { download_tracker(
                    downloads, library, reader, config, view, open_error, toc_open, opening, toasts,
                ) }
            }
            div { class: "toolbar",
                div { class: "search-field",
                    {icon("search", 17)}
                    input {
                        class: "input search-input",
                        r#type: "text",
                        value: "{(z.query)()}",
                        placeholder: "Search by title, author, or ISBN…",
                        aria_label: "Search Z-Library",
                        oninput: move |event| z.query.set(event.value()),
                        onkeydown: move |event| {
                            if event.key() == Key::Enter {
                                perform_search((z.query)(), (z.ext)(), (z.lang)(), 1, config, z);
                            }
                        },
                    }
                }
                div { class: "segmented ext-filter", role: "group", aria_label: "File type filter",
                    for (value, label) in [
                        ("", "All"),
                        ("epub", "EPUB"),
                        ("pdf", "PDF"),
                        ("mobi", "MOBI"),
                        ("azw3", "AZW3"),
                        ("txt", "TXT"),
                        ("fb2", "FB2"),
                    ] {
                        button {
                            class: if (z.ext)().as_str() == value { "segment active" } else { "segment" },
                            aria_pressed: if (z.ext)().as_str() == value { "true" } else { "false" },
                            onclick: move |_| z.ext.set(value.to_string()),
                            "{label}"
                        }
                    }
                }
                select {
                    class: "input lang-filter",
                    role: "group",
                    aria_label: "Language filter",
                    value: "{(z.lang)()}",
                    onchange: move |event| z.lang.set(event.value()),
                    for (value, label) in [
                        ("", "Any language"),
                        ("english", "English"),
                        ("spanish", "Spanish"),
                        ("french", "French"),
                        ("german", "German"),
                        ("italian", "Italian"),
                        ("portuguese", "Portuguese"),
                        ("russian", "Russian"),
                        ("chinese", "Chinese"),
                        ("japanese", "Japanese"),
                        ("korean", "Korean"),
                        ("arabic", "Arabic"),
                        ("hindi", "Hindi"),
                        ("dutch", "Dutch"),
                        ("polish", "Polish"),
                        ("turkish", "Turkish"),
                        ("ukrainian", "Ukrainian"),
                    ] {
                        option { value: "{value}", "{label}" }
                    }
                }
                button {
                    class: "btn-accent",
                    disabled: (z.busy)(),
                    onclick: move |_| {
                        let query = (z.query)().clone();
                        let ext = (z.ext)().clone();
                        let lang = (z.lang)().clone();
                        perform_search(query, ext, lang, 1, config, z);
                    },
                    "Search"
                }
            }
            if !(z.status)().is_empty() {
                p { class: "muted small", role: "status", aria_live: "polite", "{(z.status)()}" }
            }
            if let Some(error) = open_error() {
                div { class: "banner error", role: "alert",
                    span { class: "banner-icon", {icon("alert", 18)} }
                    span { class: "banner-text", "{error}" }
                    button {
                        class: "banner-close",
                        aria_label: "Dismiss",
                        onclick: move |_| open_error.set(None),
                        {icon("close", 16)}
                    }
                }
            }

            if (z.busy)() {
                SearchSkeleton {}
            } else if !searched {
                div { class: "section-head",
                    h2 { class: "section-title", "Recommended" }
                    span { class: "section-count", "Popular picks" }
                }
                div { class: "rec-grid",
                    for (book, g1, g2, mono, search_title) in recs {
                        button {
                            class: "rec-tile",
                            aria_label: "Search for {book.title}",
                            onclick: move |_| {
                                z.query.set(search_title.clone());
                                z.ext.set(String::new());
                                z.lang.set("english".to_string());
                                perform_search(
                                    search_title.clone(),
                                    String::new(),
                                    "english".to_string(),
                                    1,
                                    config,
                                    z,
                                );
                            },
                            div {
                                class: "rec-cover",
                                style: "background-image: linear-gradient(160deg, {g1}, {g2});",
                                span { class: "rec-monogram", "{mono}" }
                            }
                            div { class: "rec-info",
                                div { class: "rec-title", title: "{book.title}", "{book.title}" }
                                div { class: "rec-author", title: "{book.author}", "{book.author}" }
                            }
                        }
                    }
                }
            } else if !has_groups {
                div { class: "empty",
                    div { class: "empty-icon-wrap", {icon("search", 26)} }
                    h2 { "No results" }
                    p { "Try a different title, author, or clear the file type filter." }
                    div { class: "empty-actions",
                        button {
                            class: "btn-ghost",
                            onclick: move |_| {
                                z.query.set(String::new());
                                z.ext.set(String::new());
                                z.lang.set("english".to_string());
                                z.searched.set(false);
                                z.status.set(String::new());
                            },
                            "Clear filters"
                        }
                    }
                }
            } else {
                div { class: "section-head",
                    h2 { class: "section-title", "Results" }
                    span { class: "section-count", "{rows.len()}" }
                    button {
                        class: "btn-ghost results-clear",
                        onclick: move |_| {
                            z.query.set(String::new());
                            z.ext.set(String::new());
                            z.lang.set("english".to_string());
                            z.results.set(Vec::new());
                            z.searched.set(false);
                            z.status.set(String::new());
                        },
                        "Clear search"
                    }
                }
                div { class: "results-list", role: "list",
                    for (group, existing, download) in rows {
                        ResultRow { group, on_download, existing, on_read: open_book, download }
                    }
                }
                if (z.pages)() > 1 {
                    SearchPager {
                        page: (z.page)(),
                        pages: (z.pages)(),
                        on_go: move |page: u32| {
                            perform_search(
                                (z.query)(),
                                (z.ext)(),
                                (z.lang)(),
                                page,
                                config,
                                z,
                            );
                        },
                    }
                }
            }
        }
    }
}

/// Build the shared download queue and its app-level actions. Both the search
/// results and the dedicated Downloads page use this, so retry, dismiss, clear
/// and open behave identically wherever the queue is shown.
#[allow(clippy::too_many_arguments)]
fn download_tracker(
    mut downloads: Signal<Vec<DownloadTask>>,
    library: Signal<Library>,
    reader: Signal<Option<ReaderSession>>,
    config: Signal<Config>,
    view: Signal<View>,
    open_error: Signal<Option<String>>,
    toc_open: Signal<bool>,
    opening: Signal<bool>,
    toasts: Signal<Vec<Toast>>,
) -> Element {
    let tracked = downloads.read().clone();
    let on_retry = move |key: String| {
        let task = downloads
            .read()
            .iter()
            .find(|item| item.key == key)
            .cloned();
        if let Some(task) = task {
            start_download(downloads, library, config, toasts, task.key, task.book);
        }
    };
    let on_dismiss = move |key: String| {
        downloads.write().retain(|item| item.key != key);
    };
    let on_clear_finished = move |_| {
        downloads.write().retain(|item| item.phase.is_active());
    };
    let open_book = move |id: Uuid| {
        open_book_in_reader(id, library, reader, view, open_error, toc_open, opening, toasts);
    };

    rsx! {
        DownloadTracker {
            tasks: tracked,
            on_retry,
            on_dismiss,
            on_open: open_book,
            on_clear_finished,
        }
    }
}

/// A dedicated page for the persistent queue. The sidebar links here with a
/// live count, so downloads started on “Get books” stay reachable — with their
/// progress and failures — while the reader browses the library or settings.
#[allow(clippy::too_many_arguments)]
fn downloads_view(
    downloads: Signal<Vec<DownloadTask>>,
    library: Signal<Library>,
    reader: Signal<Option<ReaderSession>>,
    config: Signal<Config>,
    mut view: Signal<View>,
    open_error: Signal<Option<String>>,
    toc_open: Signal<bool>,
    opening: Signal<bool>,
    toasts: Signal<Vec<Toast>>,
) -> Element {
    let stats = {
        let tasks = downloads.read();
        download_stats(tasks.as_slice())
    };
    let subtitle = if stats.total == 0 {
        "Downloads you start from Get books appear here, with progress and retries.".to_string()
    } else {
        download_summary(stats)
    };

    rsx! {
        div { class: "page",
            div { class: "page-header",
                div { class: "heading-group",
                    h1 { class: "page-title", "Downloads" }
                    p { class: "page-subtitle", "{subtitle}" }
                }
                div { class: "page-actions",
                    button {
                        class: "btn-ghost",
                        onclick: move |_| view.set(View::Search),
                        {icon("download", 16)}
                        span { "Get books" }
                    }
                }
            }
            if stats.total == 0 {
                div { class: "empty",
                    div { class: "empty-icon-wrap", {icon("download", 26)} }
                    h2 { "No downloads yet" }
                    p { "Start a download from Get books. You can keep browsing while it runs; progress and failures stay on this page." }
                    div { class: "empty-actions",
                        button {
                            class: "btn-accent",
                            onclick: move |_| view.set(View::Search),
                            "Browse books"
                        }
                    }
                }
            } else {
                { download_tracker(
                    downloads, library, reader, config, view, open_error, toc_open, opening, toasts,
                ) }
            }
        }
    }
}

/// The persistent download queue. It lives above the search results and on the
/// Downloads page, so a download never disappears just because the reader
/// searched again or moved to another page.
#[component]
fn DownloadTracker(
    tasks: Vec<DownloadTask>,
    on_retry: EventHandler<String>,
    on_dismiss: EventHandler<String>,
    on_open: EventHandler<Uuid>,
    on_clear_finished: EventHandler<()>,
) -> Element {
    let mut collapsed = use_signal(|| false);
    let stats = download_stats(&tasks);
    let finished = stats.total - stats.active;

    rsx! {
        section { class: "tracker", aria_label: "Downloads",
            div { class: "tracker-head",
                div { class: "tracker-title",
                    {icon("download", 16)}
                    span { "Downloads" }
                    span { class: "chip-count", "{stats.total}" }
                }
                div { class: "tracker-head-actions",
                    if stats.active > 0 {
                        span { class: "tracker-summary", "{stats.active} downloading" }
                    }
                    if finished > 0 {
                        button {
                            class: "btn-ghost tracker-clear",
                            onclick: move |_| on_clear_finished.call(()),
                            "Clear finished"
                        }
                    }
                    button {
                        class: "icon-btn",
                        aria_label: if collapsed() { "Show downloads" } else { "Hide downloads" },
                        aria_expanded: if collapsed() { "false" } else { "true" },
                        onclick: move |_| collapsed.set(!collapsed()),
                        {icon(if collapsed() { "chevron-right" } else { "chevron-down" }, 16)}
                    }
                }
            }
            if !collapsed() {
                div { class: "tracker-list", role: "list",
                    for task in tasks.iter().rev().cloned() {
                        DownloadItem {
                            key: "{task.key}",
                            task: task.clone(),
                            on_retry,
                            on_dismiss,
                            on_open,
                        }
                    }
                }
            }
        }
    }
}

#[component]
fn DownloadItem(
    task: DownloadTask,
    on_retry: EventHandler<String>,
    on_dismiss: EventHandler<String>,
    on_open: EventHandler<Uuid>,
) -> Element {
    let retry_key = task.key.clone();
    let dismiss_key = task.key.clone();

    rsx! {
        div { class: "tracker-item", role: "listitem",
            div { class: "tracker-info",
                div { class: "tracker-name", title: "{task.title}", "{task.title}" }
                div { class: "tracker-author", title: "{task.author}", "{task.author}" }
                if task.phase == DownloadPhase::Downloading {
                    div { class: "tracker-progress",
                        div { class: "progress",
                            div { class: "progress-bar", style: "width: {task.percent()}%;" }
                        }
                        span { class: "tracker-pct", "{task.percent()}%" }
                    }
                } else if task.phase == DownloadPhase::Done {
                    div { class: "tracker-note",
                        {icon("check", 13)}
                        span { "Added to your library" }
                    }
                } else {
                    div { class: "tracker-note error",
                        {icon("alert", 13)}
                        span { "Download failed" }
                    }
                    if let Some(error) = task.error.clone() {
                        p { class: "tracker-error", title: "{error}", "{error}" }
                    }
                }
            }
            div { class: "tracker-actions",
                if task.phase == DownloadPhase::Done {
                    if let Some(id) = task.book_id {
                        button {
                            class: "btn-ghost tracker-btn",
                            onclick: move |_| on_open.call(id),
                            "Open"
                        }
                    }
                } else if task.phase == DownloadPhase::Error {
                    button {
                        class: "btn-ghost tracker-btn",
                        onclick: move |_| on_retry.call(retry_key.clone()),
                        "Retry"
                    }
                }
                if !task.phase.is_active() {
                    button {
                        class: "icon-btn tracker-dismiss",
                        aria_label: "Dismiss download",
                        onclick: move |_| on_dismiss.call(dismiss_key.clone()),
                        {icon("close", 14)}
                    }
                }
            }
        }
    }
}

#[component]
/// Move through the mirror's pages of results.
#[component]
fn SearchPager(page: u32, pages: u32, on_go: EventHandler<u32>) -> Element {
    let first = page <= 1;
    let last = page >= pages;
    rsx! {
        nav { class: "search-pager", aria_label: "Search result pages",
            button {
                class: "btn-ghost",
                disabled: first,
                onclick: move |_| {
                    if !first {
                        on_go.call(page.saturating_sub(1));
                    }
                },
                "Previous page"
            }
            span { class: "page-indicator", aria_live: "polite", "Page {page} of {pages}" }
            button {
                class: "btn-ghost",
                disabled: last,
                onclick: move |_| {
                    if !last {
                        on_go.call(page + 1);
                    }
                },
                "Next page"
            }
        }
    }
}

fn SearchSkeleton() -> Element {
    rsx! {
        div { class: "results-list skeleton-list", role: "status", aria_label: "Searching",
            for _ in 0..6 {
                div { class: "result-row skeleton-row", aria_hidden: "true",
                    div { class: "row-cover sk-block" }
                    div { class: "row-info",
                        div { class: "sk-block sk-line sk-title" }
                        div { class: "sk-block sk-line sk-author" }
                        div { class: "sk-block sk-line sk-meta" }
                    }
                    div { class: "sk-block sk-action" }
                }
            }
        }
    }
}

#[component]
fn ResultRow(
    group: SearchGroup,
    on_download: EventHandler<(String, SearchBook)>,
    existing: Option<BookEntry>,
    on_read: EventHandler<Uuid>,
    download: Option<DownloadTask>,
) -> Element {
    let mut selected = use_signal(|| 0usize);
    let formats = group.formats.clone();
    let current = formats.get(selected()).cloned().unwrap_or_default();
    let cover = group.cover.clone();
    let (g1, g2) = cover::gradient_hex(&group.title);
    let mono = monogram(&group.title);
    let group_key = group.key.clone();
    let mut meta_parts: Vec<String> = Vec::new();
    if !group.year.is_empty() && group.year != "-" {
        meta_parts.push(group.year.clone());
    }
    if !group.language.is_empty() {
        meta_parts.push(group.language.clone());
    }
    if !current.size.is_empty() {
        meta_parts.push(current.size.clone());
    }
    let meta = meta_parts.join(" · ");

    let existing_id = existing.as_ref().map(|book| book.id);
    let in_library = existing.is_some();
    let read_label = existing
        .as_ref()
        .map(|book| if book.progress > 0.0 && book.progress < 0.999 { "Continue" } else { "Read" })
        .unwrap_or("Read");
    let phase = download.as_ref().map(|task| task.phase);
    let downloading = phase == Some(DownloadPhase::Downloading);
    let failed = phase == Some(DownloadPhase::Error);
    let pct = download.as_ref().map(|task| task.percent()).unwrap_or(0);
    let failure = download
        .as_ref()
        .and_then(|task| task.error.clone())
        .unwrap_or_default();

    rsx! {
        div { class: "result-row", role: "listitem",
            div {
                class: "row-cover",
                style: "background-image: linear-gradient(160deg, {g1}, {g2});",
                span { class: "row-cover-monogram", "{mono}" }
                if !cover.is_empty() {
                    div { class: "row-cover-art", style: "background-image: url(\"{cover}\");" }
                }
            }
            div { class: "row-info",
                div { class: "result-title", title: "{group.title}", "{group.title}" }
                div { class: "result-author", title: "{group.author}", "{group.author}" }
                if !meta.is_empty() {
                    div { class: "muted small", "{meta}" }
                }
                if in_library {
                    div { class: "result-badges",
                        span { class: "result-badge",
                            {icon("check", 12)}
                            "In your library"
                        }
                    }
                }
            }
            div { class: "row-actions",
                if downloading {
                    div { class: "download-progress",
                        div { class: "progress",
                            div { class: "progress-bar", style: "width: {pct}%;" }
                        }
                        span { class: "download-pct", "{pct}%" }
                    }
                } else if let Some(id) = existing_id {
                    button {
                        class: "btn-accent btn-download",
                        title: "Open {group.title} in the reader",
                        onclick: move |_| on_read.call(id),
                        {icon("library", 16)}
                        span { "{read_label}" }
                    }
                } else {
                    if failed {
                        span { class: "download-failed", title: "{failure}", "Download failed" }
                    }
                    if formats.len() > 1 {
                        div { class: "format-picker", role: "group", aria_label: "File format",
                            for (index, format) in formats.iter().enumerate() {
                                button {
                                    class: if selected() == index { "format-chip active" } else { "format-chip" },
                                    aria_pressed: if selected() == index { "true" } else { "false" },
                                    onclick: move |_| selected.set(index),
                                    "{format.extension.to_uppercase()}"
                                }
                            }
                        }
                    }
                    button {
                        class: "btn-accent btn-download",
                        onclick: move |_| on_download.call((group_key.clone(), current.clone())),
                        {icon("download", 16)}
                        span { if failed { "Retry" } else { "Download" } }
                    }
                }
            }
        }
    }
}

// ---- Settings ----

/// What the settings page knows about a newer release.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct UpdateState {
    pub phase: UpdatePhase,
    pub version: String,
    pub notes: String,
    pub page_url: String,
    pub error: String,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum UpdatePhase {
    #[default]
    Idle,
    Checking,
    UpToDate,
    Available,
    Downloading,
    Ready,
    Failed,
}

/// Open a link in the person's browser, for release notes.
fn open_external(url: &str) {
    if url.is_empty() {
        return;
    }
    #[cfg(windows)]
    let _ = std::process::Command::new("cmd")
        .args(["/C", "start", "", url])
        .spawn();
    #[cfg(target_os = "macos")]
    let _ = std::process::Command::new("open").arg(url).spawn();
    #[cfg(all(unix, not(target_os = "macos")))]
    let _ = std::process::Command::new("xdg-open").arg(url).spawn();
}

/// Ask GitHub for the newest release. Nothing is downloaded until asked for,
/// and nothing is replaced until the person restarts into the new build.
fn check_for_updates(mut update: Signal<UpdateState>) {
    if matches!(update.read().phase, UpdatePhase::Checking | UpdatePhase::Downloading) {
        return;
    }
    update.write().phase = UpdatePhase::Checking;
    update.write().error.clear();
    spawn(async move {
        match crate::updates::check().await {
            Ok(release) => {
                let current = crate::updates::current_version();
                let mut state = update.write();
                state.version = release.version.clone();
                state.notes = release.notes.clone();
                state.page_url = release.page_url.clone();
                state.phase = if crate::updates::is_newer(&release.version, current) {
                    UpdatePhase::Available
                } else {
                    UpdatePhase::UpToDate
                };
            }
            Err(error) => {
                let mut state = update.write();
                state.error = error;
                state.phase = UpdatePhase::Failed;
            }
        }
    });
}

/// Download the release and hand the swap to a helper that runs once this
/// process closes, then quit so the files can be replaced.
fn install_update(mut update: Signal<UpdateState>, toasts: Signal<Vec<Toast>>) {
    let state = update.read().clone();
    if state.version.is_empty() {
        return;
    }
    if matches!(state.phase, UpdatePhase::Downloading) {
        return;
    }
    update.write().phase = UpdatePhase::Downloading;
    spawn(async move {
        let release = crate::updates::Release {
            version: state.version.clone(),
            tag: String::new(),
            notes: state.notes.clone(),
            assets: latest_assets().await,
            page_url: state.page_url.clone(),
        };
        let outcome = async {
            let zip = crate::updates::download_running_zip(&release).await?;
            crate::updates::install_zip(&zip, &release)
        }
        .await;
        match outcome {
            Ok(()) => {
                update.write().phase = UpdatePhase::Ready;
                push_toast(
                    toasts,
                    ToastKind::Info,
                    "Estante will close, update itself, and start again.",
                );
                // Give the toast a moment, then hand over to the helper.
                tokio::time::sleep(std::time::Duration::from_millis(1_200)).await;
                std::process::exit(0);
            }
            Err(error) => {
                let mut state = update.write();
                state.error = error.clone();
                state.phase = UpdatePhase::Failed;
                push_toast(toasts, ToastKind::Error, error);
            }
        }
    });
}

/// The asset list of the newest release, fetched again at install time so the
/// download URLs are never stale.
async fn latest_assets() -> Vec<(String, String)> {
    crate::updates::check()
        .await
        .map(|release| release.assets)
        .unwrap_or_default()
}

fn settings_view(
    mut config: Signal<Config>,
    mut sort_mode: Signal<SortMode>,
    mut library: Signal<Library>,
    update: Signal<UpdateState>,
    toasts: Signal<Vec<Toast>>,
) -> Element {
    let current_version = crate::updates::current_version().to_string();
    let update_state = update.read().clone();
    let update_hint = match update_state.phase {
        UpdatePhase::Idle => "Updates come from Estante's GitHub releases.".to_string(),
        UpdatePhase::Checking => "Looking for a newer release…".to_string(),
        UpdatePhase::UpToDate => "You are on the newest version.".to_string(),
        UpdatePhase::Available => format!("Version {} is available.", update_state.version),
        UpdatePhase::Downloading => format!("Downloading version {}…", update_state.version),
        UpdatePhase::Ready => format!("Version {} is ready; Estante will restart into it.", update_state.version),
        UpdatePhase::Failed => "Could not check for updates.".to_string(),
    };
    let release_notes = update_state.notes.chars().take(400).collect::<String>();
    let mut check_updates = move |_| check_for_updates(update);
    let mut install_update = move |_| install_update(update, toasts);
    let settings = config.read();
    let app_theme = settings.theme;
    let open_maximized = settings.open_maximized;
    let default_sort = settings.default_sort;
    let reader_font_size = settings.reader.font_size;
    let reader_theme = settings.reader.theme;
    let reader_font = settings.reader.font;
    let line_height = settings.reader.line_height;
    let page_width = settings.reader.page_width;
    let justify = settings.reader.justify;
    let extra_dirs = settings.extra_dirs.clone();
    drop(settings);
    let storage_dir = library_ops::books_dir();
    let line_tight = (line_height - 1.5).abs() < 0.01;
    let line_normal = (line_height - 1.7).abs() < 0.01;
    let line_loose = (line_height - 2.0).abs() < 0.01;

    let toggle_maximized = move |_| {
        let next = !config.read().open_maximized;
        config.write().open_maximized = next;
        config.write().save();
    };

    let change_storage = move |_| {
        if let Some(dir) = rfd::FileDialog::new().pick_folder() {
            let path = dir.to_string_lossy().to_string();
            config.write().storage_dir = path;
            config.write().save();
            push_toast(
                toasts,
                ToastKind::Info,
                format!("Library folder set to {}.", dir.display()),
            );
        }
    };

    let add_folder = move |_| {
        if let Some(dir) = rfd::FileDialog::new().pick_folder() {
            let (entries, failures) = library_ops::import_dir(&dir);
            let count = entries.len();
            {
                let mut lib = library.write();
                for entry in entries {
                    lib.add(entry);
                }
                if count > 0 {
                    lib.save();
                }
            }
            let dir_str = dir.to_string_lossy().to_string();
            {
                let mut c = config.write();
                if !c.extra_dirs.iter().any(|d| d == &dir_str) {
                    c.extra_dirs.push(dir_str);
                }
                c.save();
            }
            let message = if failures.is_empty() {
                format!(
                    "Imported {count} book{} from {}.",
                    if count == 1 { "" } else { "s" },
                    dir.display()
                )
            } else {
                format!(
                    "Imported {count} book{}; {} skipped.",
                    if count == 1 { "" } else { "s" },
                    failures.len()
                )
            };
            push_toast(
                toasts,
                if failures.is_empty() { ToastKind::Success } else { ToastKind::Info },
                message,
            );
        }
    };

    rsx! {
        div { class: "page settings-page",
            div { class: "page-header",
                div { class: "heading-group",
                    h1 { class: "page-title", "Settings" }
                    p { class: "page-subtitle", "Make Estante fit the way you read." }
                }
            }

            div { class: "panel",
                h2 { "Window" }
                div { class: "setting-row",
                    div { class: "setting-copy",
                        div { class: "setting-name", "Start maximized" }
                        p { class: "setting-desc", "Open Estante as a maximized window the next time it starts. The title bar and window controls stay available." }
                    }
                    label { class: "switch",
                        input {
                            r#type: "checkbox",
                            checked: open_maximized,
                            aria_label: "Start maximized",
                            onchange: toggle_maximized,
                        }
                        span { class: "switch-track", aria_hidden: "true" }
                    }
                }
            }

            div { class: "panel",
                h2 { "Appearance" }
                div { class: "field",
                    label { "App theme" }
                    div { class: "segmented", role: "group", aria_label: "App theme",
                        button {
                            class: if app_theme == AppTheme::Dark { "segment active" } else { "segment" },
                            aria_pressed: if app_theme == AppTheme::Dark { "true" } else { "false" },
                            onclick: move |_| { config.write().theme = AppTheme::Dark; config.write().save(); },
                            "Dark"
                        }
                        button {
                            class: if app_theme == AppTheme::Light { "segment active" } else { "segment" },
                            aria_pressed: if app_theme == AppTheme::Light { "true" } else { "false" },
                            onclick: move |_| { config.write().theme = AppTheme::Light; config.write().save(); },
                            "Light"
                        }
                    }
                }
            }

            div { class: "panel",
                h2 { "Reading" }
                div { class: "field",
                    label { "Page theme" }
                    div { class: "segmented", role: "group", aria_label: "Reader page theme",
                        for theme in [ReaderTheme::Sepia, ReaderTheme::Light, ReaderTheme::Dark].into_iter() {
                            button {
                                class: if reader_theme == theme { "segment active" } else { "segment" },
                                aria_pressed: if reader_theme == theme { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.theme = theme; config.write().save(); },
                                "{theme.label()}"
                            }
                        }
                    }
                }
                div { class: "field",
                    label { "Typeface" }
                    div { class: "segmented", role: "group", aria_label: "Reader typeface",
                        button {
                            class: if reader_font == ReaderFont::Serif { "segment active" } else { "segment" },
                            aria_pressed: if reader_font == ReaderFont::Serif { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.font = ReaderFont::Serif; config.write().save(); },
                            "Serif"
                        }
                        button {
                            class: if reader_font == ReaderFont::Sans { "segment active" } else { "segment" },
                            aria_pressed: if reader_font == ReaderFont::Sans { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.font = ReaderFont::Sans; config.write().save(); },
                            "Sans"
                        }
                    }
                }
                div { class: "field",
                    label { "Text size" }
                    div { class: "row", role: "group", aria_label: "Text size",
                        button { class: "btn-ghost", aria_label: "Decrease text size", onclick: move |_| { config.write().reader.smaller_font(); config.write().save(); }, "A−" }
                        span { class: "muted", "{reader_font_size as u32} px" }
                        button { class: "btn-ghost", aria_label: "Increase text size", onclick: move |_| { config.write().reader.larger_font(); config.write().save(); }, "A+" }
                    }
                }
                div { class: "field",
                    label { "Line spacing" }
                    div { class: "segmented", role: "group", aria_label: "Line spacing",
                        button {
                            class: if line_tight { "segment active" } else { "segment" },
                            aria_pressed: if line_tight { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.line_height = 1.5; config.write().save(); },
                            "Tight"
                        }
                        button {
                            class: if line_normal { "segment active" } else { "segment" },
                            aria_pressed: if line_normal { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.line_height = 1.7; config.write().save(); },
                            "Normal"
                        }
                        button {
                            class: if line_loose { "segment active" } else { "segment" },
                            aria_pressed: if line_loose { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.line_height = 2.0; config.write().save(); },
                            "Loose"
                        }
                    }
                }
                div { class: "field",
                    label { "Page width" }
                    div { class: "segmented", role: "group", aria_label: "Page width",
                        for option in [ReaderWidth::Narrow, ReaderWidth::Standard, ReaderWidth::Wide].into_iter() {
                            button {
                                class: if page_width == option { "segment active" } else { "segment" },
                                aria_pressed: if page_width == option { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.page_width = option; config.write().save(); },
                                "{option.label()}"
                            }
                        }
                    }
                }
                div { class: "field",
                    label { "Text alignment" }
                    div { class: "segmented", role: "group", aria_label: "Text alignment",
                        button {
                            class: if !justify { "segment active" } else { "segment" },
                            aria_pressed: if !justify { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.justify = false; config.write().save(); },
                            "Left"
                        }
                        button {
                            class: if justify { "segment active" } else { "segment" },
                            aria_pressed: if justify { "true" } else { "false" },
                            onclick: move |_| { config.write().reader.justify = true; config.write().save(); },
                            "Justified"
                        }
                    }
                }
            }

            div { class: "panel",
                h2 { "Library" }
                div { class: "field",
                    label { "Default sort" }
                    div { class: "segmented", role: "group", aria_label: "Default library sort",
                        for mode in [SortMode::Recent, SortMode::Title, SortMode::Author].into_iter() {
                            button {
                                class: if default_sort == mode { "segment active" } else { "segment" },
                                aria_pressed: if default_sort == mode { "true" } else { "false" },
                                onclick: move |_| {
                                    config.write().default_sort = mode;
                                    config.write().save();
                                    sort_mode.set(mode);
                                },
                                "{mode.label()}"
                            }
                        }
                    }
                }
            }

            div { class: "panel",
                h2 { "Storage" }
                div { class: "setting-row storage-setting",
                    div { class: "setting-copy",
                        div { class: "setting-name", "Library folder" }
                        p { class: "setting-desc", "Books you add or download are stored here. Change it to use another drive or folder." }
                    }
                    div { class: "setting-actions",
                        span { class: "path-chip", title: "{storage_dir.display()}", "{storage_dir.display()}" }
                        button { class: "btn-ghost", onclick: change_storage, "Change…" }
                    }
                }
                div { class: "setting-row storage-setting",
                    div { class: "setting-copy",
                        div { class: "setting-name", "Additional folders" }
                        p { class: "setting-desc", "Add a folder of ebooks and Estante imports everything inside it into your library." }
                    }
                    div { class: "setting-actions",
                        button {
                            class: "btn-ghost",
                            onclick: add_folder,
                            {icon("plus", 15)}
                            span { "Add folder" }
                        }
                    }
                }
                if !extra_dirs.is_empty() {
                    ul { class: "dir-list",
                        for dir in extra_dirs {
                            li { class: "dir-item",
                                span { class: "dir-path", title: "{dir}", "{dir}" }
                                button {
                                    class: "dir-remove",
                                    aria_label: "Remove {dir}",
                                    onclick: move |_| {
                                        let mut c = config.write();
                                        c.extra_dirs.retain(|d| d != &dir);
                                        c.save();
                                    },
                                    {icon("close", 14)}
                                }
                            }
                        }
                    }
                }
            }

            div { class: "panel",
                h2 { "Updates" }
                div { class: "setting-row",
                    div { class: "setting-copy",
                        div { class: "setting-name", "Estante {current_version}" }
                        p { class: "setting-desc", "{update_hint}" }
                        if !update_state.error.is_empty() {
                            p { class: "setting-desc error-text", "{update_state.error}" }
                        }
                        if !update_state.notes.is_empty() && update_state.phase == UpdatePhase::Available {
                            p { class: "setting-desc release-notes", "{release_notes}" }
                        }
                    }
                    div { class: "row-actions",
                        button {
                            class: "btn-ghost",
                            disabled: matches!(update_state.phase, UpdatePhase::Checking | UpdatePhase::Downloading),
                            onclick: move |_| check_updates(()),
                            if matches!(update_state.phase, UpdatePhase::Checking) { "Checking…" } else { "Check for updates" }
                        }
                        if matches!(update_state.phase, UpdatePhase::Available | UpdatePhase::Ready | UpdatePhase::Downloading) {
                            button {
                                class: "btn-primary",
                                disabled: matches!(update_state.phase, UpdatePhase::Downloading | UpdatePhase::Ready),
                                onclick: move |_| install_update(()),
                                if matches!(update_state.phase, UpdatePhase::Downloading) {
                                    "Downloading…"
                                } else if matches!(update_state.phase, UpdatePhase::Ready) {
                                    "Restarting…"
                                } else {
                                    "Download {update_state.version}"
                                }
                            }
                        }
                        if !update_state.page_url.is_empty() {
                            button {
                                class: "btn-ghost",
                                onclick: move |_| open_external(&update_state.page_url),
                                "Release notes"
                            }
                        }
                    }
                }
            }

            div { class: "panel",
                h2 { "Z-Library account" }
                div { class: "field",
                    label { "Domain" }
                    input { class: "input", r#type: "text", value: "{config.read().zlib_domain.clone()}", aria_label: "Z-Library domain", autocomplete: "url", oninput: move |event| config.write().zlib_domain = event.value() }
                }
                div { class: "field",
                    label { "Email" }
                    input { class: "input", r#type: "text", value: "{config.read().zlib_email.clone()}", aria_label: "Z-Library email", autocomplete: "email", oninput: move |event| config.write().zlib_email = event.value() }
                }
                div { class: "field",
                    label { "Password" }
                    input { class: "input", r#type: "password", value: "{config.read().zlib_password.clone()}", aria_label: "Z-Library password", autocomplete: "current-password", oninput: move |event| config.write().zlib_password = event.value() }
                }
                div { class: "row",
                    button {
                        class: "btn-ghost",
                        onclick: move |_| {
                            // Entering credentials here opts back into the saved
                            // one-time sign in (for example after signing out).
                            config.write().zlib_auto_sign_in = true;
                            config.write().save();
                        },
                        "Save"
                    }
                }
            }

            p { class: "muted small", "Estante — a fast, local-first ebook hub. No account needed to read." }
        }
    }
}

// ---- Reader ----

/// The script that moves the reader's scroller to `offset`, a fraction of the
/// distance the chapter can scroll.
///
/// The scroller is re-created whenever the chapter changes, so the jump is also
/// retried shortly after in case the new one is not laid out yet.
fn reader_scroll_script(offset: f32) -> String {
    let offset = if offset.is_nan() { 0.0 } else { offset.clamp(0.0, 1.0) };
    format!(
        "const place = () => {{\n\
           const scroller = document.getElementById('reader-scroll');\n\
           if (!scroller) return false;\n\
           const range = scroller.scrollHeight - scroller.clientHeight;\n\
           scroller.scrollTop = range > 0 ? range * {offset} : 0;\n\
           return true;\n\
         }};\n\
         if (!place()) setTimeout(place, 40);\n\
         setTimeout(place, 120);"
    )
}

/// Put the reader back on the spot it was left at. `offset` is a fraction of
/// the chapter's scrollable height, so the same value lands correctly whatever
/// the window size or text size.
fn restore_reader_scroll(offset: f32) {
    let _ = document::eval(&reader_scroll_script(offset));
}

fn focus_reader_root(offset: f32) {
    restore_reader_scroll(offset);
    let _ = document::eval(
        "setTimeout(() => {\
           document.getElementById('reader-root')?.focus();\
           document.querySelector('.reader-toc .toc-item.current')?.scrollIntoView({ block: 'nearest' });\
         }, 0)",
    );
}

/// Watch the reader's scroll container and report how far down the chapter it
/// has moved, so the position survives closing the book. One listener serves
/// every book opened afterwards.
fn watch_reader_scroll(mut library: Signal<Library>, mut reader: Signal<Option<ReaderSession>>) {
    spawn(async move {
        let mut eval = document::eval(
            "if (!window.__estanteScrollWatch) {\
               window.__estanteScrollWatch = true;\
               document.addEventListener('scroll', (event) => {\
                 const scroller = event.target;\
                 if (!scroller || scroller.id !== 'reader-scroll') return;\
                 const range = scroller.scrollHeight - scroller.clientHeight;\
                 const fraction = range > 0 ? scroller.scrollTop / range : 0;\
                 dioxus.send(Math.min(1, Math.max(0, fraction)));\
               }, true);\
             }\
            await new Promise(() => {});",
        );
        let mut last_saved = std::time::Instant::now();
        while let Ok(fraction) = eval.recv::<f64>().await {
            let fraction = fraction as f32;
            // The open book is the only one a scroll can belong to.
            let open = reader.peek().as_ref().map(|s| s.book_id);
            let Some(book_id) = open else {
                continue;
            };
            if let Some(session) = reader.write().as_mut() {
                session.set_chapter_offset(fraction);
            }
            let changed = library.write().record_chapter_offset(book_id, fraction);
            if changed && last_saved.elapsed().as_millis() >= 700 {
                library.read().save();
                last_saved = std::time::Instant::now();
            }
        }
    });
}

fn focus_current_toc_item() {
    let _ = document::eval(
        "setTimeout(() => {\
           const toc = document.querySelector('.reader-toc.drawer');\
           const item = toc?.querySelector('.toc-item.current') || toc?.querySelector('.toc-item');\
           if (!item) return;\
           item.scrollIntoView({ block: 'center' });\
           item.focus();\
         }, 50)",
    );
}

fn close_toc_drawer(mut toc_open: Signal<bool>) {
    toc_open.set(false);
    let _ = document::eval(
        "setTimeout(() => document.querySelector('.reader-toc-toggle')?.focus(), 50)",
    );
}

fn reader_view(
    mut reader: Signal<Option<ReaderSession>>,
    mut config: Signal<Config>,
    mut library: Signal<Library>,
    mut view: Signal<View>,
    mut toc_open: Signal<bool>,
    mut settings_open: Signal<bool>,
    viewport: Viewport,
) -> Element {
    let snapshot = reader.read();
    let Some(session) = snapshot.as_ref() else {
        return rsx! {
            div { class: "reader empty-reader",
                div { class: "reader-empty",
                    div { class: "empty-icon-wrap", {icon("library", 28)} }
                    h2 { "No book open" }
                    p { "Pick a book from your library to start reading." }
                    button { class: "btn-accent", onclick: move |_| view.set(View::Library), "Back to library" }
                }
            }
        };
    };

    let book_title = session.book.title.clone();
    let author = session.book.author.clone();
    let total = session.total();
    let chapter_index = session.chapter;
    let (chapter_title, paragraphs, chapter_image, chapter_images) = session
        .current()
        .map(|chapter| {
            (
                chapter.title.clone(),
                chapter.paragraphs.clone(),
                chapter.image.clone(),
                chapter.images.clone(),
            )
        })
        .unwrap_or_else(|| (String::new(), Vec::new(), None, Vec::new()));
    let toc = session.toc();
    drop(snapshot);

    let settings = config.read();
    let theme = settings.reader.theme;
    let font = settings.reader.font;
    let font_size = settings.reader.font_size;
    let line_height = settings.reader.line_height;
    let page_width = settings.reader.page_width;
    let justify = settings.reader.justify;
    drop(settings);
    let line_tight = (line_height - 1.5).abs() < 0.01;
    let line_normal = (line_height - 1.7).abs() < 0.01;
    let line_loose = (line_height - 2.0).abs() < 0.01;
    let line_label = if line_tight {
        "1.5"
    } else if line_loose {
        "2.0"
    } else {
        "1.7"
    };

    let layout = viewport.reader_layout();
    let pinned_toc = layout.pinned_toc && total > 0;
    let theme_class = match theme {
        ReaderTheme::Light => "light",
        ReaderTheme::Sepia => "sepia",
        ReaderTheme::Dark => "dark",
    };
    let font_class = match font {
        ReaderFont::Serif => "serif",
        ReaderFont::Sans => "sans",
    };
    let reader_class = format!(
        "reader {theme_class} {font_class} {}{}{}{}",
        page_width.class(),
        if justify { " justify" } else { "" },
        if layout.compact_chrome { " compact" } else { "" },
        if layout.short { " short" } else { "" }
    );
    let pct = if total == 0 {
        0
    } else {
        (((chapter_index + 1) as f32 / total as f32) * 100.0).round() as u32
    };
    let chapter_word = if total == 1 { "chapter" } else { "chapters" };

    let mut close = move || {
        // The scroll watcher throttles its writes, so flush the spot the reader
        // is leaving on before the session goes away.
        let leaving = reader.read().as_ref().map(|s| (s.book_id, s.chapter_offset));
        if let Some((book_id, offset)) = leaving {
            let mut lib = library.write();
            lib.record_chapter_offset(book_id, offset);
            lib.save();
        }
        reader.set(None);
        view.set(View::Library);
        toc_open.set(false);
        settings_open.set(false);
    };

    let mut close_settings = move || {
        settings_open.set(false);
        let _ = document::eval(
            "setTimeout(() => document.querySelector('.reader-settings-toggle')?.focus(), 50)",
        );
    };

    let toggle_settings = move |_| {
        let next = !settings_open();
        if next {
            toc_open.set(false);
        }
        settings_open.set(next);
        if next {
            let _ = document::eval(
                "setTimeout(() => document.querySelector('.reader-settings-close')?.focus(), 50)",
            );
        }
    };

    let mut navigate = move |target: usize| {
        let mut changed = None;
        {
            let mut guard = reader.write();
            if let Some(session) = guard.as_mut() {
                if session.go_to(target) {
                    // PDF pages are rendered lazily; load the page we just moved
                    // to instead of rasterising the whole document up front.
                    let _ = session.ensure_current_page_image();
                    changed = Some((
                        session.book_id,
                        session.chapter,
                        session.total(),
                        session.chapter_offset,
                    ));
                }
            }
        }
        // Where the reader ends up: the top of a new chapter, or the spot it is
        // already on when the chapter did not change (tapping the current entry
        // in Contents must not throw the position away).
        let landed = match changed {
            Some((id, chapter, total, offset)) => {
                let mut lib = library.write();
                lib.record_position(id, chapter, total, offset);
                lib.save();
                drop(lib);
                offset
            }
            None => reader.read().as_ref().map_or(0.0, |s| s.chapter_offset),
        };
        // Also close when the chosen chapter is already open, so tapping the
        // current entry in Contents dismisses the drawer as expected.
        toc_open.set(false);
        settings_open.set(false);
        // Keep arrows working after the drawer (and its focused item) closes.
        focus_reader_root(landed);
    };

    let mut select_chapter = move |index: usize| navigate(index);
    let prev_chapter = move |_| {
        if chapter_index > 0 {
            navigate(chapter_index - 1);
        }
    };
    let next_chapter = move |_| {
        if chapter_index + 1 < total {
            navigate(chapter_index + 1);
        }
    };

    let toc_toggle = move |_| {
        let next = !toc_open();
        if next {
            settings_open.set(false);
            toc_open.set(true);
            focus_current_toc_item();
        } else {
            toc_open.set(false);
        }
    };

    let increase_font = move |_| {
        config.write().reader.larger_font();
        config.write().save();
    };
    let decrease_font = move |_| {
        config.write().reader.smaller_font();
        config.write().save();
    };

    rsx! {
        div {
            id: "reader-root",
            class: "{reader_class}",
            tabindex: "0",
            role: "region",
            aria_label: "Book reader",
            style: "--reader-font-size: {font_size}px; --reader-line-height: {line_height}; --reader-page-padding: {layout.padding}px;",
            onkeydown: move |event| {
                if settings_open() {
                    if event.key() == Key::Escape {
                        close_settings();
                    }
                    return;
                }
                match event.key() {
                    Key::ArrowRight => {
                        if chapter_index + 1 < total {
                            navigate(chapter_index + 1);
                        }
                    }
                    Key::ArrowLeft => {
                        if chapter_index > 0 {
                            navigate(chapter_index - 1);
                        }
                    }
                    Key::Escape => {
                        if toc_open() {
                            close_toc_drawer(toc_open);
                        } else {
                            close();
                        }
                    }
                    _ => {}
                }
            },
            header { class: if layout.compact_chrome { "reader-bar compact" } else { "reader-bar" },
                button { class: "reader-back", title: "Back to library (Esc)", aria_label: "Back to library", onclick: move |_| close(),
                    {icon("arrow-left", 18)}
                    span { class: "reader-control-label", "Library" }
                }
                div { class: "reader-divider", aria_hidden: "true" }
                div { class: "reader-id",
                    div { class: "reader-book-title", "{book_title}" }
                    div { class: "reader-book-author", "{author}" }
                }
                div { class: "reader-controls",
                    if !pinned_toc && total > 0 {
                        button {
                            class: "reader-control reader-toc-toggle",
                            title: "Contents",
                            aria_label: "Contents",
                            aria_expanded: if toc_open() { "true" } else { "false" },
                            onclick: toc_toggle,
                            {icon("list", 18)}
                            span { class: "reader-control-label", "Contents" }
                        }
                    }
                    button {
                        class: "reader-control reader-settings-toggle",
                        title: "Reading settings",
                        aria_label: "Reading settings",
                        aria_expanded: if settings_open() { "true" } else { "false" },
                        onclick: toggle_settings,
                        "Aa"
                    }
                }
            }

            if settings_open() {
                div {
                    class: "reader-settings-backdrop",
                    onclick: move |_| close_settings(),
                    aria_hidden: "true",
                }
                section {
                    class: "reader-settings-popover",
                    role: "dialog",
                    aria_modal: "true",
                    aria_label: "Reading settings",
                    onkeydown: move |event| {
                        if event.key() != Key::Tab {
                            return;
                        }
                        event.prevent_default();
                        let backwards = event.modifiers().shift();
                        let _ = document::eval(&format!(
                            "const items = [...document.querySelectorAll('.reader-settings-popover button')];\
                             if (!items.length) return;\
                             const current = items.indexOf(document.activeElement);\
                             const next = {backwards} ? (current <= 0 ? items.length - 1 : current - 1) : (current >= items.length - 1 ? 0 : current + 1);\
                             items[next]?.focus();"
                        ));
                    },
                    div { class: "reader-settings-head",
                        h2 { class: "reader-settings-title", "Reading settings" }
                        button {
                            class: "icon-btn reader-settings-close",
                            title: "Close reading settings",
                            aria_label: "Close reading settings",
                            onclick: move |_| close_settings(),
                            {icon("close", 16)}
                        }
                    }
                    div { class: "reader-setting",
                        div { class: "reader-setting-label", "Text size" }
                        div { class: "reader-size-row",
                            button {
                                class: "reader-step",
                                title: "Smaller text",
                                aria_label: "Decrease text size",
                                onclick: decrease_font,
                                "A−"
                            }
                            span { class: "reader-size-value", "{font_size as u32} px · line {line_label}" }
                            button {
                                class: "reader-step",
                                title: "Larger text",
                                aria_label: "Increase text size",
                                onclick: increase_font,
                                "A+"
                            }
                        }
                    }
                    div { class: "reader-setting",
                        div { class: "reader-setting-label", "Line spacing" }
                        div { class: "reader-segmented", role: "group", aria_label: "Line spacing",
                            button {
                                class: if line_tight { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if line_tight { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.line_height = 1.5; config.write().save(); },
                                "Tight"
                            }
                            button {
                                class: if line_normal { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if line_normal { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.line_height = 1.7; config.write().save(); },
                                "Normal"
                            }
                            button {
                                class: if line_loose { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if line_loose { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.line_height = 2.0; config.write().save(); },
                                "Loose"
                            }
                        }
                    }
                    div { class: "reader-setting",
                        div { class: "reader-setting-label", "Typeface" }
                        div { class: "reader-segmented", role: "group", aria_label: "Typeface",
                            button {
                                class: if font == ReaderFont::Serif { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if font == ReaderFont::Serif { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.font = ReaderFont::Serif; config.write().save(); },
                                "Serif"
                            }
                            button {
                                class: if font == ReaderFont::Sans { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if font == ReaderFont::Sans { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.font = ReaderFont::Sans; config.write().save(); },
                                "Sans"
                            }
                        }
                    }
                    div { class: "reader-setting",
                        div { class: "reader-setting-label", "Page width" }
                        div { class: "reader-segmented", role: "group", aria_label: "Page width",
                            for option in [ReaderWidth::Narrow, ReaderWidth::Standard, ReaderWidth::Wide].into_iter() {
                                button {
                                    class: if page_width == option { "reader-segment active" } else { "reader-segment" },
                                    aria_pressed: if page_width == option { "true" } else { "false" },
                                    onclick: move |_| { config.write().reader.page_width = option; config.write().save(); },
                                    "{option.label()}"
                                }
                            }
                        }
                    }
                    div { class: "reader-setting",
                        div { class: "reader-setting-label", "Text alignment" }
                        div { class: "reader-segmented", role: "group", aria_label: "Text alignment",
                            button {
                                class: if !justify { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if !justify { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.justify = false; config.write().save(); },
                                "Left"
                            }
                            button {
                                class: if justify { "reader-segment active" } else { "reader-segment" },
                                aria_pressed: if justify { "true" } else { "false" },
                                onclick: move |_| { config.write().reader.justify = true; config.write().save(); },
                                "Justified"
                            }
                        }
                    }
                    div { class: "reader-setting",
                        div { class: "reader-setting-label", "Page theme" }
                        div { class: "reader-theme-options", role: "group", aria_label: "Page theme",
                            for option in [ReaderTheme::Sepia, ReaderTheme::Light, ReaderTheme::Dark].into_iter() {
                                button {
                                    class: if theme == option { "reader-theme-option active" } else { "reader-theme-option" },
                                    aria_label: "{option.label()} reading theme",
                                    aria_pressed: if theme == option { "true" } else { "false" },
                                    onclick: move |_| { config.write().reader.theme = option; config.write().save(); },
                                    span {
                                        class: match option {
                                            ReaderTheme::Sepia => "reader-theme-preview sepia",
                                            ReaderTheme::Light => "reader-theme-preview light",
                                            ReaderTheme::Dark => "reader-theme-preview dark",
                                        },
                                        aria_hidden: "true",
                                    }
                                    span { class: "reader-theme-name", "{option.label()}" }
                                    if theme == option {
                                        span { class: "reader-theme-check", aria_hidden: "true", "✓" }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if total == 0 {
                div { class: "reader-body",
                    main { class: "reader-main",
                        div { class: "reader-scroll",
                            div { class: "reader-empty",
                                div { class: "empty-icon-wrap", {icon("library", 28)} }
                                h1 { "{book_title}" }
                                p { "This file doesn’t contain any readable text." }
                                button { class: "btn-accent", onclick: move |_| close(), "Back to library" }
                            }
                        }
                    }
                }
            } else {
                div {
                    class: if pinned_toc { "reader-body has-toc" } else { "reader-body" },
                    if !pinned_toc && toc_open() {
                        button {
                            class: "toc-backdrop",
                            aria_label: "Close contents",
                            onclick: move |_| close_toc_drawer(toc_open),
                        }
                    }
                    if pinned_toc || toc_open() {
                        aside {
                            class: if pinned_toc { "reader-toc pinned" } else { "reader-toc drawer" },
                            aria_label: "Table of contents",
                            div { class: "toc-head",
                                div {
                                    div { class: "toc-title", "Contents" }
                                    div { class: "toc-count", "{total} {chapter_word}" }
                                }
                                if !pinned_toc {
                                    button {
                                        class: "icon-btn",
                                        title: "Close contents",
                                        aria_label: "Close contents",
                                        onclick: move |_| close_toc_drawer(toc_open),
                                        {icon("close", 16)}
                                    }
                                }
                            }
                            nav { class: "toc-list",
                                for (index, title) in toc.iter().enumerate() {
                                    button {
                                        class: if index == chapter_index { "toc-item current" } else { "toc-item" },
                                        aria_current: if index == chapter_index { "true" } else { "false" },
                                        onclick: move |_| select_chapter(index),
                                        span { class: "toc-number", "{index + 1}" }
                                        span { class: "toc-label", "{title}" }
                                    }
                                }
                            }
                        }
                    }

                    main { class: "reader-main",
                        div {
                            key: "{chapter_index}",
                            class: "reader-scroll",
                            id: "reader-scroll",
                            article { class: "reader-content",
                                if let Some(image) = chapter_image.as_ref() {
                                    img {
                                        class: "reader-page-image",
                                        src: "{cover::data_uri_bytes(&image.mime, &image.bytes)}",
                                        alt: "Page {chapter_index + 1}",
                                    }
                                } else {
                                    div { class: "chapter-eyebrow", "Chapter {chapter_index + 1} of {total}" }
                                    h1 { class: "chapter-title", "{chapter_title}" }
                                    div { class: "chapter-rule", aria_hidden: "true" }
                                    if paragraphs.is_empty() && chapter_images.is_empty() {
                                        p { class: "chapter-empty", "This chapter has no readable text." }
                                    }
                                    for paragraph in paragraphs {
                                        p {
                                            class: match paragraph.style {
                                                ParagraphStyle::Body => "reader-paragraph",
                                                ParagraphStyle::Verbatim => "reader-paragraph verbatim",
                                                ParagraphStyle::Quote => "reader-paragraph quote",
                                                ParagraphStyle::Heading => "reader-paragraph heading",
                                                ParagraphStyle::Verse => "reader-paragraph verse",
                                            },
                                            "{paragraph.text}"
                                        }
                                    }
                                    for image in chapter_images {
                                        figure { class: "reader-figure",
                                            img {
                                                class: "reader-illustration",
                                                src: "{cover::data_uri_bytes(&image.mime, &image.bytes)}",
                                                alt: "{image.alt_text()}",
                                            }
                                            if !image.alt.trim().is_empty() {
                                                figcaption { class: "reader-figcaption", "{image.alt}" }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        footer { class: "reader-footer",
                            button {
                                class: "reader-nav-btn",
                                disabled: chapter_index == 0,
                                title: "Previous chapter (←)",
                                aria_label: "Previous chapter",
                                onclick: prev_chapter,
                                {icon("chevron-left", 16)}
                                span { class: "reader-control-label", "Previous" }
                            }
                            div { class: "reader-pos",
                                div {
                                    class: "reader-pos-line",
                                    title: "Use the left and right arrow keys to change chapters",
                                    span { class: "reader-chapter-pos", "Chapter {chapter_index + 1} of {total}" }
                                    span { class: "reader-percent", "{pct}% read" }
                                }
                                if total > 1 {
                                    input {
                                        class: "reader-scrubber",
                                        r#type: "range",
                                        min: "1",
                                        max: "{total}",
                                        value: "{chapter_index + 1}",
                                        title: "Drag to change chapters",
                                        aria_label: "Chapter",
                                        aria_valuetext: "Chapter {chapter_index + 1} of {total}",
                                        style: "--scrubber-progress: {pct}%;",
                                        onchange: move |event| {
                                            if let Ok(value) = event.value().parse::<usize>() {
                                                if value >= 1 && value <= total {
                                                    navigate(value - 1);
                                                }
                                            }
                                        },
                                    }
                                }
                            }
                            button {
                                class: "reader-nav-btn",
                                disabled: chapter_index + 1 >= total,
                                title: "Next chapter (→)",
                                aria_label: "Next chapter",
                                onclick: next_chapter,
                                span { class: "reader-control-label", "Next" }
                                {icon("chevron-right", 16)}
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---- Icons ----

fn icon(name: &str, size: u32) -> Element {
    let path = match name {
        "library" => "M12 6.5C10.5 5 8.5 4.5 5 4.5v14c3.5 0 5.5.5 7 2 1.5-1.5 3.5-2 7-2v-14c-3.5 0-5.5.5-7 2Zm0 0v14",
        "search" => "M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16ZM21 21l-4.35-4.35",
        "download" => "M12 3v12M7 10l5 5 5-5M5 21h14",
        "sliders" => "M4 7h8M16 7h4M4 17h4M12 17h8M14 5v4M8 15v4",
        "plus" => "M12 5v14M5 12h14",
        "sun" => "M12 17a5 5 0 1 0 0-10 5 5 0 0 0 0 10ZM12 1v2M12 21v2M4.2 4.2l1.4 1.4M18.4 18.4l1.4 1.4M1 12h2M21 12h2M4.2 19.8l1.4-1.4M18.4 5.6l1.4-1.4",
        "moon" => "M21 12.8A8.5 8.5 0 1 1 11.2 3 7 7 0 0 0 21 12.8Z",
        "star" => "M12 3.5l2.6 5.3 5.9.9-4.3 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8L3.5 9.7l5.9-.9L12 3.5Z",
        "alert" => "M12 9v4M12 17h.01M10.3 3.9 2.5 17.4A1.8 1.8 0 0 0 4 20h16a1.8 1.8 0 0 0 1.5-2.6L13.7 3.9a1.8 1.8 0 0 0-3.4 0Z",
        "close" => "M18 6 6 18M6 6l12 12",
        "chevron-left" => "m15 18-6-6 6-6",
        "chevron-right" => "m9 18 6-6-6-6",
        "chevron-down" => "m6 9 6 6 6-6",
        "arrow-left" => "M19 12H5M12 19l-7-7 7-7",
        "list" => "M8 6h13M8 12h13M8 18h13M3 6h.01M3 12h.01M3 18h.01",
        "circle-half" => "M12 3a9 9 0 1 0 0 18V3Z",
        "check" => "M20 6 9 17l-5-5",
        "info" => "M12 16v-4M12 8h.01M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z",
        "trash" => "M3 6h18M8 6V4h8v2M19 6l-1 14H6L5 6M10 11v6M14 11v6",
        "user" => "M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM4.5 21a7.5 7.5 0 0 1 15 0",
        _ => "M12 3v18M3 12h18",
    };

    rsx! {
        svg {
            width: "{size}",
            height: "{size}",
            view_box: "0 0 24 24",
            fill: "none",
            stroke: "currentColor",
            stroke_width: "1.7",
            stroke_linecap: "round",
            stroke_linejoin: "round",
            path { d: "{path}" }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn book(id: &str, title: &str, author: &str, ext: &str, cover: &str) -> SearchBook {
        SearchBook {
            id: id.to_string(),
            hash: format!("h{id}"),
            title: title.to_string(),
            author: author.to_string(),
            year: "1965".to_string(),
            language: "English".to_string(),
            cover: cover.to_string(),
            extension: ext.to_string(),
            size: "1 MB".to_string(),
            download_url: format!("u{id}"),
        }
    }

    #[test]
    fn groups_merge_formats_for_the_same_book() {
        let books = vec![
            book("1", "Dune", "Frank Herbert", "epub", "http://covers/1.jpg"),
            book("2", "Dune", "Frank Herbert", "pdf", ""),
            book("3", "Emma", "Jane Austen", "epub", ""),
        ];
        let groups = group_results(&books);
        assert_eq!(groups.len(), 2, "Dune (2 formats) + Emma (1 format)");
        let dune = groups.iter().find(|g| g.title == "Dune").expect("Dune group");
        assert_eq!(dune.formats.len(), 2, "both Dune formats are grouped");
        assert_eq!(dune.cover, "http://covers/1.jpg", "cover is taken from the first non-empty");
    }

    #[test]
    fn formats_prefer_epub_first() {
        let books = vec![
            book("1", "Dune", "Frank Herbert", "pdf", ""),
            book("2", "Dune", "Frank Herbert", "epub", ""),
            book("3", "Dune", "Frank Herbert", "mobi", ""),
        ];
        let groups = group_results(&books);
        let dune = groups.iter().find(|g| g.title == "Dune").expect("Dune group");
        let order: Vec<&str> = dune.formats.iter().map(|b| b.extension.as_str()).collect();
        assert_eq!(order, vec!["epub", "pdf", "mobi"]);
    }

    #[test]
    fn recommendations_are_curated_and_complete() {
        let recs = recommended_books();
        assert!(recs.len() >= 6, "expected a shelf of starter picks");
        assert!(
            recs.iter().all(|b| !b.title.is_empty() && !b.author.is_empty()),
            "every recommendation needs a title and author"
        );
    }

    fn task(phase: DownloadPhase) -> DownloadTask {
        DownloadTask {
            key: "dune".into(),
            title: "Dune".into(),
            author: "Frank Herbert".into(),
            book: book("1", "Dune", "Frank Herbert", "epub", ""),
            progress: 0.5,
            phase,
            error: None,
            book_id: None,
        }
    }

    #[test]
    fn download_stats_and_summary_track_each_phase() {
        let tasks = vec![
            task(DownloadPhase::Downloading),
            task(DownloadPhase::Error),
            task(DownloadPhase::Done),
        ];
        let stats = download_stats(&tasks);
        assert_eq!(
            stats,
            DownloadStats {
                total: 3,
                active: 1,
                failed: 1,
                done: 1,
            }
        );
        assert_eq!(download_summary(stats), "1 downloading · 1 failed · 1 finished");
    }

    #[test]
    fn the_scroll_script_is_valid_javascript() {
        let script = reader_scroll_script(0.42);
        // A Rust float suffix here would be a JavaScript syntax error.
        assert!(script.contains("range * 0.42 "), "script was: {script}");
        assert!(!script.contains("0.42f"));
        assert!(script.contains("scroller.scrollTop"));
        assert!(script.contains("reader-scroll"));
        // An unfilled format placeholder would be a syntax error in the page.
        assert!(!script.contains("{offset}"));
        assert!(!script.contains("{{"));

        // Out-of-range and nonsense values are pulled back into the chapter.
        assert!(reader_scroll_script(4.0).contains("range * 1 "));
        assert!(reader_scroll_script(-2.0).contains("range * 0 "));
        assert!(reader_scroll_script(f32::NAN).contains("range * 0 "));
    }

    #[test]
    fn download_summary_skips_empty_groups() {
        let stats = download_stats(&[task(DownloadPhase::Done)]);
        assert_eq!(download_summary(stats), "1 finished");
        assert_eq!(download_summary(DownloadStats::default()), "");
    }
}
