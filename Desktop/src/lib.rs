//! Library surface for the integration tests.
//!
//! The application is a binary, so the integration tests in `tests/` need a
//! library target that exposes the same modules. Each module is included from
//! the identical source file, so there is exactly one implementation.

#![allow(dead_code)]

#[path = "../src/book.rs"]
pub mod book;
#[path = "../src/config.rs"]
pub mod config;
#[path = "../src/cover.rs"]
pub mod cover;
#[path = "../src/encoding.rs"]
pub mod encoding;
#[path = "../src/epub_reader.rs"]
pub mod epub_reader;
#[path = "../src/fb2_reader.rs"]
pub mod fb2_reader;
#[path = "../src/format.rs"]
pub mod format;
#[path = "../src/layout.rs"]
pub mod layout;
#[path = "../src/library.rs"]
pub mod library;
#[path = "../src/library_ops.rs"]
pub mod library_ops;
#[path = "../src/mobi_reader.rs"]
pub mod mobi_reader;
#[path = "../src/pdf_reader.rs"]
pub mod pdf_reader;
#[path = "../src/reader.rs"]
pub mod reader;
#[path = "../src/txt_reader.rs"]
pub mod txt_reader;
#[path = "../src/updates.rs"]
pub mod updates;
