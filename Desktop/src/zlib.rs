use serde::Deserialize;
use serde_json::Value;
use std::path::Path;

const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
const LOGIN_PATH: &str = "/eapi/user/login";
const SEARCH_PATH: &str = "/eapi/book/search";

#[derive(Debug, Clone, Default)]
pub struct SearchOptions {
    pub page: i32,
    pub count: i32,
    pub extensions: Vec<String>,
    pub exact: bool,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub struct SearchBook {
    pub id: String,
    pub hash: String,
    pub title: String,
    pub author: String,
    pub year: String,
    pub language: String,
    pub cover: String,
    pub extension: String,
    pub size: String,
    pub download_url: String,
}

#[derive(Debug, Clone)]
pub struct SearchResult {
    pub books: Vec<SearchBook>,
    pub page: i32,
    pub total_pages: i32,
}

#[derive(Debug, thiserror::Error)]
pub enum ZlibError {
    #[error("network error: {0}")]
    Network(#[from] reqwest::Error),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
    #[error("not logged in")]
    NotLoggedIn,
    #[error("login failed: {0}")]
    LoginFailed(String),
    #[error("search failed: {0}")]
    SearchFailed(String),
    #[error("download failed: {0}")]
    DownloadFailed(String),
}

pub struct ZlibClient {
    domain: String,
    email: String,
    password: String,
    http: reqwest::Client,
    cookies: Vec<(String, String)>,
    logged_in: bool,
}

impl ZlibClient {
    pub fn new(domain: impl Into<String>, email: impl Into<String>, password: impl Into<String>) -> Self {
        let http = reqwest::Client::builder()
            .user_agent(USER_AGENT)
            .build()
            .expect("http client");
        Self {
            domain: normalize_domain(&domain.into()),
            email: email.into(),
            password: password.into(),
            http,
            cookies: Vec::new(),
            logged_in: false,
        }
    }

    /// Build a client that already carries a session saved from a previous
    /// launch. Requests made through it never sign in again.
    pub fn with_session(
        domain: impl Into<String>,
        email: impl Into<String>,
        password: impl Into<String>,
        user_id: impl Into<String>,
        user_key: impl Into<String>,
    ) -> Self {
        let mut client = Self::new(domain, email, password);
        client.set_session(user_id, user_key);
        client
    }

    /// Restore the session cookies without any network round trip.
    pub fn set_session(&mut self, user_id: impl Into<String>, user_key: impl Into<String>) {
        let user_id = user_id.into();
        let user_key = user_key.into();
        self.clear_session();
        if !user_id.trim().is_empty() && !user_key.trim().is_empty() {
            self.cookies.push(("remix_userid".into(), user_id));
            self.cookies.push(("remix_userkey".into(), user_key));
            self.logged_in = true;
        }
    }

    pub fn clear_session(&mut self) {
        self.cookies.retain(|(name, _)| {
            name != "remix_userid" && name != "remix_userkey"
        });
        self.logged_in = false;
    }

    pub fn is_logged_in(&self) -> bool {
        self.logged_in
    }

    /// The cookie pair worth persisting so the next launch can skip the login
    /// form entirely.
    pub fn session(&self) -> Option<(String, String)> {
        let mut user_id = None;
        let mut user_key = None;
        for (name, value) in &self.cookies {
            match name.as_str() {
                "remix_userid" => user_id = Some(value.clone()),
                "remix_userkey" => user_key = Some(value.clone()),
                _ => {}
            }
        }
        match (user_id, user_key) {
            (Some(user_id), Some(user_key)) if !user_id.is_empty() && !user_key.is_empty() => {
                Some((user_id, user_key))
            }
            _ => None,
        }
    }

    /// Sign in only when there is no usable session yet.
    pub async fn ensure_login(&mut self) -> Result<(), ZlibError> {
        if self.logged_in && self.session().is_some() {
            return Ok(());
        }
        self.login().await
    }

    fn cookie_header(&self) -> String {
        self.cookies
            .iter()
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ")
    }

    fn auth(&self, mut req: reqwest::RequestBuilder) -> reqwest::RequestBuilder {
        req = req.header("source", "android").header("Accept", "application/json");
        for (k, v) in &self.cookies {
            req = req.header(k, v);
        }
        let cookie = self.cookie_header();
        if !cookie.is_empty() {
            req = req.header("Cookie", cookie);
        }
        req
    }

