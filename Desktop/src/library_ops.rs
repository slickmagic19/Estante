use crate::book::BookEntry;
use crate::config::base_dir;
use crate::cover;
use crate::epub_reader::{self, EpubError};
use crate::format::{self, BookFormat};
use std::path::{Path, PathBuf};
use uuid::Uuid;

pub fn books_dir() -> PathBuf {
    let configured = crate::config::Config::load().storage_dir;
    let dir = if configured.trim().is_empty() {
        base_dir().join("books")
    } else {
        let path = PathBuf::from(&configured);
        if path.is_absolute() {
            path
        } else {
            base_dir().join(path)
        }
    };
    let _ = std::fs::create_dir_all(&dir);
    dir
}

/// File extensions Estante recognises as ebooks.
pub const EBOOK_EXTENSIONS: [&str; 10] = [
    "epub", "pdf", "mobi", "azw3", "azw", "prc", "fb2", "txt", "text", "djvu",
];

pub fn is_ebook_file(path: &Path) -> bool {
    path.extension()
        .map(|ext| BookFormat::from_extension(&ext.to_string_lossy()).is_some())
        .unwrap_or(false)
}

/// Import every ebook file directly inside `dir` (non-recursive). Returns the
/// imported entries and a list of per-file error messages.
pub fn import_dir(dir: &Path) -> (Vec<BookEntry>, Vec<String>) {
    let mut imported = Vec::new();
    let mut failures = Vec::new();
    if let Ok(entries) = std::fs::read_dir(dir) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_file() && is_ebook_file(&path) {
                match import_file(&path) {
                    Ok(entry) => imported.push(entry),
                    Err(error) => failures.push(format!("{}: {error}", path.display())),
                }
            }
        }
    }
    (imported, failures)
}

#[derive(Debug, thiserror::Error)]
pub enum ImportError {
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
    #[error("epub error: {0}")]
    Epub(#[from] EpubError),
}

/// Copy a book file into the managed library and build a `BookEntry` for it.
/// The file's bytes decide its format, so a renamed or extensionless book is
/// recorded as what it actually is. EPUB files are parsed for metadata and a
/// cover; other formats fall back to the file name.
pub fn import_file(src: &Path) -> Result<BookEntry, ImportError> {
    let detected = format::detect_file(src).map_err(ImportError::Io)?;
    let format = detected.format;
    let ext = format.extension().to_string();
    let id = Uuid::new_v4();
    let dest = books_dir().join(format!("{id}.{ext}"));
    std::fs::copy(src, &dest)?;

    let mut entry = BookEntry::new(
        file_stem(src),
        "Unknown",
        format.label(),
        dest.to_string_lossy().to_string(),
    );
    entry.id = id;

    if format == BookFormat::Epub {
        match epub_reader::open(&dest) {
            Ok(book) => {
                if !book.title.trim().is_empty() {
                    entry.title = book.title;
                }
                if !book.author.trim().is_empty() {
                    entry.author = book.author;
                }
                entry.page_count = book.chapters.len();
                if let Some(cov) = book.cover {
                    if let Some(path) = cover::save_cover(id, &cov.bytes) {
                        entry.cover_path = Some(path.to_string_lossy().to_string());
                    }
                }
            }
            Err(_) => {
                // Keep the file-name fallback metadata if parsing fails.
            }
        }
    }

    Ok(entry)
}

fn file_stem(path: &Path) -> String {
    path.file_stem()
        .map(|s| s.to_string_lossy().to_string())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "Untitled".to_string())
}

/// Import a freshly downloaded file using metadata we already know from the
/// source (title/author/format), so downloads keep their real names instead of
/// falling back to the temp file name. EPUBs are still parsed for a cover and
/// page count.
pub fn import_downloaded(
    src: &Path,
    title: &str,
    author: &str,
    format: &str,
) -> Result<BookEntry, ImportError> {
    // The bytes decide the real format; the source's own label is only a
    // fallback for files whose signature we cannot read.
    let detected = format::detect_file(src).map_err(ImportError::Io)?;
    let resolved = if detected.source == crate::format::DetectionSource::Fallback {
        BookFormat::from_extension(format).unwrap_or(detected.format)
    } else {
        detected.format
    };
    let ext = resolved.extension().to_string();
    let id = Uuid::new_v4();
    let dest = books_dir().join(format!("{id}.{ext}"));
    std::fs::copy(src, &dest)?;

    let display_format = if format.trim().is_empty() {
        resolved.label().to_string()
    } else {
        format.trim().to_uppercase()
    };
    let entry_title = if title.trim().is_empty() { file_stem(src) } else { title.to_string() };
    let entry_author = if author.trim().is_empty() { "Unknown".to_string() } else { author.to_string() };

    let mut entry = BookEntry::new(
        entry_title,
        entry_author,
        display_format,
        dest.to_string_lossy().to_string(),
    );
    entry.id = id;

    if resolved == BookFormat::Epub {
        if let Ok(book) = epub_reader::open(&dest) {
            if !book.title.trim().is_empty() {
                entry.title = book.title;
            }
            if !book.author.trim().is_empty() {
                entry.author = book.author;
            }
            entry.page_count = book.chapters.len();
            if let Some(cov) = book.cover {
                if let Some(path) = cover::save_cover(id, &cov.bytes) {
                    entry.cover_path = Some(path.to_string_lossy().to_string());
                }
            }
        }
    }

    Ok(entry)
}



