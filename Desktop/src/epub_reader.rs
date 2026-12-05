use epub::doc::EpubDoc;
use scraper::{Html, Selector};
use std::collections::HashMap;
use std::path::Path;

#[derive(Debug, Clone)]
pub struct CoverImage {
    pub bytes: Vec<u8>,
    pub mime: String,
}

#[derive(Debug, Clone)]
pub struct Chapter {
    pub title: String,
    /// Paragraph-level text, ready for the reader to paginate/scroll.
    pub paragraphs: Vec<String>,
}

#[derive(Debug, Clone)]
pub struct EpubBook {
    pub title: String,
    pub author: String,
    pub language: String,
    pub publisher: String,
    pub cover: Option<CoverImage>,
    pub chapters: Vec<Chapter>,
}

#[derive(Debug, thiserror::Error)]
pub enum EpubError {
    #[error("epub parse error: {0}")]
    Doc(#[from] epub::doc::DocError),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
}

/// Parse an EPUB file into a structured, renderable book.
pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, EpubError> {
    let mut doc = EpubDoc::new(path)?;

    let title = doc
        .get_title()
        .filter(|t| !t.trim().is_empty())
        .unwrap_or_else(|| "Untitled".to_string());
    let author = doc
        .mdata("creator")
        .map(|m| m.value.clone())
        .filter(|a| !a.trim().is_empty())
        .unwrap_or_else(|| "Unknown".to_string());
    let language = doc
        .mdata("language")
        .map(|m| m.value.clone())
        .unwrap_or_default();
    let publisher = doc
        .mdata("publisher")
        .map(|m| m.value.clone())
        .unwrap_or_default();

    let cover = doc.get_cover().map(|(bytes, mime)| CoverImage { bytes, mime });

    // Map a resource path to a human title from the table of contents.
    let mut toc_titles: HashMap<String, String> = HashMap::new();
    collect_toc_titles(&doc.toc, &mut toc_titles);

let mut chapters = Vec::new();
    // Collect spine references first so the immutable borrow of `doc` ends
    // before we call the `&mut self` resource accessors below.
    let spine_refs: Vec<(usize, String, String)> = doc
        .spine
        .iter()
        .enumerate()
        .map(|(idx, spine)| {
            let path_key = doc
                .resources
                .get(&spine.idref)
                .map(|r| r.path.to_string_lossy().to_string())
                .unwrap_or_default();
            (idx, spine.idref.clone(), path_key)
        })
        .collect();

    for (idx, idref, path_key) in spine_refs {
        let Some((raw, _mime)) = doc.get_resource_str(&idref) else {
            continue;
        };
        if raw.trim().is_empty() {
            continue;
        }
        let (heading, paragraphs) = extract_chapter(&raw);
        let title = toc_titles
            .get(&normalize_href(&path_key))
            .cloned()
            .or_else(|| toc_titles.get(&path_key).cloned())
            .filter(|t| !t.trim().is_empty())
            .or(heading)
            .filter(|t| !t.trim().is_empty())
            .unwrap_or_else(|| format!("Chapter {}", idx + 1));
        chapters.push(Chapter { title, paragraphs });
    }

    // Title pages and image-only front matter produce no paragraphs. Opening a
    // downloaded book on one of those lands on an empty "Chapter 1", so prefer
    // readable chapters; books with nothing but such pages keep them so the
    // reader can still explain that there is no readable text.
    if chapters.iter().any(|chapter| !chapter.paragraphs.is_empty()) {
        chapters.retain(|chapter| !chapter.paragraphs.is_empty());
    }

    Ok(EpubBook {
        title,
        author,
        language,
        publisher,
        cover,
        chapters,
    })
}

fn collect_toc_titles(points: &[epub::doc::NavPoint], out: &mut HashMap<String, String>) {
    for p in points {
        let key = p.content.to_string_lossy().to_string();
        if !p.label.trim().is_empty() {
            out.insert(key.clone(), p.label.clone());
            out.insert(normalize_href(&key), p.label.clone());
            // Also index by file name only, since spine paths can differ slightly.
            if let Some(name) = p.content.file_name() {
                out.insert(name.to_string_lossy().to_string(), p.label.clone());
            }
        }
        collect_toc_titles(&p.children, out);
    }
}

fn normalize_href(href: &str) -> String {
    href.trim()
        .trim_start_matches("./")
        .trim_start_matches('/')
        .to_string()
}

fn clean_text(raw: &str) -> String {
    raw.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn is_heading(tag: &str) -> bool {
    matches!(tag, "h1" | "h2" | "h3" | "h4" | "h5" | "h6")
}

/// Extract a heading (if any) and paragraph-level text from an XHTML chapter.
///
/// Only leaf block elements are collected so nested markup (`<div><p>…</p></div>`,
/// `<blockquote><p>…</p></blockquote>`) is not duplicated. The heading that
/// becomes the chapter title is removed from the body to avoid showing it twice.
fn extract_chapter(raw: &str) -> (Option<String>, Vec<String>) {
    let document = Html::parse_document(raw);
    let heading_sel = Selector::parse("h1, h2, h3, h4").unwrap();
    let heading = document
        .select(&heading_sel)
        .next()
        .map(|h| clean_text(&h.text().collect::<String>()))
        .filter(|s| !s.is_empty());

    let block_sel = Selector::parse("p, li, blockquote, pre, h1, h2, h3, h4, h5, h6, div, td, th").unwrap();
    let mut paragraphs: Vec<String> = Vec::new();
    let mut skipped_title = false;

    for node in document.select(&block_sel) {
        // Containers are represented by their leaf blocks.
        if node.select(&block_sel).next().is_some() {
            continue;
        }
        let tag = node.value().name();
        let text = clean_text(&node.text().collect::<String>());
        if text.is_empty() {
            continue;
        }
        if !skipped_title {
            if let Some(title) = &heading {
                if is_heading(tag) && text == *title {
                    skipped_title = true;
                    continue;
                }
            }
        }
        // Nested markup can occasionally repeat a line; keep the body clean.
        if paragraphs.last().map(|last| last == &text).unwrap_or(false) {
            continue;
        }
        paragraphs.push(text);
    }

    if paragraphs.is_empty() {
        let body_sel = Selector::parse("body").unwrap();
        if let Some(body) = document.select(&body_sel).next() {
            let text = clean_text(&body.text().collect::<String>());
            if !text.is_empty() {
                paragraphs.push(text);
            }
        }
    }

    (heading, paragraphs)
}

/// Extract readable paragraphs from a standalone HTML document (used by the
/// MOBI reader, whose content is HTML). The leading heading is dropped.
pub(crate) fn html_paragraphs(raw: &str) -> Vec<String> {
    extract_chapter(raw).1
}

/// Split a chapter's paragraphs into readable "pages" sized for a viewport.
/// This is a cheap, deterministic estimate used for the progress indicator and
/// page slider; the reader itself renders continuously.
pub fn paginate(paragraphs: &[String], chars_per_page: usize) -> Vec<usize> {
    // Returns the starting paragraph index of each page.
    let mut starts = vec![0usize];
    let mut used = 0usize;
    for (i, p) in paragraphs.iter().enumerate() {
        let len = p.chars().count() + 1;
        if used + len > chars_per_page && i > starts[starts.len() - 1] {
            starts.push(i);
            used = len;
        } else {
            used += len;
        }
    }
    starts
}



#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::io::Write;

    const CONTAINER: &str = r#"<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"#;

    const OPF: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">urn:uuid:test</dc:identifier>
    <dc:title>Test Book</dc:title>
    <dc:creator>Jane Doe</dc:creator>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="ch1"/>
  </spine>
</package>"#;

    const NAV: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Nav</title></head>
<body>
<nav epub:type="toc" id="toc">
  <h1>Contents</h1>
  <ol><li><a href="ch1.xhtml">First Chapter</a></li></ol>
</nav>
</body>
</html>"#;

    const CH1: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>First</title></head>
<body>
<h1>First Chapter</h1>
<p>Hello world paragraph one.</p>
<p>Second paragraph here.</p>
</body>
</html>"#;

    pub(crate) fn write_test_epub(path: &std::path::Path) {
        let file = std::fs::File::create(path).unwrap();
        let mut zip = zip::ZipWriter::new(file);
        let stored = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Stored);
        let deflated = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        zip.start_file("mimetype", stored).unwrap();
        zip.write_all(b"application/epub+zip").unwrap();
        zip.start_file("META-INF/container.xml", deflated).unwrap();
        zip.write_all(CONTAINER.as_bytes()).unwrap();
        zip.start_file("OEBPS/content.opf", deflated).unwrap();
        zip.write_all(OPF.as_bytes()).unwrap();
        zip.start_file("OEBPS/nav.xhtml", deflated).unwrap();
        zip.write_all(NAV.as_bytes()).unwrap();
        zip.start_file("OEBPS/ch1.xhtml", deflated).unwrap();
        zip.write_all(CH1.as_bytes()).unwrap();
        zip.finish().unwrap();
    }

