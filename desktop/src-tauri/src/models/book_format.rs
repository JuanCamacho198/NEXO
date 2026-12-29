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
    Audiobook,
    Cbz,
}

impl BookFormat {
    pub const ALL: [BookFormat; 4] =
        [BookFormat::Epub, BookFormat::Pdf, BookFormat::Audiobook, BookFormat::Cbz];

    pub fn as_str(self) -> &'static str {
        match self {
            BookFormat::Epub => "epub",
            BookFormat::Pdf => "pdf",
            BookFormat::Audiobook => "audiobook",
            BookFormat::Cbz => "cbz",
        }
    }

    /// The file extension, without the dot.
    pub fn extension(self) -> &'static str {
        match self {
            BookFormat::Epub => "epub",
            BookFormat::Pdf => "pdf",
            BookFormat::Audiobook => "m4b",
            BookFormat::Cbz => "cbz",
        }
    }

    /// `Some` for a known format in any case, `None` otherwise.
    pub fn parse(value: &str) -> Option<Self> {
        value.parse().ok()
    }

    pub fn from_extension(extension: &str) -> Option<Self> {
        let trimmed = extension.trim().trim_start_matches('.');
        let lower = trimmed.to_ascii_lowercase();
        if matches!(lower.as_str(), "mp3" | "m4b" | "m4a" | "opus" | "ogg" | "flac" | "aac") {
            return Some(BookFormat::Audiobook);
        }
        if matches!(lower.as_str(), "cbz" | "cb7" | "cbr") {
            return Some(BookFormat::Cbz);
        }
        Self::ALL.into_iter().find(|format| format.extension().eq_ignore_ascii_case(trimmed))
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

/// File formats accepted by local book import. Simple text/markup and
/// non-EPUB ebook formats (`.fb2`, `.fb2.zip`, `.mobi`, `.azw3`, `.prc`) are
/// packaged into a canonical EPUB 3 archive at import time so every stored book
/// remains a [`BookFormat`] (`epub`, `pdf`, or `audiobook`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ImportableFormat {
    Epub,
    Pdf,
    Cbz,
    Cb7,
    Cbr,
    Txt,
    Markdown,
    Html,
    Fb2,
    Fb2Zip,
    Mobi,
    Azw3,
    Prc,
    M4b,
    Mp3,
    M4a,
    Opus,
    Ogg,
    Flac,
    Aac,
}

impl ImportableFormat {
    pub fn from_extension(extension: &str) -> Option<Self> {
        let trimmed = extension.trim().trim_start_matches('.');
        if trimmed.eq_ignore_ascii_case("epub") {
            Some(Self::Epub)
        } else if trimmed.eq_ignore_ascii_case("pdf") {
            Some(Self::Pdf)
        } else if trimmed.eq_ignore_ascii_case("cbz") {
            Some(Self::Cbz)
        } else if trimmed.eq_ignore_ascii_case("cb7") {
            Some(Self::Cb7)
        } else if trimmed.eq_ignore_ascii_case("cbr") {
            Some(Self::Cbr)
        } else if trimmed.eq_ignore_ascii_case("txt") {
            Some(Self::Txt)
        } else if trimmed.eq_ignore_ascii_case("md") || trimmed.eq_ignore_ascii_case("markdown") {
            Some(Self::Markdown)
        } else if trimmed.eq_ignore_ascii_case("html") || trimmed.eq_ignore_ascii_case("htm") {
            Some(Self::Html)
        } else if trimmed.eq_ignore_ascii_case("fb2.zip") {
            Some(Self::Fb2Zip)
        } else if trimmed.eq_ignore_ascii_case("fb2") {
            Some(Self::Fb2)
        } else if trimmed.eq_ignore_ascii_case("mobi") {
            Some(Self::Mobi)
        } else if trimmed.eq_ignore_ascii_case("azw3") {
            Some(Self::Azw3)
        } else if trimmed.eq_ignore_ascii_case("prc") {
            Some(Self::Prc)
        } else if trimmed.eq_ignore_ascii_case("m4b") {
            Some(Self::M4b)
        } else if trimmed.eq_ignore_ascii_case("mp3") {
            Some(Self::Mp3)
        } else if trimmed.eq_ignore_ascii_case("m4a") {
            Some(Self::M4a)
        } else if trimmed.eq_ignore_ascii_case("opus") {
            Some(Self::Opus)
        } else if trimmed.eq_ignore_ascii_case("ogg") {
            Some(Self::Ogg)
        } else if trimmed.eq_ignore_ascii_case("flac") {
            Some(Self::Flac)
        } else if trimmed.eq_ignore_ascii_case("aac") {
            Some(Self::Aac)
        } else {
            None
        }
    }

    pub fn from_path(path: &std::path::Path) -> Option<Self> {
        if let Some(name) = path.file_name().and_then(|value| value.to_str()) {
            let trimmed = name.trim();
            if trimmed.len() > ".fb2.zip".len()
                && trimmed.as_bytes()[trimmed.len() - ".fb2.zip".len()..]
                    .eq_ignore_ascii_case(b".fb2.zip")
            {
                return Some(Self::Fb2Zip);
            }
        }
        path.extension().and_then(|value| value.to_str()).and_then(Self::from_extension)
    }

