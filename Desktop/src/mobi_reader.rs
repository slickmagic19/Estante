//! MOBI / AZW / AZW3 support built on the `mobi` crate.
//!
//! The crate hands back the book as a single HTML document, which is flattened
//! into the same `EpubBook`/`Chapter` shape the reader already renders. The HTML
//! is reduced to paragraph text and grouped into page-sized chapters.

use crate::epub_reader::{html_paragraphs, Chapter, EpubBook};
use std::path::Path;

/// Paragraphs grouped into one "page".
const PARAGRAPHS_PER_PAGE: usize = 24;

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, String> {
    let book = mobi::Mobi::from_path(path.as_ref()).map_err(|error| error.to_string())?;

    let title = {
        let title = book.title();
        if title.trim().is_empty() {
            "Untitled".to_string()
        } else {
            title
        }
    };
    let author = book
        .author()
        .filter(|author| !author.trim().is_empty())
        .unwrap_or_else(|| "Unknown".to_string());
    let publisher = book.publisher().unwrap_or_default();

    let html = book.content_as_string_lossy();
    let paragraphs = html_paragraphs(&html);
    let chapters = paragraphs
        .chunks(PARAGRAPHS_PER_PAGE)
        .map(|group| Chapter::text(String::new(), group.to_vec()))
        .filter(|chapter| !chapter.paragraphs.is_empty())
        .collect();

    Ok(EpubBook {
        title,
        author,
        language: String::new(),
        publisher,
        cover: None,
        chapters,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::epub_reader::tests::texts;

    #[test]
    fn mobi_html_is_flattened_into_pages() {
        // The crate's HTML output is what `html_paragraphs` receives; exercise
        // that path directly since building a real MOBI in a test is heavy.
        let html = "<html><body><h1>Chapter</h1><p>One.</p><p>Two.</p></body></html>";
        let paragraphs = html_paragraphs(html);
        assert_eq!(texts(&paragraphs), vec!["One.", "Two."]);
    }

    #[test]
    fn a_missing_file_reports_an_error() {
        assert!(open("/does/not/exist.mobi").is_err());
    }
}
