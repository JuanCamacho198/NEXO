package com.nexo.domain.definition

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parser proven against the REAL downloaded wikitext fixtures.
 *
 * The fixtures under `src/test/resources/wiktionary/fixtures/` are verbatim
 * responses from `{lang}.wiktionary.org/w/api.php?action=parse&prop=wikitext`.
 * They are the parser's contract: a rule that the real pages do not exercise is
 * not a rule the parser needs.
 *
 * No test in this file touches the network.
 */
class WiktionaryParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The fixture is the raw API envelope; the parser takes `parse.wikitext["*"]`.
     * Pulling it here proves the envelope the client targets is the one the real
     * download produced.
     */
    private fun wikitext(name: String): String {
        val raw =
            javaClass.classLoader
                ?.getResourceAsStream("wiktionary/fixtures/$name")
                ?.bufferedReader()
                ?.readText()
                ?: error("missing test fixture wiktionary/fixtures/$name")
        val root = json.parseToJsonElement(raw)
        val parse = root.jsonObject["parse"] ?: error("fixture $name has no parse node")
        val node = parse.jsonObject["wikitext"] ?: error("fixture $name has no wikitext")
        return node.jsonObject["*"]?.jsonPrimitive?.content
            ?: error("fixture $name has no wikitext[*]")
    }

    // ── The fixtures themselves ───────────────────────────────────────────

    /**
     * Guards the fixtures: if a download had returned an error page, every
     * assertion below would pass vacuously on empty input.
     */
    @Test
    fun fixtures_carry_the_real_wikitext_payload() {
        val house = wikitext("es_house.json")
        assertTrue("house must be an English entry", house.contains("{{lengua|en}}"))

        val casa = wikitext("es_casa.json")
        assertTrue("casa must carry a Spanish section", casa.contains("{{lengua|es}}"))
        assertTrue("casa must carry an Italian section", casa.contains("{{lengua|it}}"))
        assertTrue(
            "casa is the multi-language case",
            casa.split("== {{lengua|").size - 1 >= 18,
        )

        val juxtaposition = wikitext("en_juxtaposition.json")
        assertTrue("juxtaposition is an en-wiktionary page", juxtaposition.contains("==English=="))
    }

    // ── The es shape ──────────────────────────────────────────────────────

    @Test
    fun house_in_english_section_gives_spanish_gloss() {
        val defs = WiktionaryParser.definitions(wikitext("es_house.json"), "en", "es")
        val joined = defs.joinToString(" | ") { it.text }
        assertTrue("expected 'casa' in $joined", joined.contains("casa"))
        assertTrue("expected 'sala' in $joined", joined.contains("sala"))
    }

    @Test
    fun house_reports_part_of_speech() {
        val defs = WiktionaryParser.definitions(wikitext("es_house.json"), "en", "es")
        val parts = defs.mapNotNull { it.partOfSpeech }
        assertTrue("expected a sustantivo sense, got $parts", parts.any { it.contains("sustantivo") })
    }

    @Test
    fun phrasal_verb_give_up_gives_spanish_gloss() {
        val defs = WiktionaryParser.definitions(wikitext("es_give_up.json"), "en", "es")
        val joined = defs.joinToString(" | ") { it.text }
        assertTrue("expected 'rendirse' in $joined", joined.contains("rendirse"))
        assertTrue("expected 'desistir' in $joined", joined.contains("desistir"))
    }

    @Test
    fun serendipity_gives_spanish_gloss() {
        val defs = WiktionaryParser.definitions(wikitext("es_serendipity.json"), "en", "es")
        val joined = defs.joinToString(" | ") { it.text }
        assertTrue("expected 'serendipia' in $joined", joined.contains("serendipia"))
    }

    /**
     * The hard case: `casa` stacks 20 language sections on one page. Asking for
     * the SPANISH section must return the Spanish sense (a dwelling), and asking
     * for the ITALIAN one must return the Italian sense — the only proof that
     * language selection actually selects.
     */
    @Test
    fun casa_selects_spanish_and_italian_apart() {
        val wikitext = wikitext("es_casa.json")
        val es = WiktionaryParser.definitions(wikitext, "es", "es").joinToString(" | ") { it.text }
        val it = WiktionaryParser.definitions(wikitext, "it", "es").joinToString(" | ") { it.text }

        assertTrue(
            "Spanish section must define casa as a building, got $es",
            es.contains("edificación") || es.contains("edificacion"),
        )
        assertTrue(
            "Spanish section must carry the dwelling senses, got $es",
            es.contains("domicilio") || es.contains("vivienda"),
        )
        assertTrue("Italian section must define casa as tienda, got $it", it.contains("tienda"))
        assertEquals("language selection must produce different output", false, es == it)
    }

    /** A language the page does not carry is not an error: empty, not a throw. */
    @Test
    fun missing_language_section_is_empty_not_error() {
        assertTrue(WiktionaryParser.definitions(wikitext("es_house.json"), "ja", "es").isEmpty())
    }

    // ── The en shape ──────────────────────────────────────────────────────

    @Test
    fun en_juxtaposition_yields_english_definitions() {
        val defs = WiktionaryParser.definitions(wikitext("en_juxtaposition.json"), "en", "en")
        val joined = defs.joinToString(" | ") { it.text }
        assertTrue("en shape must produce senses", defs.isNotEmpty())
        assertTrue(
            "expected the real Noun senses, got $joined",
            joined.contains("nearness") || joined.contains("emphasis"),
        )
        assertTrue(
            "expected the Verb sense, got $joined",
            joined.contains("place in juxtaposition"),
        )
    }

    /**
     * The decoys: `#*` quotations, `#:` examples, `##` sub-senses and the
     * Translations table must NOT become definitions. A parser that took them
     * would return a quotation as the meaning of the word.
     */
    @Test
    fun en_parser_rejects_quotations_examples_and_subsenses() {
        val defs = WiktionaryParser.definitions(wikitext("en_juxtaposition.json"), "en", "en")
        val joined = defs.joinToString(" | ") { it.text }
        assertTrue("a quotation leaked: $joined", !joined.contains("Coleridge"))
        assertTrue("an example leaked: $joined", !joined.contains("mother father"))
        assertTrue("a ## sub-sense leaked: $joined", !joined.contains("absence of operators"))
        assertTrue("translations leaked: $joined", !joined.contains("justaposição"))
    }

    /** The en block cutter selects the language, as the es one does. */
    @Test
    fun en_block_cutter_selects_the_requested_language() {
        val wikitext = wikitext("en_juxtaposition.json")
        assertTrue(
            "absent language must not fall back",
            WiktionaryParser.definitions(wikitext, "ja", "ja").isEmpty(),
        )
        assertTrue(
            "a dropped cross-reference must not borrow the English block",
            WiktionaryParser.definitions(wikitext, "fr", "fr").isEmpty(),
        )
    }

    /** Sense lines opening with a language-code template must not print the code. */
    @Test
    fun en_sense_templates_do_not_leak_the_language_code() {
        val wikitext =
            """
            ==English==
            ===Verb===
            # {{lb|en|transitive}} To [[place]] side by side.
            # {{plural of|en|house}}
            # {{senseid|en|Q1}} {{gloss|of a building}} A home.
            # {{alternative form of|en|colour|nocap=1}}
            """.trimIndent()

        val texts = WiktionaryParser.definitions(wikitext, "en", "en").map { it.text }

        assertEquals(
            listOf("To place side by side", "plural of house", "of a building A home", "alternative form of colour"),
            texts,
        )
    }

    @Test
    fun en_juxtaposition_has_no_language_code_prefix() {
        val defs = WiktionaryParser.definitions(wikitext("en_juxtaposition.json"), "en", "en")

        assertTrue(defs.isNotEmpty())
        defs.forEach { assertTrue("leaked code in '${it.text}'", !it.text.startsWith("en ")) }
    }

    // ── Form-of / lemma redirect extraction ───────────────────────────────

    @Test
    fun es_forma_adjetivo_extracts_lemma_and_marks_form_of_only() {
        val wikitext =
            """
            == {{lengua|es}} ==
            === Forma adjetiva ===
            ;1: {{forma adjetivo|estratégico|g=m|n=p}}
            """.trimIndent()

        val parsed = WiktionaryParser.parsePage(wikitext, "es", "es", queriedWord = "estratégicos")

        assertTrue(parsed.isFormOfOnly)
        assertEquals("estratégico", parsed.lemmaRedirect)
        assertEquals("estratégico", WiktionaryParser.extractLemmaRedirect(wikitext, "es", "estratégicos"))
    }

    @Test
    fun es_form_of_templates_extract_first_positional_lemma_skipping_named_args() {
        val verbo =
            """
            == {{lengua|es}} ==
            === Forma verbal ===
            ;1: {{forma verbo|leng=es|hablar|p=3s|t=pres|m=ind}}
            """.trimIndent()
        val sustantivo =
            """
            == {{lengua|es}} ==
            === Forma sustantiva ===
            ;1: {{f.s|casa|g=f|n=p}}
            """.trimIndent()
        val plural =
            """
            == {{lengua|es}} ==
            === Forma sustantiva ===
            ;1: {{plural|libro}}.
            """.trimIndent()

        assertEquals("hablar", WiktionaryParser.extractLemmaRedirect(verbo, "es", "habla"))
        assertEquals("casa", WiktionaryParser.extractLemmaRedirect(sustantivo, "es", "casas"))
        assertEquals("libro", WiktionaryParser.extractLemmaRedirect(plural, "es", "libros"))
    }

    @Test
    fun en_form_of_templates_extract_second_positional_lemma() {
        val pluralOf =
            """
            ==English==
            ===Adjective===
            # {{plural of|en|strategic}}
            """.trimIndent()
        val inflectionOf =
            """
            ==Spanish==
            ===Adjective===
            # {{inflection of|es|estratégico||m|p}}
            """.trimIndent()
        val pastTenseOf =
            """
            ==English==
            ===Verb===
            # {{past tense of|en|walk}}
            """.trimIndent()

        assertEquals("strategic", WiktionaryParser.extractLemmaRedirect(pluralOf, "en", "strategics"))
        assertEquals("estratégico", WiktionaryParser.extractLemmaRedirect(inflectionOf, "es", "estratégicos"))
        assertEquals("walk", WiktionaryParser.extractLemmaRedirect(pastTenseOf, "en", "walked"))
    }

    @Test
    fun forma_heading_with_single_word_stub_is_heuristic_lemma_redirect() {
        val wikitext =
            """
            == {{lengua|es}} ==
            === Forma adjetiva ===
            ;1: [[estratégico]]
            """.trimIndent()

        val parsed = WiktionaryParser.parsePage(wikitext, "es", "es", queriedWord = "estratégicos")

        assertTrue(parsed.isFormOfOnly)
        assertEquals("estratégico", parsed.lemmaRedirect)

        // Same word as queriedWord must NOT self-redirect.
        val selfParsed = WiktionaryParser.parsePage(wikitext, "es", "es", queriedWord = "estratégico")
        assertFalse(selfParsed.isFormOfOnly)
        assertNull(selfParsed.lemmaRedirect)
    }

    @Test
    fun mixed_entry_with_real_definition_and_form_of_does_not_redirect() {
        val wikitext =
            """
            == {{lengua|es}} ==
            === {{sustantivo masculino|es}} ===
            ;1: Edificio destinado a vivienda.
            === Forma verbal ===
            ;1: {{forma verbo|casar|p=3s|t=pres|m=ind}}
            """.trimIndent()

        val parsed = WiktionaryParser.parsePage(wikitext, "es", "es", queriedWord = "casa")

        assertFalse(parsed.isFormOfOnly)
        assertNull(parsed.lemmaRedirect)
        assertTrue(parsed.definitions.any { it.text.contains("Edificio destinado a vivienda") })
    }

    // ── Totality ──────────────────────────────────────────────────────────

    @Test
    fun garbage_and_empty_input_do_not_throw() {
        assertTrue(WiktionaryParser.definitions("", "en", "es").isEmpty())
        assertTrue(WiktionaryParser.definitions("   \n\n  ", "en", "es").isEmpty())
        assertTrue(WiktionaryParser.definitions("not wikitext at all {{{", "en", "es").isEmpty())
        assertTrue(
            WiktionaryParser
                .definitions("== {{lengua|en}} ==\n=== Title ===\nno senses here", "en", "es")
                .isEmpty(),
        )
    }
}
