use crate::book::BookEntry;
use crate::epub_reader::{self, Chapter, EpubBook, EpubError};
use uuid::Uuid;

#[derive(Debug, thiserror::Error)]
pub enum ReaderError {
    #[error("Estante can’t read this file format (this is a {0} file).")]
    Unsupported(String),
    #[error("Could not open this EPUB: {0}")]
    Epub(#[from] EpubError),
    #[error("Could not open this PDF: {0}")]
    Pdf(#[from] crate::pdf_reader::PdfError),
    #[error("Could not open this MOBI: {0}")]
    Mobi(String),
    #[error("Could not open this file: {0}")]
    Parse(String),
}

/// File name (without extension) of a library entry, used to recognise parsers
/// that fall back to the stored file name as a title.
fn file_stem(path: &str) -> String {
    std::path::Path::new(path)
        .file_stem()
        .map(|stem| stem.to_string_lossy().to_string())
        .unwrap_or_default()
}

/// A book that is currently open in the reader, plus the current chapter.
#[derive(Debug, Clone)]
pub struct ReaderSession {
    pub book_id: Uuid,
    pub book: EpubBook,
    pub chapter: usize,
}

impl ReaderSession {
    /// Open a library entry, resuming at the last recorded chapter.
    pub fn open(entry: &BookEntry) -> Result<Self, ReaderError> {
        let format = entry.format.trim().to_lowercase();
        let mut book = match format.as_str() {
            "epub" => epub_reader::open(&entry.file_path)?,
            "pdf" => crate::pdf_reader::open(&entry.file_path)?,
            "mobi" | "azw" | "azw3" | "prc" => {
                crate::mobi_reader::open(&entry.file_path).map_err(ReaderError::Mobi)?
            }
            "fb2" => crate::fb2_reader::open(&entry.file_path).map_err(ReaderError::Parse)?,
            "txt" | "text" => crate::txt_reader::open(&entry.file_path).map_err(ReaderError::Parse)?,
            _ => {
                let shown = if entry.format.trim().is_empty() {
                    "unknown".to_string()
                } else {
                    entry.format.clone()
                };
                return Err(ReaderError::Unsupported(shown));
            }
        };
        // PDFs carry no metadata, so their parser falls back to the stored file
        // name (a UUID for imported books) and "Unknown". Show the library's
        // title and author instead.
        if book.title.trim().is_empty()
            || book.title == "Untitled"
            || book.title == file_stem(&entry.file_path)
        {
            if !entry.title.trim().is_empty() {
                book.title = entry.title.clone();
            }
        }
        if book.author.trim().is_empty() || book.author == "Unknown" {
            if !entry.author.trim().is_empty() {
                book.author = entry.author.clone();
            }
        }
        Ok(Self::from_book(entry.id, book, entry.current_page))
    }

    /// Build a session from an already-parsed book.
    pub fn from_book(book_id: Uuid, book: EpubBook, start_chapter: usize) -> Self {
        let total = book.chapters.len();
        let chapter = if total == 0 {
            0
        } else {
            start_chapter.min(total - 1)
        };
        Self {
            book_id,
            book,
            chapter,
        }
    }

    pub fn total(&self) -> usize {
        self.book.chapters.len()
    }

    pub fn current(&self) -> Option<&Chapter> {
        self.book.chapters.get(self.chapter)
    }

    pub fn is_empty(&self) -> bool {
        self.book.chapters.is_empty()
    }

    /// Progress through the book, based on the chapter being read.
    pub fn progress(&self) -> f32 {
        let total = self.total();
        if total == 0 {
            0.0
        } else {
            ((self.chapter + 1) as f32 / total as f32).clamp(0.0, 1.0)
        }
    }

    pub fn progress_percent(&self) -> u32 {
        (self.progress() * 100.0).round() as u32
    }

    pub fn can_go_prev(&self) -> bool {
        self.chapter > 0
    }

    pub fn can_go_next(&self) -> bool {
        !self.is_empty() && self.chapter + 1 < self.total()
    }

    /// Move to a chapter, clamped to the book. Returns whether it changed.
    pub fn go_to(&mut self, index: usize) -> bool {
        let total = self.total();
        if total == 0 {
            return false;
        }
        let next = index.min(total - 1);
        if next == self.chapter {
            false
        } else {
            self.chapter = next;
            true
        }
    }

    pub fn next(&mut self) -> bool {
        self.go_to(self.chapter.saturating_add(1))
    }

    pub fn prev(&mut self) -> bool {
        if self.chapter == 0 {
            false
        } else {
            self.go_to(self.chapter - 1)
        }
    }

    /// Chapter labels for the table of contents.
    pub fn toc(&self) -> Vec<String> {
        self.book
            .chapters
            .iter()
            .enumerate()
            .map(|(index, chapter)| {
                if chapter.title.trim().is_empty() {
                    format!("Chapter {}", index + 1)
                } else {
                    chapter.title.trim().to_string()
                }
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::epub_reader::CoverImage;

    fn book_with(chapters: usize) -> EpubBook {
        EpubBook {
            title: "A Book".into(),
            author: "A Writer".into(),
            language: "en".into(),
            publisher: String::new(),
            cover: None::<CoverImage>,
            chapters: (0..chapters)
                .map(|i| Chapter {
                    title: format!("Chapter {}", i + 1),
                    paragraphs: vec![format!("Body {}", i + 1)],
                })
                .collect(),
        }
    }

    #[test]
    fn resumes_and_clamps_start_chapter() {
        let id = Uuid::new_v4();
        let session = ReaderSession::from_book(id, book_with(4), 2);
        assert_eq!(session.chapter, 2);
        assert_eq!(session.progress_percent(), 75);

        let clamped = ReaderSession::from_book(id, book_with(4), 99);
        assert_eq!(clamped.chapter, 3);
        assert_eq!(clamped.progress(), 1.0);

        let empty = ReaderSession::from_book(id, book_with(0), 5);
        assert_eq!(empty.chapter, 0);
        assert!(empty.is_empty());
        assert_eq!(empty.progress(), 0.0);
        assert!(!empty.can_go_next());
    }

    #[test]
    fn navigation_stops_at_the_edges() {
        let mut session = ReaderSession::from_book(Uuid::new_v4(), book_with(3), 0);
        assert!(!session.can_go_prev());
        assert!(!session.prev());
        assert!(session.next());
        assert_eq!(session.chapter, 1);
        assert!(session.next());
        assert_eq!(session.chapter, 2);
        assert!(!session.can_go_next());
        assert!(!session.next());
        assert!(session.prev());
        assert_eq!(session.chapter, 1);
        assert!(!session.go_to(1));
        assert!(session.go_to(99));
        assert_eq!(session.chapter, 2);
    }

    #[test]
    fn toc_falls_back_to_numbered_chapters() {
        let mut book = book_with(2);
        book.chapters[1].title = "   ".into();
        let session = ReaderSession::from_book(Uuid::new_v4(), book, 0);
        assert_eq!(session.toc(), vec!["Chapter 1", "Chapter 2"]);
    }

    #[test]
    fn opens_a_real_epub_and_exposes_readable_text() {
        use crate::epub_reader::tests::write_test_epub;

        let path = std::env::temp_dir().join("estante_reader_session_test.epub");
        write_test_epub(&path);
        let entry = BookEntry::new(
            "ignored",
            "ignored",
            "EPUB",
            path.to_string_lossy().to_string(),
        );
        let session = ReaderSession::open(&entry).expect("open generated epub");
        assert_eq!(session.total(), 1);
        let chapter = session.current().expect("chapter");
        assert_eq!(chapter.title, "First Chapter");
        assert!(chapter
            .paragraphs
            .iter()
            .any(|line| line.contains("Hello world paragraph one.")));
        assert_eq!(session.progress_percent(), 100);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn non_supported_format_is_rejected_before_touching_the_filesystem() {
        let entry = BookEntry::new("Image", "Someone", "DJVU", "/does/not/exist.djvu");
        let error = ReaderSession::open(&entry).unwrap_err();
        assert!(matches!(error, ReaderError::Unsupported(_)));
        assert!(error.to_string().contains("DJVU"));
    }

    #[test]
    fn pdf_books_open_in_the_reader() {
        use crate::pdf_reader::write_test_pdf;

        let path = std::env::temp_dir().join("estante_reader_session_test.pdf");
        write_test_pdf(&path);
        let entry = BookEntry::new(
            "A Real PDF Title",
            "A Real Author",
            "PDF",
            path.to_string_lossy().to_string(),
        );
        let session = ReaderSession::open(&entry).expect("open generated pdf");
        assert!(!session.is_empty());
        assert_eq!(session.book.title, "A Real PDF Title");
        assert_eq!(session.book.author, "A Real Author");
        let all: String = session
            .book
            .chapters
            .iter()
            .flat_map(|chapter| chapter.paragraphs.iter())
            .cloned()
            .collect::<Vec<_>>()
            .join(" ");
        assert!(all.contains("Hello PDF"));
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn missing_file_reports_an_open_error() {
        let entry = BookEntry::new("Gone", "Someone", "EPUB", "/does/not/exist.epub");
        let error = ReaderSession::open(&entry).unwrap_err();
        assert!(matches!(error, ReaderError::Epub(_)));
        assert!(error.to_string().starts_with("Could not open this EPUB"));
    }
}
