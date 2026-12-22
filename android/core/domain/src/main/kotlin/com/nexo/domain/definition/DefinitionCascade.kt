package com.nexo.domain.definition

import com.nexo.domain.model.WiktionaryErrorCode
import com.nexo.domain.model.WiktionaryFetch

/**
 * A source of raw wikitext: the URL boundary the cascade drives, injected so the
 * ordering can be asserted with fakes and never touches the network in a test.
 *
 * The result tells the cascade three different things and keeps them apart:
 * [WiktionaryFetch.Success] is a page to parse, [WiktionaryFetch.MissingPage] is
 * a reachable wiki that does not have the word, and [WiktionaryFetch.Failure] is
 * a source that did not answer. "Missing" and "failed" are NOT the same, which is
 * what lets the cascade report a true failure honestly (ODD invariant 2).
 */
fun interface WikitextSource {
    suspend fun fetch(
        word: String,
        wikiLanguage: String,
    ): WiktionaryFetch
}

/** A translation of [text] into [targetLanguage], or a failure. */
fun interface GlossTranslator {
    suspend fun translate(
        text: String,
        targetLanguage: String,
    ): String?
}

/**
 * The 3-step definition cascade — the order is the whole design.
 *
 * 1. `{readerLanguage}.wiktionary` for the WORD's own language. When it hits,
 *    the gloss is already in the reader's language and was written by a human
 *    (`casa` for `house`). Marked [DefinitionSource.Native]. Best outcome,
 *    preferred on purpose. SKIPPED when the word's language is unknown, because
 *    the `{{lengua|XX}}` section cannot be chosen.
 * 2. `en.wiktionary`, the same word. The COVERAGE fallback: many words are not
 *    on the reader's-language wiki at all.
 * 3. MyMemory, translating the step-2 English gloss into the reader's language.
 *    Marked [DefinitionSource.Translated], and the UI must say so — this is the
 *    only step that can invent a wrong answer.
 *
 * ## The two outcomes that must not be conflated
 *
 * - Every source REACHED and none had a usable gloss → [DefinitionResult.empty],
 *   the honest "no definition", with `source = null`. A source returning
 *   [WiktionaryFetch.MissingPage] or an empty parse counts as reaching it.
 * - Every source FAILED to answer (network/HTTP/parse) → the result carries a
 *   [DefinitionFailure]. The reader is told the service failed, NOT that their
 *   word does not exist.
 *
 * A transport failure of ONE source never aborts the cascade: that source MISSES
 * and the next one runs. A definition from a later source beats a hard error from
 * an earlier one. Only when EVERY source has failed is a failure reported.
 */