#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn imports_text_file() {
        let src = std::env::temp_dir().join("estante_import_test.txt");
        std::fs::write(&src, b"hello").unwrap();
        let entry = import_file(&src).expect("import");
        assert_eq!(entry.title, "estante_import_test");
        assert_eq!(entry.format, "TXT");
        assert!(std::path::Path::new(&entry.file_path).exists());
        let _ = std::fs::remove_file(&entry.file_path);
        let _ = std::fs::remove_file(&src);
    }

    #[test]
    fn import_downloaded_keeps_source_metadata() {
        let src = std::env::temp_dir().join("estante_download_test.pdf");
        std::fs::write(&src, b"%PDF-1.4 test").unwrap();
        let entry = import_downloaded(&src, "A Real Title", "A Real Author", "PDF").expect("import");
        assert_eq!(entry.title, "A Real Title");
        assert_eq!(entry.author, "A Real Author");
        assert_eq!(entry.format, "PDF");
        assert!(std::path::Path::new(&entry.file_path).exists());
        assert!(entry.file_path.to_lowercase().ends_with(".pdf"));
        let _ = std::fs::remove_file(&entry.file_path);
        let _ = std::fs::remove_file(&src);
    }

    #[test]
    fn ebook_extensions_are_recognised() {
        assert!(is_ebook_file(std::path::Path::new("a.epub")));
        assert!(is_ebook_file(std::path::Path::new("a.PDF")));
        assert!(is_ebook_file(std::path::Path::new("a.mobi")));
        assert!(is_ebook_file(std::path::Path::new("a.fb2")));
        assert!(is_ebook_file(std::path::Path::new("a.txt")));
        assert!(!is_ebook_file(std::path::Path::new("a.zip")));
        assert!(!is_ebook_file(std::path::Path::new("noext")));
    }

    #[test]
    fn a_renamed_pdf_is_imported_as_a_pdf_not_an_epub() {
        // Mirror sites serve PDFs under an .epub name; the bytes decide.
        let src = std::env::temp_dir().join("estante_renamed_test.epub");
        std::fs::write(&src, b"%PDF-1.4\nnot really an epub").unwrap();
        let entry = import_file(&src).expect("import");
        assert_eq!(entry.format, "PDF");
        assert!(entry.file_path.to_lowercase().ends_with(".pdf"));
        let _ = std::fs::remove_file(&entry.file_path);
        let _ = std::fs::remove_file(&src);
    }

    #[test]
    fn an_extensionless_book_is_imported_as_what_it_is() {
        let src = std::env::temp_dir().join("estante_noext_test");
        std::fs::write(&src, b"%PDF-1.7\nno extension here").unwrap();
        let entry = import_file(&src).expect("import");
        assert_eq!(entry.format, "PDF");
        let _ = std::fs::remove_file(&entry.file_path);
        let _ = std::fs::remove_file(&src);
    }

    #[test]
    fn import_dir_imports_ebook_files() {
        use std::collections::HashSet;

        let dir = std::env::temp_dir().join("estante_import_dir_test");
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("one.txt"), b"one").unwrap();
        std::fs::write(dir.join("two.pdf"), b"%PDF-1.4 two").unwrap();
        std::fs::write(dir.join("ignore.zip"), b"zip").unwrap();

        let managed = books_dir();
        let before: HashSet<PathBuf> = std::fs::read_dir(&managed)
            .map(|entries| {
                entries
                    .flatten()
                    .map(|e| e.path())
                    .filter(|p| p.is_file())
                    .collect()
            })
            .unwrap_or_default();

        let (entries, failures) = import_dir(&dir);
        assert_eq!(entries.len(), 2, "two ebook files imported");
        assert!(failures.is_empty());

        // Remove only the files this test created, never the user's library.
        if let Ok(entries) = std::fs::read_dir(&managed) {
            for entry in entries.flatten() {
                let path = entry.path();
                if path.is_file() && !before.contains(&path) {
                    let _ = std::fs::remove_file(&path);
                }
            }
        }
        let _ = std::fs::remove_dir_all(&dir);
    }
}