use crate::config::base_dir;
use std::path::PathBuf;
use uuid::Uuid;

pub fn covers_dir() -> PathBuf {
    let dir = base_dir().join("covers");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

pub fn cover_path(id: Uuid) -> PathBuf {
    covers_dir().join(format!("{id}.img"))
}

/// Persist raw cover bytes (any image format).
pub fn save_cover(id: Uuid, bytes: &[u8]) -> Option<PathBuf> {
    let path = cover_path(id);
    std::fs::write(&path, bytes).ok()?;
    Some(path)
}

fn mime_for(bytes: &[u8]) -> &'static str {
    if bytes.starts_with(&[0x89, b'P', b'N', b'G']) {
        "image/png"
    } else if bytes.starts_with(&[0xFF, 0xD8]) {
        "image/jpeg"
    } else if bytes.starts_with(b"GIF8") {
        "image/gif"
    } else if bytes.starts_with(b"RIFF") {
        "image/webp"
    } else {
        "image/png"
    }
}

/// Convert a cover file into a `data:` URI usable as an `<img src>`.
pub fn data_uri(path: &str) -> Option<String> {
    let bytes = std::fs::read(path).ok()?;
    if bytes.is_empty() {
        return None;
    }
    let mime = mime_for(&bytes);
    let b64 = base64::Engine::encode(&base64::engine::general_purpose::STANDARD, &bytes);
    Some(format!("data:{mime};base64,{b64}"))
}

/// Build a `data:` URI from in-memory bytes with an explicit MIME type (used for
/// rendered PDF page images).
pub fn data_uri_bytes(mime: &str, bytes: &[u8]) -> String {
    let b64 = base64::Engine::encode(&base64::engine::general_purpose::STANDARD, bytes);
    format!("data:{mime};base64,{b64}")
}

/// Low-saturation tonal gradient pairs for books without artwork. They stay
/// inside the neutral Astryx palette instead of competing with real covers.
const GRADIENTS: [(&str, &str); 8] = [
    ("#4A4A4A", "#262626"),
    ("#454B54", "#24282E"),
    ("#4D4640", "#29241F"),
    ("#3F4A47", "#202724"),
    ("#4C4751", "#27242B"),
    ("#4E4A3F", "#28251E"),
    ("#3F4652", "#1F232A"),
    ("#4B4242", "#272020"),
];

/// Deterministic two-color gradient (hex) derived from a seed string, used as a
/// CSS fallback when a book has no cover.
pub fn gradient_hex(seed: &str) -> (String, String) {
    let mut h: u64 = 1469598103934665603;
    for b in seed.bytes() {
        h ^= b as u64;
        h = h.wrapping_mul(1099511628211);
    }
    let (a, b) = GRADIENTS[(h as usize) % GRADIENTS.len()];
    (a.to_string(), b.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gradient_is_deterministic_and_well_formed() {
        let first = gradient_hex("The Left Hand of Darkness");
        let second = gradient_hex("The Left Hand of Darkness");
        assert_eq!(first, second);
        assert!(first.0.starts_with('#') && first.0.len() == 7);
        assert!(first.1.starts_with('#') && first.1.len() == 7);
    }

    #[test]
    fn different_titles_can_get_different_gradients() {
        let seeds = ["Dune", "Piranesi", "Beloved", "Solaris", "Ulysses", "Middlemarch"];
        let unique: std::collections::HashSet<_> = seeds.iter().map(|s| gradient_hex(s)).collect();
        assert!(unique.len() > 1);
    }
}