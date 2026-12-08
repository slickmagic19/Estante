//! Checking GitHub for a newer Estante and installing it.
//!
//! Estante is a portable app: an update is the release's zip asset, unpacked
//! beside the running executable by a small script that waits for this process
//! to exit first. The version rules live here so they can be tested without a
//! network, and they match the Android half of the project exactly.

use std::path::{Path, PathBuf};

/// Where releases are published.
pub const REPOSITORY: &str = "slickmagic19/Estante";

/// The endpoint that names the newest published release.
pub const LATEST_RELEASE_URL: &str =
    "https://api.github.com/repos/slickmagic19/Estante/releases/latest";

/// The page a person can open in a browser.
pub const RELEASES_PAGE: &str = "https://github.com/slickmagic19/Estante/releases";

/// The version this executable reports.
pub fn current_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

/// One published release, as much of it as the app needs.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Release {
    pub version: String,
    pub tag: String,
    pub notes: String,
    pub assets: Vec<(String, String)>,
    pub page_url: String,
}

impl Release {
    /// The asset for a platform: this build wants the portable `.zip`.
    pub fn asset(&self, extension: &str, must_contain: &str) -> Option<&str> {
        self.assets
            .iter()
            .find(|(name, url)| {
                name.to_lowercase().ends_with(&extension.to_lowercase())
                    && !url.is_empty()
                    && (must_contain.is_empty()
                        || name.to_lowercase().contains(&must_contain.to_lowercase()))
            })
            .map(|(_, url)| url.as_str())
    }
}

/// Whether `candidate` is a version worth installing over `current`.
///
/// Compared part by part as numbers, so `0.10.0` beats `0.9.0`; an unreadable
/// version is never an update, because guessing there is not worth it.
pub fn is_newer(candidate: &str, current: &str) -> bool {
    let left = numbers(candidate);
    let right = numbers(current);
    if left.is_empty() || right.is_empty() {
        return false;
    }
    let length = left.len().max(right.len());
    for index in 0..length {
        let a = *left.get(index).unwrap_or(&0);
        let b = *right.get(index).unwrap_or(&0);
        if a != b {
            return a > b;
        }
    }
    false
}

/// `v0.2.0` and `0.2.0` both read as `[0, 2, 0]`; anything else reads as nothing.
pub fn numbers(version: &str) -> Vec<u32> {
    let cleaned = version.trim().trim_start_matches(['v', 'V']);
    let head: String = cleaned
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == '.')
        .collect();
    let head = head.trim_matches('.');
    if head.is_empty() {
        return Vec::new();
    }
    head.split('.')
        .map(|part| part.parse::<u32>().ok())
        .collect::<Option<Vec<u32>>>()
        .unwrap_or_default()
}

