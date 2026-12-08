package dev.estante.core.text

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Byte-to-text decoding that never quietly rewrites a book.
 *
 * Books arrive in whatever encoding the tool that produced them chose: UTF-8,
 * UTF-16 with a byte-order mark, or a legacy single-byte code page. Decoding
 * every file as UTF-8 (lossily) replaces each accented or non-Latin character
 * with U+FFFD, which silently alters the text. This object selects the right
 * codec first and only falls back to lossy decoding when nothing fits.
 */
data class Decoded(
    val text: String,
    /** The codec that was used, for diagnostics. */
    val encoding: String,
    /** True when undecodable bytes had to be replaced with U+FFFD. */
    val lossy: Boolean,
)

object BookEncoding {

    private val BOM_UTF8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val BOM_UTF16LE = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val BOM_UTF16BE = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

    private val WINDOWS_1251: Charset? = runCatching { Charset.forName("windows-1251") }.getOrNull()
    private val WINDOWS_1252: Charset = charsetOr("windows-1252", Charsets.ISO_8859_1)

    fun readTextFile(path: File): Decoded = decode(path.readBytes())

    /**
     * Decode bytes into text, choosing the encoding from the bytes themselves.
     *
     * The order of preference is: an explicit byte-order mark, optional UTF-16
     * without one, then UTF-8 (which is self-validating), then a charset named
     * inside the document, then a scored guess between the common legacy code
     * pages. Only the last two can lose information, and they report it.
     */
    fun decode(bytes: ByteArray): Decoded {
        if (bytes.isEmpty()) return Decoded("", "utf-8", lossy = false)

        if (bytes.startsWith(BOM_UTF8)) {
            val (text, lossy) = decodeStrict(bytes.copyOfRange(3, bytes.size), Charsets.UTF_8)
            return Decoded(text, "utf-8", lossy)
        }
        if (bytes.startsWith(BOM_UTF16LE)) {
            val (text, lossy) = decodeUtf16(bytes.copyOfRange(2, bytes.size), littleEndian = true)
            return Decoded(text, "utf-16le", lossy)
        }
        if (bytes.startsWith(BOM_UTF16BE)) {
            val (text, lossy) = decodeUtf16(bytes.copyOfRange(2, bytes.size), littleEndian = false)
            return Decoded(text, "utf-16be", lossy)
        }

        // UTF-16 without a BOM: text in UTF-16 has a NUL in every other byte for
        // all the ASCII-range characters that dominate markup and prose.
        sniffBomlessUtf16(bytes)?.let { littleEndian ->
            val (text, lossy) = decodeUtf16(bytes, littleEndian)
            return Decoded(text, if (littleEndian) "utf-16le" else "utf-16be", lossy)
        }

        // UTF-8 is self-validating: if it parses, that is almost certainly what
        // it is. This is the common case and it is lossless.
        decodeStrict(bytes, Charsets.UTF_8).let { (text, isLossy) ->
            if (!isLossy) return Decoded(text, "utf-8", lossy = false)
        }

        // A charset declared in the document itself outranks any guess.
        declaredCharset(bytes)?.let { charset ->
            val (text, lossy) = decodeLossy(bytes, charset)
            return Decoded(text, charset.name(), lossy)
        }

        // Last resort: score the legacy code pages against each other.
        val charset = guessLegacyEncoding(bytes)
        val (text, lossy) = decodeLossy(bytes, charset)
        return Decoded(text, charset.name(), lossy)
    }

    /**
     * Decode strictly, reporting whether any byte had to be replaced.
     *
     * A strict decode of UTF-8 fails on its first invalid byte, which is exactly
     * the evidence needed to rule UTF-8 out.
     */
    private fun decodeStrict(bytes: ByteArray, charset: Charset): Pair<String, Boolean> {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return try {
            val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
            text to text.contains('\uFFFD')
        } catch (error: CharacterCodingException) {
            String(bytes, charset) to true
        }
    }

    private fun decodeLossy(bytes: ByteArray, charset: Charset): Pair<String, Boolean> {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
        return text to text.contains('\uFFFD')
    }

