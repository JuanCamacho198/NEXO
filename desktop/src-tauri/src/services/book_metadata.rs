use std::io::{Read, Seek};
use std::path::Path;

use epub::doc::EpubDoc;

const MAX_TAGS: usize = 12;
const MAX_TAG_CHARS: usize = 50;

#[derive(Debug, Clone, Default, PartialEq)]
pub struct DescriptiveMetadata {
    pub description: Option<String>,
    pub publisher: Option<String>,
    pub tags: Vec<String>,
    pub chapter_count: i64,
}

pub fn clean_text(value: &str) -> Option<String> {
    let trimmed = value.trim();
    (!trimmed.is_empty()).then(|| trimmed.to_string())
}

pub fn normalize_tags<'a>(raw: impl IntoIterator<Item = &'a str>) -> Vec<String> {
    let mut tags: Vec<String> = Vec::new();
    for item in raw {
        for part in item.split([',', ';']) {
            let tag = part.trim();
            if tag.is_empty() || tag.chars().count() > MAX_TAG_CHARS {
                continue;
            }
            if tags.iter().any(|existing| existing.eq_ignore_ascii_case(tag)) {
                continue;
            }
            tags.push(tag.to_string());
            if tags.len() == MAX_TAGS {
                return tags;
            }
        }
    }
    tags
}

pub fn read_descriptive<R: Read + Seek>(doc: &EpubDoc<R>) -> DescriptiveMetadata {
    let single = |property: &str| doc.mdata(property).and_then(|item| clean_text(&item.value));
    let subjects = doc
        .metadata
        .iter()
        .filter(|item| item.property == "subject")
        .map(|item| item.value.as_str());
    let chapter_count = doc
        .spine
        .iter()
        .filter(|item| item.linear && doc.resources.contains_key(&item.idref))
        .count() as i64;
    DescriptiveMetadata {
        description: single("description"),
        publisher: single("publisher"),
        tags: normalize_tags(subjects),
        chapter_count,
    }
}

pub fn read_descriptive_from_path(path: &Path) -> Option<DescriptiveMetadata> {
    let data = std::fs::read(path).ok()?;
    let doc = EpubDoc::from_reader(std::io::Cursor::new(data)).ok()?;
    Some(read_descriptive(&doc))
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::io::{Cursor, Write};

    pub(crate) fn epub_with_opf_metadata(extra_metadata: &str) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut zip = zip::ZipWriter::new(&mut cursor);
            let stored = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Stored);
            let deflated = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated);
            zip.start_file("mimetype", stored).unwrap();
            zip.write_all(b"application/epub+zip").unwrap();
            zip.start_file("META-INF/container.xml", deflated).unwrap();
            zip.write_all(
                br#"<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
            )
            .unwrap();
            let opf = format!(
                r#"<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:meta-test</dc:identifier><dc:title>Meta Test</dc:title>{}</metadata><manifest><item id="c0" href="Text/c0.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="Text/c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="Text/c2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c0"/><itemref idref="c1"/><itemref idref="c2" linear="no"/></spine></package>"#,
                extra_metadata
            );
            zip.start_file("OEBPS/content.opf", deflated).unwrap();
            zip.write_all(opf.as_bytes()).unwrap();
            for name in ["c0", "c1", "c2"] {
                zip.start_file(format!("OEBPS/Text/{name}.xhtml"), deflated).unwrap();
                zip.write_all(br#"<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body><p>hi</p></body></html>"#).unwrap();
            }
            zip.finish().unwrap();
        }
        cursor.into_inner()
    }

    #[test]
    fn reads_html_description_publisher_subjects_and_linear_chapters() {
        let bytes = epub_with_opf_metadata(
            "<dc:description>&lt;p&gt;Una &lt;em&gt;gran&lt;/em&gt; historia.&lt;/p&gt;</dc:description>\
             <dc:publisher> Editorial Test </dc:publisher>\
             <dc:subject>Historia</dc:subject><dc:subject>historia</dc:subject>\
             <dc:subject>Ciencia; Viajes</dc:subject>",
        );
        let doc = EpubDoc::from_reader(Cursor::new(bytes)).unwrap();
        let meta = read_descriptive(&doc);
        assert_eq!(meta.description.as_deref(), Some("<p>Una <em>gran</em> historia.</p>"));
        assert_eq!(meta.publisher.as_deref(), Some("Editorial Test"));
        assert_eq!(meta.tags, vec!["Historia", "Ciencia", "Viajes"]);
        assert_eq!(meta.chapter_count, 2, "the non-linear spine item is not a chapter");
    }

    #[test]
    fn absent_fields_stay_empty() {
        let doc = EpubDoc::from_reader(Cursor::new(epub_with_opf_metadata(""))).unwrap();
        let meta = read_descriptive(&doc);
        assert_eq!(meta.description, None);
        assert_eq!(meta.publisher, None);
        assert!(meta.tags.is_empty());
    }

    #[test]
    fn tags_are_capped_and_overlong_entries_dropped() {
        let many: Vec<String> = (0..30).map(|n| format!("t{n}")).collect();
        let joined = many.join(",");
        assert_eq!(normalize_tags([joined.as_str()]).len(), MAX_TAGS);
        let long = "x".repeat(MAX_TAG_CHARS + 1);
        assert!(normalize_tags([long.as_str()]).is_empty());
    }
}
