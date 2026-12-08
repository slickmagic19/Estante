use serde::{Deserialize, Serialize};
use std::path::PathBuf;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum AppTheme {
    #[default]
    Dark,
    Light,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum ReaderTheme {
    #[default]
    Sepia,
    Light,
    Dark,
}

impl ReaderTheme {
    pub fn next(self) -> Self {
        match self {
            ReaderTheme::Sepia => ReaderTheme::Light,
            ReaderTheme::Light => ReaderTheme::Dark,
            ReaderTheme::Dark => ReaderTheme::Sepia,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            ReaderTheme::Sepia => "Sepia",
            ReaderTheme::Light => "Light",
            ReaderTheme::Dark => "Dark",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum ReaderFont {
    #[default]
    Serif,
    Sans,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum ReaderWidth {
    Narrow,
    #[default]
    Standard,
    Wide,
}

impl ReaderWidth {
    pub fn label(self) -> &'static str {
        match self {
            ReaderWidth::Narrow => "Narrow",
            ReaderWidth::Standard => "Standard",
            ReaderWidth::Wide => "Wide",
        }
    }

    pub fn class(self) -> &'static str {
        match self {
            ReaderWidth::Narrow => "width-narrow",
            ReaderWidth::Standard => "width-standard",
            ReaderWidth::Wide => "width-wide",
        }
    }
}

impl ReaderFont {
    pub fn toggled(self) -> Self {
        match self {
            ReaderFont::Serif => ReaderFont::Sans,
            ReaderFont::Sans => ReaderFont::Serif,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct ReaderSettings {
    pub font_size: f32,
    pub line_height: f32,
    pub theme: ReaderTheme,
    pub font: ReaderFont,
    pub justify: bool,
    pub page_width: ReaderWidth,
}

impl Default for ReaderSettings {
    fn default() -> Self {
        Self {
            font_size: 20.0,
            line_height: 1.7,
            theme: ReaderTheme::Sepia,
            font: ReaderFont::Serif,
            justify: false,
            page_width: ReaderWidth::Standard,
        }
    }
}

impl ReaderSettings {
    pub const MIN_FONT_SIZE: f32 = 15.0;
    pub const MAX_FONT_SIZE: f32 = 30.0;
    pub const FONT_STEP: f32 = 1.0;

    pub fn set_font_size(&mut self, size: f32) {
        self.font_size = if size.is_finite() {
            size.clamp(Self::MIN_FONT_SIZE, Self::MAX_FONT_SIZE)
        } else {
            Self::MIN_FONT_SIZE
        };
    }

    pub fn larger_font(&mut self) {
        self.set_font_size(self.font_size + Self::FONT_STEP);
    }

    pub fn smaller_font(&mut self) {
        self.set_font_size(self.font_size - Self::FONT_STEP);
    }

    pub fn next_theme(&mut self) {
        self.theme = self.theme.next();
    }

    pub fn toggle_font(&mut self) {
        self.font = self.font.toggled();
    }
}

/// Mirror domains that used to ship as the default but are no longer reliable.
/// Configs still pointing at them are moved to the current default on load.
const RETIRED_DOMAINS: [&str; 1] = ["https://z-lib.gd"];

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Config {
    pub theme: AppTheme,
    pub reader: ReaderSettings,
    /// Z-Library mirror domain, e.g. "https://z-lib.gd".
    pub zlib_domain: String,
    pub zlib_email: String,
    pub zlib_password: String,
    /// Saved Z-Library session cookies. Persisting them is what lets the reader
    /// sign in once instead of on every launch and every download.
    #[serde(default)]
    pub zlib_user_id: String,
    #[serde(default)]
    pub zlib_user_key: String,
    /// Sign in silently on launch with the saved credentials when no session
    /// is stored. Turning it off (by signing out) keeps the user signed out.
    #[serde(default = "default_true")]
    pub zlib_auto_sign_in: bool,
    /// Directory where downloaded books are saved.
    pub download_dir: String,
    /// Where library books are stored. Empty means the default
    /// `data_dir/books`. Relative paths are resolved against the data dir.
    #[serde(default)]
    pub storage_dir: String,
    /// Extra folders to scan for books; their contents are imported into the
    /// library.
    #[serde(default)]
    pub extra_dirs: Vec<String>,
    /// Remember the last opened book.
    pub last_book_id: Option<String>,
    /// Start Estante with the window maximized.
    #[serde(default, alias = "open_fullscreen")]
    pub open_maximized: bool,
    /// Sort order used when the library first opens.
    #[serde(default)]
    pub default_sort: crate::library::SortMode,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            theme: AppTheme::Dark,
            reader: ReaderSettings::default(),
            zlib_domain: "https://z-library.sk".to_string(),
            zlib_email: String::new(),
            zlib_password: String::new(),
            zlib_user_id: String::new(),
            zlib_user_key: String::new(),
            zlib_auto_sign_in: true,
            download_dir: default_download_dir(),
            storage_dir: String::new(),
            extra_dirs: Vec::new(),
            last_book_id: None,
            open_maximized: false,
            default_sort: crate::library::SortMode::Recent,
        }
    }
}

fn default_true() -> bool {
    true
}

fn default_download_dir() -> String {
    dirs::download_dir()
        .unwrap_or_else(|| dirs::home_dir().unwrap_or_else(|| PathBuf::from(".")))
        .join("Estante")
        .to_string_lossy()
        .to_string()
}

impl Config {
    pub fn config_path() -> PathBuf {
        base_dir().join("config.json")
    }

    pub fn load() -> Self {
        let path = Self::config_path();
        let mut config = match std::fs::read(&path) {
            Ok(bytes) => serde_json::from_slice(&bytes).unwrap_or_default(),
            Err(_) => Self::default(),
        };
        config.migrate();
        config
    }

    /// Move settings written by older versions onto current defaults. Retired
    /// mirror domains are the main case: a config still pointing at one would
    /// otherwise keep failing to reach it on every launch.
    fn migrate(&mut self) {
        let domain = self.zlib_domain.trim().trim_end_matches('/').to_lowercase();
        if domain.is_empty() || RETIRED_DOMAINS.iter().any(|retired| domain == *retired) {
            self.zlib_domain = Self::default().zlib_domain;
        }
    }

    pub fn save(&self) {
        let path = Self::config_path();
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        if let Ok(bytes) = serde_json::to_vec_pretty(self) {
            let _ = std::fs::write(&path, bytes);
        }
    }
}

/// Root data directory for all of Estante's state.
///
/// `ESTANTE_DATA_DIR` lets QA and screenshot tooling point the app at an
/// isolated library instead of the reader's real data.
pub fn base_dir() -> PathBuf {
    if let Some(dir) = std::env::var_os("ESTANTE_DATA_DIR") {
        let base = PathBuf::from(dir);
        let _ = std::fs::create_dir_all(&base);
        return base;
    }

    let base = dirs::data_dir()
        .unwrap_or_else(|| dirs::home_dir().unwrap_or_else(|| PathBuf::from(".")))
        .join("Estante");
    let _ = std::fs::create_dir_all(&base);
    base
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn font_size_is_clamped_to_readable_range() {
        let mut settings = ReaderSettings::default();
        settings.set_font_size(100.0);
        assert_eq!(settings.font_size, ReaderSettings::MAX_FONT_SIZE);
        settings.set_font_size(1.0);
        assert_eq!(settings.font_size, ReaderSettings::MIN_FONT_SIZE);
        settings.set_font_size(f32::NAN);
        assert_eq!(settings.font_size, ReaderSettings::MIN_FONT_SIZE);
    }

    #[test]
    fn larger_and_smaller_font_step_once() {
        let mut settings = ReaderSettings::default();
        let start = settings.font_size;
        settings.larger_font();
        assert_eq!(settings.font_size, start + ReaderSettings::FONT_STEP);
        settings.smaller_font();
        assert_eq!(settings.font_size, start);
    }

    #[test]
    fn reader_theme_cycles_without_repeating() {
        let mut theme = ReaderTheme::Sepia;
        theme = theme.next();
        assert_eq!(theme, ReaderTheme::Light);
        theme = theme.next();
        assert_eq!(theme, ReaderTheme::Dark);
        theme = theme.next();
        assert_eq!(theme, ReaderTheme::Sepia);
    }

    #[test]
    fn older_configs_receive_new_defaults() {
        let json = r#"{
            "theme": "Dark",
            "reader": {
                "font_size": 20.0,
                "line_height": 1.7,
                "theme": "Sepia",
                "font": "Serif",
                "justify": false
            },
            "zlib_domain": "https://z-lib.gd",
            "zlib_email": "reader@example.com",
            "zlib_password": "secret",
            "download_dir": "C:\\Books",
            "last_book_id": null
        }"#;
        let config: Config = serde_json::from_str(json).expect("old config should load");
        assert!(!config.open_maximized);
        assert_eq!(config.default_sort, crate::library::SortMode::Recent);
        assert_eq!(config.reader.page_width, ReaderWidth::Standard);
        assert_eq!(config.zlib_email, "reader@example.com");
        assert!(config.zlib_user_id.is_empty());
        assert!(config.zlib_user_key.is_empty());
        assert!(config.zlib_auto_sign_in, "older configs opt into the one-time sign in");
    }

    #[test]
    fn storage_defaults_are_empty() {
        let json = r#"{
            "theme": "Dark",
            "reader": {
                "font_size": 20.0,
                "line_height": 1.7,
                "theme": "Sepia",
                "font": "Serif",
                "justify": false
            },
            "zlib_domain": "https://z-lib.gd",
            "zlib_email": "reader@example.com",
            "zlib_password": "secret",
            "download_dir": "C:\\Books",
            "last_book_id": null
        }"#;
        let config: Config = serde_json::from_str(json).expect("old config should load");
        assert!(config.storage_dir.is_empty());
        assert!(config.extra_dirs.is_empty());
    }

    #[test]
    fn saved_session_round_trips_through_the_config_file() {
        let mut config = Config::default();
        config.zlib_user_id = "42".into();
        config.zlib_user_key = "userkey".into();
        config.zlib_email = "reader@example.com".into();

        let json = serde_json::to_string(&config).expect("serialize");
        let restored: Config = serde_json::from_str(&json).expect("deserialize");
        assert_eq!(restored.zlib_user_id, "42");
        assert_eq!(restored.zlib_user_key, "userkey");
        assert_eq!(restored.zlib_email, "reader@example.com");
        assert!(restored.zlib_auto_sign_in);
    }

    #[test]
    fn open_maximized_round_trips() {
        let mut config = Config::default();
        config.open_maximized = true;
        let json = serde_json::to_string(&config).expect("serialize");
        let restored: Config = serde_json::from_str(&json).expect("deserialize");
        assert!(restored.open_maximized);
    }

    #[test]
    fn font_family_toggles() {
        let mut settings = ReaderSettings::default();
        assert_eq!(settings.font, ReaderFont::Serif);
        settings.toggle_font();
        assert_eq!(settings.font, ReaderFont::Sans);
        settings.toggle_font();
        assert_eq!(settings.font, ReaderFont::Serif);
    }

    #[test]
    fn retired_domains_migrate_to_the_current_default() {
        let mut config = Config::default();
        config.zlib_domain = "https://z-lib.gd".into();
        config.migrate();
        assert_eq!(config.zlib_domain, Config::default().zlib_domain);

        let mut empty = Config::default();
        empty.zlib_domain = String::new();
        empty.migrate();
        assert_eq!(empty.zlib_domain, Config::default().zlib_domain);
    }

    #[test]
    fn a_custom_domain_is_left_untouched() {
        let mut config = Config::default();
        config.zlib_domain = "https://my-mirror.example".into();
        config.migrate();
        assert_eq!(config.zlib_domain, "https://my-mirror.example");
    }
}


