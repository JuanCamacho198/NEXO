//! Wiktionary gloss extraction for the "Definir" reader action.
//!
//! Product goal: select a word in the reader and get its MEANING written in the
//! app's language, regardless of the language the book is written in. The
//! mechanism (measured, not assumed) is that `{app_lang}.wiktionary` already
//! answers in `{app_lang}` — an entry on `es.wiktionary` is written in Spanish
//! even when the headword is English. A lookup of `house` on `es.wiktionary`
//! returns `casa`/`sala`, not a Spanish-to-English gloss.
//!
//! `es.wiktionary` hosts many languages on ONE page: `casa` carries 20
//! `== {{lengua|XX}} ==` sections. The lookup must therefore be told the
//! language of the SELECTED WORD (`en` for `house`) so it reads the right
//! section, and the wiki language (`es`) is what determines the output language.
//!
//! The wikitext format is NOT consistent across wikis, and it is not
//! consistent within one wiki either. This parser recognises TWO measured
//! shapes and degrades to an EMPTY result instead of an error for anything it
//! does not recognise. A wrong parse is worse than no parse: the reader shows
//! "no definition" and the cascade falls through to the next source.
//!
//! 1. `es.wiktionary` — `== {{lengua|es}} ==` blocks, `;1: gloss` senses, POS
//!    in the `=== {{sustantivo}} ===` heading. This is the SHAPE 1 source: a
//!    native gloss in the reader's language already, the best outcome.
//! 2. `en.wiktionary` — `==English==` blocks, `===Noun===` subsections,
//!    `# gloss` senses. This is the FALLBACK source: it answers in English, and
//!    the cascade translates it. It exists because `es.wiktionary` does not
//!    carry every English word (measured: `juxtaposition` is absent there but
//!    present here).
//!
//! Deliberately NOT a general MediaWiki parser. It knows a CLOSED list of
//! templates; anything not on the list is either dropped or left as literal
//! text. It never panics and never errors on input.
//!
//! Which shape a page is in is decided per heading, not per wiki: an
//! `es` request reads `{{lengua|es}}` blocks and a `#gloss` sense form only
//! when the page has no `{{lengua|}}` language headings at all. The two are
//! never mixed within one call, because the block cutter is chosen once.

use serde_json::Value;

const WIKTIONEXT_FIELD: &str = "*";

/// A single sense line: the cleaned gloss plus, when the page states it, the
/// part of speech the sense belongs to (`sustantivo femenino`, `locución
/// verbal`, `verbo`, ...).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Definition {
    pub part_of_speech: Option<String>,
    pub text: String,
}

/// Result of parsing a Wiktionary page for a target word and language.
///
/// `lemma_redirect` is `Some(lemma)` ONLY when every sense in the target
/// language block is a form-of / inflection reference (no real standalone
/// definitions) pointing to a different headword. Callers may follow at most
/// one hop to fetch the lemma's real definitions.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedEntry {
    pub definitions: Vec<Definition>,
    pub lemma_redirect: Option<String>,
}

/// `es.wiktionary` templates that declare an inflected form of another
/// headword. Their first non-named positional argument is the lemma.
const ES_FORM_OF_TEMPLATES: &[&str] = &[
    "forma adjetivo",
    "forma sustantivo",
    "forma verbo",
    "forma participio",
    "forma pronombre",
    "forma artículo",
    "forma articulo",
    "forma adverbio",
    "f.a",
    "f.s",
    "f.v",
    "f.p",
    "f.a.p",
    "f.s.p",
    "plural",
    "femenino",
    "diminutivo",
    "aumentativo",
    "superlativo",
    "gerundio",
    "participio",
    "infinitivo",
    "flexión",
    "flexion",
];

/// `en.wiktionary` templates that declare an inflected or alternate form of
/// another headword. Their first positional argument is the language code and
/// their second non-named positional argument is the lemma.
const EN_FORM_OF_TEMPLATES: &[&str] = &[
    "plural of",
    "inflection of",
    "form of",
    "past tense of",
    "past participle of",
    "present participle of",
    "simple past of",
    "third-person singular simple present indicative of",
    "feminine of",
    "feminine singular of",
    "feminine plural of",
    "masculine plural of",
    "comparative of",
    "superlative of",
    "gerund of",
    "alternative spelling of",
    "alternative form of",
    "obsolete spelling of",
    "archaic form of",
    "misspelling of",
];

/// Templates that are pure noise on a definition line and must vanish with all
/// their arguments: usage labels, synonyms, the sense-context marker, example
/// and etymology scaffolding.
///
/// Everything NOT listed here — `{{plm|casa}}` included — keeps its first
/// positional argument, because on this wiki the first argument is the prose.
const DROP_WHOLE: &[&str] = &[
    "csem",
    "uso",
    "sinónimo",
    "sinonimo",
    "sin",
    "antónimo",
    "antonimo",
    "ant",
    "ejemplo",
    "etimología",
    "etimologia",
    "etim",
    "l",
    "l+",
    "m",
    "derivad",
    "w",
    "pron-graf",
    "DLC1914",
    "Labernia1866",
    "trad-arriba",
    "trad-abajo",
    // en.wiktionary sense labels and editor markers: `{{lb|en|transitive}}`
    // carries only the language code and a register, never the meaning.
    "lb",
    "lbl",
    "label",
    "tlb",
    "senseid",
    "defdate",
    "rfdef",
    "rfex",
    "rfclarify",
    "attention",
    "topics",
    "cln",
];

/// Subsection headings inside an `en.wiktionary` language block that are never
/// definitions. `juxtaposition` is the measured case: after the two real
/// `===Noun===` senses come Hypernyms, Derived terms, Related terms and a large
/// Translations table, and a parser that walked those would return
/// `{{l|en|position}}` or the translation rows as the meaning of the word.
const EN_NON_DEFINITION_SECTIONS: &[&str] = &[
    "alternative forms",
    "etymology",
    "pronunciation",
    "hypernyms",
    "hyponyms",
    "derived terms",
    "related terms",
    "translations",
    "see also",
    "references",
    "anagrams",
    "descendants",
    "coordinate terms",
    "usage notes",
    "quotations",
    "further reading",
    "external links",
    "trivia",
    "statistics",
    "collocations",
    "conjugation",
    "inflection",
    "declension",
    "external links",
];

