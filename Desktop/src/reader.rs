use crate::book::BookEntry;
use crate::epub_reader::{self, Chapter, EpubBook, EpubError};
use crate::format::{self, BookFormat, DetectionSource};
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
    /// The format the file actually turned out to be, which may differ from
    /// the extension the library recorded.
    pub format: BookFormat,
    /// How that format was decided.
    pub detected_by: DetectionSource,
    /// The file the session was opened from. PDF pages are rendered from this
    /// path on demand rather than all at once.
    pub source_path: String,
    /// How far into the current chapter the reader sits, as a fraction of the
    /// chapter's scrollable height. The view reports it as the reader scrolls
    /// and uses it to reopen on the same spot.
    pub chapter_offset: f32,
}

impl ReaderSession {
    /// Open a library entry, resuming at the last recorded chapter.
    ///
    /// The file's bytes decide which parser runs, not the extension it was
    /// imported under: a renamed PDF opens as a PDF instead of failing as an
    /// EPUB, and a book with no extension at all still opens.
    pub fn open(entry: &BookEntry) -> Result<Self, ReaderError> {
        let path = std::path::Path::new(&entry.file_path);
        let detected = format::detect_file(path).unwrap_or_else(|_| {
            // The file could not be read at all; fall back to the extension so
            // the error message names the format the user expects.
            let format = BookFormat::from_extension(&entry.format)
                .unwrap_or(BookFormat::Txt);
            format::Detected {
                format,
                source: DetectionSource::Extension,
            }
        });

        if !detected.format.is_readable() {
            return Err(ReaderError::Unsupported(detected.format.label().to_string()));
        }

        let mut book = match detected.format {
            BookFormat::Epub => epub_reader::open(&entry.file_path)?,
            BookFormat::Pdf => crate::pdf_reader::open(&entry.file_path)?,
            BookFormat::Mobi | BookFormat::Azw3 => {
                crate::mobi_reader::open(&entry.file_path).map_err(ReaderError::Mobi)?
            }
            BookFormat::Fb2 => crate::fb2_reader::open(&entry.file_path).map_err(ReaderError::Parse)?,
            BookFormat::Txt => crate::txt_reader::open(&entry.file_path).map_err(ReaderError::Parse)?,
            BookFormat::Djvu => {
                return Err(ReaderError::Unsupported(BookFormat::Djvu.label().to_string()))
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
        let mut session = Self::from_book(entry.id, book, entry.current_page);
        // Resume on the exact spot left inside that chapter, not its first line.
        session.set_chapter_offset(entry.chapter_offset);
        session.format = detected.format;
        session.detected_by = detected.source;
        session.source_path = entry.file_path.clone();

        // PDFium can read the page count instantly, but rasterising pages is
        // slow. Render only the page the reader is about to show; the rest are
        // rendered on navigation. If that fails, fall back to extracted text.
        if session.format == BookFormat::Pdf && session.ensure_current_page_image().is_err() {
            let fallback = crate::pdf_reader::open_text(path)?;
            session = Self::from_book(entry.id, fallback, entry.current_page);
            session.format = BookFormat::Pdf;
            session.detected_by = detected.source;
            session.source_path = entry.file_path.clone();
        }

        Ok(session)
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
            format: BookFormat::Epub,
            detected_by: DetectionSource::Extension,
            source_path: String::new(),
            chapter_offset: 0.0,
        }
    }

    /// Render the current page for formats that are rasterised lazily (PDF).
    ///
    /// Only one page image is kept in memory at a time, so a long PDF cannot
    /// grow the reader without bound.
    pub fn ensure_current_page_image(&mut self) -> Result<(), ReaderError> {
        if self.format != BookFormat::Pdf {
            return Ok(());
        }
        let index = self.chapter;
        if self.book.chapters.get(index).map_or(true, |chapter| chapter.image.is_some()) {
            return Ok(());
        }
        let image = crate::pdf_reader::render_page(
            std::path::Path::new(&self.source_path),
            index,
        )?;
        for chapter in &mut self.book.chapters {
            chapter.image = None;
        }
        if let Some(chapter) = self.book.chapters.get_mut(index) {
            chapter.image = Some(image);
        }
        Ok(())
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
            // A new chapter starts at its first line; the old position belonged
            // to the chapter we just left.
            self.chapter_offset = 0.0;
            true
        }
    }

