package dev.estante.core

import dev.estante.core.cover.Covers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoversTest {

    @Test
    fun `gradients are deterministic and well formed`() {
        val first = Covers.gradientHex("The Left Hand of Darkness")
        val second = Covers.gradientHex("The Left Hand of Darkness")
        assertEquals(first, second)
        assertTrue(first.first.startsWith("#") && first.first.length == 7)
        assertTrue(first.second.startsWith("#") && first.second.length == 7)
    }

    @Test
    fun `different titles can get different gradients`() {
        val seeds = listOf("Dune", "Piranesi", "Beloved", "Solaris", "Ulysses", "Middlemarch")
        assertTrue(seeds.map { Covers.gradientHex(it) }.toSet().size > 1)
    }

    @Test
    fun `monograms take up to two initials`() {
        assertEquals("TL", Covers.monogram("The Left Hand of Darkness"))
        assertEquals("D", Covers.monogram("Dune"))
        assertEquals("", Covers.monogram("   "))
    }

    @Test
    fun `image types are sniffed from their bytes`() {
        val png = Fixtures.ONE_PIXEL_PNG
        assertEquals("image/png", Covers.mimeFor(png))
        assertEquals("image/jpeg", Covers.mimeFor(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0, 0)))
        assertEquals("image/gif", Covers.mimeFor("GIF89a".toByteArray()))
        assertEquals("image/webp", Covers.mimeFor("RIFFxxxxWEBP".toByteArray()))
        assertEquals("png", Covers.extensionFor("image/png"))
        assertEquals("jpg", Covers.extensionFor("image/jpeg"))
    }
}
