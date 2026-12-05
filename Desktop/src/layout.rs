//! Responsive geometry for the app shell, library grid and reader.
//!
//! All breakpoints live here so the UI can be driven from a single, tested
//! source of truth. The window reports a logical (DPI-independent) size; the
//! helpers below turn it into the exact layout the current view should use.

pub const CARD_MIN_WIDTH: f32 = 158.0;
pub const CARD_GAP: f32 = 20.0;
pub const MAX_COLUMNS: usize = 8;
/// Matches `.page` in the stylesheet so column maths uses the painted width.
pub const PAGE_MAX_WIDTH: f32 = 1500.0;

pub const COMPACT_BREAKPOINT: f32 = 560.0;
pub const RAIL_BREAKPOINT: f32 = 920.0;

pub const FULL_SIDEBAR: f32 = 264.0;
pub const RAIL_SIDEBAR: f32 = 76.0;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Viewport {
    pub width: f32,
    pub height: f32,
}

impl Default for Viewport {
    fn default() -> Self {
        Self {
            width: 1280.0,
            height: 820.0,
        }
    }
}

impl Viewport {
    pub fn new(width: f32, height: f32) -> Self {
        Self {
            width: if width.is_finite() { width.max(320.0) } else { 1280.0 },
            height: if height.is_finite() { height.max(320.0) } else { 820.0 },
        }
    }

    /// Convert a physical window size using its DPI scale. Zero-sized or
    /// nonsensical events are ignored: Windows can emit a 0x0 resize while the
    /// webview is being attached, and trusting it collapses the whole shell.
    pub fn from_physical(width: f32, height: f32, scale: f32) -> Option<Self> {
        if !width.is_finite()
            || !height.is_finite()
            || !scale.is_finite()
            || width <= 0.0
            || height <= 0.0
            || scale <= 0.0
        {
            return None;
        }
        Some(Self::new(width / scale, height / scale))
    }

    pub fn shell(self) -> Shell {
        if self.width < COMPACT_BREAKPOINT {
            Shell::Compact
        } else if self.width < RAIL_BREAKPOINT {
            Shell::Rail
        } else {
            Shell::Full
        }
    }

    pub fn is_landscape(self) -> bool {
        self.width > self.height
    }

    pub fn sidebar_width(self) -> f32 {
        match self.shell() {
            Shell::Full => FULL_SIDEBAR,
            Shell::Rail => RAIL_SIDEBAR,
            Shell::Compact => 0.0,
        }
    }

    pub fn content_width(self) -> f32 {
        (self.width - self.sidebar_width()).max(0.0)
    }

    pub fn page_padding(self) -> f32 {
        match self.shell() {
            Shell::Full => 32.0,
            Shell::Rail => 24.0,
            Shell::Compact => 16.0,
        }
    }

    /// Number of book-card columns that fit without overflowing.
    pub fn library_columns(self) -> usize {
        let page_width = self.content_width().min(PAGE_MAX_WIDTH);
        columns_for(page_width - self.page_padding() * 2.0)
    }

    pub fn reader_layout(self) -> ReaderLayout {
        let pinned_toc = self.width >= 1180.0 && self.height >= 620.0;
        let padding = if self.width < COMPACT_BREAKPOINT {
            20.0
        } else if self.width < 900.0 {
            28.0
        } else {
            48.0
        };

        ReaderLayout {
            pinned_toc,
            compact_chrome: self.width < 720.0,
            short: self.height < 560.0,
            padding,
        }
    }
}

/// Shell density: full sidebar, icon rail, or a horizontal top bar.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Shell {
    Full,
    Rail,
    Compact,
}

