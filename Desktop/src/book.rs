use chrono::{DateTime, Local};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

/// A single book stored in the user's library.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct BookEntry {
    pub id: Uuid,
    pub title: String,
    pub author: String,
    pub format: String,
    pub file_path: String,
    pub cover_path: Option<String>,
    pub added_at: DateTime<Local>,
    pub last_read_at: Option<DateTime<Local>>,
    /// Reading progress in the range 0.0..=1.0.
    pub progress: f32,
    pub favorite: bool,
    pub tags: Vec<String>,
    pub page_count: usize,
    pub current_page: usize,
    /// How far into `current_page` the reader had scrolled, as a fraction of
    /// the chapter's scrollable height. Reopening the book lands on this spot
    /// rather than at the chapter's first line.
    #[serde(default)]
    pub chapter_offset: f32,
}

impl BookEntry {
    pub fn new(
        title: impl Into<String>,
        author: impl Into<String>,
        format: impl Into<String>,
        file_path: impl Into<String>,
    ) -> Self {
        Self {
            id: Uuid::new_v4(),
            title: title.into(),
            author: author.into(),
            format: format.into(),
            file_path: file_path.into(),
            cover_path: None,
            added_at: Local::now(),
            last_read_at: None,
            progress: 0.0,
            favorite: false,
            tags: Vec::new(),
            page_count: 0,
            current_page: 0,
            chapter_offset: 0.0,
        }
    }

    /// Where in the current chapter the reader sat, clamped to 0.0..=1.0.
    pub fn set_chapter_offset(&mut self, offset: f32) {
        self.chapter_offset = if offset.is_nan() {
            0.0
        } else {
            offset.clamp(0.0, 1.0)
        };
    }

    /// Clamp progress into 0.0..=1.0 and keep `current_page` consistent.
    pub fn set_progress(&mut self, progress: f32, page_count: usize) {
        self.progress = progress.clamp(0.0, 1.0);
        self.page_count = page_count;
        if page_count > 0 {
            self.current_page = ((self.progress * page_count as f32).round() as usize)
                .min(page_count.saturating_sub(1));
        }
    }

    pub fn progress_percent(&self) -> u32 {
        (self.progress.clamp(0.0, 1.0) * 100.0).round() as u32
    }
}



#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn progress_is_clamped() {
        let mut b = BookEntry::new("T", "A", "EPUB", "x.epub");
        b.set_progress(1.8, 100);
        assert_eq!(b.progress, 1.0);
        assert_eq!(b.current_page, 99);
        b.set_progress(-0.5, 100);
        assert_eq!(b.progress, 0.0);
        assert_eq!(b.current_page, 0);
    }

    #[test]
    fn the_chapter_offset_is_clamped() {
        let mut b = BookEntry::new("T", "A", "EPUB", "x.epub");
        assert_eq!(b.chapter_offset, 0.0);
        b.set_chapter_offset(0.42);
        assert!((b.chapter_offset - 0.42).abs() < 1e-6);
        b.set_chapter_offset(-3.0);
        assert_eq!(b.chapter_offset, 0.0);
        b.set_chapter_offset(9.5);
        assert_eq!(b.chapter_offset, 1.0);
        b.set_chapter_offset(f32::NAN);
        assert_eq!(b.chapter_offset, 0.0);
    }

    #[test]
    fn a_library_without_an_offset_still_loads() {
        // library.json written before the offset existed.
        let json = r#"{"id":"00000000-0000-0000-0000-000000000000","title":"T","author":"A",
            "format":"EPUB","file_path":"x.epub","cover_path":null,
            "added_at":"2026-01-01T00:00:00+08:00","last_read_at":null,
            "progress":0.5,"favorite":false,"tags":[],"page_count":10,"current_page":4}"#;
        let book: BookEntry = serde_json::from_str(json).expect("old entry loads");
        assert_eq!(book.current_page, 4);
        assert_eq!(book.chapter_offset, 0.0);
    }

    #[test]
    fn percent_rounds() {
        let mut b = BookEntry::new("T", "A", "EPUB", "x.epub");
        b.progress = 0.333;
        assert_eq!(b.progress_percent(), 33);
    }
}