    /// Strips any recognised importable extension (including compound `.fb2.zip`)
    /// from a file name, returning the remaining stem.
    pub fn strip_extension(file_name: &str) -> &str {
        let trimmed = file_name.trim();
        let fb2_zip_len = ".fb2.zip".len();
        if trimmed.len() > fb2_zip_len
            && trimmed.as_bytes()[trimmed.len() - fb2_zip_len..].eq_ignore_ascii_case(b".fb2.zip")
        {
            return &trimmed[..trimmed.len() - fb2_zip_len];
        }
        if let Some(dot) = trimmed.rfind('.') {
            if dot > 0 && Self::from_extension(&trimmed[dot + 1..]).is_some() {
                return &trimmed[..dot];
            }
        }
        trimmed
    }

    pub fn is_audio(self) -> bool {
        matches!(
            self,
            Self::M4b | Self::Mp3 | Self::M4a | Self::Opus | Self::Ogg | Self::Flac | Self::Aac
        )
    }

    pub fn supports_mp4_chapters(self) -> bool {
        matches!(self, Self::M4b | Self::M4a)
    }

    pub fn stored_format(self) -> BookFormat {
        match self {
            Self::Pdf => BookFormat::Pdf,
            Self::Cbz | Self::Cb7 | Self::Cbr => BookFormat::Cbz,
            Self::Epub
            | Self::Txt
            | Self::Markdown
            | Self::Html
            | Self::Fb2
            | Self::Fb2Zip
            | Self::Mobi
            | Self::Azw3
            | Self::Prc => BookFormat::Epub,
            Self::M4b | Self::Mp3 | Self::M4a | Self::Opus | Self::Ogg | Self::Flac | Self::Aac => {
                BookFormat::Audiobook
            }
        }
    }

