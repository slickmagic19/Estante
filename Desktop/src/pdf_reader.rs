//! PDF support.
//!
//! Pages are rendered to images with PDFium (via `pdfium-bundled`, the same
//! engine Chromium uses) so the reader shows the real page layout — spacing,
//! titles, hyphenation and all — instead of re-flowed text. If PDFium cannot be
//! loaded (for example the runtime library is unavailable and cannot be
//! downloaded), the PDF is flattened to text with `pdf-extract` as a fallback.

use crate::epub_reader::{Chapter, CoverImage, EpubBook};
use std::path::Path;

/// Paragraphs grouped into one "page" when the PDF has no page markers.
const PARAGRAPHS_PER_PAGE: usize = 24;

/// Rendered page width in pixels: wide enough for crisp text, small enough to
/// keep memory reasonable on large books.
const RENDER_WIDTH: i32 = 1000;

#[derive(Debug, thiserror::Error)]
pub enum PdfError {
    #[error("pdf parse error: {0}")]
    Parse(String),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
}

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, PdfError> {
    let path = path.as_ref();
    // Prefer PDFium so the reader shows the real page layout. Pages are rendered
    // lazily by `render_page`; rendering all of them up front takes minutes on a
    // long book. Fall back to text extraction if PDFium is not available.
    match open_lazy(path) {
        Ok(book) => Ok(book),
        Err(_) => open_text(path),
    }
}

