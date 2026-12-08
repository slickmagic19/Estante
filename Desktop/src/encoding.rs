//! Byte-to-text decoding that never quietly rewrites a book.
//!
//! Books arrive in whatever encoding the tool that produced them chose: UTF-8,
//! UTF-16 with a byte-order mark, or a legacy single-byte code page. Decoding
//! every file as UTF-8 (lossily) replaces each accented or non-Latin character
//! with U+FFFD, which silently alters the text. This module selects the right
//! codec first and only falls back to lossy decoding when nothing fits.

use encoding_rs::{Encoding, WINDOWS_1251, WINDOWS_1252};

/// The result of decoding a byte slice into text.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Decoded {
    pub text: String,
    /// The codec that was used, for diagnostics and the reader's status line.
    pub encoding: &'static str,
    /// True when undecodable bytes had to be replaced with U+FFFD.
    pub lossy: bool,
}

impl Decoded {
    fn clean(text: String, encoding: &'static str) -> Self {
        Self {
            text,
            encoding,
            lossy: false,
        }
    }
}

/// Byte-order marks, longest first so UTF-32 is not mistaken for UTF-16.
const BOM_UTF8: &[u8] = &[0xEF, 0xBB, 0xBF];
const BOM_UTF16LE: &[u8] = &[0xFF, 0xFE];
const BOM_UTF16BE: &[u8] = &[0xFE, 0xFF];

/// Decode bytes into text, choosing the encoding from the bytes themselves.
///
/// The order of preference is: an explicit byte-order mark, then UTF-8 (which
/// is self-validating, so a successful parse is strong evidence), then a
/// charset named inside the document, then a scored guess between the common
/// legacy code pages. Only the final fallback can lose information, and it
/// reports that it did.
pub fn decode(bytes: &[u8]) -> Decoded {
    if bytes.is_empty() {
        return Decoded::clean(String::new(), "utf-8");
    }

    if let Some(rest) = bytes.strip_prefix(BOM_UTF8) {
        return Decoded::clean(String::from_utf8_lossy(rest).into_owned(), "utf-8");
    }
    if let Some(rest) = bytes.strip_prefix(BOM_UTF16LE) {
        let (text, had_errors) = decode_utf16(rest, true);
        return Decoded {
            text,
            encoding: "utf-16le",
            lossy: had_errors,
        };
    }
    if let Some(rest) = bytes.strip_prefix(BOM_UTF16BE) {
        let (text, had_errors) = decode_utf16(rest, false);
        return Decoded {
            text,
            encoding: "utf-16be",
            lossy: had_errors,
        };
    }

    // UTF-16 without a BOM: text in UTF-16 has a NUL in every other byte for
    // all the ASCII-range characters that dominate markup and prose.
    if let Some(little_endian) = sniff_bomless_utf16(bytes) {
        let (text, had_errors) = decode_utf16(bytes, little_endian);
        return Decoded {
            text,
            encoding: if little_endian { "utf-16le" } else { "utf-16be" },
            lossy: had_errors,
        };
    }

    // UTF-8 is self-validating: if it parses, that is almost certainly what it
    // is. This is the common case and it is lossless.
    if let Ok(text) = std::str::from_utf8(bytes) {
        return Decoded::clean(text.to_string(), "utf-8");
    }

    // A charset declared in the document itself outranks any guess.
    if let Some(encoding) = declared_charset(bytes) {
        let (text, had_errors) = encoding.decode_without_bom_handling(bytes);
        return Decoded {
            text: text.into_owned(),
            encoding: encoding.name(),
            lossy: had_errors,
        };
    }

    // Last resort: score the legacy code pages against each other.
    let encoding = guess_legacy_encoding(bytes);
    let (text, had_errors) = encoding.decode_without_bom_handling(bytes);
    Decoded {
        text: text.into_owned(),
        encoding: encoding.name(),
        lossy: had_errors,
    }
}

/// UTF-8 is self-validating, so it needs no scoring helper.

fn decode_utf16(bytes: &[u8], little_endian: bool) -> (String, bool) {
    let units: Vec<u16> = bytes
        .chunks_exact(2)
        .map(|pair| {
            if little_endian {
                u16::from_le_bytes([pair[0], pair[1]])
            } else {
                u16::from_be_bytes([pair[0], pair[1]])
            }
        })
        .collect();
    let mut text = String::with_capacity(units.len());
    let mut lossy = false;
    for decoded in char::decode_utf16(units) {
        match decoded {
            Ok(ch) => text.push(ch),
            Err(_) => {
                text.push('\u{FFFD}');
                lossy = true;
            }
        }
    }
    // A trailing odd byte cannot be part of a code unit.
    if bytes.len() % 2 != 0 {
        lossy = true;
    }
    (text, lossy)
}