    pub async fn login(&mut self) -> Result<(), ZlibError> {
        if self.email.is_empty() || self.password.is_empty() {
            return Err(ZlibError::LoginFailed("missing email or password".into()));
        }
        let url = format!("{}{}", self.domain, LOGIN_PATH);
        let resp = self
            .http
            .post(&url)
            .form(&[
                ("email", self.email.as_str()),
                ("password", self.password.as_str()),
            ])
            .send()
            .await?;
        let parsed: LoginResponse = resp.json().await?;
        if parsed.success != 1 {
            return Err(ZlibError::LoginFailed(if parsed.error.is_empty() {
                "login rejected".into()
            } else {
                parsed.error
            }));
        }
        let key = if !parsed.user.remix_userkey.is_empty() {
            parsed.user.remix_userkey
        } else {
            parsed.user.legacy_remix_key
        };
        let uid = value_to_string(&parsed.user.id);
        if uid.is_empty() || key.is_empty() {
            return Err(ZlibError::LoginFailed("no credentials".into()));
        }
        // Replace any stale cookies so repeated sign-ins do not duplicate them.
        self.clear_session();
        self.cookies.push(("remix_userid".into(), uid));
        self.cookies.push(("remix_userkey".into(), key));
        self.logged_in = true;
        Ok(())
    }

    pub async fn search(&self, query: &str, opts: &SearchOptions) -> Result<SearchResult, ZlibError> {
        if !self.logged_in {
            return Err(ZlibError::NotLoggedIn);
        }
        let page = if opts.page <= 0 { 1 } else { opts.page };
        let count = opts.count.clamp(1, 50);
        let mut form: Vec<(String, String)> = vec![
            ("message".into(), query.to_string()),
            ("page".into(), page.to_string()),
            ("limit".into(), count.to_string()),
        ];
        if opts.exact {
            form.push(("e".into(), "1".into()));
        }
        for ext in &opts.extensions {
            form.push(("extensions[]".into(), ext.to_lowercase()));
        }
        let url = format!("{}{}", self.domain, SEARCH_PATH);
        let resp = self
            .auth(self.http.post(&url))
            .form(&form)
            .send()
            .await?;
        let parsed: SearchResponse = resp.json().await?;
        if parsed.success != 1 {
            return Err(ZlibError::SearchFailed(if parsed.error.is_empty() {
                "search rejected".into()
            } else {
                parsed.error
            }));
        }
        let books = parsed.books.iter().map(|b| map_eapi_book(b, &self.domain)).collect();
        Ok(SearchResult {
            books,
            page: if parsed.pagination.current == 0 { page } else { parsed.pagination.current },
            total_pages: parsed.pagination.total_pages,
        })
    }

    /// Resolve the real file URL for a book. The `/file` endpoint answers with
    /// JSON carrying `file.downloadLink`; mirrors that stream the file directly
    /// fall back to the original URL.
    pub async fn resolve_download_url(&self, book: &SearchBook) -> Result<String, ZlibError> {
        if !self.logged_in {
            return Err(ZlibError::NotLoggedIn);
        }
        if book.download_url.is_empty() {
            return Err(ZlibError::DownloadFailed("missing url".into()));
        }
        let resp = self.auth(self.http.get(&book.download_url)).send().await?;
        if !resp.status().is_success() {
            return Err(ZlibError::DownloadFailed(format!("http {}", resp.status())));
        }
        let bytes = resp.bytes().await?;
        if looks_like_json(&bytes) {
            let value: Value = serde_json::from_slice(&bytes)
                .map_err(|e| ZlibError::DownloadFailed(format!("invalid json: {e}")))?;
            let link = download_link(&value)
                .ok_or_else(|| ZlibError::DownloadFailed("no download link in response".into()))?;
            Ok(absolutize(&self.domain, link))
        } else {
            Ok(book.download_url.clone())
        }
    }

