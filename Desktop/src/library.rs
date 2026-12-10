use crate::book::BookEntry;
use crate::config::base_dir;
use chrono::Local;
use serde::{Deserialize, Serialize};
use std::path::Path;
use uuid::Uuid;

/// How the library grid is ordered.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum SortMode {
    #[default]
    Recent,
    Title,
    Author,
}

impl SortMode {
    pub fn label(self) -> &'static str {
        match self {
            SortMode::Recent => "Recent",
            SortMode::Title => "Title",
            SortMode::Author => "Author",
        }
    }
}

/// A book counts as finished at roughly 100%, allowing for rounding.
pub const FINISHED_THRESHOLD: f32 = 0.999;

/// Quick shelf views offered above the library grid.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum LibraryFilter {
    #[default]
    All,
    Reading,
    Finished,
    Favorites,
}

impl LibraryFilter {
    pub fn label(self) -> &'static str {
        match self {
            LibraryFilter::All => "All",
            LibraryFilter::Reading => "Reading",
            LibraryFilter::Finished => "Finished",
            LibraryFilter::Favorites => "Favorites",
        }
    }

    pub fn matches(self, book: &BookEntry) -> bool {
        match self {
            LibraryFilter::All => true,
            LibraryFilter::Reading => book.progress > 0.0 && book.progress < FINISHED_THRESHOLD,
            LibraryFilter::Finished => book.progress >= FINISHED_THRESHOLD,
            LibraryFilter::Favorites => book.favorite,
        }
    }
}

/// Books that match the current search and shelf filter, in display order.
pub fn filtered_books(
    books: &[BookEntry],
    query: &str,
    filter: LibraryFilter,
    sort: SortMode,
) -> Vec<BookEntry> {
    let needle = query.trim().to_lowercase();
    let mut visible: Vec<BookEntry> = books
        .iter()
        .filter(|b| filter.matches(b))
        .filter(|b| {
            needle.is_empty()
                || b.title.to_lowercase().contains(&needle)
                || b.author.to_lowercase().contains(&needle)
        })
        .cloned()
        .collect();

    match sort {
        SortMode::Recent => visible.sort_by(|a, b| {
            let a_time = a.last_read_at.unwrap_or(a.added_at);
            let b_time = b.last_read_at.unwrap_or(b.added_at);
            b_time.cmp(&a_time)
        }),
        SortMode::Title => visible.sort_by(|a, b| {
            a.title
                .to_lowercase()
                .cmp(&b.title.to_lowercase())
                .then_with(|| a.author.to_lowercase().cmp(&b.author.to_lowercase()))
        }),
        SortMode::Author => visible.sort_by(|a, b| {
            a.author
                .to_lowercase()
                .cmp(&b.author.to_lowercase())
                .then_with(|| a.title.to_lowercase().cmp(&b.title.to_lowercase()))
        }),
    }

    visible
}

