# Estante

A calm, native desktop e-book reader and library manager built with [Dioxus](https://dioxuslabs.com/) and Rust. Estante keeps your books in one place, remembers where you left off, and gives you a distraction-free reading surface for EPUB and PDF.

## Features

- **Library** — a responsive grid of book covers with reading progress, favorites, and a full-width *Read / Continue* action on every card.
- **Continue reading** — jump straight back into the last book you opened; progress is tracked automatically.
- **Shelves & filters** — All, Reading, Finished, and Favorites views, with sorting by Recent, Title, or Author.
- **EPUB & PDF reader** — paginated EPUB chapters and text-extracted PDF pages in a single reader.
- **Reader customization** — Sepia / Light / Dark reader themes, serif or sans fonts, adjustable font size and line height, page width, and optional justification.
- **Search & download** — search a Z-Library mirror, sign in once (session is remembered), and download books straight into your library.
- **Import** — scan extra folders and import existing EPUB/PDF files.
- **Light & dark app themes** — applied before the window paints to avoid a flash on launch.
- **Accessible by design** — WCAG text-contrast checks guard the palette.

## Tech stack

- [Rust](https://www.rust-lang.org/) (edition 2021)
- [Dioxus](https://dioxuslabs.com/) 0.6 (desktop/webview)
- `epub`, `pdf-extract` for document parsing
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
│   │   ├── epub_reader.rs  # EPUB parsing & pagination
│   │   ├── pdf_reader.rs   # PDF text extraction & pagination
│   │   ├── zlib.rs         # Z-Library search/download client
│   │   ├── cover.rs        # Generated placeholder covers
│   │   ├── config.rs       # Persisted settings
│   │   ├── layout.rs       # Responsive layout helpers
│   │   └── wcag.rs         # Contrast checks (tests)
│   ├── Cargo.toml
│   └── Cargo.lock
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

### Tests

```bash
cd Desktop
cargo test
```

## Data & configuration

Estante stores its data in the platform's local data directory:

- **Config:** `config.json` (theme, reader settings, Z-Library credentials/session, download & storage folders).
- **Library & covers:** under the same data directory.

Set the `ESTANTE_DATA_DIR` environment variable to point Estante at an isolated data directory (useful for testing or screenshots).

## License

No license has been added yet. Add one before distributing this project.