//! Plain-text support.
//!
//! A `.txt` book is the least structured thing Estante opens, which makes it
//! the easiest to mangle. Two rules govern this module:
//!
//! 1. Decode with the right codec, never lossily by default. A Cyrillic or
//!    Western European text file read as UTF-8 becomes a field of U+FFFD.
//! 2. Keep the author's layout. Blank lines separate paragraphs, and leading
//!    whitespace is meaningful in a plain-text book (indented first lines,
//!    ASCII art, tables, verse). Collapsing it would rewrite the book.

use crate::encoding;
use crate::epub_reader::{Chapter, EpubBook, Paragraph, ParagraphStyle};
use std::path::Path;

/// Paragraphs grouped into one "page" so the reader has chapters to page
/// through. The reader renders continuously, so this only affects navigation.
const PARAGRAPHS_PER_PAGE: usize = 24;

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, String> {
    let path = path.as_ref();
    let decoded = encoding::read_text_file(path).map_err(|error| error.to_string())?;
    let paragraphs = paragraphs_from_text(&decoded.text);

    let chapters = paragraphs
        .chunks(PARAGRAPHS_PER_PAGE)
        .map(|group| Chapter::text(String::new(), group.to_vec()))
        .filter(|chapter| !chapter.paragraphs.is_empty())
        .collect();

    Ok(EpubBook {
        title: file_stem(path),
        author: "Unknown".to_string(),
        language: String::new(),
        publisher: String::new(),
        cover: None,
        chapters,
    })
}

/// Turn plain text into paragraphs without changing what it says.
///
/// A run of non-blank lines is one paragraph; a blank line ends it. Lines
/// inside a paragraph are joined with a single space, because a hard-wrapped
/// line break in a text file is a layout artefact, not a sentence break. Text
/// that is indented or contains internal runs of spaces is kept verbatim
/// instead, since there the spacing is deliberate.
pub fn paragraphs_from_text(text: &str) -> Vec<Paragraph> {
    // Normalise line endings only; nothing else about the characters changes.
    let text = text.replace("\r\n", "\n").replace('\r', "\n");

    let mut paragraphs = Vec::new();
    let mut block: Vec<&str> = Vec::new();

    let flush = |block: &mut Vec<&str>, out: &mut Vec<Paragraph>| {
        if block.is_empty() {
            return;
        }
        let paragraph = join_block(block);
        block.clear();
        if paragraph.text.trim().is_empty() {
            return;
        }
        out.push(paragraph);
    };

    for line in text.split('\n') {
        if line.trim().is_empty() {
            flush(&mut block, &mut paragraphs);
        } else {
            block.push(line);
        }
    }
    flush(&mut block, &mut paragraphs);

    paragraphs
}

/// Join the lines of one paragraph, preserving layout where it is meaningful.
fn join_block(lines: &[&str]) -> Paragraph {
    let indented = lines
        .iter()
        .any(|line| line.starts_with(' ') || line.starts_with('\t'));
    let spaced = lines.iter().any(|line| line.contains("  "));
    let single = lines.len() == 1;

    if indented || spaced || single {
        // Deliberate layout: keep every line exactly as written.
        let text = lines
            .iter()
            .map(|line| line.trim_end())
            .collect::<Vec<_>>()
            .join("\n");
        let style = if indented || spaced {
            ParagraphStyle::Verbatim
        } else {
            ParagraphStyle::Body
        };
        return Paragraph::with_style(text, style);
    }

    // Hard-wrapped prose: reflow the line breaks, which are a layout artefact.
    let text = lines
        .iter()
        .map(|line| line.trim())
        .collect::<Vec<_>>()
        .join(" ");
    Paragraph::new(text)
}