    /// Download a book, streaming the response and reporting progress (0.0..=1.0)
    /// as bytes arrive. The final file is validated and written to `dest_dir`.
    pub async fn download_stream(
        &self,
        book: &SearchBook,
        dest_dir: impl AsRef<Path>,
        on_progress: impl Fn(f32),
    ) -> Result<std::path::PathBuf, ZlibError> {
        if !self.logged_in {
            return Err(ZlibError::NotLoggedIn);
        }
        on_progress(0.02);
        let link = self.resolve_download_url(book).await?;

        let mut resp = self.auth(self.http.get(&link)).send().await?;
        if !resp.status().is_success() {
            return Err(ZlibError::DownloadFailed(format!("http {}", resp.status())));
        }
        let total = resp.content_length().unwrap_or(0);
        let mut bytes: Vec<u8> = Vec::new();
        let mut downloaded: u64 = 0;
        while let Some(chunk) = resp.chunk().await? {
            downloaded += chunk.len() as u64;
            bytes.extend_from_slice(&chunk);
            if total > 0 {
                on_progress((downloaded as f64 / total as f64).clamp(0.0, 1.0) as f32);
            } else {
                on_progress(0.5);
            }
        }
        on_progress(1.0);

        if bytes.is_empty() {
            return Err(ZlibError::DownloadFailed("empty response".into()));
        }
        let ext = if book.extension.is_empty() { "bin" } else { &book.extension.to_lowercase() };
        // Catch the common failure mode (an HTML/JSON error page saved as .epub)
        // early with a clear message instead of a cryptic zip error at open time.
        if ext == "epub" && !bytes.starts_with(b"PK") {
            return Err(ZlibError::DownloadFailed(
                "downloaded file is not a valid EPUB (missing ZIP signature)".into(),
            ));
        }

        let dest = dest_dir.as_ref();
        std::fs::create_dir_all(dest)?;
        let path = dest.join(sanitize_filename(&format!("{}.{}", book.title, ext)));
        std::fs::write(&path, &bytes)?;
        Ok(path)
    }

    pub async fn download(&self, book: &SearchBook, dest_dir: impl AsRef<Path>) -> Result<std::path::PathBuf, ZlibError> {
        self.download_stream(book, dest_dir, |_| {}).await
    }

    /// Fetch arbitrary bytes (e.g. a cover image) with the session cookies.
    pub async fn fetch_bytes(&self, url: &str) -> Result<Vec<u8>, ZlibError> {
        let resp = self.auth(self.http.get(url)).send().await?;
        if !resp.status().is_success() {
            return Err(ZlibError::DownloadFailed(format!("http {}", resp.status())));
        }
        Ok(resp.bytes().await?.to_vec())
    }
}

fn normalize_domain(domain: &str) -> String {
    domain.trim().trim_end_matches('/').to_string()
}

/// Whether a buffer's first non-whitespace byte is `{`, i.e. a JSON object.
fn looks_like_json(bytes: &[u8]) -> bool {
    bytes
        .iter()
        .find(|b| !b.is_ascii_whitespace())
        .map(|b| *b == b'{')
        .unwrap_or(false)
}

/// Pull the real file URL out of a `/file` JSON response. The mobile API nests
/// it under `file.downloadLink`; older shapes use a top-level field.
fn download_link(value: &Value) -> Option<&str> {
    let file = value.get("file");
    for candidate in [
        file.and_then(|f| f.get("downloadLink")).and_then(|s| s.as_str()),
        value.get("downloadLink").and_then(|s| s.as_str()),
        value.get("url").and_then(|s| s.as_str()),
        value.get("link").and_then(|s| s.as_str()),
    ] {
        if let Some(link) = candidate {
            if !link.is_empty() {
                return Some(link);
            }
        }
    }
    None
}

fn absolutize(domain: &str, url: &str) -> String {
    if url.starts_with('/') {
        format!("{domain}{url}")
    } else {
        url.to_string()
    }
}

fn sanitize_filename(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if (c as u32) < 0x20 => ' ',
            c => c,
        })
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() { "book".into() } else { trimmed.chars().take(150).collect() }
}