/// The book a reader is most likely to want to resume.
pub fn continue_reading(books: &[BookEntry]) -> Option<&BookEntry> {
    books
        .iter()
        .filter(|b| b.progress > 0.0 && b.progress < FINISHED_THRESHOLD)
        .max_by_key(|b| b.last_read_at.unwrap_or(b.added_at))
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Library {
    pub books: Vec<BookEntry>,
}

impl Library {
    pub fn path() -> std::path::PathBuf {
        base_dir().join("library.json")
    }

    pub fn load() -> Self {
        match std::fs::read(Self::path()) {
            Ok(bytes) => serde_json::from_slice(&bytes).unwrap_or_default(),
            Err(_) => Self::default(),
        }
    }

    pub fn save(&self) {
        let path = Self::path();
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        if let Ok(bytes) = serde_json::to_vec_pretty(self) {
            let _ = std::fs::write(&path, bytes);
        }
    }

    pub fn add(&mut self, book: BookEntry) {
        // Replace an existing entry that points at the same file.
        if let Some(existing) = self
            .books
            .iter_mut()
            .find(|b| b.file_path == book.file_path)
        {
            *existing = book;
            return;
        }
        self.books.push(book);
    }

    pub fn remove(&mut self, id: Uuid) -> Option<BookEntry> {
        let idx = self.books.iter().position(|b| b.id == id)?;
        Some(self.books.remove(idx))
    }

    pub fn get(&self, id: Uuid) -> Option<&BookEntry> {
        self.books.iter().find(|b| b.id == id)
    }

    pub fn get_mut(&mut self, id: Uuid) -> Option<&mut BookEntry> {
        self.books.iter_mut().find(|b| b.id == id)
    }

    /// Record which chapter was reached and refresh the resume position.
    ///
    /// `offset` is how far into that chapter the reader had scrolled, as a
    /// fraction of the chapter's scrollable height, so reopening the book lands
    /// on the same spot instead of the chapter's first line.
    pub fn record_progress(&mut self, id: Uuid, chapter: usize, total: usize) -> bool {
        self.record_position(id, chapter, total, 0.0)
    }

    /// Record the chapter and the position inside it.
    pub fn record_position(
        &mut self,
        id: Uuid,
        chapter: usize,
        total: usize,
        offset: f32,
    ) -> bool {
        let Some(book) = self.get_mut(id) else {
            return false;
        };
        book.page_count = total;
        if total == 0 {
            book.progress = 0.0;
            book.current_page = 0;
            book.set_chapter_offset(0.0);
        } else {
            let chapter = chapter.min(total - 1);
            book.progress = ((chapter + 1) as f32 / total as f32).clamp(0.0, 1.0);
            book.current_page = chapter;
            book.set_chapter_offset(offset);
        }
        book.last_read_at = Some(Local::now());
        true
    }

    /// Remember the position inside the current chapter without touching the
    /// chapter or the progress reading. Returns whether anything changed.
    pub fn record_chapter_offset(&mut self, id: Uuid, offset: f32) -> bool {
        let Some(book) = self.get_mut(id) else {
            return false;
        };
        let before = book.chapter_offset;
        book.set_chapter_offset(offset);
        book.chapter_offset != before
    }

    pub fn toggle_favorite(&mut self, id: Uuid) -> bool {
        let Some(book) = self.get_mut(id) else {
            return false;
        };
        book.favorite = !book.favorite;
        book.favorite
    }

    /// Remove entries whose backing file no longer exists. Returns the count removed.
    pub fn prune_missing(&mut self) -> usize {
        let before = self.books.len();
        self.books
            .retain(|b| Path::new(&b.file_path).exists() || b.file_path.is_empty());
        before - self.books.len()
    }
}



#[cfg(test)]
mod tests {
    use super::*;
    use crate::book::BookEntry;

    #[test]
    fn add_replaces_same_file() {
        let mut lib = Library::default();
let a = BookEntry::new("A", "X", "EPUB", "/tmp/a.epub");
        let id = a.id;
        lib.add(a);
        let mut b = BookEntry::new("B", "Y", "EPUB", "/tmp/a.epub");
        b.id = id;
        lib.add(b);
        assert_eq!(lib.books.len(), 1);
        assert_eq!(lib.books[0].title, "B");
    }

    #[test]
    fn remove_and_get() {
        let mut lib = Library::default();
        let a = BookEntry::new("A", "X", "EPUB", "/tmp/a.epub");
        let id = a.id;
        lib.add(a);
        assert!(lib.get(id).is_some());
        assert!(lib.remove(id).is_some());
        assert!(lib.get(id).is_none());
        assert!(lib.remove(id).is_none());
    }

    #[test]
    fn filtering_matches_title_and_author() {
        let mut lib = Library::default();
        let mut a = BookEntry::new("The Left Hand of Darkness", "Ursula K. Le Guin", "EPUB", "/tmp/a.epub");
        a.favorite = true;
        lib.add(a);
        lib.add(BookEntry::new("Piranesi", "Susanna Clarke", "EPUB", "/tmp/b.epub"));

        let by_title = filtered_books(&lib.books, "piranesi", LibraryFilter::All, SortMode::Title);
        assert_eq!(by_title.len(), 1);
        assert_eq!(by_title[0].title, "Piranesi");

        let by_author = filtered_books(&lib.books, "le guin", LibraryFilter::All, SortMode::Title);
        assert_eq!(by_author.len(), 1);
        assert_eq!(by_author[0].author, "Ursula K. Le Guin");

        let favorites = filtered_books(&lib.books, "", LibraryFilter::Favorites, SortMode::Title);
        assert_eq!(favorites.len(), 1);
        assert_eq!(favorites[0].title, "The Left Hand of Darkness");
    }

    #[test]
    fn sorts_by_title_author_and_recent() {
        let mut lib = Library::default();
        lib.add(BookEntry::new("Zebra", "Alice", "EPUB", "/tmp/z.epub"));
        lib.add(BookEntry::new("Apple", "Carol", "EPUB", "/tmp/a.epub"));
        lib.add(BookEntry::new("Mango", "Bob", "EPUB", "/tmp/m.epub"));

        let titles: Vec<String> = filtered_books(&lib.books, "", LibraryFilter::All, SortMode::Title)
            .into_iter()
            .map(|b| b.title)
            .collect();
        assert_eq!(titles, vec!["Apple", "Mango", "Zebra"]);

        let authors: Vec<String> = filtered_books(&lib.books, "", LibraryFilter::All, SortMode::Author)
            .into_iter()
            .map(|b| b.author)
            .collect();
        assert_eq!(authors, vec!["Alice", "Bob", "Carol"]);

        let id = lib.books[1].id;
        lib.books[1].last_read_at = Some(Local::now());
        let recent = filtered_books(&lib.books, "", LibraryFilter::All, SortMode::Recent);
        assert_eq!(recent[0].id, id);
    }

    #[test]
    fn shelf_filters_separate_reading_finished_and_favorites() {
        let mut lib = Library::default();
        let mut reading = BookEntry::new("Reading", "A", "EPUB", "/tmp/r.epub");
        reading.progress = 0.4;
        let mut finished = BookEntry::new("Finished", "B", "EPUB", "/tmp/f.epub");
        finished.progress = 1.0;
        let unread = BookEntry::new("Unread", "C", "EPUB", "/tmp/u.epub");
        let mut favorite = BookEntry::new("Favorite", "D", "EPUB", "/tmp/v.epub");
        favorite.favorite = true;
        for book in [reading, finished, unread, favorite] {
            lib.add(book);
        }

        let reading_only = filtered_books(&lib.books, "", LibraryFilter::Reading, SortMode::Title);
        assert_eq!(reading_only.len(), 1);
        assert_eq!(reading_only[0].title, "Reading");

        let finished_only = filtered_books(&lib.books, "", LibraryFilter::Finished, SortMode::Title);
        assert_eq!(finished_only.len(), 1);
        assert_eq!(finished_only[0].title, "Finished");

        let favorites = filtered_books(&lib.books, "", LibraryFilter::Favorites, SortMode::Title);
        assert_eq!(favorites.len(), 1);
        assert_eq!(favorites[0].title, "Favorite");

        let all = filtered_books(&lib.books, "", LibraryFilter::All, SortMode::Title);
        assert_eq!(all.len(), 4);
    }

    #[test]
    fn continue_reading_skips_unopened_and_finished_books() {
        let mut lib = Library::default();
        let mut unread = BookEntry::new("Unread", "A", "EPUB", "/tmp/u.epub");
        unread.progress = 0.0;
        let mut finished = BookEntry::new("Finished", "B", "EPUB", "/tmp/f.epub");
        finished.progress = 1.0;
        let mut idle = BookEntry::new("Idle", "C", "EPUB", "/tmp/i.epub");
        idle.progress = 0.25;
        idle.last_read_at = Some(Local::now() - chrono::Duration::hours(2));
        let mut active = BookEntry::new("Active", "D", "EPUB", "/tmp/a.epub");
        active.progress = 0.5;
        active.last_read_at = Some(Local::now());
        for book in [unread, finished, idle, active] {
            lib.add(book);
        }

        assert_eq!(continue_reading(&lib.books).map(|b| b.title.as_str()), Some("Active"));
    }

    #[test]
    fn progress_records_resume_chapter() {
        let mut lib = Library::default();
        let book = BookEntry::new("Book", "A", "EPUB", "/tmp/b.epub");
        let id = book.id;
        lib.add(book);

        assert!(lib.record_progress(id, 2, 5));
        let saved = lib.get(id).unwrap();
        assert_eq!(saved.current_page, 2);
        assert_eq!(saved.page_count, 5);
        assert!((saved.progress - 0.6).abs() < f32::EPSILON);
        assert!(saved.last_read_at.is_some());

        assert!(lib.record_progress(id, 99, 5));
        assert_eq!(lib.get(id).unwrap().current_page, 4);
        assert_eq!(lib.get(id).unwrap().progress, 1.0);
        assert!(!lib.record_progress(Uuid::new_v4(), 0, 5));
    }

    #[test]
    fn progress_keeps_the_position_inside_the_chapter() {
        let mut lib = Library::default();
        let book = BookEntry::new("Book", "A", "EPUB", "/tmp/b.epub");
        let id = book.id;
        lib.add(book);

        assert!(lib.record_position(id, 2, 5, 0.75));
        let saved = lib.get(id).unwrap();
        assert_eq!(saved.current_page, 2);
        assert_eq!(saved.page_count, 5);
        assert!((saved.chapter_offset - 0.75).abs() < 1e-6);

        // Out-of-range offsets are clamped, an empty book forgets its position.
        assert!(lib.record_position(id, 1, 5, 4.0));
        assert_eq!(lib.get(id).unwrap().chapter_offset, 1.0);
        assert!(lib.record_position(id, 0, 0, 0.5));
        assert_eq!(lib.get(id).unwrap().chapter_offset, 0.0);

        // Adjusting only the offset leaves the chapter alone.
        assert!(lib.record_chapter_offset(id, 0.3));
        assert_eq!(lib.get(id).unwrap().current_page, 0);
        assert!(!lib.record_chapter_offset(id, 0.3));
    }

    #[test]
    fn a_removed_book_can_be_restored_from_the_undo_action() {
        let mut lib = Library::default();
        let book = BookEntry::new("Book", "A", "EPUB", "/tmp/b.epub");
        let id = book.id;
        lib.add(book);

        let removed = lib.remove(id).expect("book is in the library");
        assert!(lib.get(id).is_none());

        // The undo toast puts the same entry back.
        lib.add(removed);
        assert!(lib.get(id).is_some());
        assert_eq!(lib.books.len(), 1);
    }

    #[test]
    fn favorite_toggles() {
        let mut lib = Library::default();
        let book = BookEntry::new("Book", "A", "EPUB", "/tmp/b.epub");
        let id = book.id;
        lib.add(book);
        assert!(lib.toggle_favorite(id));
        assert!(lib.get(id).unwrap().favorite);
        assert!(!lib.toggle_favorite(id));
        assert!(!lib.get(id).unwrap().favorite);
        assert!(!lib.toggle_favorite(Uuid::new_v4()));
    }

    #[test]
    fn prune_missing_files() {
        let mut lib = Library::default();
        let path = std::env::temp_dir().join("estante_prune_test.epub");
        std::fs::write(&path, b"x").unwrap();
        let mut a = BookEntry::new("A", "X", "EPUB", path.to_string_lossy().to_string());
        a.id = uuid::Uuid::new_v4();
        lib.add(a);
        let gone = BookEntry::new("Gone", "X", "EPUB", "/no/such/file.epub");
        lib.add(gone);
        assert_eq!(lib.books.len(), 2);
        let removed = lib.prune_missing();
        assert_eq!(removed, 1);
        assert_eq!(lib.books.len(), 1);
        let _ = std::fs::remove_file(&path);
    }
}