/// Read the newest-release payload from GitHub.
pub fn parse_release(json: &str) -> Option<Release> {
    let body: serde_json::Value = serde_json::from_str(json).ok()?;
    let tag = body.get("tag_name")?.as_str()?.to_string();
    let version = tag.trim().trim_start_matches(['v', 'V']).to_string();
    if version.is_empty() {
        return None;
    }
    let assets = body
        .get("assets")
        .and_then(|value| value.as_array())
        .map(|items| {
            items
                .iter()
                .filter_map(|item| {
                    let name = item.get("name")?.as_str()?.to_string();
                    let url = item.get("browser_download_url")?.as_str()?.to_string();
                    (!url.is_empty()).then_some((name, url))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default();
    Some(Release {
        version,
        tag,
        notes: body
            .get("body")
            .and_then(|value| value.as_str())
            .unwrap_or_default()
            .to_string(),
        assets,
        page_url: body
            .get("html_url")
            .and_then(|value| value.as_str())
            .unwrap_or(RELEASES_PAGE)
            .to_string(),
    })
}

/// Ask GitHub for the newest release.
pub async fn check() -> Result<Release, String> {
    let client = reqwest::Client::builder()
        .user_agent(format!("Estante-Desktop-Updater/{}", current_version()))
        .build()
        .map_err(|error| error.to_string())?;
    let response = client
        .get(LATEST_RELEASE_URL)
        .header("Accept", "application/vnd.github+json")
        .send()
        .await
        .map_err(|error| format!("Could not reach GitHub: {error}"))?;
    if !response.status().is_success() {
        return Err(format!("GitHub answered {}", response.status()));
    }
    let text = response.text().await.map_err(|error| error.to_string())?;
    parse_release(&text).ok_or_else(|| "GitHub did not answer with a release.".to_string())
}

/// Download the release's portable zip into the temp directory.
pub async fn download_running_zip(release: &Release) -> Result<PathBuf, String> {
    let url = release
        .asset(".zip", "windows")
        .or_else(|| release.asset(".zip", ""))
        .ok_or_else(|| "This release has no Windows build.".to_string())?;
    let client = reqwest::Client::builder()
        .user_agent(format!("Estante-Desktop-Updater/{}", current_version()))
        .build()
        .map_err(|error| error.to_string())?;
    let bytes = client
        .get(url)
        .send()
        .await
        .map_err(|error| format!("Download failed: {error}"))?
        .bytes()
        .await
        .map_err(|error| format!("Download failed: {error}"))?;
    if bytes.len() < 1024 || &bytes[..2] != b"PK" {
        return Err("The download was not an Estante build.".to_string());
    }
    let path = std::env::temp_dir().join(format!("estante-{}-update.zip", release.version));
    std::fs::write(&path, &bytes).map_err(|error| format!("Could not save the update: {error}"))?;
    Ok(path)
}

/// Unpack the zip beside the running executable and hand over to a helper that
/// swaps the files once this process has exited.
///
/// Windows will not let a running executable be replaced, so the copy has to
/// happen after the app closes: the helper waits, copies, and starts Estante
/// again.
pub fn install_zip(zip: &Path, release: &Release) -> Result<(), String> {
    let exe = std::env::current_exe().map_err(|error| error.to_string())?;
    let app_dir = exe
        .parent()
        .ok_or_else(|| "Could not find the application folder.".to_string())?
        .to_path_buf();
    let staging = std::env::temp_dir().join(format!("estante-{}-staging", release.version));
    if staging.exists() {
        std::fs::remove_dir_all(&staging).map_err(|error| error.to_string())?;
    }
    std::fs::create_dir_all(&staging).map_err(|error| error.to_string())?;
    extract_zip(zip, &staging)?;

    // Zip files usually wrap everything in one folder; use whatever holds the exe.
    let source = find_exe_dir(&staging).unwrap_or(staging);
    let script = std::env::temp_dir().join("estante-update.cmd");
    let script_body = format!(
        "@echo off\r\n\
         ping -n 3 127.0.0.1 >nul\r\n\
         robocopy \"{source}\" \"{target}\" /E /NFL /NDL /NJH /NJS /NP >nul\r\n\
         start \"\" \"{exe}\"\r\n\
         del \"%~f0\"\r\n",
        source = source.display(),
        target = app_dir.display(),
        exe = exe.display(),
    );
    std::fs::write(&script, script_body).map_err(|error| error.to_string())?;

    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const DETACHED_PROCESS: u32 = 0x0000_0008;
        std::process::Command::new("cmd")
            .arg("/c")
            .arg(&script)
            .creation_flags(DETACHED_PROCESS)
            .spawn()
            .map_err(|error| format!("Could not start the updater: {error}"))?;
    }
    #[cfg(not(windows))]
    {
        let _ = script_body;
        return Err("Installing an update this way is Windows only.".to_string());
    }
    Ok(())
}

/// Extract every file in `zip` into `target`.
fn extract_zip(zip: &Path, target: &Path) -> Result<(), String> {
    let file = std::fs::File::open(zip).map_err(|error| error.to_string())?;
    let mut archive = zip::ZipArchive::new(file).map_err(|error| error.to_string())?;
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index).map_err(|error| error.to_string())?;
        let Some(relative) = entry.enclosed_name() else {
            continue;
        };
        let destination = target.join(relative);
        if entry.is_dir() {
            std::fs::create_dir_all(&destination).map_err(|error| error.to_string())?;
            continue;
        }
        if let Some(parent) = destination.parent() {
            std::fs::create_dir_all(parent).map_err(|error| error.to_string())?;
        }
        let mut out = std::fs::File::create(&destination).map_err(|error| error.to_string())?;
        std::io::copy(&mut entry, &mut out).map_err(|error| error.to_string())?;
    }
    Ok(())
}

/// The folder inside the staging area that holds `estante.exe`.
fn find_exe_dir(root: &Path) -> Option<PathBuf> {
    if root.join("estante.exe").is_file() {
        return Some(root.to_path_buf());
    }
    let entries = std::fs::read_dir(root).ok()?;
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            if path.join("estante.exe").is_file() {
                return Some(path);
            }
            if let Some(found) = find_exe_dir(&path) {
                return Some(found);
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_later_version_is_newer() {
        assert!(is_newer("0.2.0", "0.1.0"));
        assert!(is_newer("v0.2.1", "0.2.0"));
        assert!(is_newer("1.0.0", "0.99.9"));
        assert!(is_newer("0.10.0", "0.9.0"));
    }

    #[test]
    fn the_same_or_an_older_version_is_not_an_update() {
        assert!(!is_newer("0.1.0", "0.1.0"));
        assert!(!is_newer("v0.1.0", "0.1.0"));
        assert!(!is_newer("0.0.9", "0.1.0"));
        assert!(!is_newer("", "0.1.0"));
        assert!(!is_newer("latest", "0.1.0"));
    }

    #[test]
    fn a_release_payload_becomes_a_version_and_its_assets() {
        let json = r#"{
            "tag_name": "v0.2.0",
            "body": "Skeletons, pagination, updates.",
            "html_url": "https://github.com/slickmagic19/Estante/releases/tag/v0.2.0",
            "assets": [
                {"name": "Estante-v0.2.0-windows-x64-portable.zip", "browser_download_url": "https://example.test/win.zip"},
                {"name": "Estante-v0.2.0-android.apk", "browser_download_url": "https://example.test/app.apk"}
            ]
        }"#;
        let release = parse_release(json).expect("release");
        assert_eq!(release.version, "0.2.0");
        assert_eq!(release.tag, "v0.2.0");
        assert!(release.notes.contains("Skeletons"));
        assert_eq!(
            release.asset(".zip", "windows"),
            Some("https://example.test/win.zip")
        );
        assert_eq!(release.asset(".apk", "estante"), Some("https://example.test/app.apk"));
    }

    #[test]
    fn a_payload_without_a_version_is_refused() {
        assert!(parse_release("").is_none());
        assert!(parse_release("<html>rate limited</html>").is_none());
        assert!(parse_release(r#"{"name":"no tag"}"#).is_none());
    }
}