/// Count the pages and build one (not-yet-rendered) chapter per page. This is
/// cheap: it opens the document but rasterises nothing.
fn open_lazy(path: &Path) -> Result<EpubBook, PdfError> {
    let pdfium = pdfium_auto::bind_pdfium_silent()
        .map_err(|error| PdfError::Parse(format!("pdfium unavailable: {error}")))?;
    let document = pdfium
        .load_pdf_from_file(path, None)
        .map_err(|error| PdfError::Parse(error.to_string()))?;
    let page_count = document.pages().len() as usize;

    if page_count == 0 {
        return Err(PdfError::Parse("pdf has no pages".into()));
    }

    let chapters = (0..page_count)
        .map(|_| Chapter {
            title: String::new(),
            paragraphs: Vec::new(),
            image: None,
            images: Vec::new(),
        })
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

/// Render a single page to a PNG image with PDFium.
pub fn render_page(path: &Path, page_index: usize) -> Result<CoverImage, PdfError> {
    use pdfium_render::prelude::*;

    let index = u16::try_from(page_index)
        .map_err(|_| PdfError::Parse("page index out of range".into()))?;
    let pdfium = pdfium_auto::bind_pdfium_silent()
        .map_err(|error| PdfError::Parse(format!("pdfium unavailable: {error}")))?;
    let document = pdfium
        .load_pdf_from_file(path, None)
        .map_err(|error| PdfError::Parse(error.to_string()))?;
    let page = document
        .pages()
        .get(index)
        .map_err(|error| PdfError::Parse(error.to_string()))?;
    let dynamic = page
        .render_with_config(&PdfRenderConfig::new().set_target_width(RENDER_WIDTH))
        .map_err(|error| PdfError::Parse(error.to_string()))?
        .as_image();
    let mut cursor = std::io::Cursor::new(Vec::new());
    dynamic
        .write_to(&mut cursor, image::ImageFormat::Png)
        .map_err(|error| PdfError::Parse(error.to_string()))?;

    Ok(CoverImage {
        bytes: cursor.into_inner(),
        mime: "image/png".to_string(),
    })
}

/// Flatten the PDF to text with `pdf-extract` (fallback path).
pub(crate) fn open_text(path: &Path) -> Result<EpubBook, PdfError> {
    let text = pdf_extract::extract_text(path).map_err(|error| PdfError::Parse(error.to_string()))?;

    let pages: Vec<String> = if text.contains('\x0c') {
        text.split('\x0c')
            .map(|page| page.trim().to_string())
            .filter(|page| !page.is_empty())
            .collect()
    } else {
        chunk_paragraphs(&text)
    };

    let chapters = pages
        .into_iter()
        .map(|page| Chapter {
            title: String::new(),
            paragraphs: page
                .lines()
                .map(|line| line.trim().to_string())
                .filter(|line| !line.is_empty())
                .map(crate::epub_reader::Paragraph::new)
                .collect(),
            image: None,
            images: Vec::new(),
        })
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

fn chunk_paragraphs(text: &str) -> Vec<String> {
    let paragraphs: Vec<&str> = text
        .lines()
        .map(|line| line.trim())
        .filter(|line| !line.is_empty())
        .collect();
    if paragraphs.is_empty() {
        return Vec::new();
    }
    paragraphs
        .chunks(PARAGRAPHS_PER_PAGE)
        .map(|chunk| chunk.join("\n"))
        .collect()
}

fn file_stem(path: &Path) -> String {
    path.file_stem()
        .map(|stem| stem.to_string_lossy().to_string())
        .filter(|stem| !stem.trim().is_empty())
        .unwrap_or_else(|| "Untitled".to_string())
}

#[cfg(test)]
pub(crate) fn write_test_pdf(path: &Path) {
    let content = "BT /F1 24 Tf 72 700 Td (Hello PDF paragraph one.) Tj ET";
    let objects = vec![
        "<</Type/Catalog/Pages 2 0 R>>".to_string(),
        "<</Type/Pages/Kids[3 0 R]/Count 1>>".to_string(),
        "<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>".to_string(),
        format!("<</Length {}>>stream\n{}\nendstream", content.len(), content),
        "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>".to_string(),
    ];

    let mut pdf = String::from("%PDF-1.4\n");
    let mut offsets = Vec::new();
    for (index, object) in objects.iter().enumerate() {
        offsets.push(pdf.len());
        pdf.push_str(&format!("{} 0 obj\n{}\nendobj\n", index + 1, object));
    }
    let xref_start = pdf.len();
    pdf.push_str(&format!("xref\n0 {}\n", objects.len() + 1));
    pdf.push_str("0000000000 65535 f \n");
    for offset in &offsets {
        pdf.push_str(&format!("{:010} 00000 n \n", offset));
    }
    pdf.push_str(&format!(
        "trailer\n<</Size {}/Root 1 0 R>>\nstartxref\n{}\n%%EOF",
        objects.len() + 1,
        xref_start
    ));
    std::fs::write(path, pdf).unwrap();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_text_from_a_pdf() {
        let path = std::env::temp_dir().join("estante_pdf_reader_test.pdf");
        write_test_pdf(&path);

        let book = open_text(&path).expect("parse generated pdf");
        assert!(!book.chapters.is_empty(), "pdf has at least one page");
        let all: String = book
            .chapters
            .iter()
            .flat_map(|chapter| chapter.paragraphs.iter())
            .map(|paragraph| paragraph.text.clone())
            .collect::<Vec<_>>()
            .join(" ");
        assert!(all.contains("Hello PDF"), "extracted text was: {all:?}");

        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn missing_pdf_reports_an_error() {
        let error = open("/does/not/exist.pdf").unwrap_err();
        assert!(
            matches!(error, PdfError::Io(_) | PdfError::Parse(_)),
            "unexpected error: {error:?}"
        );
    }

    #[test]
    fn opening_a_pdf_is_lazy_and_renders_one_page_at_a_time() {
        if !pdfium_auto::is_pdfium_cached() && std::env::var("ESTANTE_FORCE_PDFIUM").is_err() {
            // Avoid triggering a large runtime download during tests.
            return;
        }
        let path = std::env::temp_dir().join("estante_pdf_render_test.pdf");
        write_test_pdf(&path);

        let book = open(&path).expect("open generated pdf");
        assert!(!book.chapters.is_empty());
        assert!(
            book.chapters.iter().all(|chapter| chapter.image.is_none()),
            "opening must not rasterise every page"
        );

        let image = render_page(&path, 0).expect("render first page");
        assert_eq!(image.mime, "image/png");
        assert!(!image.bytes.is_empty());

        let _ = std::fs::remove_file(&path);
    }
}