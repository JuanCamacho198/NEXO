package com.nexo.presentation.strings

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class RatingStringFormatTest {
    private fun androidRoot(): File =
        generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }

    private fun ratingStrings(): List<Triple<File, String, String>> =
        androidRoot()
            .walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.name == "strings.xml" && it.parentFile.name.startsWith("values") }
            .filter { it.invariantSeparatorsPath.contains("/src/main/res/") }
            .flatMap { file ->
                val nodes =
                    DocumentBuilderFactory
                        .newInstance()
                        .newDocumentBuilder()
                        .parse(file)
                        .getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) }.map { Triple(file, it.attributes.getNamedItem("name").nodeValue, it.textContent) }
            }.filter { (_, name, _) -> name.contains("rating") }
            .toList()

    @Test
    fun ratingStrings_formatWithStringArguments_inEnglishAndSpanish() {
        val strings = ratingStrings()
        assertTrue("no rating strings found", strings.isNotEmpty())
        for (locale in listOf(Locale.ENGLISH, Locale("es"))) {
            for ((file, name, text) in strings) {
                runCatching { String.format(locale, text, "4,5", "4,5", "4,5") }
                    .onFailure { throw AssertionError("$name in ${file.parentFile.name} (${file.invariantSeparatorsPath}) rejects String args: $it") }
            }
        }
    }
}
