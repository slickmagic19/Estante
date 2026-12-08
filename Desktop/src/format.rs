//! Working out what a book file actually is.
//!
//! A file's extension is a claim, not a fact. Downloads get renamed, mirror
//! sites serve `.epub` files that are really PDFs, and plenty of books arrive
//! with no extension at all. Opening by extension alone rejects readable books
//! and, worse, hands a file to the wrong parser. This module inspects the bytes
//! and decides, falling back to the extension only when the bytes are
//! inconclusive.

use std::path::Path;

/// The document formats Estante can open.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum BookFormat {
    Epub,
    Pdf,
    Mobi,
    Azw3,
    Fb2,
    Txt,
    Djvu,
}

impl BookFormat {
    /// The canonical lower-case extension for this format.
    pub fn extension(self) -> &'static str {
        match self {
            BookFormat::Epub => "epub",
            BookFormat::Pdf => "pdf",
            BookFormat::Mobi => "mobi",
            BookFormat::Azw3 => "azw3",
            BookFormat::Fb2 => "fb2",
            BookFormat::Txt => "txt",
            BookFormat::Djvu => "djvu",
        }
    }

    /// Human-facing name used in messages and the library.
    pub fn label(self) -> &'static str {
        match self {
            BookFormat::Epub => "EPUB",
            BookFormat::Pdf => "PDF",
            BookFormat::Mobi => "MOBI",
            BookFormat::Azw3 => "AZW3",
            BookFormat::Fb2 => "FB2",
            BookFormat::Txt => "TXT",
            BookFormat::Djvu => "DJVU",
        }
    }

    /// Whether the reader has a parser for this format.
    pub fn is_readable(self) -> bool {
        !matches!(self, BookFormat::Djvu)
    }

    /// Map a file extension onto a format. Case-insensitive.
    pub fn from_extension(ext: &str) -> Option<Self> {
        match ext.trim().trim_start_matches('.').to_lowercase().as_str() {
            "epub" => Some(BookFormat::Epub),
            "pdf" => Some(BookFormat::Pdf),
            "mobi" | "prc" | "palmbook" => Some(BookFormat::Mobi),
            "azw3" | "azw" => Some(BookFormat::Azw3),
            "fb2" | "fb2.zip" => Some(BookFormat::Fb2),
            "txt" | "text" | "md" | "markdown" | "rst" => Some(BookFormat::Txt),
            "djvu" | "djv" => Some(BookFormat::Djvu),
            _ => None,
        }
    }
}

/// How a format was decided, so the caller can explain itself.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DetectionSource {
    /// The bytes matched a known signature.
    Magic,
    /// The bytes were inconclusive; the extension decided.
    Extension,
    /// Nothing matched; the file is treated as plain text.
    Fallback,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Detected {
    pub format: BookFormat,
    pub source: DetectionSource,
}

/// Identify a book from its bytes, using `path`'s extension only as a tiebreak.
///
/// The byte signatures are checked first because they cannot lie about the
/// container format. ZIP-based formats are separated by looking inside the
/// archive for the `mimetype` entry that EPUB requires, which distinguishes a
/// real EPUB from any other zip (including an FB2 in a zip, which is common).
pub fn detect(path: impl AsRef<Path>, bytes: &[u8]) -> Detected {
    let path = path.as_ref();

    if let Some(format) = sniff_magic(bytes) {
        return Detected {
            format,
            source: DetectionSource::Magic,
        };
    }

    // ZIP without an EPUB mimetype: could be an FB2 archive, or a plain zip of
    // text. Trust the extension if it names a format we can read.
    if let Some(format) = extension_format(path) {
        return Detected {
            format,
            source: DetectionSource::Extension,
        };
    }

    // No usable extension. Text is the safe reading of last resort: it opens
    // and shows the reader something, and the parser never writes anything.
    Detected {
        format: BookFormat::Txt,
        source: DetectionSource::Fallback,
    }
}