    /// Record how far into the current chapter the reader has scrolled.
    pub fn set_chapter_offset(&mut self, offset: f32) {
        self.chapter_offset = if offset.is_nan() {
            0.0
        } else {
            offset.clamp(0.0, 1.0)
        };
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
    use crate::epub_reader::Paragraph;

    fn book_with(chapters: usize) -> EpubBook {
        EpubBook {
            title: "A Book".into(),
            author: "A Writer".into(),
            language: "en".into(),
            publisher: String::new(),
            cover: None::<CoverImage>,
            chapters: (0..chapters)
                .map(|i| Chapter::text(format!("Chapter {}", i + 1), vec![Paragraph::new(format!("Body {}", i + 1))]))
                .collect(),
        }
    }

    #[test]
    fn a_new_chapter_starts_at_its_first_line() {
        let mut session = ReaderSession::from_book(Uuid::new_v4(), book_with(4), 0);
        assert_eq!(session.chapter_offset, 0.0);
        session.set_chapter_offset(0.8);
        assert!((session.chapter_offset - 0.8).abs() < 1e-6);
        // Moving on discards the old chapter's position.
        assert!(session.go_to(2));
        assert_eq!(session.chapter_offset, 0.0);
        // Asking for the chapter already open changes nothing either.
        session.set_chapter_offset(0.5);
        assert!(!session.go_to(2));
        assert!((session.chapter_offset - 0.5).abs() < 1e-6);
        // Out-of-range offsets are clamped.
        session.set_chapter_offset(5.0);
        assert_eq!(session.chapter_offset, 1.0);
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
            .any(|line| line.text.contains("Hello world paragraph one.")));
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
            .map(|paragraph| paragraph.text.clone())
            .collect::<Vec<_>>()
            .join(" ");
        // PDFs render to page images (true layout); the text fallback is only
        // used when PDFium is unavailable. Either is a valid open.
        let has_page_image = session
            .book
            .chapters
            .iter()
            .any(|chapter| chapter.image.is_some());
        assert!(all.contains("Hello PDF") || has_page_image);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_real_epub_reopens_where_it_was_left() {
        use crate::epub_reader::tests::write_test_epub;

        let path = std::env::temp_dir().join("estante_resume_offset.epub");
        write_test_epub(&path);
        let mut entry = BookEntry::new(
            "Resumed",
            "Someone",
            "EPUB",
            path.to_string_lossy().to_string(),
        );
        assert_eq!(ReaderSession::open(&entry).unwrap().chapter_offset, 0.0);

        entry.set_chapter_offset(0.35);
        let resumed = ReaderSession::open(&entry).expect("open generated epub");
        assert!((resumed.chapter_offset - 0.35).abs() < 1e-6);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn missing_file_reports_an_open_error() {
        let entry = BookEntry::new("Gone", "Someone", "EPUB", "/does/not/exist.epub");
        let error = ReaderSession::open(&entry).unwrap_err();
        assert!(matches!(error, ReaderError::Epub(_)));
        assert!(error.to_string().starts_with("Could not open this EPUB"));
    }

    #[test]
    fn a_mislabelled_epub_opens_as_the_pdf_it_really_is() {
        use crate::pdf_reader::write_test_pdf;

        let path = std::env::temp_dir().join("estante_mislabelled.epub");
        write_test_pdf(&path);
        // The library recorded it as an EPUB because that was its extension.
        let entry = BookEntry::new(
            "Mislabelled",
            "Someone",
            "EPUB",
            path.to_string_lossy().to_string(),
        );
        let session = ReaderSession::open(&entry).expect("open despite the wrong extension");
        assert_eq!(session.format, crate::format::BookFormat::Pdf);
        assert_eq!(session.detected_by, crate::format::DetectionSource::Magic);
        assert!(!session.is_empty());
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_utf16_text_file_opens_without_losing_characters() {
        let original = "Глава первая\n\nПривет, мир.";
        let mut bytes = vec![0xFF, 0xFE];
        for unit in original.encode_utf16() {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let path = std::env::temp_dir().join("estante_reader_utf16.txt");
        std::fs::write(&path, &bytes).unwrap();
        let entry = BookEntry::new("UTF-16", "Someone", "TXT", path.to_string_lossy().to_string());
        let session = ReaderSession::open(&entry).expect("open utf-16 text");
        let all: String = session
            .book
            .chapters
            .iter()
            .map(|chapter| chapter.plain_text())
            .collect::<Vec<_>>()
            .join("\n");
        assert!(all.contains("Привет, мир."), "text was: {all:?}");
        assert!(!all.contains('\u{FFFD}'));
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_djvu_is_rejected_with_its_real_format_named() {
        let path = std::env::temp_dir().join("estante_reader_test.djvu");
        std::fs::write(&path, b"AT&TFORM\0\0\0\0DJVU").unwrap();
        let entry = BookEntry::new("Scanned", "Someone", "DJVU", path.to_string_lossy().to_string());
        let error = ReaderSession::open(&entry).unwrap_err();
        assert!(matches!(error, ReaderError::Unsupported(_)));
        assert!(error.to_string().contains("DJVU"));
        let _ = std::fs::remove_file(&path);
    }
}
