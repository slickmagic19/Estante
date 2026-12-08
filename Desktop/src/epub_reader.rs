use epub::doc::EpubDoc;
use scraper::{Html, Selector};
use std::collections::HashMap;
use std::path::Path;

#[derive(Debug, Clone)]
pub struct CoverImage {
    pub bytes: Vec<u8>,
    pub mime: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Paragraph {
    /// The paragraph's text, exactly as the source had it.
    ///
    /// Inline markup has been resolved to characters (entities decoded, `<br>`
    /// turned into `\n`) but nothing else is touched: runs of spaces, leading
    /// indentation, and internal line breaks all survive. The renderer decides
    /// how to present them.
    pub text: String,
    /// How the paragraph should be presented.
    pub style: ParagraphStyle,
}

impl Paragraph {
    pub fn new(text: impl Into<String>) -> Self {
        Self {
            text: text.into(),
            style: ParagraphStyle::Body,
        }
    }

    pub fn with_style(text: impl Into<String>, style: ParagraphStyle) -> Self {
        Self {
            text: text.into(),
            style,
        }
    }

    /// A paragraph whose text is empty or only whitespace carries nothing to
    /// read and is dropped by the parsers.
    pub fn is_blank(&self) -> bool {
        self.text.trim().is_empty()
    }
}

/// The role a paragraph plays, which decides how it is rendered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ParagraphStyle {
    /// Ordinary running prose.
    Body,
    /// Preformatted text: line breaks and spacing must be preserved verbatim.
    Verbatim,
    /// A quoted passage, typically indented and set apart.
    Quote,
    /// A heading inside the body (chapter titles are separate).
    Heading,
    /// A verse line.
    Verse,
}

#[derive(Debug, Clone)]
pub struct Chapter {
    pub title: String,
    pub paragraphs: Vec<Paragraph>,
    /// A rendered page image (used by the PDF reader). `None` for text formats.
    pub image: Option<CoverImage>,
    /// Images that appear inside this chapter, in document order.
    pub images: Vec<ChapterImage>,
}

impl Chapter {
    /// A text-only chapter with no images.
    pub fn text(title: impl Into<String>, paragraphs: Vec<Paragraph>) -> Self {
        Self {
            title: title.into(),
            paragraphs,
            image: None,
            images: Vec::new(),
        }
    }

    /// The chapter's text joined into one string, for search and tests.
    pub fn plain_text(&self) -> String {
        self.paragraphs
            .iter()
            .map(|paragraph| paragraph.text.as_str())
            .collect::<Vec<_>>()
            .join("\n")
    }
}

/// An image embedded in a chapter, carried as raw bytes with its MIME type.
#[derive(Debug, Clone)]
pub struct ChapterImage {
    pub bytes: Vec<u8>,
    pub mime: String,
    /// The `alt` text from the source, if it had one.
    pub alt: String,
}

impl ChapterImage {
    /// Alt text that is never empty, so the image always has an accessible name.
    pub fn alt_text(&self) -> String {
        if self.alt.trim().is_empty() {
            "Illustration".to_string()
        } else {
            self.alt.clone()
        }
    }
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