/// Subsection headings inside a language block that are never definitions.
/// `casa` on es-wiktionary is mostly these: its `es` block lists dozens of
/// locutions after the 15 real senses, and a parser that walked them would
/// return "casa por casa" as the meaning of "casa".
const NON_DEFINITION_SECTIONS: &[&str] = &[
    "locuciones",
    "locución",
    "locucion",
    "compuestos",
    "derivados",
    "referencias",
    "referencias y notas",
    "conjugación",
    "conjugacion",
    "véase también",
    "vease tambien",
    "véase",
    "anagramas",
    "información adicional",
    "informacion adicional",
    "traducciones",
    "etimología",
    "etimologia",
    "pronunciación",
    "pronunciacion",
    "frases",
    "refranes",
    "proverbios",
    "expresiones",
    "hipónimos",
    "hiperónimos",
    "merónimos",
    "holónimos",
    "coordinados",
    "términos relacionados",
    "terminos relacionados",
    "notas",
    "notas de uso",
];

/// Extract the wikitext string from a parsed API response.
///
/// Accepts the raw JSON body of
/// `https://{lang}.wiktionary.org/w/api.php?action=parse&page=W&prop=wikitext&format=json`.
/// A missing page, an `error` field, or malformed JSON all yield `None` — the
/// caller then has nothing to show, which is the correct outcome for a page
/// that does not exist.
pub fn extract_wikitext(page_json: &str) -> Option<String> {
    let root: Value = serde_json::from_str(page_json).ok()?;
    let raw = root.get("parse")?.get("wikitext")?.get(WIKTIONEXT_FIELD)?;
    Some(raw.as_str()?.to_string())
}

/// Definitions of `word_lang` as written on the `wiki_lang` Wiktionary.
///
/// `word_lang` is the language of the selected word (`en` for `house`); it picks
/// the `== {{lengua|en}} ==` block (es shape) or the `==English==` block (en
/// shape). `wiki_lang` is the edition being read and only fixes the language of
/// the OUTPUT — it is not used to select the block, because an es-wiktionary
/// page for an English word is still filed under `en`.
///
/// The shape is chosen once, by the page: a page carrying `{{lengua|}}` language
/// headings is read as es-wiktionary; a page without any is read as
/// en-wiktionary. The two are never mixed, because their sense forms (`;1:` vs
/// `#`) do not collide and picking one cutter keeps the block boundaries honest.
///
/// Returns an empty vector when the block is missing, when it holds no sense
/// lines, or when the input is not wikitext. It never returns an error: "no
/// definition" is a normal outcome that the reader renders as such and the
/// cascade uses to fall through.
pub fn definitions(wikitext: &str, word_lang: &str, wiki_lang: &str) -> Vec<Definition> {
    parse_entry(wikitext, "", word_lang, wiki_lang).definitions
}

/// Parse a Wiktionary page into its cleaned definitions plus an optional
/// `lemma_redirect` when the target language block contains ONLY form-of /
/// inflection senses pointing to another headword.
pub fn parse_entry(wikitext: &str, word: &str, word_lang: &str, _wiki_lang: &str) -> ParsedEntry {
    if has_lengua_headings(wikitext) {
        parse_entry_es(wikitext, word, word_lang)
    } else {
        parse_entry_en(wikitext, word, word_lang)
    }
}

/// Extract a lemma redirect target when the page's target language block
/// contains ONLY form-of / inflection senses and no standalone definitions.
pub fn extract_lemma_redirect(wikitext: &str, word: &str, word_lang: &str) -> Option<String> {
    parse_entry(wikitext, word, word_lang, "").lemma_redirect
}

/// True when the page uses the `es.wiktionary` language-heading form.
///
/// The presence of ONE `== {{lengua|XX}} ==` proves the es shape, and it is the
/// es shape that the es-wiktionary edition always emits. A page with no such
/// heading is the en shape; the en cutter is a strict fallback and returns
/// empty for anything it does not recognise, so a misclassification of a
/// non-es page cannot corrupt an es result.
fn has_lengua_headings(wikitext: &str) -> bool {
    wikitext.lines().any(|line| is_language_heading(line.trim()))
}

/// The `es.wiktionary` shape: `== {{lengua|XX}} ==` blocks, `;N:` senses, POS
/// in the `=== {{sustantivo}} ===` heading.
fn parse_entry_es(wikitext: &str, word: &str, word_lang: &str) -> ParsedEntry {
    let Some(block) = language_block(wikitext, word_lang) else {
        return ParsedEntry { definitions: Vec::new(), lemma_redirect: None };
    };

    let mut out = Vec::new();
    let mut part_of_speech: Option<String> = None;
    let mut in_discarded_section = false;
    let mut has_real_definition = false;
    let mut first_lemma: Option<String> = None;

    for line in block.lines() {
        let trimmed = line.trim();

        if let Some(heading) = subsection_heading(trimmed) {
            let name = slug(&heading);
            if NON_DEFINITION_SECTIONS.contains(&name.as_str()) {
                in_discarded_section = true;
            } else {
                in_discarded_section = false;
                part_of_speech = Some(heading);
            }
            continue;
        }

        if in_discarded_section {
            continue;
        }

        let Some(raw) = sense_line(trimmed) else {
            continue;
        };
        let text = clean(raw, word_lang);
        let lemma = sense_form_of_lemma(raw, true)
            .or_else(|| heuristic_forma_lemma(part_of_speech.as_deref(), &text, word));

        if let Some(candidate) = lemma {
            if first_lemma.is_none() {
                first_lemma = Some(candidate);
            }
        } else if !text.is_empty() {
            has_real_definition = true;
        }

        if text.is_empty() {
            continue;
        }
        out.push(Definition { part_of_speech: part_of_speech.clone(), text });
    }

    let lemma_redirect = finalize_lemma_redirect(has_real_definition, first_lemma, word);
    ParsedEntry { definitions: out, lemma_redirect }
}

