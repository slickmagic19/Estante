package dev.estante.core

import dev.estante.core.text.BookEncoding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EncodingTest {

    @Test
    fun `plain ascii is utf-8 and lossless`() {
        val decoded = BookEncoding.decode("Hello, world.".toByteArray())
        assertEquals("Hello, world.", decoded.text)
        assertEquals("utf-8", decoded.encoding)
        assertFalse(decoded.lossy)
    }

    @Test
    fun `a utf-8 bom is stripped rather than kept as a character`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Café".toByteArray()
        val decoded = BookEncoding.decode(bytes)
        assertEquals("Café", decoded.text)
        assertFalse(decoded.text.startsWith('\uFEFF'))
        assertEquals("utf-8", decoded.encoding)
    }

    @Test
    fun `utf-16 little endian with a bom round trips`() {
        val original = "Chapter One — Café"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16(original, true)
        val decoded = BookEncoding.decode(bytes)
        assertEquals(original, decoded.text)
        assertEquals("utf-16le", decoded.encoding)
        assertFalse(decoded.lossy)
    }

    @Test
    fun `utf-16 big endian with a bom round trips`() {
        val original = "Chapter Two — naïve"
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + utf16(original, false)
        val decoded = BookEncoding.decode(bytes)
        assertEquals(original, decoded.text)
        assertEquals("utf-16be", decoded.encoding)
    }

    @Test
    fun `utf-16 without a bom is still detected`() {
        val original = "A long enough run of plain ASCII prose to sniff."
        val decoded = BookEncoding.decode(utf16(original, true))
        assertEquals(original, decoded.text)
        assertEquals("utf-16le", decoded.encoding)
    }

    @Test
    fun `windows-1252 text keeps its accents`() {
        val bytes = byteArrayOf(
            'C'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte(), ' '.code.toByte(),
            'n'.code.toByte(), 'a'.code.toByte(), 0xEF.toByte(), 'v'.code.toByte(), 'e'.code.toByte(),
            ' '.code.toByte(), 'r'.code.toByte(), 0xE9.toByte(), 's'.code.toByte(), 'u'.code.toByte(),
            'm'.code.toByte(), 0xE9.toByte(),
        )
        val decoded = BookEncoding.decode(bytes)
        assertEquals("Café naïve résumé", decoded.text)
        assertEquals("windows-1252", decoded.encoding)
        assertFalse(decoded.lossy)
    }

    @Test
    fun `windows-1251 cyrillic is not mangled`() {
        val bytes = byteArrayOf(
            0xCF.toByte(), 0xF0.toByte(), 0xE8.toByte(), 0xE2.toByte(), 0xE5.toByte(),
            0xF2.toByte(), 0x2C, 0x20, 0xEC.toByte(), 0xE8.toByte(), 0xF0.toByte(),
        )
        val decoded = BookEncoding.decode(bytes)
        assertEquals("Привет, мир", decoded.text)
        assertEquals("windows-1251", decoded.encoding)
        assertFalse(decoded.lossy)
    }

    @Test
    fun `a declared charset wins over the guess`() {
        val bytes = """<?xml version="1.0" encoding="windows-1252"?><a>Caf""".toByteArray() +
            byteArrayOf(0xE9.toByte()) + "</a>".toByteArray()
        val decoded = BookEncoding.decode(bytes)
        assertEquals("windows-1252", decoded.encoding)
        assertTrue(decoded.text.contains("Café"))
    }

    @Test
    fun `an html meta charset is honoured`() {
        val bytes = """<html><head><meta charset="windows-1251"></head><body>""".toByteArray() +
            byteArrayOf(0xCF.toByte(), 0xF0.toByte(), 0xE8.toByte()) + "</body></html>".toByteArray()
        val decoded = BookEncoding.decode(bytes)
        assertEquals("windows-1251", decoded.encoding)
        assertTrue(decoded.text.contains("При"))
    }

    @Test
    fun `an unpaired utf-16 surrogate is reported as lossy`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0xD8.toByte(), 'a'.code.toByte(), 0x00)
        val decoded = BookEncoding.decode(bytes)
        assertEquals("utf-16le", decoded.encoding)
        assertTrue(decoded.lossy)
        assertTrue(decoded.text.contains('\uFFFD'))
    }

    @Test
    fun `empty input is empty text`() {
        val decoded = BookEncoding.decode(ByteArray(0))
        assertEquals("", decoded.text)
        assertFalse(decoded.lossy)
    }

    @Test
    fun `the demo txt fixtures decode without loss`() {
        val western = BookEncoding.readTextFile(Fixtures.resource("txt-western.txt"))
        assertEquals("windows-1252", western.encoding)
        assertFalse(western.lossy)
        assertTrue(western.text.contains("façade"))

        val cyrillic = BookEncoding.readTextFile(Fixtures.resource("txt-utf16.txt"))
        assertEquals("utf-16le", cyrillic.encoding)
        assertTrue(cyrillic.text.contains("Привет, мир"))
    }

    private fun utf16(text: String, littleEndian: Boolean): ByteArray {
        val out = mutableListOf<Byte>()
        for (unit in text.toCharArray()) {
            val value = unit.code
            if (littleEndian) {
                out += (value and 0xFF).toByte()
                out += ((value shr 8) and 0xFF).toByte()
            } else {
                out += ((value shr 8) and 0xFF).toByte()
                out += (value and 0xFF).toByte()
            }
        }
        return out.toByteArray()
    }
}
