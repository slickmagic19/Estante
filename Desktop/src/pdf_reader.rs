//! Minimal PDF support built on `pdf-extract`.
//!
//! A PDF is flattened into the same `EpubBook`/`Chapter` shape the reader
//! already renders, so the rest of the app does not need to know the format.
//! Each PDF page (form-feed separated) becomes a chapter; when the extractor
//! does not emit page breaks the text is chunked into page-sized groups.

use crate::epub_reader::{Chapter, EpubBook};
use std::path::Path;

#[derive(Debug, thiserror::Error)]
pub enum PdfError {
    #[error("pdf parse error: {0}")]
    Parse(String),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
}

/// Paragraphs grouped into one "page" when the PDF has no page markers.
const PARAGRAPHS_PER_PAGE: usize = 24;

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, PdfError> {
    let path = path.as_ref();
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
                .collect(),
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

        let book = open(&path).expect("parse generated pdf");
        assert!(!book.chapters.is_empty(), "pdf has at least one page");
        let all: String = book
            .chapters
            .iter()
            .flat_map(|chapter| chapter.paragraphs.iter())
            .cloned()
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
}