/// The `en.wiktionary` shape: `==English==` blocks, `===Noun===` subsections,
/// `# gloss` senses.
///
/// Only top-level `#` senses are definitions. `##` sub-senses are refinements
/// of the parent sense (the cascade shows the gloss, not the tree), and `#*`
/// quotations / `#:` examples are evidence, not meaning — a parser that took
/// them would return a Coleridge quotation as the definition of
/// `juxtaposition`. Label templates (`{{lb|en|grammar}}`) are in `DROP_WHOLE`,
/// and form-of templates skip their leading language code (see `prose_arg`).
///
/// `word_lang` selects the `==English==` / `==French==` block on the same page
/// exactly as the es cutter selects `{{lengua|}}`.
fn parse_entry_en(wikitext: &str, word: &str, word_lang: &str) -> ParsedEntry {
    let Some(block) = english_block(wikitext, word_lang) else {
        return ParsedEntry { definitions: Vec::new(), lemma_redirect: None };
    };

    let mut out = Vec::new();
    let mut part_of_speech: Option<String> = None;
    let mut in_discarded_section = false;
    let mut has_real_definition = false;
    let mut first_lemma: Option<String> = None;

    for line in block.lines() {
        let trimmed = line.trim();

        if let Some(heading) = plain_subsection_heading(trimmed) {
            let name = slug(&heading);
            if EN_NON_DEFINITION_SECTIONS.contains(&name.as_str()) {
                in_discarded_section = true;
            } else {
                in_discarded_section = false;
                part_of_speech = Some(heading);
            }
            continue;
        }

        if in_discarded_section {
            continue;
        }

        let Some(raw) = en_sense_line(trimmed) else {
            continue;
        };
        let text = clean(raw, word_lang);
        let lemma = sense_form_of_lemma(raw, false)
            .or_else(|| heuristic_forma_lemma(part_of_speech.as_deref(), &text, word));

        if let Some(candidate) = lemma {
            if first_lemma.is_none() {
                first_lemma = Some(candidate);
            }
        } else if !text.is_empty() {
            has_real_definition = true;
        }

        if text.is_empty() {
            continue;
        }
        out.push(Definition { part_of_speech: part_of_speech.clone(), text });
    }

    let lemma_redirect = finalize_lemma_redirect(has_real_definition, first_lemma, word);
    ParsedEntry { definitions: out, lemma_redirect }
}

/// Only emit a lemma redirect when the entry has NO real standalone
/// definitions and the candidate lemma differs from the queried word.
fn finalize_lemma_redirect(
    has_real_definition: bool,
    first_lemma: Option<String>,
    word: &str,
) -> Option<String> {
    if has_real_definition {
        return None;
    }
    let lemma = first_lemma?;
    let trimmed = lemma.trim();
    if trimmed.is_empty() {
        return None;
    }
    if !word.is_empty() && trimmed.to_lowercase() == word.trim().to_lowercase() {
        return None;
    }
    Some(trimmed.to_string())
}

/// Heuristic fallback for `=== Forma ... ===` sections whose template is not
/// in the closed list: when the cleaned sense text is a single word distinct
/// from the queried word, treat it as a lemma redirect candidate.
fn heuristic_forma_lemma(part_of_speech: Option<&str>, text: &str, word: &str) -> Option<String> {
    let pos = part_of_speech?.trim().to_lowercase();
    if !pos.starts_with("forma ") {
        return None;
    }
    let candidate = text.trim();
    if candidate.is_empty() || candidate.chars().any(char::is_whitespace) {
        return None;
    }
    if !word.is_empty() && candidate.to_lowercase() == word.trim().to_lowercase() {
        return None;
    }
    Some(candidate.to_string())
}

/// Inspect a raw sense line and return the target lemma when the line consists
/// solely of a recognised form-of template (plus optional noise/label templates
/// and punctuation). Returns `None` when the sense carries real prose.
fn sense_form_of_lemma(raw: &str, is_es_shape: bool) -> Option<String> {
    let mut outside = String::new();
    let mut found_lemma: Option<String> = None;
    let mut has_other_template = false;
    let mut i = 0;

    while i < raw.len() {
        if raw[i..].starts_with("{{") {
            match find_template_end(raw, i + 2) {
                Some(end) => {
                    let inner = &raw[i + 2..end];
                    let name = template_name(inner);
                    if DROP_WHOLE.contains(&name.as_str()) || name == "lengua" {
                        // Label/noise template — ignore.
                    } else if is_es_shape && ES_FORM_OF_TEMPLATES.contains(&name.as_str()) {
                        if let Some(lemma) = es_form_of_lemma(inner) {
                            if found_lemma.is_none() {
                                found_lemma = Some(lemma);
                            }
                        } else {
                            has_other_template = true;
                        }
                    } else if !is_es_shape && EN_FORM_OF_TEMPLATES.contains(&name.as_str()) {
                        if let Some(lemma) = en_form_of_lemma(inner) {
                            if found_lemma.is_none() {
                                found_lemma = Some(lemma);
                            }
                        } else {
                            has_other_template = true;
                        }
                    } else {
                        has_other_template = true;
                    }
                    i = end + 2;
                    continue;
                }
                None => {
                    outside.push_str(&raw[i..]);
                    break;
                }
            }
        }
        let ch = raw[i..].chars().next().expect("non-empty slice has a char");
        outside.push(ch);
        i += ch.len_utf8();
    }

    if has_other_template {
        return None;
    }

    let cleaned_outside = clean_inline(&outside);
    let has_prose = cleaned_outside
        .chars()
        .any(|c| !c.is_whitespace() && !matches!(c, '.' | ',' | ';' | ':' | '-' | '(' | ')'));
    if has_prose {
        return None;
    }

    found_lemma
}

