//! FictionBook (`.fb2`) support built on `quick-xml`.
//!
//! FB2 is XML, and like any XML document it carries its own encoding — most
//! Russian FB2 files are windows-1251, and reading them as UTF-8 destroys the
//! text. The file is decoded with the codec its declaration names before the
//! XML parser ever sees it.
//!
//! Each top-level `<section>` becomes a chapter: its `<title>` supplies the
//! chapter title and its block elements become the paragraphs. Sections nest,
//! so a part with sub-chapters produces one chapter per leaf section rather
//! than one chapter containing everything.

use crate::encoding;
use crate::epub_reader::{Chapter, EpubBook, Paragraph, ParagraphStyle};
use quick_xml::events::Event;
use quick_xml::Reader;
use std::path::Path;

/// Paragraphs grouped into one "page" when a section has no explicit title.
const PARAGRAPHS_PER_PAGE: usize = 24;

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, String> {
    let decoded = encoding::read_text_file(path.as_ref()).map_err(|error| error.to_string())?;
    parse(&decoded.text)
}

/// Parse FB2 XML that has already been decoded to text.
pub fn parse(xml: &str) -> Result<EpubBook, String> {
    // Strip a leading byte-order mark if the decoder left one; XML parsers
    // reject it when it appears after decoding.
    let xml = xml.trim_start_matches('\u{FEFF}');
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);

    let mut chapters: Vec<Chapter> = Vec::new();
    let mut loose: Vec<Paragraph> = Vec::new();
    // One open `<section>`: its title, its own paragraphs, and the chapters
    // produced by the sections nested inside it.
    struct OpenSection {
        title: String,
        paragraphs: Vec<Paragraph>,
        children: Vec<Chapter>,
    }
    let mut stack: Vec<OpenSection> = Vec::new();

    let mut in_title = false;
    let mut in_p = false;
    let mut in_book_title = false;
    let mut in_first = false;
    let mut in_last = false;
    let mut in_epigraph = false;
    let mut in_poem = false;
    let mut in_cite = false;
    let mut buf = String::new();

    let mut book_title = String::new();
    let mut author = String::new();

    loop {
        match reader.read_event() {
            Ok(Event::Start(element)) => match element.name().as_ref() {
                b"section" => {
                    stack.push(OpenSection {
                        title: String::new(),
                        paragraphs: Vec::new(),
                        children: Vec::new(),
                    });
                }
                b"title" => in_title = true,
                b"epigraph" => in_epigraph = true,
                b"poem" => in_poem = true,
                b"cite" => in_cite = true,
                b"p" | b"v" | b"subtitle" | b"text-author" => {
                    in_p = true;
                    buf.clear();
                }
                b"book-title" => in_book_title = true,
                b"first-name" => in_first = true,
                b"last-name" => in_last = true,
                _ => {}
            },
            Ok(Event::Empty(element)) => match element.name().as_ref() {
                // An empty paragraph is a deliberate blank line in FB2.
                b"empty-line" => {
                    if let Some(section) = stack.last_mut() {
                        section.paragraphs.push(Paragraph::new(String::new()));
                    }
                }
                _ => {}
            },
            Ok(Event::End(element)) => match element.name().as_ref() {
                b"section" => {
                    if let Some(section) = stack.pop() {
                        // A section that only wrapped child sections has
                        // nothing of its own to show, so it contributes no
                        // chapter of its own; its children still do.
                        let mut produced = Vec::new();
                        if !section.paragraphs.is_empty() || !section.title.is_empty() {
                            produced.push(Chapter::text(section.title, section.paragraphs));
                        }
                        produced.extend(section.children);

                        match stack.last_mut() {
                            // Nested: hand the chapters to the parent, which
                            // emits them in document order after its own text.
                            Some(parent) => parent.children.extend(produced),
                            None => chapters.extend(produced),
                        }
                    }
                }
                b"title" => in_title = false,
                b"epigraph" => in_epigraph = false,
                b"poem" => in_poem = false,
                b"cite" => in_cite = false,
                b"p" | b"v" | b"subtitle" | b"text-author" => {
                    in_p = false;
                    let text = buf.trim().to_string();
                    buf.clear();
                    if text.is_empty() {
                        continue;
                    }
                    if in_title {
                        // The first paragraph of a <title> is the chapter name.
                        if let Some(section) = stack.last_mut() {
                            if section.title.is_empty() {
                                section.title = text;
                            }
                        }
                    } else {
                        let style = if in_poem {
                            ParagraphStyle::Verse
                        } else if in_cite || in_epigraph {
                            ParagraphStyle::Quote
                        } else {
                            ParagraphStyle::Body
                        };
                        let paragraph = Paragraph::with_style(text, style);
                        if let Some(section) = stack.last_mut() {
                            section.paragraphs.push(paragraph);
                        } else {
                            loose.push(paragraph);
                        }
                    }
                }
                b"book-title" => in_book_title = false,
                b"first-name" => in_first = false,
                b"last-name" => in_last = false,
                _ => {}
            },
            Ok(Event::Text(text)) => {
                let text = text
                    .unescape()
                    .map(|value| value.to_string())
                    .unwrap_or_default();
                if in_book_title {
                    book_title.push_str(&text);
                }
                if in_first {
                    author.push_str(&text);
                    author.push(' ');
                }
                if in_last {
                    author.push_str(&text);
                    author.push(' ');
                }
                if in_p {
                    buf.push_str(&text);
                }
            }
            Ok(Event::CData(data)) => {
                let text = String::from_utf8_lossy(&data).to_string();
                if in_p {
                    buf.push_str(&text);
                }
            }
            Ok(Event::Eof) => break,
            Err(error) => return Err(error.to_string()),
            _ => {}
        }
    }

    // Some files keep text outside any <section>; fall back to chunking it.
    if chapters.is_empty() && !loose.is_empty() {
        chapters = loose
            .chunks(PARAGRAPHS_PER_PAGE)
            .map(|group| Chapter::text(String::new(), group.to_vec()))
            .collect();
    }

    let title = {
        let title = book_title.trim();
        if title.is_empty() {
            "Untitled".to_string()
        } else {
            title.to_string()
        }
    };
    let author = {
        let author = author.trim();
        if author.is_empty() {
            "Unknown".to_string()
        } else {
            author.to_string()
        }
    };

    Ok(EpubBook {
        title,
        author,
        language: String::new(),
        publisher: String::new(),
        cover: None,
        chapters,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::epub_reader::tests::texts;

    const FB2: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description>
    <title-info>
      <book-title>My Book</book-title>
      <author><first-name>Jane</first-name><last-name>Doe</last-name></author>
    </title-info>
  </description>
  <body>
    <section>
      <title><p>Chapter One</p></title>
      <p>Hello world.</p>
      <p>Second line.</p>
    </section>
  </body>
</FictionBook>"#;

    #[test]
    fn parses_title_author_and_chapter() {
        let path = std::env::temp_dir().join("estante_fb2_reader_test.fb2");
        std::fs::write(&path, FB2).unwrap();

        let book = open(&path).expect("parse fb2");
        assert_eq!(book.title, "My Book");
        assert_eq!(book.author.trim(), "Jane Doe");
        assert_eq!(book.chapters.len(), 1);
        assert_eq!(book.chapters[0].title, "Chapter One");
        assert_eq!(
            texts(&book.chapters[0].paragraphs),
            vec!["Hello world.", "Second line."]
        );

        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn a_windows_1251_fb2_file_is_decoded_correctly() {
        // The declaration says windows-1251, and the body holds Cyrillic bytes
        // that are invalid UTF-8. Reading them as UTF-8 would produce U+FFFD.
        let mut bytes: Vec<u8> = br#"<?xml version="1.0" encoding="windows-1251"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>"#
            .to_vec();
        bytes.extend_from_slice(&[0xCF, 0xF0, 0xE8, 0xE2, 0xE5, 0xF2]); // Привет
        bytes.extend_from_slice(b"</book-title></title-info></description><body><section><p>");
        bytes.extend_from_slice(&[0xCC, 0xE8, 0xF0]); // Мир
        bytes.extend_from_slice(b"</p></section></body></FictionBook>");

        let path = std::env::temp_dir().join("estante_fb2_1251_test.fb2");
        std::fs::write(&path, &bytes).unwrap();

        let book = open(&path).expect("parse windows-1251 fb2");
        assert_eq!(book.title, "Привет");
        assert_eq!(texts(&book.chapters[0].paragraphs), vec!["Мир"]);

        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn nested_sections_become_separate_chapters() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>Nested</book-title></title-info></description>
  <body>
    <section>
      <title><p>Part One</p></title>
      <p>Intro.</p>
      <section>
        <title><p>Chapter A</p></title>
        <p>Alpha.</p>
      </section>
      <section>
        <title><p>Chapter B</p></title>
        <p>Beta.</p>
      </section>
    </section>
  </body>
</FictionBook>"#;
        let book = parse(xml).expect("parse nested fb2");
        let titles: Vec<&str> = book
            .chapters
            .iter()
            .map(|chapter| chapter.title.as_str())
            .collect();
        assert_eq!(titles, vec!["Part One", "Chapter A", "Chapter B"]);
        assert_eq!(texts(&book.chapters[1].paragraphs), vec!["Alpha."]);
    }

    #[test]
    fn epigraphs_and_poems_keep_their_style() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <body><section>
    <epigraph><p>A quoted epigraph.</p></epigraph>
    <poem><stanza><v>A verse line.</v></stanza></poem>
    <p>Ordinary prose.</p>
  </section></body>
</FictionBook>"#;
        let book = parse(xml).expect("parse fb2");
        let styles: Vec<ParagraphStyle> = book.chapters[0]
            .paragraphs
            .iter()
            .map(|paragraph| paragraph.style)
            .collect();
        assert_eq!(
            styles,
            vec![ParagraphStyle::Quote, ParagraphStyle::Verse, ParagraphStyle::Body]
        );
    }

    #[test]
    fn empty_line_elements_are_kept_as_breaks() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <body><section><p>Before.</p><empty-line/><p>After.</p></section></body>
</FictionBook>"#;
        let book = parse(xml).expect("parse fb2");
        assert_eq!(texts(&book.chapters[0].paragraphs), vec!["Before.", "", "After."]);
    }

    #[test]
    fn entities_are_decoded_rather_than_shown_raw() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <body><section><p>Tom &amp; Jerry &lt;3</p></section></body>
</FictionBook>"#;
        let book = parse(xml).expect("parse fb2");
        assert_eq!(texts(&book.chapters[0].paragraphs), vec!["Tom & Jerry <3"]);
    }

    #[test]
    fn a_missing_file_reports_an_error() {
        assert!(open("/does/not/exist.fb2").is_err());
    }
}
