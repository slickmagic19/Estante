//! Plain-text support.
//!
//! A `.txt` file is read as UTF-8 (lossy) and split into page-sized groups of
//! non-empty lines so it renders like any other book.

use crate::epub_reader::{Chapter, EpubBook};
use std::path::Path;

/// Lines grouped into one "page".
const LINES_PER_PAGE: usize = 24;

pub fn open(path: impl AsRef<Path>) -> Result<EpubBook, String> {
    let path = path.as_ref();
    let text = std::fs::read_to_string(path).map_err(|error| error.to_string())?;

    let lines: Vec<String> = text
        .lines()
        .map(|line| line.trim().to_string())
        .filter(|line| !line.is_empty())
        .collect();

    let chapters = lines
        .chunks(LINES_PER_PAGE)
        .map(|group| Chapter {
            title: String::new(),
            paragraphs: group.to_vec(),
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

fn file_stem(path: &Path) -> String {
    path.file_stem()
        .map(|stem| stem.to_string_lossy().to_string())
        .filter(|stem| !stem.trim().is_empty())
        .unwrap_or_else(|| "Untitled".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_non_empty_lines_as_paragraphs() {
        let path = std::env::temp_dir().join("estante_txt_reader_test.txt");
        std::fs::write(&path, "one\ntwo\n\n  three  \n").unwrap();

        let book = open(&path).expect("read txt");
        assert_eq!(book.title, "estante_txt_reader_test");
        let paragraphs: Vec<&String> = book
            .chapters
            .iter()
            .flat_map(|chapter| chapter.paragraphs.iter())
            .collect();
        assert_eq!(paragraphs, vec!["one", "two", "three"]);

        let _ = std::fs::remove_file(&path);
    }
}