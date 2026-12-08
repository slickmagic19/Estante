#![allow(dead_code)] // A few helper APIs are exercised only by the test suite.
mod app;
mod book;
mod config;
mod cover;
mod encoding;
mod epub_reader;
mod fb2_reader;
mod format;
mod layout;
mod library;
mod library_ops;
mod mobi_reader;
mod pdf_reader;
mod reader;
mod txt_reader;
mod updates;
mod zlib;

#[cfg(test)]
mod wcag;

use app::APP_CSS;
use config::{AppTheme, Config as AppConfig};
use dioxus::desktop::{muda::Menu, Config, LogicalSize, WindowBuilder};

fn main() {
    // Portable builds ship `pdfium.dll` next to the executable; point the PDF
    // engine at it so pages render without a runtime download. A user-provided
    // PDFIUM_LIB_PATH always wins.
    if std::env::var_os("PDFIUM_LIB_PATH").is_none() {
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                let dll = dir.join("pdfium.dll");
                if dll.is_file() {
                    std::env::set_var("PDFIUM_LIB_PATH", dll);
                }
            }
        }
    }

    // Match the saved theme before the webview paints: avoids a light flash
    // and a light title bar on a dark launch.
    let saved = AppConfig::load();
    let dark = saved.theme == AppTheme::Dark;
    let native_theme = if dark {
        dioxus::desktop::tao::window::Theme::Dark
    } else {
        dioxus::desktop::tao::window::Theme::Light
    };
    let background = if dark {
        (27, 27, 27, 255)
    } else {
        (241, 241, 241, 255)
    };

    let window = WindowBuilder::new()
        .with_title("Estante")
        .with_inner_size(LogicalSize::new(1180.0, 760.0))
        .with_min_inner_size(LogicalSize::new(320.0, 480.0))
        .with_visible(true)
        .with_always_on_top(false)
        .with_maximized(saved.open_maximized)
        .with_theme(Some(native_theme));

    dioxus::LaunchBuilder::desktop()
        .with_cfg(
            Config::new()
                .with_window(window)
                // The default Window/Edit/Help menu is a light native strip on
                // Windows and has no place in this single-window app.
                .with_menu(None::<Menu>)
                .with_background_color(background)
                // The inline icon stops the webview from requesting a missing
                // /favicon.ico and logging a 404 on every launch.
                .with_custom_head(format!(
                    "<style>{APP_CSS}</style>\
                     <link rel=\"icon\" href=\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Crect width='24' height='24' rx='5' fill='%231b1b1b'/%3E%3Cpath d='M6 5v14M9 5v14M12 5v14M15 5v14M18 5v14' stroke='white' stroke-width='1.5'/%3E%3C/svg%3E\">"
                )),
        )
        .launch(app::App);
}