    #[test]
    fn opens_minimal_epub() {
        let path = std::env::temp_dir().join("estante_min_test.epub");
        write_test_epub(&path);
        let book = open(&path).expect("parse epub");
        assert_eq!(book.title, "Test Book");
        assert_eq!(book.author, "Jane Doe");
        assert_eq!(book.language, "en");
        assert_eq!(book.chapters.len(), 1);
        assert_eq!(book.chapters[0].title, "First Chapter");
        assert!(book
            .chapters[0]
            .paragraphs
            .iter()
            .any(|p| p.contains("Hello world paragraph one.")));
        assert!(
            book.chapters[0]
                .paragraphs
                .iter()
                .all(|p| p != "First Chapter"),
            "chapter title should not be repeated in the body"
        );
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn textless_title_page_is_skipped() {
        let path = std::env::temp_dir().join("estante_titlepage_test.epub");
        let opf = r#"<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bookid">urn:uuid:test</dc:identifier>
    <dc:title>Test Book</dc:title>
    <dc:creator>Jane Doe</dc:creator>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="title" href="titlepage.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="title"/>
    <itemref idref="ch1"/>
  </spine>
</package>"#;
        let title_page = r#"<html xmlns="http://www.w3.org/1999/xhtml"><body><div><img src="cover.png"/></div></body></html>"#;
        {
            let file = std::fs::File::create(&path).unwrap();
            let mut zip = zip::ZipWriter::new(file);
            let stored = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Stored);
            let deflated = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated);
            zip.start_file("mimetype", stored).unwrap();
            zip.write_all(b"application/epub+zip").unwrap();
            zip.start_file("META-INF/container.xml", deflated).unwrap();
            zip.write_all(CONTAINER.as_bytes()).unwrap();
            zip.start_file("OEBPS/content.opf", deflated).unwrap();
            zip.write_all(opf.as_bytes()).unwrap();
            zip.start_file("OEBPS/nav.xhtml", deflated).unwrap();
            zip.write_all(NAV.as_bytes()).unwrap();
            zip.start_file("OEBPS/titlepage.xhtml", deflated).unwrap();
            zip.write_all(title_page.as_bytes()).unwrap();
            zip.start_file("OEBPS/ch1.xhtml", deflated).unwrap();
            zip.write_all(CH1.as_bytes()).unwrap();
            zip.finish().unwrap();
        }
        let book = open(&path).expect("parse epub");
        assert_eq!(book.chapters.len(), 1, "text-less title page should be skipped");
        assert_eq!(book.chapters[0].title, "First Chapter");
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn extract_heading_and_paragraphs() {
        let (heading, paras) = extract_chapter("<html><body><h2>Title</h2><p>One</p><p>Two</p></body></html>");
        assert_eq!(heading.as_deref(), Some("Title"));
        assert_eq!(paras, vec!["One".to_string(), "Two".to_string()]);
    }