class DefinitionCascade(
    private val nativeSource: WikitextSource,
    private val englishSource: WikitextSource,
    private val translator: GlossTranslator,
    private val englishWikiLanguage: String = ENGLISH_WIKI,
) {
    suspend fun define(request: DefinitionRequest): DefinitionResult {
        val word = request.word.trim()
        val reader = request.readerLanguage
        val wordLanguage = request.wordLanguage
        if (word.isEmpty()) {
            return DefinitionResult(
                word = word,
                definitions = emptyList(),
                source = null,
                wordLanguage = wordLanguage.wordLanguage,
                readerLanguage = reader,
                wordLanguageKnown = wordLanguage.known,
                failure = DefinitionFailure(DefinitionErrorCode.EMPTY_WORD, "empty word"),
            )
        }

        // Step 1 — the reader's-language wiki, native gloss. Skipped when the
        // word's language is unknown.
        var nativeFailed = false
        var unreachable = false
        if (wordLanguage.known) {
            val nativeLookup = fetchWithLemmaHop(nativeSource, word, wordLanguage.wordLanguage, reader)
            if (nativeLookup.definitions.isNotEmpty()) {
                return nativeResult(word, nativeLookup.definitions, reader, wordLanguage)
            }
            nativeFailed = nativeLookup.failed
            unreachable = unreachable || nativeLookup.unreachable
        }

        // Step 2 — en.wiktionary, English gloss.
        val englishLookup =
            fetchWithLemmaHop(englishSource, word, wordLanguage.wordLanguage, englishWikiLanguage)
        val englishFailed = englishLookup.failed
        unreachable = unreachable || englishLookup.unreachable
        val englishDefs: List<DefinitionItem> = englishLookup.definitions

        // Step 3 — translate the English gloss into the reader's language. Every
        // sense is attempted; a partial success is still shown.
        if (englishDefs.isNotEmpty()) {
            val items = mutableListOf<DefinitionItem>()
            var translatedAny = false
            for (def in englishDefs) {
                val translated = translator.translate(def.text, reader)
                if (translated != null && translated.isNotBlank()) {
                    translatedAny = true
                    items += DefinitionItem(text = translated, partOfSpeech = def.partOfSpeech)
                }
            }
            if (translatedAny) {
                return DefinitionResult(
                    word = word,
                    definitions = items,
                    source = DefinitionSource.Translated,
                    wordLanguage = wordLanguage.wordLanguage,
                    readerLanguage = reader,
                    wordLanguageKnown = wordLanguage.known,
                )
            }
        }

        // Every source was reached and none had a usable gloss: the honest empty
        // result, not an error.
        if (!nativeFailed && !englishFailed) {
            return DefinitionResult.empty(
                word = word,
                readerLanguage = reader,
                wordLanguage = wordLanguage.wordLanguage,
                wordLanguageKnown = wordLanguage.known,
            )
        }

        // At least one source failed. If NOTHING was reachable, that is a service
        // failure and must not be presented as "the word has no definition".
        // NETWORK only when a source could not be reached at all: an HTTP or parse
        // error means the device is online and the service is what failed.
        return DefinitionResult(
            word = word,
            definitions = emptyList(),
            source = null,
            wordLanguage = wordLanguage.wordLanguage,
            readerLanguage = reader,
            wordLanguageKnown = wordLanguage.known,
            failure =
                if (unreachable) {
                    DefinitionFailure(DefinitionErrorCode.NETWORK, "no source could be reached")
                } else {
                    DefinitionFailure(DefinitionErrorCode.HTTP_ERROR, "no source answered usably")
                },
        )
    }

    private suspend fun fetchWithLemmaHop(
        source: WikitextSource,
        word: String,
        wordLanguage: String,
        wikiLanguage: String,
    ): SourceLookup {
        val fetch = source.fetch(word, wikiLanguage)
        return when (fetch) {
            is WiktionaryFetch.Success -> {
                val parsed =
                    WiktionaryParser.parsePage(
                        wikitext = fetch.wikitext,
                        wordLanguage = wordLanguage,
                        wikiLanguage = wikiLanguage,
                        queriedWord = word,
                    )
                if (!parsed.isFormOfOnly) {
                    SourceLookup(definitions = parsed.definitions)
                } else {
                    followLemmaHop(source, word, parsed.lemmaRedirect, wordLanguage, wikiLanguage)
                }
            }
            WiktionaryFetch.MissingPage -> SourceLookup(emptyList())
            is WiktionaryFetch.Failure ->
                SourceLookup(
                    definitions = emptyList(),
                    failed = true,
                    unreachable = fetch.code == WiktionaryErrorCode.NETWORK,
                )
        }
    }

    /**
     * Follows at most ONE hop from a form-of-only entry to its base [lemma].
     * Never loops; if the lemma page is missing, fails, or is itself only a
     * form-of entry, returns empty so the cascade falls through cleanly instead
     * of displaying a 1-word stub.
     */
    private suspend fun followLemmaHop(
        source: WikitextSource,
        originalWord: String,
        lemma: String?,
        wordLanguage: String,
        wikiLanguage: String,
    ): SourceLookup {
        val target = lemma?.trim().orEmpty()
        if (target.isEmpty() || target.equals(originalWord, ignoreCase = true)) {
            return SourceLookup(emptyList())
        }
        return when (val hop = source.fetch(target, wikiLanguage)) {
            is WiktionaryFetch.Success -> {
                val hopParsed =
                    WiktionaryParser.parsePage(
                        wikitext = hop.wikitext,
                        wordLanguage = wordLanguage,
                        wikiLanguage = wikiLanguage,
                        queriedWord = target,
                    )
                if (!hopParsed.isFormOfOnly && hopParsed.definitions.isNotEmpty()) {
                    SourceLookup(definitions = hopParsed.definitions)
                } else {
                    SourceLookup(emptyList())
                }
            }
            WiktionaryFetch.MissingPage, is WiktionaryFetch.Failure -> SourceLookup(emptyList())
        }
    }

    private data class SourceLookup(
        val definitions: List<DefinitionItem>,
        val failed: Boolean = false,
        val unreachable: Boolean = false,
    )

    private fun nativeResult(
        word: String,
        defs: List<DefinitionItem>,
        reader: String,
        wordLanguage: WordLanguage,
    ): DefinitionResult =
        DefinitionResult(
            word = word,
            definitions = defs,
            source = DefinitionSource.Native,
            wordLanguage = wordLanguage.wordLanguage,
            readerLanguage = reader,
            wordLanguageKnown = wordLanguage.known,
        )

    private companion object {
        const val ENGLISH_WIKI = "en"
    }
}
