//! The book formats NEXO can open. The wire and stored values stay the
//! lowercase names ("epub", "pdf"): SQLite `books.format`, Supabase rows and
//! Drive file names keep carrying plain strings, and this type is how Rust
//! code reads them.

use std::fmt;
use std::str::FromStr;

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum BookFormat {
    Epub,
    Pdf,
}

impl BookFormat {
    pub const ALL: [BookFormat; 2] = [BookFormat::Epub, BookFormat::Pdf];

    pub fn as_str(self) -> &'static str {
        match self {
            BookFormat::Epub => "epub",
            BookFormat::Pdf => "pdf",
        }
    }

    /// The file extension, without the dot.
    pub fn extension(self) -> &'static str {
        match self {
            BookFormat::Epub => "epub",
            BookFormat::Pdf => "pdf",
        }
    }

    /// `Some` for a known format in any case, `None` otherwise.
    pub fn parse(value: &str) -> Option<Self> {
        value.parse().ok()
    }

    pub fn from_extension(extension: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|format| format.extension().eq_ignore_ascii_case(extension))
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UnknownBookFormat(pub String);

impl fmt::Display for UnknownBookFormat {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "unknown book format: {:?}", self.0)
    }
}

impl std::error::Error for UnknownBookFormat {}

impl FromStr for BookFormat {
    type Err = UnknownBookFormat;

    fn from_str(value: &str) -> Result<Self, Self::Err> {
        let trimmed = value.trim();
        Self::ALL
            .into_iter()
            .find(|format| format.as_str().eq_ignore_ascii_case(trimmed))
            .ok_or_else(|| UnknownBookFormat(value.to_string()))
    }
}

impl fmt::Display for BookFormat {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_any_case() {
        assert_eq!("epub".parse::<BookFormat>(), Ok(BookFormat::Epub));
        assert_eq!("PDF".parse::<BookFormat>(), Ok(BookFormat::Pdf));
        assert_eq!(" Epub ".parse::<BookFormat>(), Ok(BookFormat::Epub));
    }

    #[test]
    fn rejects_unknown() {
        assert_eq!("mobi".parse::<BookFormat>(), Err(UnknownBookFormat("mobi".to_string())));
        assert_eq!(BookFormat::parse(""), None);
    }

    #[test]
    fn serde_round_trip_keeps_lowercase_wire_values() {
        for format in BookFormat::ALL {
            let json = serde_json::to_string(&format).unwrap();
            assert_eq!(json, format!("\"{}\"", format.as_str()));
            assert_eq!(serde_json::from_str::<BookFormat>(&json).unwrap(), format);
        }
    }

    #[test]
    fn extensions_match_stored_names() {
        assert_eq!(BookFormat::Epub.extension(), "epub");
        assert_eq!(BookFormat::Pdf.extension(), "pdf");
        assert_eq!(BookFormat::from_extension("EPUB"), Some(BookFormat::Epub));
        assert_eq!(BookFormat::from_extension("txt"), None);
    }
}