/// Identify a book from a file on disk.
pub fn detect_file(path: impl AsRef<Path>) -> std::io::Result<Detected> {
    let path = path.as_ref();
    // A signature lives in the first few hundred bytes; reading the whole file
    // to identify it would be wasteful on a 200 MB PDF.
    let head = read_head(path, 4096)?;
    Ok(detect(path, &head))
}

fn read_head(path: &Path, limit: usize) -> std::io::Result<Vec<u8>> {
    use std::io::Read;
    let mut file = std::fs::File::open(path)?;
    let mut buffer = vec![0u8; limit];
    let mut filled = 0usize;
    loop {
        match file.read(&mut buffer[filled..]) {
            Ok(0) => break,
            Ok(n) => {
                filled += n;
                if filled == buffer.len() {
                    break;
                }
            }
            Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
            Err(error) => return Err(error),
        }
    }
    buffer.truncate(filled);
    Ok(buffer)
}

fn extension_format(path: &Path) -> Option<BookFormat> {
    let ext = path.extension()?.to_string_lossy().to_lowercase();
    BookFormat::from_extension(&ext)
}

/// Match the leading bytes against the signatures of the formats we read.
fn sniff_magic(bytes: &[u8]) -> Option<BookFormat> {
    if bytes.is_empty() {
        return None;
    }

    // PDF: "%PDF-" may be preceded by junk in some generators, but the header
    // must appear within the first kilobyte.
    let pdf_window = &bytes[..bytes.len().min(1024)];
    if pdf_window.windows(5).any(|window| window == b"%PDF-") {
        return Some(BookFormat::Pdf);
    }

    // DJVU: "AT&T" magic.
    if bytes.starts_with(b"AT&TFORM") {
        return Some(BookFormat::Djvu);
    }

    // PalmDOC / MOBI / AZW: the record header carries a type and creator.
    if bytes.len() >= 68 {
        let kind = &bytes[60..68];
        match kind {
            b"BOOKMOBI" => return Some(BookFormat::Mobi),
            b"TEXtREAd" => return Some(BookFormat::Mobi),
            // AZW3 (KF8) keeps the BOOKMOBI header but is a distinct container.
            // The extension separates the two when it is present.
            _ => {}
        }
    }

    // ZIP container: EPUB is a zip whose first entry is "mimetype" holding
    // "application/epub+zip". Check the local file header at the start.
    if bytes.starts_with(b"PK\x03\x04") {
        if zip_is_epub(bytes) {
            return Some(BookFormat::Epub);
        }
        // An FB2 archive is a zip too; the extension decides.
        return None;
    }

    // FictionBook: an XML file whose root element is <FictionBook>.
    if let Some(format) = sniff_fb2(bytes) {
        return Some(format);
    }

    None
}

/// Confirm an EPUB by finding the `mimetype` entry that the spec requires to be
/// the first file in the archive, stored uncompressed.
fn zip_is_epub(bytes: &[u8]) -> bool {
    // The local file header is 30 bytes plus the name length plus the extra
    // field length; the mimetype entry must be first and stored.
    if bytes.len() < 30 {
        return false;
    }
    let name_len = u16::from_le_bytes([bytes[26], bytes[27]]) as usize;
    let extra_len = u16::from_le_bytes([bytes[28], bytes[29]]) as usize;
    let name_start: usize = 30;
    let name_end = name_start.saturating_add(name_len);
    if bytes.len() < name_end {
        return false;
    }
    let name = &bytes[name_start..name_end];
    if name != b"mimetype" {
        // Some writers put the mimetype elsewhere; fall back to scanning the
        // whole head for the media type string.
        return bytes
            .windows(20)
            .any(|window| window == b"application/epub+zip");
    }
    let data_start = name_end.saturating_add(extra_len);
    let data_end = data_start.saturating_add(20);
    if bytes.len() < data_end {
        return false;
    }
    &bytes[data_start..data_end] == b"application/epub+zip"
}

