//! FictionBook (`.fb2`) support built on `quick-xml`.
//!
//! Each top-level `<section>` becomes a chapter: its `<title>` supplies the
//! chapter title and its `<p>` elements become the paragraphs. The book title
//! and author come from the `<title-info>` metadata block.

use crate::epub_reader::{Chapter, EpubBook};
use quick_xml::events::Event;
use quick_xml::Reader;
use std::path::Path;

/// Paragraphs grouped into one "page" when a section has no explicit title.
const PARAGRAPHS_PER_PAGE: usize = 24;

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, String> {
    let xml = std::fs::read_to_string(path.as_ref()).map_err(|error| error.to_string())?;
    let mut reader = Reader::from_str(&xml);
    reader.config_mut().trim_text(true);

    let mut chapters: Vec<Chapter> = Vec::new();
    let mut loose: Vec<String> = Vec::new();
    let mut current: Option<(String, Vec<String>)> = None;
    let mut section_depth = 0usize;

    let mut in_title = false;
    let mut in_p = false;
    let mut in_book_title = false;
    let mut in_first = false;
    let mut in_last = false;
    let mut buf = String::new();

    let mut book_title = String::new();
    let mut author = String::new();

    loop {
        match reader.read_event() {
            Ok(Event::Start(element)) => match element.name().as_ref() {
                b"section" => {
                    if section_depth == 0 {
                        current = Some((String::new(), Vec::new()));
                    }
                    section_depth += 1;
                }
                b"title" => in_title = true,
                b"p" => {
                    in_p = true;
                    buf.clear();
                }
                b"book-title" => in_book_title = true,
                b"first-name" => in_first = true,
                b"last-name" => in_last = true,
                _ => {}
            },
            Ok(Event::End(element)) => match element.name().as_ref() {
                b"section" => {
                    section_depth = section_depth.saturating_sub(1);
                    if section_depth == 0 {
                        if let Some((title, paragraphs)) = current.take() {
                            if !paragraphs.is_empty() || !title.is_empty() {
                                chapters.push(Chapter { title, paragraphs });
                            }
                        }
                    }
                }
                b"title" => in_title = false,
                b"p" => {
                    in_p = false;
                    let text = buf.trim().to_string();
                    buf.clear();
                    if text.is_empty() {
                        continue;
                    }
                    if in_title {
                        if let Some((title, _)) = current.as_mut() {
                            if title.is_empty() {
                                *title = text;
                            }
                        }
                    } else if let Some((_, paragraphs)) = current.as_mut() {
                        paragraphs.push(text.clone());
                        loose.push(text);
                    } else {
                        loose.push(text);
                    }
                }
                b"book-title" => in_book_title = false,
                b"first-name" => in_first = false,
                b"last-name" => in_last = false,
                _ => {}
            },
            Ok(Event::Text(text)) => {
                let text = text.unescape().map(|value| value.to_string()).unwrap_or_default();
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
            .map(|group| Chapter {
                title: String::new(),
                paragraphs: group.to_vec(),
            })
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
            book.chapters[0].paragraphs,
            vec!["Hello world.".to_string(), "Second line.".to_string()]
        );

        let _ = std::fs::remove_file(&path);
    }
}