package com.nexo.presentation.screen.pdfjs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The policy is the boundary the viewer's own assets run inside; these assertions are what
 * fail if someone relaxes it to make a feature work instead of shaping the feature to it.
 */
class PdfJsContentSecurityPolicyTest {
    private val directives: Map<String, List<String>> =
        CONTENT_SECURITY_POLICY
            .split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .associate { directive ->
                val parts = directive.split(' ')
                parts.first() to parts.drop(1)
            }

    private fun sources(name: String): List<String> = directives.getValue(name)

    @Test
    fun scriptSrc_allowsSelfAndWasmOnly() {
        assertTrue(sources("script-src").containsAll(listOf("'self'", "'wasm-unsafe-eval'")))
        assertTrue(sources("script-src").none { it.startsWith("http") })
    }

    @Test
    fun scriptSrc_neverGainsEvalOrInline() {
        assertFalse(sources("script-src").contains("'unsafe-eval'"))
        assertFalse(sources("script-src").contains("'unsafe-inline'"))
    }

    @Test
    fun unsafeInline_isConfinedToStyles() {
        val relaxed = directives.filterValues { it.contains("'unsafe-inline'") }.keys
        assertTrue("unsafe-inline leaked into $relaxed", relaxed.all { it == "style-src" })
    }

    @Test
    fun defaultSrc_isNoneSoAnUnlistedKindIsRefused() {
        assertEquals(listOf("'none'"), sources("default-src"))
    }

    @Test
    fun networkOrigins_areLimitedToTheAssetOrigin() {
        assertEquals(listOf("'self'"), sources("connect-src"))
        assertTrue(sources("worker-src").contains("'self'"))
        assertEquals(listOf("'none'"), sources("frame-ancestors"))
    }
}
