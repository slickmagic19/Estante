//! End-to-end checks against the seeded demo library.
//!
//! These read the real fixture files in `.demo-data/books` (built by
//! `tools/seed_demo_library.py`) and assert that each one opens, is identified
//! correctly, and keeps its content intact. They are skipped when the fixtures
//! have not been generated, so a plain `cargo test` still works.

use estante::book::BookEntry;
use estante::format::{BookFormat, DetectionSource};
use estante::reader::ReaderSession;

fn demo_dir() -> std::path::PathBuf {
    std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("repository root")
        .join(".demo-data")
        .join("books")
}

fn open(name: &str, format: &str) -> Option<ReaderSession> {
    let path = demo_dir().join(name);
    if !path.exists() {
        eprintln!("skipping {name}: run tools/seed_demo_library.py first");
        return None;
    }
    let entry = BookEntry::new(name, "Unknown", format, path.to_string_lossy().to_string());
    Some(ReaderSession::open(&entry).unwrap_or_else(|error| panic!("{name}: {error}")))
}

fn all_text(session: &ReaderSession) -> String {
    session
        .book
        .chapters
        .iter()
        .map(|chapter| chapter.plain_text())
        .collect::<Vec<_>>()
        .join("\n")
}

#[test]
fn the_epub_fixture_keeps_every_kind_of_content() {
    let Some(session) = open("epub-sample.epub", "EPUB") else {
        return;
    };
    assert_eq!(session.format, BookFormat::Epub);
    assert_eq!(session.book.title, "Formats & Fidelity");
    assert_eq!(session.book.author, "Ada Lovelace");
    assert_eq!(session.total(), 3, "three readable chapters");

    let text = all_text(&session);

    // A <br> must not weld two lines into one word.
    assert!(text.contains("It was not expected."), "text was: {text:?}");
    // A repeated line is real content and must survive.
    assert_eq!(text.matches("Never again.").count(), 2);
    // Preformatted indentation must be preserved exactly.
    let verbatim = session.book.chapters[0]
        .paragraphs
        .iter()
        .find(|paragraph| paragraph.style == estante::epub_reader::ParagraphStyle::Verbatim)
        .expect("the <pre> block survives as verbatim text");
    assert!(verbatim.text.contains("    Dear Sir,"), "verbatim was: {:?}", verbatim.text);
    assert!(verbatim.text.contains("\n\n"), "blank lines inside <pre> survive");
    // The blockquote is kept and marked as a quote.
    assert!(session.book.chapters[0]
        .paragraphs
        .iter()
        .any(|paragraph| paragraph.style == estante::epub_reader::ParagraphStyle::Quote));
    // The illustration is carried, not dropped.
    assert_eq!(session.book.chapters[0].images.len(), 1);
    assert_eq!(session.book.chapters[0].images[0].alt, "A small square of colour");
    assert!(!session.book.chapters[0].images[0].bytes.is_empty());
    // A chapter with no block elements still yields its text.
    assert!(text.contains("Just a sentence with no paragraph tag around it."));
}

#[test]
fn the_windows_1252_text_fixture_keeps_its_accents_and_layout() {
    let Some(session) = open("txt-western.txt", "TXT") else {
        return;
    };
    let text = all_text(&session);
    assert!(text.contains("Café au lait"), "text was: {text:?}");
    assert!(text.contains("naïve"), "text was: {text:?}");
    assert!(text.contains("façade"), "text was: {text:?}");
    assert!(text.contains("d’affaires"), "text was: {text:?}");
    assert!(!text.contains('\u{FFFD}'), "no character was replaced");

    // The indented block and the aligned table keep their spacing.
    let verbatim: Vec<&str> = session.book.chapters[0]
        .paragraphs
        .iter()
        .filter(|paragraph| paragraph.style == estante::epub_reader::ParagraphStyle::Verbatim)
        .map(|paragraph| paragraph.text.as_str())
        .collect();
    assert!(
        verbatim.iter().any(|block| block.contains("    This line is indented")),
        "verbatim blocks were: {verbatim:?}"
    );
    assert!(
        verbatim.iter().any(|block| block.contains("Name      Value")),
        "the aligned table keeps its spacing; blocks were: {verbatim:?}"
    );
}

#[test]
fn the_utf16_text_fixture_decodes_without_losing_a_character() {
    let Some(session) = open("txt-utf16.txt", "TXT") else {
        return;
    };
    let text = all_text(&session);
    assert!(text.contains("Привет, мир."), "text was: {text:?}");
    assert!(text.contains("UTF-16"), "text was: {text:?}");
    assert!(!text.contains('\u{FFFD}'));
    assert!(!text.contains('\u{FEFF}'), "the byte-order mark is not a character");
}

#[test]
fn the_windows_1251_fb2_fixture_decodes_and_nests_correctly() {
    let Some(session) = open("fb2-cyrillic.fb2", "FB2") else {
        return;
    };
    assert_eq!(session.format, BookFormat::Fb2);
    assert_eq!(session.book.title, "Проверка кодировки");
    assert_eq!(session.book.author.trim(), "Лев Толстой");

    let titles: Vec<&str> = session
        .book
        .chapters
        .iter()
        .map(|chapter| chapter.title.as_str())
        .collect();
    assert_eq!(
        titles,
        vec!["Часть первая", "Глава первая", "Глава вторая"],
        "nested sections become chapters in document order"
    );

    let text = all_text(&session);
    assert!(text.contains("Обычный текст главы."), "text was: {text:?}");
    assert!(text.contains("Строка стихотворения."), "text was: {text:?}");
    assert!(!text.contains('\u{FFFD}'));

    // The epigraph and the verse line keep their styles.
    let styles: Vec<_> = session.book.chapters[1]
        .paragraphs
        .iter()
        .map(|paragraph| paragraph.style)
        .collect();
    assert!(styles.contains(&estante::epub_reader::ParagraphStyle::Quote));
    assert!(styles.contains(&estante::epub_reader::ParagraphStyle::Verse));
}

#[test]
fn the_pdf_fixture_opens() {
    let Some(session) = open("pdf-sample.pdf", "PDF") else {
        return;
    };
    assert_eq!(session.format, BookFormat::Pdf);
    assert!(!session.is_empty());
    let text = all_text(&session);
    let has_page_image = session
        .book
        .chapters
        .iter()
        .any(|chapter| chapter.image.is_some());
    assert!(
        text.contains("Estante PDF Sample") || has_page_image,
        "a PDF either extracts text or renders pages"
    );
}

#[test]
fn a_pdf_wearing_an_epub_extension_is_opened_as_a_pdf() {
    let Some(session) = open("mislabelled.epub", "EPUB") else {
        return;
    };
    assert_eq!(session.format, BookFormat::Pdf, "the bytes decide, not the name");
    assert_eq!(session.detected_by, DetectionSource::Magic);
    assert!(!session.is_empty());
}