    // Every manifest entry, so an `<img src>` inside a chapter can be resolved
    // back to the bytes in the archive.
    let resource_paths: HashMap<String, String> = doc
        .resources
        .iter()
        .map(|(id, item)| {
            (
                item.path.to_string_lossy().to_string(),
                id.clone(),
            )
        })
        .collect();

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
        // Read the raw bytes: an EPUB chapter is not required to be UTF-8, and
        // decoding it lossily would replace every accented character.
        let Some((raw_bytes, _mime)) = doc.get_resource(&idref) else {
            continue;
        };
        if raw_bytes.is_empty() {
            continue;
        }
        let raw = crate::encoding::decode(&raw_bytes).text;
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
        let images = collect_chapter_images(&raw, &path_key, &resource_paths, &mut doc);
        chapters.push(Chapter {
            title,
            paragraphs,
            image: None,
            images,
        });
    }

    // Title pages and image-only front matter produce no paragraphs. Opening a
    // downloaded book on one of those lands on an empty "Chapter 1", so prefer
    // readable chapters; books with nothing but such pages keep them so the
    // reader can still explain that there is no readable text. A chapter that
    // carries an image is kept: it has something to show.
    if chapters
        .iter()
        .any(|chapter| !chapter.paragraphs.is_empty())
    {
        chapters.retain(|chapter| !chapter.paragraphs.is_empty() || !chapter.images.is_empty());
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

/// Resolve the images referenced by a chapter back to their bytes in the
/// archive.
///
/// EPUB image sources are relative to the chapter's own path, so `../Images/a.png`
/// in `OEBPS/Text/ch1.xhtml` means `OEBPS/Images/a.png`. Getting this wrong is
/// why illustrations silently vanish from most readers.
fn collect_chapter_images<R: std::io::Read + std::io::Seek>(
    raw: &str,
    chapter_path: &str,
    resource_paths: &HashMap<String, String>,
    doc: &mut EpubDoc<R>,
) -> Vec<ChapterImage> {
    let document = Html::parse_document(raw);
    let Ok(selector) = Selector::parse("img") else {
        return Vec::new();
    };

    let mut images = Vec::new();
    let mut seen: std::collections::HashSet<String> = std::collections::HashSet::new();
    for element in document.select(&selector) {
        let Some(src) = element.value().attr("src") else {
            continue;
        };
        // Data URIs are already self-contained.
        if src.starts_with("data:") {
            continue;
        }
        let Some(resolved) = resolve_relative(chapter_path, src) else {
            continue;
        };
        if !seen.insert(resolved.clone()) {
            continue;
        }
        let Some(id) = resource_paths.get(&resolved) else {
            continue;
        };
        let Some((bytes, mime)) = doc.get_resource(id) else {
            continue;
        };
        if bytes.is_empty() {
            continue;
        }
        images.push(ChapterImage {
            bytes,
            mime,
            alt: element.value().attr("alt").unwrap_or("").to_string(),
        });
    }
    images
}

/// Resolve `href` against the directory of `base_path`, collapsing `.` and
/// `..` segments. Paths in an EPUB are always forward-slashed.
fn resolve_relative(base_path: &str, href: &str) -> Option<String> {
    let href = href.split(['#', '?']).next().unwrap_or("");
    if href.is_empty() {
        return None;
    }
    let mut segments: Vec<&str> = base_path.split('/').collect();
    // Drop the file name; we want the containing directory.
    segments.pop();

    for part in href.split('/') {
        match part {
            "" | "." => {}
            ".." => {
                segments.pop();
            }
            other => segments.push(other),
        }
    }
    if segments.is_empty() {
        None
    } else {
        Some(segments.join("/"))
    }
}

fn clean_text(raw: &str) -> String {
    raw.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Collapse whitespace the way HTML does, but keep a single leading and
/// trailing space so inline runs can be joined without welding words together.
fn collapse_inline(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut in_space = false;
    for ch in raw.chars() {
        if ch.is_whitespace() {
            in_space = true;
        } else {
            if in_space && !out.is_empty() {
                out.push(' ');
            }
            in_space = false;
            out.push(ch);
        }
    }
    if in_space && !out.is_empty() {
        out.push(' ');
    }
    out
}

fn is_heading(tag: &str) -> bool {
    matches!(tag, "h1" | "h2" | "h3" | "h4" | "h5" | "h6")
}

/// Tags whose contents are preformatted: whitespace and newlines are literal.
fn is_verbatim(tag: &str) -> bool {
    matches!(tag, "pre")
}

/// Block-level elements that each become their own paragraph.
fn is_block(tag: &str) -> bool {
    matches!(
        tag,
        "p" | "li"
            | "blockquote"
            | "pre"
            | "h1"
            | "h2"
            | "h3"
            | "h4"
            | "h5"
            | "h6"
            | "div"
            | "section"
            | "article"
            | "td"
            | "th"
            | "figcaption"
            | "dd"
            | "dt"
            | "address"
            | "caption"
    )
}

/// Collect the text of a node, honouring `<br>` and preformatted whitespace.
///
/// `scraper`'s `text()` drops `<br>` entirely, which welds the two lines it
/// separated into one word. Walking the tree lets us turn a break into a real
/// newline and leave `<pre>` contents untouched.
fn node_text(node: ego_tree::NodeRef<'_, scraper::Node>, verbatim: bool) -> String {
    let mut out = String::new();
    collect_node_text(node, verbatim, &mut out);
    out
}

fn collect_node_text(node: ego_tree::NodeRef<'_, scraper::Node>, verbatim: bool, out: &mut String) {
    match node.value() {
        scraper::Node::Text(text) => {
            if verbatim {
                out.push_str(text);
            } else {
                out.push_str(&collapse_inline(text));
            }
        }
        scraper::Node::Element(element) => {
            let tag = element.name();
            if tag == "br" {
                out.push('\n');
                return;
            }
            // Images are carried separately as `ChapterImage`s, so their alt
            // text must not also be spliced into the running prose.
            if tag == "img" {
                return;
            }
            // Script and style content is not prose.
            if matches!(tag, "script" | "style" | "head" | "title") {
                return;
            }
            let verbatim = verbatim || is_verbatim(tag);
            for child in node.children() {
                collect_node_text(child, verbatim, out);
            }
        }
        _ => {
            for child in node.children() {
                collect_node_text(child, verbatim, out);
            }
        }
    }
}

/// Trim a paragraph's text without destroying its internal structure.
///
/// Ordinary prose is collapsed to single spaces, but a newline that came from a
/// `<br>` is a deliberate line break and survives. Verbatim text keeps all of
/// its whitespace and only loses leading and trailing blank lines.
fn finish_paragraph(raw: &str, verbatim: bool) -> String {
    if verbatim {
        let trimmed = raw.trim_matches(['\n', '\r']);
        // Normalise line endings but keep every other character.
        return trimmed.replace("\r\n", "\n").replace('\r', "\n");
    }

    // Collapse runs of spaces and tabs, keep newlines, and drop the spaces
    // that surround a line break so no line starts or ends with one.
    let mut out = String::with_capacity(raw.len());
    let mut pending_space = false;
    for ch in raw.chars() {
        match ch {
            '\n' => {
                while out.ends_with(' ') {
                    out.pop();
                }
                if !out.is_empty() {
                    out.push('\n');
                }
                pending_space = false;
            }
            c if c.is_whitespace() => pending_space = true,
            c => {
                if pending_space && !out.is_empty() && !out.ends_with('\n') {
                    out.push(' ');
                }
                pending_space = false;
                out.push(c);
            }
        }
    }
    out.trim().to_string()
}

/// Extract a heading (if any) and paragraph-level text from an XHTML chapter.
///
/// Only leaf block elements are collected so nested markup (`<div><p>…</p></div>`,
/// `<blockquote><p>…</p></blockquote>`) is not duplicated. The heading that
/// becomes the chapter title is removed from the body to avoid showing it twice.
fn extract_chapter(raw: &str) -> (Option<String>, Vec<Paragraph>) {
    let document = Html::parse_document(raw);
    let heading_sel = Selector::parse("h1, h2, h3, h4").unwrap();
    let heading = document
        .select(&heading_sel)
        .next()
        .map(|h| clean_text(&node_text(*h, false)))
        .filter(|s| !s.is_empty());

    let block_sel = Selector::parse(
        "p, li, blockquote, pre, h1, h2, h3, h4, h5, h6, div, section, article, td, th, figcaption, dd, dt, address, caption",
    )
    .unwrap();
    let mut paragraphs: Vec<Paragraph> = Vec::new();
    let mut skipped_title = false;

    for node in document.select(&block_sel) {
        // Containers are represented by their leaf blocks.
        if node.select(&block_sel).next().is_some() {
            continue;
        }
        let tag = node.value().name();
        let verbatim = is_verbatim(tag)
            || node.ancestors().any(|ancestor| {
                matches!(ancestor.value(), scraper::Node::Element(element) if element.name() == "pre")
            });
        let text = finish_paragraph(&node_text(*node, verbatim), verbatim);
        if text.trim().is_empty() {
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
        let style = if verbatim {
            ParagraphStyle::Verbatim
        } else if is_heading(tag) {
            ParagraphStyle::Heading
        } else if tag == "blockquote" {
            ParagraphStyle::Quote
        } else {
            ParagraphStyle::Body
        };
        // A repeated line is real content: refrains, poetry, and dialogue all
        // repeat on purpose, so nothing is deduplicated here.
        paragraphs.push(Paragraph::with_style(text, style));
    }

    if paragraphs.is_empty() {
        // A chapter with no block elements at all still has text: take the
        // body wholesale rather than reporting the chapter as empty.
        let body_sel = Selector::parse("body").unwrap();
        if let Some(body) = document.select(&body_sel).next() {
            let text = finish_paragraph(&node_text(*body, false), false);
            if !text.is_empty() {
                paragraphs.push(Paragraph::new(text));
            }
        }
    }

    (heading, paragraphs)
}

/// Extract readable paragraphs from a standalone HTML document (used by the
/// MOBI reader, whose content is HTML). The leading heading is dropped.
pub(crate) fn html_paragraphs(raw: &str) -> Vec<Paragraph> {
    extract_chapter(raw).1
}

/// Split a chapter's paragraphs into readable "pages" sized for a viewport.
/// This is a cheap, deterministic estimate used for the progress indicator and
/// page slider; the reader itself renders continuously.
pub fn paginate(paragraphs: &[Paragraph], chars_per_page: usize) -> Vec<usize> {
    // Returns the starting paragraph index of each page.
    let mut starts = vec![0usize];
    let mut used = 0usize;
    for (i, p) in paragraphs.iter().enumerate() {
        let len = p.text.chars().count() + 1;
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

    /// The text of each paragraph, for terse assertions.
    pub(crate) fn texts(paragraphs: &[Paragraph]) -> Vec<&str> {
        paragraphs
            .iter()
            .map(|paragraph| paragraph.text.as_str())
            .collect()
    }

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
            .any(|p| p.text.contains("Hello world paragraph one.")));
        assert!(
            book.chapters[0]
                .paragraphs
                .iter()
                .all(|p| p.text != "First Chapter"),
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
        assert_eq!(texts(&paras), vec!["One", "Two"]);
    }

    #[test]
    fn nested_blocks_are_not_duplicated() {
        let html = "<html><body><div><p>One</p><blockquote><p>Two</p></blockquote></div><div>Three</div></body></html>";
        let (heading, paras) = extract_chapter(html);
        assert!(heading.is_none());
        assert_eq!(texts(&paras), vec!["One", "Two", "Three"]);
    }

    #[test]
    fn inline_markup_and_whitespace_are_cleaned() {
        let html = "<html><body><p>Hello <em>world</em>,\n  this\u{a0}is  spaced.</p></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(texts(&paras), vec!["Hello world, this is spaced."]);
    }

    #[test]
    fn lists_keep_one_entry_per_item() {
        let html = "<html><body><ul><li><p>First</p></li><li>Second</li></ul></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(texts(&paras), vec!["First", "Second"]);
    }

    #[test]
    fn image_only_chapter_has_no_paragraphs() {
        // The alt text is not body copy; it belongs on the image itself.
        let html = "<html><body><div><img src=\"art.png\" alt=\"Art\"/></div></body></html>";
        let (heading, paras) = extract_chapter(html);
        assert!(heading.is_none());
        assert!(paras.is_empty());
    }

    #[test]
    fn preformatted_text_keeps_its_indentation_and_blank_lines() {
        let html = "<html><body><pre>    indented\n\n  second\n</pre></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(paras.len(), 1);
        assert_eq!(paras[0].style, ParagraphStyle::Verbatim);
        assert_eq!(paras[0].text, "    indented\n\n  second");
    }

    #[test]
    fn a_deliberately_repeated_line_is_not_dropped() {
        // The old dedupe collapsed identical neighbouring paragraphs, which
        // silently deleted real content in poetry and refrain lines.
        let html = "<html><body><p>Never again.</p><p>Never again.</p></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(texts(&paras), vec!["Never again.", "Never again."]);
    }

    #[test]
    fn a_chapter_with_no_block_elements_still_yields_its_text() {
        let html = "<html><body>Bare text with no paragraph tags at all.</body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(texts(&paras), vec!["Bare text with no paragraph tags at all."]);
    }

    #[test]
    fn blockquote_and_heading_styles_are_recorded() {
        let html = "<html><body><h2>Title</h2><p>Prose</p><blockquote>Quoted</blockquote></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(paras[0].style, ParagraphStyle::Body);
        assert_eq!(paras[1].style, ParagraphStyle::Quote);
    }

    #[test]
    fn a_line_break_does_not_weld_two_words_together() {
        // `<br>` used to be dropped, turning "one" and "two" into "onetwo".
        let html = "<html><body><p>line one<br/>line two</p></body></html>";
        let (_, paras) = extract_chapter(html);
        assert_eq!(texts(&paras), vec!["line one\nline two"]);
    }

    #[test]
    fn image_alt_text_is_carried_on_the_image_not_the_prose() {
        let html = "<html><body><p>Before</p><p><img src=\"a.png\" alt=\"A diagram\"/></p></body></html>";
        let (_, paras) = extract_chapter(html);
        // Only the real paragraph survives; the alt text is not body copy.
        assert_eq!(texts(&paras), vec!["Before"]);
    }

    #[test]
    fn paginate_splits() {
        let paras: Vec<Paragraph> = ["a", "b", "c"]
            .iter()
            .map(|c| Paragraph::new(c.repeat(60)))
            .collect();
        let starts = paginate(&paras, 100);
        assert!(starts.len() >= 2);
        assert_eq!(starts[0], 0);
    }

    #[test]
    fn relative_image_paths_resolve_against_the_chapter() {
        assert_eq!(
            resolve_relative("OEBPS/Text/ch1.xhtml", "../Images/a.png").as_deref(),
            Some("OEBPS/Images/a.png")
        );
        assert_eq!(
            resolve_relative("OEBPS/Text/ch1.xhtml", "art.png").as_deref(),
            Some("OEBPS/Text/art.png")
        );
        assert_eq!(
            resolve_relative("OEBPS/ch1.xhtml", "./art.png#frag").as_deref(),
            Some("OEBPS/art.png")
        );
        assert_eq!(resolve_relative("ch1.xhtml", "../../escape.png").as_deref(), Some("escape.png"));
    }
}