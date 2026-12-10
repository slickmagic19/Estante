# Estante for Android

The Android edition of Estante: the same library, the same books, the same
reading surface as the desktop app, built as a native Kotlin/Jetpack Compose
application.

<p align="center">
  <img src="docs/screenshots/library-dark.png" width="24%" alt="Library in dark mode" />
  <img src="docs/screenshots/reader-sepia.png" width="24%" alt="Reader in sepia" />
  <img src="docs/screenshots/search-light.png" width="24%" alt="Searching for books" />
  <img src="docs/screenshots/settings-dark.png" width="24%" alt="Settings" />
</p>

## What it does

- **Real cover art** — EPUB, FB2, Kindle and PDF books show the artwork their
  file carries (a PDF uses its first page), with a generated tonal cover only for
  books that have none; the shelf fills in covers for books imported earlier.
- **Library** — a cover grid with reading progress, favorites, format badges,
  and a full-width *Read / Continue* action on every card.
- **Continue reading** — the shelf opens with the book you are in the middle of,
  and the reader resumes on the exact spot inside the chapter you stopped at,
  not the top of the chapter.
- **Shelves & sorting** — All, Reading, Finished and Favorites, sorted by
  Recent, Title or Author.
- **Multi-format reader** — EPUB, FB2, MOBI, AZW3/KF8 (PalmDOC), PDF and plain
  text. The format is decided from the file's bytes, so a PDF named `.epub`
  still opens as a PDF and a Kindle Format 8 file is filed as AZW3, not MOBI.
- **PDFs read as pages** — each page is drawn by the platform renderer and shown
  in a pinch-to-zoom viewer with − / % / + controls and double-tap to fit, one
  page in memory at a time. A PDF keeps its own typography rather than being
  reflowed.
- **Reader controls** — Sepia / Light / Dark page themes, serif or sans type,
  text size, line spacing, page width and justification. Progress is recorded as
  you change chapters and scroll, so the place inside a chapter is remembered.
- **Updates in-app** — Settings → Check for updates asks GitHub for the newest
  release, downloads the APK and hands it to Android's installer, so a new build
  is one tap away without a store.
- **Import** — pick files with the system picker or import a whole folder;
  files are copied into the app's own library.
- **Get books** — search a Z-Library mirror, sign in once, and download a book
  straight into the shelf, with a download tracker. The search carries the same
  two filters as the desktop app: file type (All / EPUB / PDF / MOBI / AZW3 /
  TXT / FB2) and language, **English by default**. Results for one title fold
  into a single row with EPUB-first format ranking and a picker for the other
  formats; a book already on the shelf shows *Open* instead of *Download*, and
  a curated dozen recommendations is offered before the first search.
- **Downloads that land real books** — a mirror answers `/file` with JSON
  pointing at its CDN, so the answer is resolved before anything is written;
  the bytes are then checked against the format they claim (ZIP for EPUB, `%PDF`
  for PDF, `BOOKMOBI` for Kindle files) and an error page is refused with a
  reason instead of being filed as a book. Failed downloads can be retried from
  the Downloads tab.
- **Accessible by design** — the palette is the desktop palette, and WCAG 2.2 AA
  contrast is checked by the test suite for every theme.

## Project layout

```
Android/
├── core/                      # Pure Kotlin: no Android dependencies, fully unit-tested
│   └── src/main/kotlin/dev/estante/core/
│       ├── book/              # BookEntry: progress, percentages, resume state
│       ├── library/           # Shelves, sorting, continue-reading, JSON store
│       ├── config/            # Settings, reader defaults, legacy-config migration
│       ├── format/            # Byte-level format detection (magic, not extension)
│       ├── text/              # Decoding, the paragraph model, tolerant HTML reader
│       ├── epub/ fb2/ mobi/ txt/   # One parser per format, same chapter model
│       ├── reader/            # ReaderSession: navigation, progress, lazy PDF pages
│       ├── cover/             # Generated covers and monograms
│       ├── theme/             # Palette and WCAG contrast maths
│       └── zlib/              # Z-Library client with mirror fallback
├── app/                       # Jetpack Compose UI
│   └── src/main/kotlin/dev/estante/app/
│       ├── MainActivity.kt    # Activity, file pickers, "open with" handling
│       ├── EstanteViewModel.kt# All app state; parsing and IO off the main thread
│       ├── data/              # Book import, app storage, PDF page rasteriser
│       └── ui/                # Library, reader, settings, search, downloads
└── docs/screenshots/          # Rendered by the UI test suite
```

`core` mirrors the desktop's Rust modules one for one, and its tests are ported
from the Rust test suite, so both apps behave the same way on the same files.

## Build and run

Requires a JDK 21 and the Android SDK (compileSdk 35, minSdk 26).

```bash
cd Android
# Point Gradle at your SDK (once):
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug           # onto a connected device or emulator
```

## Tests

```bash
cd Android
./gradlew :core:test            # parsers, library, config, Z-Library client, WCAG
./gradlew :app:testDebugUnitTest # Compose screens, import, view model end to end
```

The app tests run on Robolectric, so they need no device. They cover the
screens as a user drives them: picking a shelf, searching, opening a book,
moving between chapters, opening the contents drawer, changing reading
settings, importing a file and downloading a book. `ScreenshotTest` renders
each screen into `app/build/screenshots/` and fails if a screen draws nothing;
the images in `docs/screenshots/` come from it.

## Data

Everything lives in the app's private storage (`filesDir`):

- `library.json` — the shelf, with progress, favorites and resume positions.
- `config.json` — theme, reader settings and the saved Z-Library session.
- `books/` and `covers/` — imported book files and their artwork.

Nothing is written outside that directory, and no book file is ever modified.

## Known gaps

- **AZW3 with HUFF/CDIC compression** — Amazon's dictionary compression — is
  detected and reported by name instead of being opened. PalmDOC-compressed
  Kindle files, which is what Gutenberg, Standard Ebooks and calibre produce,
  do open; the test suite reads a real KF8 download from Gutenberg.
- **PDF text is not parsed.** Pages are rendered images, so a PDF reads exactly
  as its own typesetting and cannot be turned into reflowable text; text size and
  theme do not apply to it, and a page the renderer cannot draw comes up blank.
  Encrypted PDFs are refused by name.
- **Z-Library** — signing in, searching and downloading were driven end to end on
  a phone against a stand-in mirror that speaks the same protocol (JSON login,
  search, and a `/file` answer pointing at a CDN), but not against a live
  account, which needs one of your own. If a mirror changes its answer shape,
  `resolveDownloadUrl` is where it will show up.
- No instrumentation tests and no emulator run: the UI is verified with
  Robolectric and rendered screenshots.