fn value_to_string(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn map_eapi_book(item: &EapiBook, domain: &str) -> SearchBook {
    let id = value_to_string(&item.id);
    let size = if !item.filesize_string.is_empty() { item.filesize_string.clone() } else { value_to_string(&item.filesize) };
    let download_url = if !id.is_empty() && !item.hash.is_empty() {
        format!("{}/eapi/book/{}/{}/file", domain, id, item.hash)
    } else {
        item.dl.clone()
    };
    SearchBook {
        id,
        hash: item.hash.clone(),
        title: item.title.clone(),
        author: item.author.clone(),
        year: value_to_string(&item.year),
        language: item.language.clone(),
        cover: item.cover.clone(),
        extension: item.extension.clone(),
        size,
        download_url,
    }
}

#[derive(Debug, Deserialize)]
struct LoginResponse {
    success: i32,
    #[serde(default)]
    error: String,
    #[serde(default)]
    user: LoginUser,
}

#[derive(Debug, Deserialize, Default)]
struct LoginUser {
    #[serde(default)]
    id: Value,
    #[serde(default, rename = "remix_userkey")]
    remix_userkey: String,
    #[serde(default, rename = "remix_user_key")]
    legacy_remix_key: String,
}

#[derive(Debug, Deserialize)]
struct SearchResponse {
    success: i32,
    #[serde(default)]
    error: String,
    #[serde(default)]
    books: Vec<EapiBook>,
    #[serde(default)]
    pagination: EapiPagination,
}

#[derive(Debug, Deserialize, Default)]
struct EapiPagination {
    #[serde(default)]
    current: i32,
    #[serde(default, rename = "total_pages")]
    total_pages: i32,
}

#[derive(Debug, Deserialize)]
struct EapiBook {
    #[serde(default)] id: Value,
    #[serde(default)] hash: String,
    #[serde(default)] title: String,
    #[serde(default)] author: String,
    #[serde(default)] year: Value,
    #[serde(default)] language: String,
    #[serde(default)] cover: String,
    #[serde(default)] extension: String,
    #[serde(default, rename = "filesizeString")] filesize_string: String,
    #[serde(default)] filesize: Value,
    #[serde(default)] dl: String,
}

pub mod isbn {
    pub fn normalize(value: &str) -> String {
        value.chars().filter(|c| c.is_ascii_digit() || *c == 'X' || *c == 'x').collect::<String>().to_uppercase()
    }
    pub fn valid_isbn13(value: &str) -> bool {
        let v = normalize(value);
        if v.len() != 13 || !v.bytes().all(|b| b.is_ascii_digit()) { return false; }
        let sum: u32 = v.bytes().enumerate().map(|(i, b)| (b - b'0') as u32 * if i % 2 == 1 { 3 } else { 1 }).sum();
        sum % 10 == 0
    }
    pub fn valid_isbn10(value: &str) -> bool {
        let v = normalize(value);
        let bytes = v.as_bytes();
        if bytes.len() != 10 { return false; }
        let mut sum = 0u32;
        for i in 0..9 {
            let b = bytes[i];
            if !b.is_ascii_digit() { return false; }
            sum += (b - b'0') as u32 * (10 - i as u32);
        }
        let check = bytes[9];
        let cv = if check == b'X' { 10 } else if check.is_ascii_digit() { (check - b'0') as u32 } else { return false; };
        (sum + cv) % 11 == 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn isbn13() { assert!(isbn::valid_isbn13("9780306406157")); assert!(!isbn::valid_isbn13("9780306406158")); }
    #[test]
    fn isbn10() { assert!(isbn::valid_isbn10("0306406152")); assert!(isbn::valid_isbn10("043942089X")); }
    #[test]
    fn sanitize() { assert_eq!(sanitize_filename("A/B:C"), "A_B_C"); }

    #[test]
    fn saved_session_restores_without_logging_in() {
        let client = ZlibClient::with_session(
            "https://z-lib.gd",
            "reader@example.com",
            "secret",
            "42",
            "userkey",
        );
        assert!(client.is_logged_in());
        assert_eq!(
            client.session(),
            Some(("42".to_string(), "userkey".to_string()))
        );
        assert_eq!(client.cookie_header(), "remix_userid=42; remix_userkey=userkey");
    }

    #[test]
    fn empty_session_stays_signed_out() {
        let client = ZlibClient::with_session("https://z-lib.gd", "a@b.c", "secret", "", "");
        assert!(!client.is_logged_in());
        assert!(client.session().is_none());
    }

    #[test]
    fn clear_session_forgets_the_cookies() {
        let mut client = ZlibClient::with_session("https://z-lib.gd", "a@b.c", "secret", "42", "k");
        client.clear_session();
        assert!(!client.is_logged_in());
        assert!(client.session().is_none());
        assert!(client.cookie_header().is_empty());
    }

    #[test]
    fn json_detection_ignores_leading_whitespace() {
        assert!(looks_like_json(b"  {\"a\":1}"));
        assert!(!looks_like_json(b"PK\x03\x04zip"));
        assert!(!looks_like_json(b"   "));
    }

    #[test]
    fn download_link_is_read_from_the_file_response() {
        let nested: Value = serde_json::from_str(
            r#"{"success":1,"file":{"downloadLink":"https://cdn.example/dl/abc","allowDownload":true}}"#,
        )
        .unwrap();
        assert_eq!(download_link(&nested), Some("https://cdn.example/dl/abc"));

        let top: Value = serde_json::from_str(r#"{"success":1,"downloadLink":"/dl/xyz"}"#).unwrap();
        assert_eq!(download_link(&top), Some("/dl/xyz"));

        let empty: Value = serde_json::from_str(r#"{"success":1,"file":{}}"#).unwrap();
        assert_eq!(download_link(&empty), None);
    }

    #[test]
    fn absolutize_only_prefixes_relative_links() {
        assert_eq!(absolutize("https://z-lib.gd", "/dl/1"), "https://z-lib.gd/dl/1");
        assert_eq!(absolutize("https://z-lib.gd", "https://cdn/x"), "https://cdn/x");
    }
}