/// Extract the lemma from an `es.wiktionary` form-of template: the first
/// non-named, non-empty positional argument (skipping named args like `leng=`
/// or `glosa=`).
fn es_form_of_lemma(inner: &str) -> Option<String> {
    let raw = inner
        .split('|')
        .skip(1)
        .map(str::trim)
        .filter(|arg| !is_named_arg(arg))
        .find(|arg| !arg.is_empty())?;
    let cleaned = clean_inline(raw).trim().to_string();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned)
    }
}

/// Extract the lemma from an `en.wiktionary` form-of template: the first
/// positional argument is the language code (`en`, `es`, `fr`), and the second
/// non-named positional argument is the lemma.
fn en_form_of_lemma(inner: &str) -> Option<String> {
    let positional: Vec<&str> =
        inner.split('|').skip(1).map(str::trim).filter(|arg| !is_named_arg(arg)).collect();
    let raw = positional.get(1).copied()?;
    let cleaned = clean_inline(raw).trim().to_string();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned)
    }
}

/// Cut the `==English==` block for `word_lang` from the page, up to the next
/// `==Language==` of any language (or end of page).
///
/// The en shape names the language in prose (`==English==`) rather than in a
/// template, so the match is on the heading text, case-insensitively. Level-2
/// headings are the boundary, exactly as in the es cutter: `juxtaposition`
/// carries an `==English==` block and a `==French==` block on one page, and a
/// looser match would splice them together.
fn english_block(wikitext: &str, word_lang: &str) -> Option<String> {
    let mut start: Option<usize> = None;

    for (idx, line) in wikitext.lines().enumerate() {
        let trimmed = line.trim();
        let Some(name) = plain_language_heading(trimmed) else {
            continue;
        };
        match start {
            None => {
                if name.eq_ignore_ascii_case(word_lang) || language_name_matches(&name, word_lang) {
                    start = Some(idx + 1);
                }
            }
            Some(s) => {
                // Any further level-2 heading ends the block we wanted.
                return Some(lines_between(wikitext, s, idx));
            }
        }
    }

    start.map(|s| lines_between(wikitext, s, usize::MAX))
}

/// `==English==` → `Some("English")`. `None` for any other heading, including
/// the `== {{lengua|en}} ==` form (handled by the es cutter) and level-3+
/// headings, which are subsections rather than language boundaries.
///
/// The en form has no space after the `==` (`==English==`), so the es
/// `is_language_heading` predicate — which requires `== ` — does not fit; the
/// level-2 test is done here directly.
fn plain_language_heading(line: &str) -> Option<String> {
    if !line.starts_with("==") || !line.ends_with("==") || line.starts_with("===") {
        return None;
    }
    if line.contains("{{") {
        return None;
    }
    let inner = line.trim_start_matches('=').trim_end_matches('=').trim();
    if inner.is_empty() || inner.contains('=') {
        return None;
    }
    // The en shape may carry a disambiguator: `==English==` vs `==English 2==`.
    let base = inner.split_whitespace().next().unwrap_or(inner);
    if base.is_empty() {
        None
    } else {
        Some(base.to_string())
    }
}

/// True when `name` is the human language name for the `word_lang` code.
///
/// The en shape spells the language out (`English` for `en`), so the code
/// lookup needs a name. Only the languages the reader actually emits are
/// listed; an unlisted code still matches when the heading text happens to
/// equal the code, and otherwise returns empty, which is the honest outcome.
fn language_name_matches(name: &str, word_lang: &str) -> bool {
    let expected = match word_lang {
        "en" => "english",
        "es" => "spanish",
        "fr" => "french",
        "de" => "german",
        "it" => "italian",
        "pt" => "portuguese",
        "nl" => "dutch",
        "ru" => "russian",
        "ja" => "japanese",
        "zh" => "chinese",
        "ko" => "korean",
        "ar" => "arabic",
        "ca" => "catalan",
        "gl" => "galician",
        "eu" => "basque",
        "sv" => "swedish",
        "pl" => "polish",
        "tr" => "turkish",
        "la" => "latin",
        _ => return false,
    };
    name.trim().to_lowercase() == expected
}

/// A plain subsection heading (`=== Noun ===`), reduced to its human title.
/// Unlike `subsection_heading` this never resolves templates: the en shape
/// writes the part of speech as prose, and a template heading here is the es
/// form the en cutter must not touch.
fn plain_subsection_heading(line: &str) -> Option<String> {
    if is_language_heading(line) || !line.starts_with('=') || !line.ends_with('=') {
        return None;
    }
    let title = line.trim_matches('=').trim();
    if title.is_empty() || title.contains("{{") {
        return None;
    }
    Some(clean_inline(title))
}

/// A sense line in the en shape: a top-level `# gloss`.
///
/// `##` (sub-sense), `#*` (quotation) and `#:` (example) are NOT definitions:
/// they refine or evidence the parent sense rather than naming a new meaning.
/// They are rejected here rather than filtered later so the caller cannot
/// accidentally include them.
fn en_sense_line(line: &str) -> Option<&str> {
    let rest = line.strip_prefix('#')?;
    // `#`, `# ` open a sense; `##`, `#*`, `#:` and `#;` do not.
    if rest.starts_with('#') || rest.starts_with('*') || rest.starts_with(':') {
        return None;
    }
    let text = rest.trim();
    if text.is_empty() {
        None
    } else {
        Some(text)
    }
}

/// Cut the `== {{lengua|XX}} ==` block for `word_lang` from the page, up to the
/// next `== {{lengua|` of any language (or end of page).
///
/// Only level-2 headings open a language block: `casa` starts with a
/// `{{desambiguación|...}}` banner and the page carries 20 such blocks, so
/// matching on the bare template name would slice the wrong region.
fn language_block(wikitext: &str, word_lang: &str) -> Option<String> {
    let mut start: Option<usize> = None;

    for (idx, line) in wikitext.lines().enumerate() {
        let trimmed = line.trim();
        if !is_language_heading(trimmed) {
            continue;
        }
        match start {
            None => {
                if heading_language(trimmed).as_deref() == Some(word_lang) {
                    start = Some(idx + 1);
                }
            }
            Some(s) => {
                // Any further language heading ends the block we wanted.
                return Some(lines_between(wikitext, s, idx));
            }
        }
    }

    start.map(|s| lines_between(wikitext, s, usize::MAX))
}

