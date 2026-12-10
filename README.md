# Estante

A calm, native e-book reader and library manager. The desktop app is built with
[Dioxus](https://dioxuslabs.com/) and Rust; the Android app in `Android/` is the
same product built with Kotlin and Jetpack Compose. Estante keeps your books in
one place, remembers where you left off, and gives you a distraction-free
reading surface for EPUB and PDF.

## Features

- **Library** — a responsive grid of book covers with reading progress, favorites, and a full-width *Read / Continue* action on every card.
- **Continue reading** — jump straight back into the last book you opened. Estante remembers the chapter *and* the spot inside it, so a book reopens on the line you left rather than the top of the chapter, and the position is kept as you scroll.
- **Shelves & filters** — All, Reading, Finished, and Favorites views, with sorting by Recent, Title, or Author.
- **Updates in-app** — Settings → Check for updates asks GitHub for the newest release and installs it: the desktop unpacks the portable zip beside the running exe and restarts, the Android build downloads the APK and hands it to the system installer.
- **Multi-format reader** — EPUB, MOBI/AZW3, FB2, PDF, and plain text, with byte-level format detection (renamed or extensionless files still open). The Android port shows PDFs as zoomable page images, rasterised lazily.
- **Reader customization** — Sepia / Light / Dark reader themes, serif or sans fonts, adjustable font size and line height, page width, and optional justification.
- **Search & download** — search a Z-Library mirror, sign in once (session is remembered), filter by file type and language (English by default), and download books straight into your library.
- **Import** — scan extra folders and import existing EPUB/PDF files.
- **Light & dark app themes** — applied before the window paints to avoid a flash on launch.
- **Accessible by design** — WCAG text-contrast checks guard the palette.

## Tech stack

- [Rust](https://www.rust-lang.org/) (edition 2021)
- [Dioxus](https://dioxuslabs.com/) 0.6 (desktop/webview)
- `epub`, `mobi`, `quick-xml`, `pdfium-render`/`pdfium-auto`, and `encoding_rs` for multi-format document parsing
- `reqwest` + `scraper` for search/download
- `serde` / `serde_json` for config and library persistence

## Project layout

```
.
├── Desktop/            # The Dioxus desktop application
│   ├── assets/         # Fonts and CSS (embedded into the app)
│   ├── src/            # Application source
│   │   ├── main.rs         # Entry point & window setup
│   │   ├── app.rs          # Root component, views, theming, toasts
│   │   ├── library.rs      # Library model, filters, sorting
│   │   ├── library_ops.rs  # Importing books from disk
│   │   ├── reader.rs       # Reading session & progress
│   │   ├── format.rs       # Byte-level format detection
│   │   ├── encoding.rs     # Text decoding (UTF-8/16, legacy codepages)
│   │   ├── epub_reader.rs  # EPUB parsing & pagination
│   │   ├── mobi_reader.rs  # MOBI / AZW3 parsing
│   │   ├── fb2_reader.rs   # FB2 parsing
│   │   ├── txt_reader.rs   # Plain-text layout preservation
│   │   ├── pdf_reader.rs   # PDF page rendering (lazy)
│   │   ├── zlib.rs         # Z-Library search/download client
│   │   ├── cover.rs        # Generated placeholder covers
│   │   ├── config.rs       # Persisted settings
│   │   ├── layout.rs       # Responsive layout helpers
│   │   └── wcag.rs         # Contrast checks (tests)
│   ├── Cargo.toml
│   └── Cargo.lock
├── Android/            # The Android app (Kotlin + Jetpack Compose)
│   ├── core/           #   Portable logic: format detection, parsers, library
│   ├── app/            #   Compose UI, import, downloads, PDF rendering
│   └── README.md       #   Build, test and known gaps
├── tools/              # Demo-library fixture generator
├── README.md
└── .gitignore
```

## Getting started

### Prerequisites

- A current [Rust toolchain](https://rustup.rs/) (stable).
- On Windows, the WebView2 runtime (bundled on current Windows versions).

### Build and run

```bash
cd Desktop
cargo run
```

### Build a release binary

```bash
cd Desktop
cargo build --release
```

For a portable package, place `pdfium.dll` next to `estante.exe`. The app detects it automatically and renders PDF pages without a runtime download. The rest of the app (including CSS and fonts) is embedded in the executable; only the WebView2 runtime is supplied by Windows.

### Tests

```bash
cd Desktop
cargo test
```

The end-to-end reader checks read `.demo-data/books`; generate the fixtures with `python tools/seed_demo_library.py` first, otherwise those tests skip.

## Android

The Android app in `Android/` is the same library, reader and search surface,
built with Kotlin and Jetpack Compose. Its parser, library and settings logic
lives in a plain Kotlin module with the desktop's tests ported to it, so both
apps read the same files the same way.

```bash
cd Android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test :app:testDebugUnitTest
```

The app tests run on Robolectric (no device needed) and include an end-to-end
pass over a real EPUB plus a screenshot render of every screen. See
[Android/README.md](Android/README.md) for details and known gaps.

## Data & configuration

Estante stores its data in the platform's local data directory:

- **Config:** `config.json` (theme, reader settings, Z-Library credentials/session, download & storage folders).
- **Library & covers:** under the same data directory.

Set the `ESTANTE_DATA_DIR` environment variable to point Estante at an isolated data directory (useful for testing or screenshots).

## License

No license has been added yet. Add one before distributing this project.