    pub fn needs_epub_packaging(self) -> bool {
        matches!(
            self,
            Self::Txt
                | Self::Markdown
                | Self::Html
                | Self::Fb2
                | Self::Fb2Zip
                | Self::Mobi
                | Self::Azw3
                | Self::Prc
        )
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
        assert_eq!("AudioBook".parse::<BookFormat>(), Ok(BookFormat::Audiobook));
        assert_eq!("CBZ".parse::<BookFormat>(), Ok(BookFormat::Cbz));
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
        assert_eq!(BookFormat::Audiobook.extension(), "m4b");
        assert_eq!(BookFormat::Cbz.extension(), "cbz");
        assert_eq!(BookFormat::from_extension("EPUB"), Some(BookFormat::Epub));
        assert_eq!(BookFormat::from_extension("CBZ"), Some(BookFormat::Cbz));
        assert_eq!(BookFormat::from_extension("cb7"), Some(BookFormat::Cbz));
        assert_eq!(BookFormat::from_extension("CBR"), Some(BookFormat::Cbz));
        assert_eq!(BookFormat::from_extension("m4b"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("MP3"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("m4a"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("opus"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("OGG"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("flac"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("AAC"), Some(BookFormat::Audiobook));
        assert_eq!(BookFormat::from_extension("txt"), None);
    }

    #[test]
    fn importable_format_maps_simple_formats_to_epub_storage() {
        assert_eq!(ImportableFormat::from_extension("cbz"), Some(ImportableFormat::Cbz));
        assert_eq!(ImportableFormat::from_extension("CBZ"), Some(ImportableFormat::Cbz));
        assert_eq!(ImportableFormat::from_extension("cb7"), Some(ImportableFormat::Cb7));
        assert_eq!(ImportableFormat::from_extension("CBR"), Some(ImportableFormat::Cbr));
        assert_eq!(ImportableFormat::from_extension("txt"), Some(ImportableFormat::Txt));
        assert_eq!(ImportableFormat::from_extension("MD"), Some(ImportableFormat::Markdown));
        assert_eq!(ImportableFormat::from_extension("markdown"), Some(ImportableFormat::Markdown));
        assert_eq!(ImportableFormat::from_extension("html"), Some(ImportableFormat::Html));
        assert_eq!(ImportableFormat::from_extension("HTM"), Some(ImportableFormat::Html));
        assert_eq!(ImportableFormat::from_extension("M4B"), Some(ImportableFormat::M4b));
        assert_eq!(ImportableFormat::from_extension("mp3"), Some(ImportableFormat::Mp3));
        assert_eq!(ImportableFormat::from_extension("m4a"), Some(ImportableFormat::M4a));
        assert_eq!(ImportableFormat::from_extension("OPUS"), Some(ImportableFormat::Opus));
        assert_eq!(ImportableFormat::from_extension("ogg"), Some(ImportableFormat::Ogg));
        assert_eq!(ImportableFormat::from_extension("FLAC"), Some(ImportableFormat::Flac));
        assert_eq!(ImportableFormat::from_extension("aac"), Some(ImportableFormat::Aac));
        assert_eq!(ImportableFormat::from_extension("docx"), None);

        assert_eq!(ImportableFormat::Txt.stored_format(), BookFormat::Epub);
        assert_eq!(ImportableFormat::Markdown.stored_format(), BookFormat::Epub);
        assert_eq!(ImportableFormat::Html.stored_format(), BookFormat::Epub);
        assert_eq!(ImportableFormat::Pdf.stored_format(), BookFormat::Pdf);
        assert_eq!(ImportableFormat::Cbz.stored_format(), BookFormat::Cbz);
        assert_eq!(ImportableFormat::Cb7.stored_format(), BookFormat::Cbz);
        assert_eq!(ImportableFormat::Cbr.stored_format(), BookFormat::Cbz);
        assert_eq!(ImportableFormat::M4b.stored_format(), BookFormat::Audiobook);
        assert_eq!(ImportableFormat::Mp3.stored_format(), BookFormat::Audiobook);
        assert_eq!(ImportableFormat::M4a.stored_format(), BookFormat::Audiobook);
        assert_eq!(ImportableFormat::Opus.stored_format(), BookFormat::Audiobook);
        assert_eq!(ImportableFormat::Ogg.stored_format(), BookFormat::Audiobook);
        assert_eq!(ImportableFormat::Flac.stored_format(), BookFormat::Audiobook);
        assert_eq!(ImportableFormat::Aac.stored_format(), BookFormat::Audiobook);

        assert!(ImportableFormat::Txt.needs_epub_packaging());
        assert!(ImportableFormat::Markdown.needs_epub_packaging());
        assert!(ImportableFormat::Html.needs_epub_packaging());
        assert!(!ImportableFormat::Epub.needs_epub_packaging());
        assert!(!ImportableFormat::Pdf.needs_epub_packaging());
        assert!(!ImportableFormat::Cbz.needs_epub_packaging());
        assert!(!ImportableFormat::M4b.needs_epub_packaging());
        assert!(!ImportableFormat::Mp3.needs_epub_packaging());
    }

    #[test]
    fn importable_format_supports_fb2_and_mobi_families_including_compound_fb2_zip() {
        use std::path::Path;

        assert_eq!(ImportableFormat::from_extension("fb2"), Some(ImportableFormat::Fb2));
        assert_eq!(ImportableFormat::from_extension("FB2.ZIP"), Some(ImportableFormat::Fb2Zip));
        assert_eq!(ImportableFormat::from_extension("mobi"), Some(ImportableFormat::Mobi));
        assert_eq!(ImportableFormat::from_extension("AZW3"), Some(ImportableFormat::Azw3));
        assert_eq!(ImportableFormat::from_extension("prc"), Some(ImportableFormat::Prc));
        assert_eq!(ImportableFormat::from_extension("zip"), None);

        assert_eq!(
            ImportableFormat::from_path(Path::new("C:/books/War and Peace.fb2.zip")),
            Some(ImportableFormat::Fb2Zip)
        );
        assert_eq!(
            ImportableFormat::from_path(Path::new("novel.FB2.ZIP")),
            Some(ImportableFormat::Fb2Zip)
        );
        assert_eq!(ImportableFormat::from_path(Path::new("archive.zip")), None);
        assert_eq!(ImportableFormat::from_path(Path::new(".fb2.zip")), None);
        assert_eq!(
            ImportableFormat::from_path(Path::new("dune.mobi")),
            Some(ImportableFormat::Mobi)
        );
        assert_eq!(
            ImportableFormat::from_path(Path::new("dune.azw3")),
            Some(ImportableFormat::Azw3)
        );
        assert_eq!(ImportableFormat::from_path(Path::new("dune.prc")), Some(ImportableFormat::Prc));

        for fmt in [
            ImportableFormat::Fb2,
            ImportableFormat::Fb2Zip,
            ImportableFormat::Mobi,
            ImportableFormat::Azw3,
            ImportableFormat::Prc,
        ] {
            assert_eq!(fmt.stored_format(), BookFormat::Epub);
            assert!(fmt.needs_epub_packaging());
            assert!(!fmt.is_audio());
        }

        assert_eq!(ImportableFormat::strip_extension("War and Peace.fb2.zip"), "War and Peace");
        assert_eq!(ImportableFormat::strip_extension("NOVEL.FB2.ZIP"), "NOVEL");
        assert_eq!(ImportableFormat::strip_extension("book.fb2"), "book");
        assert_eq!(ImportableFormat::strip_extension("book.mobi"), "book");
        assert_eq!(ImportableFormat::strip_extension("book.AZW3"), "book");
        assert_eq!(ImportableFormat::strip_extension("book.prc"), "book");
        assert_eq!(ImportableFormat::strip_extension("archive.zip"), "archive.zip");
        assert_eq!(ImportableFormat::strip_extension(".fb2.zip"), ".fb2.zip");
    }
}