impl Shell {
    pub fn class(self) -> &'static str {
        match self {
            Shell::Full => "full",
            Shell::Rail => "rail",
            Shell::Compact => "compact",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ReaderLayout {
    /// Whether the table of contents stays visible beside the page.
    pub pinned_toc: bool,
    /// Narrow windows get icon-led chrome and tighter page margins.
    pub compact_chrome: bool,
    /// Landscape windows that are short on height.
    pub short: bool,
    /// Horizontal page padding in logical pixels.
    pub padding: f32,
}

/// Fit as many cards as possible, keeping the gap and a minimum card width.
pub fn columns_for(available: f32) -> usize {
    if !available.is_finite() || available <= 0.0 {
        return 1;
    }
    let step = CARD_MIN_WIDTH + CARD_GAP;
    let columns = ((available + CARD_GAP) / step).floor() as usize;
    columns.clamp(1, MAX_COLUMNS)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shell_breakpoints() {
        assert_eq!(Viewport::new(1440.0, 900.0).shell(), Shell::Full);
        assert_eq!(Viewport::new(920.0, 800.0).shell(), Shell::Full);
        assert_eq!(Viewport::new(919.0, 800.0).shell(), Shell::Rail);
        assert_eq!(Viewport::new(560.0, 800.0).shell(), Shell::Rail);
        assert_eq!(Viewport::new(559.0, 800.0).shell(), Shell::Compact);
    }

    #[test]
    fn landscape_grid_gets_progressive_columns() {
        assert_eq!(Viewport::new(1920.0, 1080.0).library_columns(), 8);
        assert_eq!(Viewport::new(1440.0, 900.0).library_columns(), 6);
        assert_eq!(Viewport::new(1024.0, 768.0).library_columns(), 4);
    }

    #[test]
    fn portrait_grid_never_overflows() {
        for width in [320.0, 375.0, 430.0, 520.0, 600.0, 800.0, 900.0] {
            let viewport = Viewport::new(width, 900.0);
            let columns = viewport.library_columns();
            let page_width = viewport.content_width().min(PAGE_MAX_WIDTH);
            let available = page_width - viewport.page_padding() * 2.0;
            let needed = columns as f32 * CARD_MIN_WIDTH + (columns as f32 - 1.0) * CARD_GAP;
            assert!(columns >= 1 && columns <= MAX_COLUMNS, "width {width}");
            assert!(
                needed <= available + 0.01,
                "width {width}: {columns} columns need {needed}px, only {available}px available"
            );
        }
    }

    #[test]
    fn invalid_resize_events_are_ignored() {
        assert_eq!(Viewport::from_physical(0.0, 0.0, 1.0), None);
        assert_eq!(Viewport::from_physical(1180.0, 740.0, 0.0), None);
        assert_eq!(Viewport::from_physical(f32::NAN, 740.0, 1.0), None);
        assert_eq!(
            Viewport::from_physical(1180.0, 740.0, 1.0),
            Some(Viewport::new(1180.0, 740.0))
        );
        assert_eq!(
            Viewport::from_physical(1475.0, 925.0, 1.25),
            Some(Viewport::new(1180.0, 740.0))
        );
    }

    #[test]
    fn columns_are_bounded() {
        assert_eq!(columns_for(0.0), 1);
        assert_eq!(columns_for(-50.0), 1);
        assert_eq!(columns_for(f32::NAN), 1);
        assert_eq!(columns_for(10_000.0), MAX_COLUMNS);
    }

    #[test]
    fn reader_pins_contents_only_when_there_is_room() {
        let wide = Viewport::new(1440.0, 900.0).reader_layout();
        assert!(wide.pinned_toc);
        assert!(!wide.compact_chrome);
        assert!(!wide.short);

        let portrait = Viewport::new(900.0, 1400.0).reader_layout();
        assert!(!portrait.pinned_toc);
        assert!(!portrait.compact_chrome);

        let phone = Viewport::new(390.0, 844.0).reader_layout();
        assert!(!phone.pinned_toc);
        assert!(phone.compact_chrome);
    }

    #[test]
    fn short_landscape_compacts_vertical_chrome() {
        let short = Viewport::new(1000.0, 480.0).reader_layout();
        assert!(short.short);
        assert!(!short.pinned_toc);
        assert!(Viewport::new(1000.0, 480.0).is_landscape());
    }

    #[test]
    fn invalid_sizes_are_sanitised() {
        let viewport = Viewport::new(f32::NEG_INFINITY, f32::NAN);
        assert!(viewport.width >= 320.0);
        assert!(viewport.height >= 320.0);
    }
}
