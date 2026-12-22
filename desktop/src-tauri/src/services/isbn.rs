//! ISBN-13 and ISBN-10 extraction, strict checksum validation, and
//! ISBN-10 → ISBN-13 normalization.

use std::sync::OnceLock;

use regex::Regex;

/// Validates a canonical 13-digit ISBN-13 string (`978` or `979` prefix +
/// strict mod-10 weighted checksum).
pub fn validate_isbn13(digits: &str) -> bool {
    let bytes = digits.as_bytes();
    if bytes.len() != 13 || !bytes.iter().all(|b| b.is_ascii_digit()) {
        return false;
    }
    if !(digits.starts_with("978") || digits.starts_with("979")) {
        return false;
    }
    let sum: u32 = bytes
        .iter()
        .enumerate()
        .map(|(i, &b)| {
            let d = (b - b'0') as u32;
            if i % 2 == 0 {
                d
            } else {
                d * 3
            }
        })
        .sum();
    sum.is_multiple_of(10)
}

/// Validates a canonical 10-character ISBN-10 string (9 digits + check digit
/// `0-9` or `X`/`x` with strict mod-11 weighted checksum).
pub fn validate_isbn10(chars: &str) -> bool {
    let bytes = chars.as_bytes();
    if bytes.len() != 10 {
        return false;
    }
    let mut sum: u32 = 0;
    for (i, &b) in bytes.iter().enumerate() {
        let val = if i < 9 {
            if !b.is_ascii_digit() {
                return false;
            }
            (b - b'0') as u32
        } else if b.is_ascii_digit() {
            (b - b'0') as u32
        } else if b == b'X' || b == b'x' {
            10
        } else {
            return false;
        };
        sum += val * (10 - i as u32);
    }
    sum.is_multiple_of(11)
}

/// Converts a valid 10-character ISBN-10 into its canonical 13-digit ISBN-13
/// (`978` prefix + first 9 digits + recomputed ISBN-13 check digit).
pub fn isbn10_to_isbn13(isbn10: &str) -> Option<String> {
    if !validate_isbn10(isbn10) {
        return None;
    }
    let prefix = format!("978{}", &isbn10[..9]);
    let sum: u32 = prefix
        .bytes()
        .enumerate()
        .map(|(i, b)| {
            let d = (b - b'0') as u32;
            if i % 2 == 0 {
                d
            } else {
                d * 3
            }
        })
        .sum();
    let check = (10 - (sum % 10)) % 10;
    Some(format!("{prefix}{check}"))
}

/// Normalizes a raw metadata value (e.g. `urn:isbn:978-0-14-143951-8`,
/// `ISBN-10: 0-14-143951-8`, or bare digits) into a validated 13-digit ISBN-13.
pub fn normalize_isbn_candidate(raw: &str) -> Option<String> {
    let mut s = raw.trim();
    if s.is_empty() {
        return None;
    }

    // Strip common URN / scheme prefixes (case-insensitive).
    loop {
        let lower = s.to_ascii_lowercase();
        let stripped = if lower.starts_with("urn:isbn:") {
            Some(&s[9..])
        } else if lower.starts_with("isbn-13:") || lower.starts_with("isbn-10:") {
            Some(&s[8..])
        } else if lower.starts_with("isbn13:") || lower.starts_with("isbn10:") {
            Some(&s[7..])
        } else if lower.starts_with("isbn:") || lower.starts_with("isbn ") {
            Some(&s[5..])
        } else {
            None
        };
        match stripped {
            Some(rest) => s = rest.trim(),
            None => break,
        }
    }

    // Strip hyphens, spaces, dots, and Unicode dashes.
    let compact: String = s
        .chars()
        .filter(|c| {
            !matches!(
                c,
                '-' | ' '
                    | '\t'
                    | '.'
                    | '\u{2010}'
                    | '\u{2011}'
                    | '\u{2012}'
                    | '\u{2013}'
                    | '\u{2014}'
                    | '\u{00A0}'
            )
        })
        .collect();

    if compact.len() == 13 && validate_isbn13(&compact) {
        return Some(compact);
    }
    if compact.len() == 10 {
        return isbn10_to_isbn13(&compact);
    }
    None
}