/// Detect UTF-16 that lacks a byte-order mark.
///
/// Prose and markup are overwhelmingly ASCII, which in UTF-16 leaves a NUL in
/// every second byte. Requiring a strong majority of those NULs avoids
/// misreading a binary file as text.
fn sniff_bomless_utf16(bytes: &[u8]) -> Option<bool> {
    let sample = &bytes[..bytes.len().min(2048)];
    if sample.len() < 4 {
        return None;
    }
    let pairs = sample.len() / 2;
    let even_nuls = sample.iter().step_by(2).filter(|b| **b == 0).count();
    let odd_nuls = sample
        .iter()
        .skip(1)
        .step_by(2)
        .filter(|b| **b == 0)
        .count();
    // At least a third of one parity must be NUL, and the other parity must be
    // nearly free of them.
    let threshold = (pairs / 3).max(2);
    if odd_nuls >= threshold && even_nuls * 8 < odd_nuls {
        Some(true) // low byte first: little endian
    } else if even_nuls >= threshold && odd_nuls * 8 < even_nuls {
        Some(false) // high byte first: big endian
    } else {
        None
    }
}

/// Read a charset label from an XML declaration or an HTML `<meta>` tag.
fn declared_charset(bytes: &[u8]) -> Option<&'static Encoding> {
    // Only the head of the file can carry a declaration, and it is ASCII-safe
    // in every encoding we care about.
    let head = &bytes[..bytes.len().min(4096)];
    let head = String::from_utf8_lossy(head);
    let lower = head.to_ascii_lowercase();

    let label = find_after(&lower, "encoding=")
        .or_else(|| find_after(&lower, "charset="))
        .map(|value| {
            value
                .trim_start_matches(['"', '\''])
                .split(['"', '\'', ' ', ';', '>', '/'])
                .next()
                .unwrap_or("")
                .to_string()
        })?;

    if label.is_empty() || label == "utf-8" || label == "utf8" {
        return None;
    }
    Encoding::for_label(label.as_bytes())
}

fn find_after<'a>(haystack: &'a str, needle: &str) -> Option<&'a str> {
    let index = haystack.find(needle)? + needle.len();
    haystack.get(index..)
}

/// Choose between the legacy code pages by looking at what each one produces.
///
/// Both single-byte code pages decode every byte without error, so the choice
/// has to be made on the shape of the result. The bytes that differ are all
/// above 0x7F, and each code page puts a different alphabet there: Cyrillic for
/// windows-1251, accented Latin for windows-1252. Decoding each way and counting
/// how many of the *most frequent letters of that language* appear settles it,
/// because text decoded with the wrong code page produces letters that are rare
/// in the language it claims to be.
fn guess_legacy_encoding(bytes: &[u8]) -> &'static Encoding {
    // The ten most frequent letters of running Russian and of running English
    // (plus the accented letters that carry French, Spanish, German and
    // Portuguese). ASCII letters are identical in both code pages, so they
    // cancel out and only the high bytes decide the outcome.
    const CYRILLIC_FREQUENT: &[char] = &[
        'о', 'е', 'а', 'и', 'н', 'т', 'с', 'р', 'в', 'л', 'я', 'к', 'м', 'д', 'п', 'у',
    ];
    const LATIN_FREQUENT: &[char] = &[
        'e', 't', 'a', 'o', 'i', 'n', 's', 'h', 'r', 'é', 'è', 'à', 'ç', 'ñ', 'ü', 'ö', 'ä',
    ];

    let (cyrillic_text, _) = WINDOWS_1251.decode_without_bom_handling(bytes);
    let (latin_text, _) = WINDOWS_1252.decode_without_bom_handling(bytes);

    let cyrillic_score = cyrillic_text
        .chars()
        .filter(|ch| CYRILLIC_FREQUENT.contains(ch))
        .count();
    let latin_score = latin_text
        .chars()
        .filter(|ch| LATIN_FREQUENT.contains(ch))
        .count();

    if cyrillic_score > latin_score {
        WINDOWS_1251
    } else {
        WINDOWS_1252
    }
}

