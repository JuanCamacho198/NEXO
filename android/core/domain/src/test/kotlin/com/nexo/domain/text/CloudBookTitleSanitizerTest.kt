package com.nexo.domain.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CloudBookTitleSanitizerTest {
    @Test
    fun `strips trailing UUID suffixes with hyphen, dashes, or underscore`() {
        assertEquals(
            "Dune",
            sanitizeCloudBookTitle("Dune - 550e8400-e29b-41d4-a716-446655440000"),
        )
        assertEquals(
            "Dune",
            sanitizeCloudBookTitle("Dune_550E8400-E29B-41D4-A716-446655440000"),
        )
        assertEquals(
            "Cien años de soledad",
            sanitizeCloudBookTitle("Cien años de soledad – 123e4567-e89b-12d3-a456-426614174000"),
        )
        assertEquals(
            "The Dispossessed",
            sanitizeCloudBookTitle("The Dispossessed — abcdef01-2345-6789-abcd-ef0123456789"),
        )
    }

    @Test
    fun `strips trailing torrent hash suffixes case-insensitively`() {
        assertEquals(
            "El Quijote",
            sanitizeCloudBookTitle("El Quijote - torrent9f8e7d6c5b4a3210"),
        )
        assertEquals(
            "Foundation",
            sanitizeCloudBookTitle("Foundation_TORRENT0123456789ABCDEF1234"),
        )
        assertEquals(
            "Neuromancer",
            sanitizeCloudBookTitle("Neuromancer — torrentaabbccddeeff"),
        )
    }

    @Test
    fun `strips chained technical suffixes when both torrent hash and UUID are present`() {
        assertEquals(
            "Hyperion",
            sanitizeCloudBookTitle(
                "Hyperion - torrent0123456789ab - 550e8400-e29b-41d4-a716-446655440000",
            ),
        )
    }

    @Test
    fun `keeps normal titles intact`() {
        assertEquals("The Hobbit", sanitizeCloudBookTitle("The Hobbit"))
        assertEquals("1984", sanitizeCloudBookTitle("1984"))
        assertEquals("Dune - Volume 2", sanitizeCloudBookTitle("Dune - Volume 2"))
        assertEquals("War and Peace — Book I", sanitizeCloudBookTitle("War and Peace — Book I"))
        assertEquals("Catalog_2026", sanitizeCloudBookTitle("Catalog_2026"))
        assertEquals(
            "Torrent Guide - torrent12345",
            sanitizeCloudBookTitle("Torrent Guide - torrent12345"),
        )
        assertEquals(
            "550e8400-e29b-41d4-a716-446655440000",
            sanitizeCloudBookTitle("550e8400-e29b-41d4-a716-446655440000"),
        )
    }

    @Test
    fun `never blanks out a title that consists only of a suffix or whitespace`() {
        assertEquals("", sanitizeCloudBookTitle("   "))
        assertEquals(
            "- 550e8400-e29b-41d4-a716-446655440000",
            sanitizeCloudBookTitle("- 550e8400-e29b-41d4-a716-446655440000"),
        )
    }

    @Test
    fun `normalizes and orders available cloud book formats`() {
        assertEquals("EPUB", normalizeCloudBookFormat(""))
        assertEquals("PDF", normalizeCloudBookFormat("  pdf "))
        assertEquals(
            listOf("EPUB", "PDF", "CBZ", "DJVU"),
            extractCloudBookFormats(listOf("pdf", "cbz", "EPUB", "djvu", "  pdf ", "")),
        )
    }

    @Test
    fun `computes deterministic warm cover palette index within bounds`() {
        val first = warmCoverPaletteIndex("Dune", paletteCount = 6)
        val second = warmCoverPaletteIndex("  dune ", paletteCount = 6)
        assertEquals(first, second)
        assertTrue(first in 0 until 6)
    }
}