/// Detect an FB2 document, which is XML with a `<FictionBook>` root.
fn sniff_fb2(bytes: &[u8]) -> Option<BookFormat> {
    // The root element can sit behind an XML declaration, a BOM, or leading
    // whitespace, but never far into the file.
    let head = &bytes[..bytes.len().min(2048)];
    let text = String::from_utf8_lossy(head);
    let lowered = text.to_ascii_lowercase();
    if lowered.contains("<fictionbook") {
        return Some(BookFormat::Fb2);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pdf_signature_wins_over_a_wrong_extension() {
        let detected = detect("book.epub", b"%PDF-1.7\nrest of file");
        assert_eq!(detected.format, BookFormat::Pdf);
        assert_eq!(detected.source, DetectionSource::Magic);
    }

    #[test]
    fn a_pdf_header_behind_leading_junk_is_still_found() {
        let mut bytes = vec![0u8; 64];
        bytes.extend_from_slice(b"%PDF-1.4\n");
        assert_eq!(detect("x.bin", &bytes).format, BookFormat::Pdf);
    }

    #[test]
    fn mobi_signature_is_recognised() {
        let mut bytes = vec![0u8; 68];
        bytes[60..68].copy_from_slice(b"BOOKMOBI");
        assert_eq!(detect("book.epub", &bytes).format, BookFormat::Mobi);
    }

    #[test]
    fn djvu_signature_is_recognised() {
        assert_eq!(
            detect("book.djvu", b"AT&TFORM\0\0\0\0DJVU").format,
            BookFormat::Djvu
        );
    }

    #[test]
    fn fb2_is_recognised_behind_an_xml_declaration() {
        let bytes = br#"<?xml version="1.0" encoding="utf-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"></FictionBook>"#;
        assert_eq!(detect("book.txt", bytes).format, BookFormat::Fb2);
        assert_eq!(detect("book.txt", bytes).source, DetectionSource::Magic);
    }

    #[test]
    fn a_zip_without_an_epub_mimetype_is_not_called_an_epub() {
        // A bare zip local header with a different first entry.
        let mut bytes = b"PK\x03\x04".to_vec();
        bytes.resize(26, 0);
        bytes.extend_from_slice(&[5, 0]); // name length
        bytes.extend_from_slice(&[0, 0]); // extra length
        bytes.extend_from_slice(b"a.txt");
        let detected = detect("archive.zip", &bytes);
        assert_ne!(detected.format, BookFormat::Epub);
    }

    #[test]
    fn an_unknown_file_with_a_known_extension_uses_the_extension() {
        let detected = detect("book.fb2", b"not really xml");
        assert_eq!(detected.format, BookFormat::Fb2);
        assert_eq!(detected.source, DetectionSource::Extension);
    }

    #[test]
    fn an_unknown_file_with_no_extension_falls_back_to_text() {
        let detected = detect("README", b"just some words");
        assert_eq!(detected.format, BookFormat::Txt);
        assert_eq!(detected.source, DetectionSource::Fallback);
    }

    #[test]
    fn extensions_are_case_insensitive_and_tolerant() {
        assert_eq!(BookFormat::from_extension("EPUB"), Some(BookFormat::Epub));
        assert_eq!(BookFormat::from_extension(".Pdf"), Some(BookFormat::Pdf));
        assert_eq!(BookFormat::from_extension("azw"), Some(BookFormat::Azw3));
        assert_eq!(BookFormat::from_extension("prc"), Some(BookFormat::Mobi));
        assert_eq!(BookFormat::from_extension("nope"), None);
    }

    #[test]
    fn djvu_is_known_but_not_readable() {
        assert!(!BookFormat::Djvu.is_readable());
        assert!(BookFormat::Epub.is_readable());
    }

    #[test]
    fn detect_file_reads_from_disk() {
        let path = std::env::temp_dir().join("estante_detect_file_test.pdf");
        std::fs::write(&path, b"%PDF-1.4\nhello").unwrap();
        let detected = detect_file(&path).expect("detect");
        assert_eq!(detected.format, BookFormat::Pdf);
        let _ = std::fs::remove_file(&path);
    }
}