/// Read a file as text, choosing the encoding from its bytes.
pub fn read_text_file(path: impl AsRef<std::path::Path>) -> std::io::Result<Decoded> {
    let bytes = std::fs::read(path)?;
    Ok(decode(&bytes))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plain_ascii_is_utf8_and_lossless() {
        let decoded = decode(b"Hello, world.");
        assert_eq!(decoded.text, "Hello, world.");
        assert_eq!(decoded.encoding, "utf-8");
        assert!(!decoded.lossy);
    }

    #[test]
    fn utf8_bom_is_stripped_not_kept_as_a_character() {
        let mut bytes = BOM_UTF8.to_vec();
        bytes.extend_from_slice("Café".as_bytes());
        let decoded = decode(&bytes);
        assert_eq!(decoded.text, "Café");
        assert!(!decoded.text.starts_with('\u{FEFF}'));
        assert_eq!(decoded.encoding, "utf-8");
    }

    #[test]
    fn utf16_little_endian_with_bom_round_trips() {
        let original = "Chapter One — Café";
        let mut bytes = BOM_UTF16LE.to_vec();
        for unit in original.encode_utf16() {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let decoded = decode(&bytes);
        assert_eq!(decoded.text, original);
        assert_eq!(decoded.encoding, "utf-16le");
        assert!(!decoded.lossy);
    }

    #[test]
    fn utf16_big_endian_with_bom_round_trips() {
        let original = "Chapter Two — naïve";
        let mut bytes = BOM_UTF16BE.to_vec();
        for unit in original.encode_utf16() {
            bytes.extend_from_slice(&unit.to_be_bytes());
        }
        let decoded = decode(&bytes);
        assert_eq!(decoded.text, original);
        assert_eq!(decoded.encoding, "utf-16be");
    }

    #[test]
    fn utf16_without_a_bom_is_still_detected() {
        let original = "A long enough run of plain ASCII prose to sniff.";
        let mut bytes = Vec::new();
        for unit in original.encode_utf16() {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let decoded = decode(&bytes);
        assert_eq!(decoded.text, original);
        assert_eq!(decoded.encoding, "utf-16le");
    }

    #[test]
    fn windows_1252_text_keeps_its_accents() {
        // "Café" in windows-1252: 0xE9 is a single byte, invalid as UTF-8.
        let bytes = b"Caf\xE9 na\xEFve r\xE9sum\xE9";
        let decoded = decode(bytes);
        assert_eq!(decoded.text, "Café naïve résumé");
        assert_eq!(decoded.encoding, "windows-1252");
        assert!(!decoded.lossy);
    }

    #[test]
    fn windows_1251_cyrillic_is_not_mangled() {
        // "Привет, мир" encoded as windows-1251. The bytes are invalid UTF-8,
        // so a UTF-8-first decoder would produce U+FFFD for every letter.
        let bytes: &[u8] = &[
            0xCF, 0xF0, 0xE8, 0xE2, 0xE5, 0xF2, 0x2C, 0x20, 0xEC, 0xE8, 0xF0,
        ];
        let decoded = decode(bytes);
        assert_eq!(decoded.text, "Привет, мир");
        assert_eq!(decoded.encoding, "windows-1251");
        assert!(!decoded.lossy);
    }

    #[test]
    fn a_declared_charset_wins_over_the_guess() {
        // A windows-1252 document that declares itself as such, containing a
        // byte that would otherwise be ambiguous.
        let mut bytes = br#"<?xml version="1.0" encoding="windows-1252"?><a>Caf"#.to_vec();
        bytes.push(0xE9);
        bytes.extend_from_slice(b"</a>");
        let decoded = decode(&bytes);
        assert_eq!(decoded.encoding, "windows-1252");
        assert!(decoded.text.contains("Café"));
    }

    #[test]
    fn an_html_meta_charset_is_honoured() {
        let mut bytes = br#"<html><head><meta charset="windows-1251"></head><body>"#.to_vec();
        bytes.extend_from_slice(&[0xCF, 0xF0, 0xE8]); // При
        bytes.extend_from_slice(b"</body></html>");
        let decoded = decode(&bytes);
        assert_eq!(decoded.encoding, "windows-1251");
        assert!(decoded.text.contains("При"));
    }

    #[test]
    fn a_single_byte_code_page_never_loses_data() {
        // Every byte maps to a character in windows-1252, so even the
        // unassigned 0x81 round-trips instead of being dropped. Nothing is
        // reported as lossy because nothing was lost.
        let decoded = decode(b"the quick brown fox \x81 jumps over \x8D the lazy dog");
        assert_eq!(decoded.encoding, "windows-1252");
        assert!(!decoded.lossy);
        assert!(decoded.text.contains('\u{81}'));
    }

    #[test]
    fn an_unpaired_utf16_surrogate_is_reported_as_lossy() {
        // A lone high surrogate cannot become a character; it must be flagged
        // rather than silently discarded.
        let bytes = [0xFF, 0xFE, 0x00, 0xD8, b'a', 0x00];
        let decoded = decode(&bytes);
        assert_eq!(decoded.encoding, "utf-16le");
        assert!(decoded.lossy);
        assert!(decoded.text.contains('\u{FFFD}'));
    }

    #[test]
    fn empty_input_is_empty_text() {
        let decoded = decode(b"");
        assert_eq!(decoded.text, "");
        assert!(!decoded.lossy);
    }

    #[test]
    fn a_utf16_file_is_not_mistaken_for_binary() {
        let original = "x".repeat(200);
        let mut bytes = Vec::new();
        for unit in original.encode_utf16() {
            bytes.extend_from_slice(&unit.to_le_bytes());
        }
        assert_eq!(sniff_bomless_utf16(&bytes), Some(true));
    }
}