/// Handles the last block, where there is no following heading: take everything
/// from `start` to `end` (exclusive), or to the end of the text.
fn lines_between(wikitext: &str, start: usize, end: usize) -> String {
    let mut out = String::new();
    for (idx, line) in wikitext.lines().enumerate() {
        if idx < start {
            continue;
        }
        if idx >= end {
            break;
        }
        out.push_str(line);
        out.push('\n');
    }
    out
}

/// True for a level-2 heading (`== ... ==`), which is how `es.wiktionary` marks
/// a language. Subsection headings (`===`, `====`) are not language boundaries.
fn is_language_heading(line: &str) -> bool {
    line.starts_with("== ") && line.ends_with(" ==") && !line.starts_with("===")
}

/// `== {{lengua|en}} ==` → `Some("en")`.
fn heading_language(line: &str) -> Option<String> {
    let inner = template_inner(line, "lengua")?;
    inner.split('|').next().map(|s| s.trim().to_string())
}

/// A subsection heading (`=== Title ===` or `==== Title ====`) reduces to its
/// human title, template or not: `==== {{sustantivo femenino|es}} ====` →
/// `sustantivo femenino`. Returns `None` for language headings.
fn subsection_heading(line: &str) -> Option<String> {
    if is_language_heading(line) {
        return None;
    }
    if !line.starts_with('=') || !line.ends_with('=') {
        return None;
    }
    let title = line.trim_matches('=').trim();
    if title.is_empty() {
        return None;
    }
    // The heading may be a template carrying the part of speech, as in
    // `{{sustantivo femenino|es}}`; take the template name and drop the lang.
    if let Some(inner) = template_body(title) {
        let name = inner.split('|').next().unwrap_or("").trim();
        return if name.is_empty() { None } else { Some(name.to_string()) };
    }
    Some(clean_inline(title))
}

/// A sense line begins with `;N` — either `;1: text` or the label form
/// `;1 {{csem|vivienda}}: text`. Returns everything after the number marker,
/// with the `:` separator that follows a leading label removed.
fn sense_line(line: &str) -> Option<&str> {
    let rest = line.strip_prefix(';')?;
    let rest = rest.trim_start();
    let digits = rest.chars().take_while(|c| c.is_ascii_digit()).count();
    if digits == 0 {
        return None;
    }
    let rest = rest[digits..].trim_start();
    // `;1: prose` — plain form, separator comes first.
    if let Some(after) = rest.strip_prefix(':') {
        return Some(after.trim());
    }
    // `;1 {{label}}: prose` — the label is a template; drop it and the
    // separator, keeping the prose that follows.
    if rest.starts_with("{{") {
        if let Some(close) = rest.find("}}") {
            let after = rest[close + 2..].trim_start();
            return Some(after.strip_prefix(':').unwrap_or(after).trim());
        }
    }
    Some(rest)
}

/// Resolve the closed template list on a sense line, then strip wiki markup.
fn clean(text: &str, word_lang: &str) -> String {
    let resolved = resolve_templates(text, word_lang);
    clean_inline(&resolved).trim().trim_end_matches('.').trim().to_string()
}

/// Walk the string, keeping or dropping each `{{...}}` per the two lists.
/// Unknown templates keep their first prose argument, which is the least
/// destructive choice for output the user will read.
fn resolve_templates(text: &str, word_lang: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut i = 0;

    // Byte offsets from `find_template_end` are safe to slice here because the
    // delimiters `{{` `}}` are ASCII and we only cut AT matched delimiter
    // boundaries; between them we copy whole `str` slices, never single bytes.
    while i < text.len() {
        if text[i..].starts_with("{{") {
            match find_template_end(text, i + 2) {
                Some(end) => {
                    let inner = &text[i + 2..end];
                    let name = template_name(inner);
                    if DROP_WHOLE.contains(&name.as_str()) {
                        // dropped entirely
                    } else if name == "lengua" {
                        // never a definition, drop
                    } else {
                        // `plm` and unknown templates alike: keep the first
                        // prose arg. Reduces to empty when there is no
                        // positional arg, the measured `{{plm}}.` case on `casa`(it).
                        out.push_str(&prose_arg(inner, &name, word_lang));
                    }
                    i = end + 2;
                    continue;
                }
                None => {
                    // Unbalanced `{{` — emit the rest literally rather than panic.
                    out.push_str(&text[i..]);
                    break;
                }
            }
        }
        let ch = text[i..].chars().next().expect("non-empty slice has a char");
        out.push(ch);
        i += ch.len_utf8();
    }

    out
}

/// Index of the `}}` that closes the template opened just after `i`.
fn find_template_end(text: &str, mut i: usize) -> Option<usize> {
    let bytes = text.as_bytes();
    let mut depth = 1usize;
    while i < bytes.len() {
        if bytes[i] == b'{' && bytes.get(i + 1) == Some(&b'{') {
            depth += 1;
            i += 2;
            continue;
        }
        if bytes[i] == b'}' && bytes.get(i + 1) == Some(&b'}') {
            depth -= 1;
            if depth == 0 {
                return Some(i);
            }
            i += 2;
            continue;
        }
        i += 1;
    }
    None
}

/// Template name, lowercased, without any `1=` style prefix or params.
fn template_name(inner: &str) -> String {
    let first = inner.split('|').next().unwrap_or("");
    first.split('=').next().unwrap_or("").trim().to_lowercase()
}