    #[test]
    fn nested_blocks_are_not_duplicated() {
        let html = "<html><body><div><p>One</p><blockquote><p>Two</p></blockquote></div><div>Three</div></body></html>";
        let (heading, paras) = extract_chapter(html);
        assert!(heading.is_none());
        assert_eq!(paras, vec!["One".to_string(), "Two".to_string(), "Three".to_string()]);
    }

    #[test]
    fn inline_markup_and_whitespace_are_cleaned() {
        let html = "<html><body><p>Hello <em>world</em>,\n  this\u{a0}is  spaced.</p></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(paras, vec!["Hello world, this is spaced.".to_string()]);
    }

    #[test]
    fn lists_keep_one_entry_per_item() {
        let html = "<html><body><ul><li><p>First</p></li><li>Second</li></ul></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(paras, vec!["First".to_string(), "Second".to_string()]);
    }

    #[test]
    fn image_only_chapter_has_no_paragraphs() {
        let html = "<html><body><div><img src=\"art.png\" alt=\"Art\"/></div></body></html>";
        let (heading, paras) = extract_chapter(html);
        assert!(heading.is_none());
        assert!(paras.is_empty());
    }

    #[test]
    fn paginate_splits() {
        let paras = vec!["a".repeat(60), "b".repeat(60), "c".repeat(60)];
        let starts = paginate(&paras, 100);
        assert!(starts.len() >= 2);
        assert_eq!(starts[0], 0);
    }
}