/// Extracts the first valid ISBN-13 (converting valid ISBN-10 when needed)
/// from arbitrary free text such as copyright / front-matter pages.
///
/// Strategy:
/// 1. Prefer explicitly labeled `ISBN` occurrences (preferring ISBN-13 over
///    ISBN-10 if both appear labeled in the scanned text).
/// 2. Fall back to bare `978`/`979` 13-digit sequences bounded by non-digits
///    (strict checksum validation prevents false positives). Bare 10-digit
///    numbers without an `ISBN` label are intentionally NOT matched.
pub fn extract_isbn_from_text(text: &str) -> Option<String> {
    static LABELED_RE: OnceLock<Regex> = OnceLock::new();
    static BARE_13_RE: OnceLock<Regex> = OnceLock::new();

    // Matches e.g.:
    //   ISBN 978-0-14-143951-8
    //   ISBN-13: 978 0 14 143951 8
    //   ISBN-10: 0-14-143951-8
    //   ISBN: 0306406152
    let labeled_re = LABELED_RE.get_or_init(|| {
        Regex::new(r"(?i)\bISBN(?:[- ]?(?:13|10))?\s*[:#]?\s*([0-9][0-9\-\s\u{2010}-\u{2014}]{8,20}[0-9Xx])\b")
            .expect("valid labeled ISBN regex")
    });

    // Matches bare 978/979 ISBN-13 with optional hyphens or spaces, not preceded/followed by a digit.
    let bare_13_re = BARE_13_RE.get_or_init(|| {
        Regex::new(r"(?:^|[^0-9])(97[89][-\s\u{2010}-\u{2014}]?(?:[0-9][-\s\u{2010}-\u{2014}]?){9}[0-9])(?:[^0-9]|$)")
            .expect("valid bare ISBN-13 regex")
    });

    let mut first_isbn10_converted: Option<String> = None;

    for caps in labeled_re.captures_iter(text) {
        if let Some(m) = caps.get(1) {
            let raw = m.as_str();
            let compact: String =
                raw.chars().filter(|c| c.is_ascii_digit() || *c == 'X' || *c == 'x').collect();
            if compact.len() == 13 && validate_isbn13(&compact) {
                return Some(compact);
            }
            if compact.len() == 10 && first_isbn10_converted.is_none() {
                if let Some(converted) = isbn10_to_isbn13(&compact) {
                    first_isbn10_converted = Some(converted);
                }
            }
        }
    }

    if let Some(converted) = first_isbn10_converted {
        return Some(converted);
    }

    for caps in bare_13_re.captures_iter(text) {
        if let Some(m) = caps.get(1) {
            if let Some(valid) = normalize_isbn_candidate(m.as_str()) {
                return Some(valid);
            }
        }
    }

    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_isbn13_checksum_and_prefix() {
        assert!(validate_isbn13("9780141439518")); // Pride and Prejudice
        assert!(validate_isbn13("9780306406157"));
        assert!(validate_isbn13("9791032305690")); // 979 prefix
                                                   // Bad check digit
        assert!(!validate_isbn13("9780141439519"));
        // Wrong prefix
        assert!(!validate_isbn13("9770141439511"));
        // Wrong length
        assert!(!validate_isbn13("978014143951"));
        assert!(!validate_isbn13("97801414395180"));
    }

    #[test]
    fn validates_isbn10_including_x_check_digit_and_converts_to_isbn13() {
        assert!(validate_isbn10("0141439513"));
        assert_eq!(isbn10_to_isbn13("0141439513").as_deref(), Some("9780141439518"));

        // X check digit: 0-8044-2957-X
        assert!(validate_isbn10("080442957X"));
        assert!(validate_isbn10("080442957x"));
        assert_eq!(isbn10_to_isbn13("080442957X").as_deref(), Some("9780804429573"));

        // Invalid check digit
        assert!(!validate_isbn10("0141439514"));
        assert_eq!(isbn10_to_isbn13("0141439514"), None);
    }

    #[test]
    fn normalizes_urn_and_formatted_candidates() {
        assert_eq!(
            normalize_isbn_candidate("urn:isbn:978-0-14-143951-8").as_deref(),
            Some("9780141439518")
        );
        assert_eq!(
            normalize_isbn_candidate("ISBN-10: 0-8044-2957-X").as_deref(),
            Some("9780804429573")
        );
        assert_eq!(normalize_isbn_candidate("978 0 306 40615 7").as_deref(), Some("9780306406157"));
        assert_eq!(normalize_isbn_candidate("urn:uuid:12345678-1234-1234-1234-123456789012"), None);
        assert_eq!(normalize_isbn_candidate("978-0-14-143951-9"), None);
    }

    #[test]
    fn extracts_isbn_from_copyright_text_preferring_labeled_isbn13() {
        let text = "Copyright 2010 Brandon Sanderson\n\
                    ISBN-10: 0-7653-2635-3\n\
                    ISBN-13: 978-0-7653-2635-5\n\
                    All rights reserved.";
        assert_eq!(extract_isbn_from_text(text).as_deref(), Some("9780765326355"));
    }

    #[test]
    fn extracts_and_converts_labeled_isbn10_from_text() {
        let text = "First edition. ISBN: 0-8044-2957-X. Printed in USA.";
        assert_eq!(extract_isbn_from_text(text).as_deref(), Some("9780804429573"));
    }

    #[test]
    fn extracts_bare_isbn13_and_rejects_invalid_or_bare_10_digit_numbers() {
        assert_eq!(
            extract_isbn_from_text("Catalog entry 978-0-14-143951-8 published 2003").as_deref(),
            Some("9780141439518")
        );
        // Bare 10-digit phone/id must not be matched without ISBN label
        assert_eq!(extract_isbn_from_text("Call 080442957X or 0141439513 today"), None);
        // Invalid checksum bare 13-digit must not be matched
        assert_eq!(extract_isbn_from_text("978-0-14-143951-9"), None);
    }
}