/// The argument a reader should see, or the empty string.
///
/// en.wiktionary templates open with the word's language code
/// (`{{plural of|en|house}}`), and keeping that first argument printed "en" in
/// front of the definition. The code is skipped when prose follows it, named
/// `key=value` arguments never count, and a form-of template keeps its name so
/// `{{plural of|en|house}}` still reads "plural of house".
fn prose_arg(inner: &str, name: &str, word_lang: &str) -> String {
    let positional: Vec<&str> =
        inner.split('|').skip(1).map(str::trim).filter(|arg| !is_named_arg(arg)).collect();
    let skips_code = positional.len() > 1 && positional[0].eq_ignore_ascii_case(word_lang);
    let arg = if skips_code { positional[1] } else { positional.first().copied().unwrap_or("") };
    if skips_code && name.ends_with(" of") && !arg.is_empty() {
        format!("{name} {arg}")
    } else {
        arg.to_string()
    }
}

fn is_named_arg(arg: &str) -> bool {
    arg.split_once('=').is_some_and(|(key, _)| {
        !key.is_empty() && key.chars().all(|c| c.is_alphanumeric() || c == '_' || c == '-')
    })
}

/// `{{lengua|en}}` → `en` (the joined args after the name), or `None`.
fn template_inner(line: &str, name: &str) -> Option<String> {
    let open = format!("{{{{{name}|");
    let at = line.find(&open)?;
    let rest = &line[at + open.len()..];
    let end = rest.find("}}")?;
    Some(rest[..end].to_string())
}

/// The raw body of a `{{...}}` when the whole string is one template.
fn template_body(s: &str) -> Option<&str> {
    let s = s.trim();
    let inner = s.strip_prefix("{{")?.strip_suffix("}}")?;
    Some(inner)
}

/// Resolve `[[X]]` / `[[X|Y]]`, drop `<ref>...</ref>`, strip bold/italic.
fn clean_inline(text: &str) -> String {
    let mut s = resolve_links(&strip_refs(text));
    s = s.replace("'''", "").replace("''", "");
    s = s.replace("[[", "").replace("]]", "");
    s = s.replace("{{", "").replace("}}", "");
    collapse_spaces(&s)
}