fn file_stem(path: &Path) -> String {
    path.file_stem()
        .map(|stem| stem.to_string_lossy().to_string())
        .filter(|stem| !stem.trim().is_empty())
        .unwrap_or_else(|| "Untitled".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::epub_reader::tests::texts;

    fn write(name: &str, bytes: &[u8]) -> std::path::PathBuf {
        let path = std::env::temp_dir().join(name);
        std::fs::write(&path, bytes).unwrap();
        path
    }

    #[test]
    fn reads_non_empty_lines_as_paragraphs() {
        let path = write("estante_txt_reader_test.txt", b"one\ntwo\n\n  three  \n");

        let book = open(&path).expect("read txt");
        assert_eq!(book.title, "estante_txt_reader_test");
        let paragraphs: Vec<&str> = book
            .chapters
            .iter()
            .flat_map(|chapter| chapter.paragraphs.iter())
            .map(|paragraph| paragraph.text.as_str())
            .collect();
        // "one\ntwo" is hard-wrapped prose, so it reflows into one paragraph;
        // the indented line keeps its leading spaces.
        assert_eq!(paragraphs, vec!["one two", "  three"]);

        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_blank_line_separates_paragraphs() {
        let paragraphs = paragraphs_from_text("First para.\n\nSecond para.\n");
        assert_eq!(texts(&paragraphs), vec!["First para.", "Second para."]);
    }

    #[test]
    fn hard_wrapped_prose_is_rejoined() {
        let paragraphs = paragraphs_from_text("The quick brown\nfox jumps over\nthe lazy dog.");
        assert_eq!(
            texts(&paragraphs),
            vec!["The quick brown fox jumps over the lazy dog."]
        );
    }

    #[test]
    fn indentation_is_preserved_rather_than_stripped() {
        let paragraphs = paragraphs_from_text("    indented first line\ncontinues here");
        assert_eq!(paragraphs.len(), 1);
        assert_eq!(paragraphs[0].style, ParagraphStyle::Verbatim);
        assert_eq!(paragraphs[0].text, "    indented first line\ncontinues here");
    }

    #[test]
    fn internal_runs_of_spaces_survive() {
        let paragraphs = paragraphs_from_text("Name      Value\nAlpha     1");
        assert_eq!(paragraphs.len(), 1);
        assert_eq!(paragraphs[0].style, ParagraphStyle::Verbatim);
        assert_eq!(paragraphs[0].text, "Name      Value\nAlpha     1");
    }

    #[test]
    fn windows_line_endings_do_not_leak_into_the_text() {
        let paragraphs = paragraphs_from_text("one\r\ntwo\r\n\r\nthree\r\n");
        assert_eq!(texts(&paragraphs), vec!["one two", "three"]);
        assert!(paragraphs.iter().all(|p| !p.text.contains('\r')));
    }

    #[test]
    fn utf16_text_files_are_decoded_not_mangled() {
        let original = "Глава первая\n\nПривет, мир.";
        let mut bytes = vec![0xFF, 0xFE];
        for unit in original.encode_utf16() {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let path = write("estante_txt_utf16_test.txt", &bytes);
        let book = open(&path).expect("read utf-16 txt");
        let all: String = book
            .chapters
            .iter()
            .map(|chapter| chapter.plain_text())
            .collect::<Vec<_>>()
            .join("\n");
        assert!(all.contains("Привет, мир."), "decoded text was: {all:?}");
        assert!(!all.contains('\u{FFFD}'), "no characters were lost");
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_windows_1252_text_file_keeps_its_accents() {
        let path = write(
            "estante_txt_1252_test.txt",
            b"Caf\xE9 au lait\n\nna\xEFve r\xE9sum\xE9",
        );
        let book = open(&path).expect("read windows-1252 txt");
        let all = book.chapters[0].plain_text();
        assert!(all.contains("Café au lait"), "decoded text was: {all:?}");
        assert!(all.contains("naïve résumé"));
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn an_empty_file_opens_with_no_chapters() {
        let path = write("estante_txt_empty_test.txt", b"");
        let book = open(&path).expect("read empty txt");
        assert!(book.chapters.is_empty());
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_missing_file_reports_an_error() {
        assert!(open("/does/not/exist.txt").is_err());
    }

    #[test]
    fn long_text_is_split_into_pages_of_paragraphs() {
        let text = (0..60)
            .map(|i| format!("Paragraph number {i}."))
            .collect::<Vec<_>>()
            .join("\n\n");
        let paragraphs = paragraphs_from_text(&text);
        assert_eq!(paragraphs.len(), 60);
        let book_chapters = paragraphs
            .chunks(PARAGRAPHS_PER_PAGE)
            .filter(|group| !group.is_empty())
            .count();
        assert_eq!(book_chapters, 3);
    }
}