    /**
     * Decode UTF-16 by hand so an unpaired surrogate becomes U+FFFD and is
     * reported, rather than being silently dropped.
     */
    private fun decodeUtf16(bytes: ByteArray, littleEndian: Boolean): Pair<String, Boolean> {
        val builder = StringBuilder(bytes.size / 2)
        var lossy = false
        var index = 0
        while (index + 1 < bytes.size) {
            val unit = if (littleEndian) {
                ((bytes[index].toInt() and 0xFF) or ((bytes[index + 1].toInt() and 0xFF) shl 8))
            } else {
                (((bytes[index].toInt() and 0xFF) shl 8) or (bytes[index + 1].toInt() and 0xFF))
            }
            when {
                Character.isHighSurrogate(unit.toChar()) -> {
                    if (index + 3 < bytes.size) {
                        val next = if (littleEndian) {
                            ((bytes[index + 2].toInt() and 0xFF) or ((bytes[index + 3].toInt() and 0xFF) shl 8))
                        } else {
                            (((bytes[index + 2].toInt() and 0xFF) shl 8) or (bytes[index + 3].toInt() and 0xFF))
                        }
                        if (Character.isLowSurrogate(next.toChar())) {
                            builder.append(unit.toChar()).append(next.toChar())
                            index += 4
                            continue
                        }
                    }
                    builder.append('\uFFFD')
                    lossy = true
                }
                Character.isLowSurrogate(unit.toChar()) -> {
                    builder.append('\uFFFD')
                    lossy = true
                }
                else -> builder.append(unit.toChar())
            }
            index += 2
        }
        if (index < bytes.size) lossy = true
        return builder.toString() to lossy
    }

    private fun sniffBomlessUtf16(bytes: ByteArray): Boolean? {
        val sample = bytes.copyOfRange(0, minOf(bytes.size, 2048))
        if (sample.size < 4) return null
        val pairs = sample.size / 2
        var evenNuls = 0
        var oddNuls = 0
        for (index in sample.indices) {
            if (sample[index].toInt() == 0) {
                if (index % 2 == 0) evenNuls++ else oddNuls++
            }
        }
        // At least a third of one parity must be NUL, and the other parity must be
        // nearly free of them.
        val threshold = maxOf(pairs / 3, 2)
        return when {
            oddNuls >= threshold && evenNuls * 8 < oddNuls -> true // low byte first
            evenNuls >= threshold && oddNuls * 8 < evenNuls -> false // high byte first
            else -> null
        }
    }

    /** Read a charset label from an XML declaration or an HTML `<meta>` tag. */
    fun declaredCharset(bytes: ByteArray): Charset? {
        // Only the head of the file can carry a declaration, and it is ASCII-safe
        // in every encoding we care about.
        val head = bytes.copyOfRange(0, minOf(bytes.size, 4096)).toString(Charsets.ISO_8859_1)
        val lower = head.lowercase()

        val label = findAfter(lower, "encoding=")
            ?: findAfter(lower, "charset=")
            ?: return null
        val cleaned = label.trimStart('"', '\'')
            .split('"', '\'', ' ', ';', '>', '/')
            .firstOrNull()
            ?.trim()
            .orEmpty()

        if (cleaned.isEmpty() || cleaned == "utf-8" || cleaned == "utf8") return null
        return charsetForLabel(cleaned)
    }

    /** Resolve a label to a Java charset, tolerating the labels sites actually use. */
    fun charsetForLabel(label: String): Charset? {
        val normalized = label.trim().trim('"', '\'').lowercase()
        val alias = when (normalized) {
            "cp1251", "x-cp1251", "win-1251" -> "windows-1251"
            "cp1252", "x-cp1252", "win-1252", "latin1", "latin-1" -> "windows-1252"
            "koi8-r", "koi8r" -> "KOI8-R"
            "iso-8859-15", "latin9" -> "ISO-8859-15"
            else -> normalized
        }
        return runCatching { Charset.forName(alias) }.getOrNull()
    }

    private fun findAfter(haystack: String, needle: String): String? {
        val index = haystack.indexOf(needle)
        if (index < 0) return null
        return haystack.substring(index + needle.length)
    }

    /**
     * Choose between the legacy code pages by looking at what each one
     * produces.
     *
     * Both single-byte code pages decode every byte without error, so the choice
     * has to be made on the shape of the result. The bytes that differ are all
     * above 0x7F, and each code page puts a different alphabet there: Cyrillic
     * for windows-1251, accented Latin for windows-1252. Counting the most
     * frequent letters of each language settles it.
     */
    fun guessLegacyEncoding(bytes: ByteArray): Charset {
        val cyrillic = WINDOWS_1251 ?: return WINDOWS_1252
        val cyrillicText = String(bytes, cyrillic)
        val latinText = String(bytes, WINDOWS_1252)

        val cyrillicScore = cyrillicText.count { it in CYRILLIC_FREQUENT }
        val latinScore = latinText.count { it in LATIN_FREQUENT }

        return if (cyrillicScore > latinScore) cyrillic else WINDOWS_1252
    }

    private val CYRILLIC_FREQUENT: Set<Char> =
        "оеаинтсрвлякмдпу".toSet()

    private val LATIN_FREQUENT: Set<Char> =
        "etaoinshréèàçñüöä".toSet()

    private fun charsetOr(name: String, fallback: Charset): Charset =
        runCatching { Charset.forName(name) }.getOrDefault(fallback)

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { this[it] == prefix[it] }
    }
}