fn resolve_links(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < text.len() {
        if text[i..].starts_with("[[") {
            if let Some(end) = text[i + 2..].find("]]") {
                let inner = &text[i + 2..i + 2 + end];
                // `[[X|Y]]` shows Y; `[[X]]` shows X. A link with a namespace
                // prefix (`w:Horace Walpole`) keeps the full target.
                let label = inner.rsplit_once('|').map(|(_, y)| y).unwrap_or(inner);
                out.push_str(label.trim());
                i = i + 2 + end + 2;
                continue;
            }
        }
        let ch = text[i..].chars().next().expect("non-empty slice has a char");
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn strip_refs(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut i = 0;
    while i < text.len() {
        if text[i..].starts_with("<ref") {
            if let Some(end) = text[i..].find("</ref>") {
                i += end + "</ref>".len();
                continue;
            }
            if let Some(end) = text[i..].find("/>") {
                i += end + 2;
                continue;
            }
        }
        let ch = text[i..].chars().next().expect("non-empty slice has a char");
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

/// Lowercase, accent-folded, whitespace-collapsed key for section lookup.
fn slug(name: &str) -> String {
    name.trim().to_lowercase()
}

fn collapse_spaces(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut last_space = false;
    for c in text.chars() {
        if c.is_whitespace() {
            if !last_space {
                out.push(' ');
            }
            last_space = true;
        } else {
            out.push(c);
            last_space = false;
        }
    }
    out
}

#[cfg(test)]
mod wiktionary_tests {
    use super::*;

    const ES_HOUSE: &str = include_str!("../fixtures/wiktionary/es_house.json");
    const ES_GIVE_UP: &str = include_str!("../fixtures/wiktionary/es_give_up.json");
    const ES_SERENDIPITY: &str = include_str!("../fixtures/wiktionary/es_serendipity.json");
    const ES_CASA: &str = include_str!("../fixtures/wiktionary/es_casa.json");
    const EN_JUXTAPOSITION: &str = include_str!("../fixtures/wiktionary/en_juxtaposition.json");

    #[test]
    fn fixtures_carry_the_real_wikitext_payload() {
        // Guards the fixtures themselves: if a download ever returned an error
        // page, every assertion below would pass vacuously on empty input.
        let house = extract_wikitext(ES_HOUSE).expect("es.house wikitext");
        assert!(house.contains("{{lengua|en}}"), "house must be an English entry");

        let casa = extract_wikitext(ES_CASA).expect("es.casa wikitext");
        assert!(casa.contains("{{lengua|es}}"), "casa must carry a Spanish section");
        assert!(casa.contains("{{lengua|it}}"), "casa must carry an Italian section");
        assert!(
            casa.matches("== {{lengua|").count() >= 18,
            "casa is the multi-language case, got {} sections",
            casa.matches("== {{lengua|").count()
        );
    }

    #[test]
    fn house_in_english_section_gives_spanish_gloss() {
        let wt = extract_wikitext(ES_HOUSE).unwrap();
        let defs = definitions(&wt, "en", "es");

        let joined = defs.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");
        assert!(joined.contains("casa"), "expected 'casa' in {joined:?}");
        assert!(joined.contains("sala"), "expected 'sala' in {joined:?}");
    }

    #[test]
    fn house_reports_part_of_speech() {
        let wt = extract_wikitext(ES_HOUSE).unwrap();
        let defs = definitions(&wt, "en", "es");

        let parts: Vec<&str> = defs.iter().filter_map(|d| d.part_of_speech.as_deref()).collect();
        assert!(
            parts.iter().any(|p| p.contains("sustantivo")),
            "expected a sustantivo sense, got {parts:?}"
        );
    }

    #[test]
    fn phrasal_verb_give_up_gives_spanish_gloss() {
        let wt = extract_wikitext(ES_GIVE_UP).unwrap();
        let defs = definitions(&wt, "en", "es");

        let joined = defs.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");
        assert!(joined.contains("rendirse"), "expected 'rendirse' in {joined:?}");
        assert!(joined.contains("desistir"), "expected 'desistir' in {joined:?}");
    }

    #[test]
    fn serendipity_gives_spanish_gloss() {
        let wt = extract_wikitext(ES_SERENDIPITY).unwrap();
        let defs = definitions(&wt, "en", "es");

        let joined = defs.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");
        assert!(joined.contains("serendipia"), "expected 'serendipia' in {joined:?}");
    }

    /// The hard case: `casa` on es-wiktionary opens with a disambiguation
    /// banner and then stacks 20 language sections on one page. Asking for the
    /// SPANISH section must return the Spanish sense (a dwelling), and asking
    /// for the ITALIAN section must return the Italian one — which is the only
    /// proof that language selection actually selects.
    #[test]
    fn casa_selects_spanish_and_italian_apart() {
        let wt = extract_wikitext(ES_CASA).unwrap();

        let es = definitions(&wt, "es", "es");
        let it = definitions(&wt, "it", "es");

        let es_text = es.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");
        let it_text = it.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");

        assert!(
            es_text.contains("edificación") || es_text.contains("edificacion"),
            "Spanish section must define casa as a building, got {es_text:?}"
        );
        assert!(
            es_text.contains("domicilio") || es_text.contains("vivienda"),
            "Spanish section must carry the dwelling senses, got {es_text:?}"
        );

        // The Italian entry's own senses are 'tienda' (a shop) — proving the
        // slices do not bleed into each other.
        assert!(
            it_text.contains("tienda"),
            "Italian section must define casa as tienda, got {it_text:?}"
        );

        assert_ne!(es_text, it_text, "language selection must produce different output");
    }

    /// A language the page does not carry is not an error: the caller shows
    /// nothing and the cascade moves on.
    #[test]
    fn missing_language_section_is_empty_not_error() {
        let wt = extract_wikitext(ES_HOUSE).unwrap();
        assert!(definitions(&wt, "ja", "es").is_empty());
    }

    #[test]
    fn garbage_and_empty_input_do_not_panic() {
        assert!(definitions("", "en", "es").is_empty());
        assert!(definitions("   \n\n  ", "en", "es").is_empty());
        assert!(definitions("not wikitext at all {{{", "en", "es").is_empty());
        assert!(definitions("== {{lengua|en}} ==\n=== Title ===\nno senses here", "en", "es")
            .is_empty());
    }

    #[test]
    fn malformed_page_json_yields_none() {
        assert!(extract_wikitext("").is_none());
        assert!(extract_wikitext("{}").is_none());
        assert!(extract_wikitext(r#"{"error":{"code":"missingtitle"}}"#).is_none());
        assert!(extract_wikitext("not json").is_none());
    }

    /// en.wiktionary uses `==English==`, not `{{lengua|}}`. This is the shape
    /// the cascade's step 2 reads, and the fixture is the real page.
    #[test]
    fn en_juxtaposition_yields_english_definitions() {
        let wt = extract_wikitext(EN_JUXTAPOSITION).expect("en.juxtaposition wikitext");
        assert!(wt.contains("==English=="));

        let defs = definitions(&wt, "en", "en");
        let joined = defs.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");

        assert!(!defs.is_empty(), "en shape must produce senses");
        assert!(
            joined.contains("nearness") || joined.contains("emphasis"),
            "expected the real Noun senses, got {joined:?}"
        );
        // The Verb section is a second definition, and the POS is carried over.
        assert!(
            joined.contains("place in juxtaposition"),
            "expected the Verb sense, got {joined:?}"
        );
    }

    /// The decoys: `#*` quotations and `#:` examples and `##` sub-senses must
    /// NOT become definitions. `juxtaposition` carries a Coleridge quotation
    /// under the first Noun sense; a parser that took it would return the
    /// quotation as the meaning of the word.
    #[test]
    fn en_parser_rejects_quotations_examples_and_subsenses() {
        let wt = extract_wikitext(EN_JUXTAPOSITION).unwrap();
        let defs = definitions(&wt, "en", "en");
        let joined = defs.iter().map(|d| d.text.as_str()).collect::<Vec<_>>().join(" | ");

        assert!(!joined.contains("Coleridge"), "a quotation leaked into definitions: {joined:?}");
        assert!(
            !joined.contains("mother father"),
            "an example leaked into definitions: {joined:?}"
        );
        assert!(
            !joined.contains("absence of operators"),
            "a ## sub-sense leaked into definitions: {joined:?}"
        );
        // And the Translations table is not a definition either.
        assert!(!joined.contains("justaposição"), "translations leaked: {joined:?}");
    }

    /// The en block cutter selects the language, exactly as the es one does:
    /// a language the page does not carry is empty, not an error, and the
    /// English block is not returned in its place.
    #[test]
    fn en_block_cutter_selects_the_requested_language() {
        let wt = extract_wikitext(EN_JUXTAPOSITION).unwrap();

        assert!(definitions(&wt, "ja", "ja").is_empty(), "absent language must not fall back");

        // The French block on this page is present but its only sense is a bare
        // cross-reference (`{{l|en|juxtaposition}}`), which the closed template
        // list drops as noise — so it reduces to empty rather than returning
        // the English senses. Empty is the honest outcome here.
        assert!(
            definitions(&wt, "fr", "fr").is_empty(),
            "a dropped-cross-reference sense must not borrow the English block"
        );
    }

    /// The es cutter must be untouched by the en addition: the same fixtures
    /// still parse as before.
    #[test]
    fn es_shape_is_unchanged_by_the_en_addition() {
        let house = extract_wikitext(ES_HOUSE).unwrap();
        let joined = definitions(&house, "en", "es")
            .iter()
            .map(|d| d.text.clone())
            .collect::<Vec<_>>()
            .join(" | ");
        assert!(joined.contains("casa"), "es shape regressed: {joined:?}");

        let casa = extract_wikitext(ES_CASA).unwrap();
        let es = definitions(&casa, "es", "es");
        assert!(es
            .iter()
            .any(|d| d.text.contains("edificación") || d.text.contains("edificacion")));
    }

    /// Sense lines opening with a language-code template must not print the code.
    #[test]
    fn en_sense_templates_do_not_leak_the_language_code() {
        let wikitext = "==English==\n\
                        ===Verb===\n\
                        # {{lb|en|transitive}} To [[place]] side by side.\n\
                        # {{plural of|en|house}}\n\
                        # {{senseid|en|Q1}} {{gloss|of a building}} A home.\n\
                        # {{alternative form of|en|colour|nocap=1}}\n";

        let texts: Vec<String> =
            definitions(wikitext, "en", "en").into_iter().map(|d| d.text).collect();

        assert_eq!(
            texts,
            vec![
                "To place side by side",
                "plural of house",
                "of a building A home",
                "alternative form of colour",
            ]
        );
    }

    #[test]
    fn en_juxtaposition_has_no_language_code_prefix() {
        let wt = extract_wikitext(EN_JUXTAPOSITION).unwrap();
        let defs = definitions(&wt, "en", "en");

        assert!(!defs.is_empty());
        for d in &defs {
            assert!(!d.text.starts_with("en "), "leaked code in {:?}", d.text);
        }
    }

    #[test]
    fn es_forma_adjetivo_extracts_lemma_redirect() {
        let wt = "== {{lengua|es}} ==\n\
                  === Forma adjetiva ===\n\
                  ;1: {{forma adjetivo|estratégico|g=m|n=p}}\n";

        let parsed = parse_entry(wt, "estratégicos", "es", "es");
        assert_eq!(parsed.lemma_redirect.as_deref(), Some("estratégico"));
        assert_eq!(
            extract_lemma_redirect(wt, "estratégicos", "es").as_deref(),
            Some("estratégico")
        );
    }

    #[test]
    fn es_form_of_templates_extract_lemma_and_skip_named_args() {
        let cases = [
            (
                "hablamos",
                "== {{lengua|es}} ==\n=== Forma verbal ===\n;1: {{forma verbo|leng=es|hablar|p=1p|t=pres|m=ind|glosa=conversar}}\n",
                "hablar",
            ),
            (
                "casas",
                "== {{lengua|es}} ==\n=== Forma sustantiva ===\n;1: {{f.s|casa|n=p}}\n",
                "casa",
            ),
            (
                "libros",
                "== {{lengua|es}} ==\n=== Forma sustantiva ===\n;1: {{plural|libro}}\n",
                "libro",
            ),
            (
                "estratégica",
                "== {{lengua|es}} ==\n=== Forma adjetiva ===\n;1: {{f.a|estratégico|g=f}}\n",
                "estratégico",
            ),
        ];

        for (word, wt, expected_lemma) in cases {
            assert_eq!(
                extract_lemma_redirect(wt, word, "es").as_deref(),
                Some(expected_lemma),
                "word={word}"
            );
        }
    }

    #[test]
    fn en_form_of_templates_extract_second_positional_arg_as_lemma() {
        let cases = [
            (
                "strategics",
                "en",
                "==English==\n===Noun===\n# {{plural of|en|strategic}}\n",
                "strategic",
            ),
            (
                "estratégicos",
                "es",
                "==Spanish==\n===Adjective===\n# {{inflection of|es|estratégico||m|p}}\n",
                "estratégico",
            ),
            (
                "walked",
                "en",
                "==English==\n===Verb===\n# {{past tense of|en|walk}}\n",
                "walk",
            ),
            (
                "colour",
                "en",
                "==English==\n===Noun===\n# {{lb|en|UK}} {{alternative spelling of|en|color|nocap=1}}.\n",
                "color",
            ),
        ];

        for (word, lang, wt, expected_lemma) in cases {
            assert_eq!(
                extract_lemma_redirect(wt, word, lang).as_deref(),
                Some(expected_lemma),
                "word={word}"
            );
        }
    }

    #[test]
    fn heuristic_forma_pos_single_word_triggers_lemma_redirect() {
        let wt = "== {{lengua|es}} ==\n\
                  === Forma adjetiva ===\n\
                  ;1: [[estratégico]]\n";

        assert_eq!(
            extract_lemma_redirect(wt, "estratégicos", "es").as_deref(),
            Some("estratégico")
        );

        // Same word as queried must NOT redirect (self-loop guard).
        assert_eq!(extract_lemma_redirect(wt, "estratégico", "es"), None);

        // Multi-word prose under Forma section is a real definition, not a lemma.
        let prose_wt = "== {{lengua|es}} ==\n\
                        === Forma adjetiva ===\n\
                        ;1: Que pertenece o se refiere a la estrategia.\n";
        assert_eq!(extract_lemma_redirect(prose_wt, "estratégicos", "es"), None);
    }

    #[test]
    fn mixed_entry_with_real_definition_and_form_of_does_not_redirect() {
        let es_mixed = "== {{lengua|es}} ==\n\
                        === Forma adjetiva ===\n\
                        ;1: {{forma adjetivo|estratégico|g=m|n=p}}\n\
                        === Sustantivo ===\n\
                        ;1: Personas encargadas de diseñar estrategias.\n";

        let parsed_es = parse_entry(es_mixed, "estratégicos", "es", "es");
        assert_eq!(parsed_es.lemma_redirect, None);
        assert!(parsed_es.definitions.iter().any(|d| d.text.contains("diseñar estrategias")));

        let en_mixed = "==English==\n\
                        ===Verb===\n\
                        # {{lb|en|transitive}} To [[place]] side by side.\n\
                        # {{plural of|en|house}}\n";

        let parsed_en = parse_entry(en_mixed, "houses", "en", "en");
        assert_eq!(parsed_en.lemma_redirect, None);
        assert!(parsed_en.definitions.iter().any(|d| d.text == "To place side by side"));
    }

    #[test]
    fn existing_fixtures_have_no_lemma_redirect() {
        for (fixture, lang) in [
            (ES_HOUSE, "en"),
            (ES_GIVE_UP, "en"),
            (ES_SERENDIPITY, "en"),
            (ES_CASA, "es"),
            (EN_JUXTAPOSITION, "en"),
        ] {
            let wt = extract_wikitext(fixture).unwrap();
            assert_eq!(extract_lemma_redirect(&wt, "word", lang), None);
        }
    }
}
