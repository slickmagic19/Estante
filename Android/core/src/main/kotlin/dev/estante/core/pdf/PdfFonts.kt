package dev.estante.core.pdf

import java.nio.charset.Charset

/**
 * A font, reduced to the two things text extraction needs: which character each
 * byte code stands for, and how wide it is.
 *
 * Three sources are tried in order: the font's own `/ToUnicode` map (exact), its
 * `/Encoding` (either a named legacy encoding or a `/Differences` list of glyph
 * names), and finally a guess that the codes are Windows-1252.
 */
private object FontIds {
    var next: Int = 1
}

/** A glyph this wide (in thousandths of the font size) is a word space. */
private const val SPACE_WIDTH: Float = 200f

/** A space is never wider than this share of the font size either. */
private const val SPACE_WIDTH_MAX: Float = 340f

class PdfFont private constructor(
    private val twoByte: Boolean,
    private val unicode: Map<Int, String>,
    private val widths: Map<Int, Float>,
    private val defaultWidth: Float,
    private val fallback: Charset,
    val name: String,
    /** Glyph names from the embedded font, so private-use ligatures can be read. */
    private val glyphNames: List<String>? = null,
    /** CID → glyph index, for fonts that are not identity-mapped. */
    private val cidToGlyph: IntArray? = null,
) {
    /** Identity of the font program, so two runs can be compared for a style change. */
    val id: Int = FontIds.next++

    /** A one-line description for diagnostics. */
    internal fun describe(): String =
        "$name twoByte=$twoByte mapped=${unicode.size} glyphs=${glyphNames?.size ?: 0}"

    /** Decoded text, plus its width in thousandths of the font size. */
    fun decode(bytes: ByteArray): Pair<String, Float> {
        val out = StringBuilder(bytes.size)
        var advance = 0f
        if (twoByte) {
            var index = 0
            while (index + 1 < bytes.size) {
                val code = ((bytes[index].toInt() and 0xFF) shl 8) or (bytes[index + 1].toInt() and 0xFF)
                index += 2
                val width = widths[code] ?: defaultWidth
                appendCode(code, out, width)
                advance += width
            }
        } else {
            for (byte in bytes) {
                val code = byte.toInt() and 0xFF
                val width = widths[code] ?: defaultWidth
                appendCode(code, out, width)
                advance += width
            }
        }
        return out.toString() to advance
    }

    private fun appendCode(code: Int, out: StringBuilder, width: Float) {
        val mapped = unicode[code]
        if (mapped != null && !isPrivateUse(mapped)) {
            out.append(expandLigatures(mapped))
            return
        }
        // A private-use mapping is a glyph the map could not name; the font can.
        glyphText(code)?.let {
            out.append(it)
            return
        }
        if (mapped != null) return
        // An unmapped glyph as wide as a space is a space the map left out.
        if (width in SPACE_WIDTH..SPACE_WIDTH_MAX) {
            out.append(' ')
            return
        }
        if (twoByte) {
            // A sparse ToUnicode map leaves most codes out; those are the codes
            // whose value already is the character.
            if (code in 0x20..0x7E || code in 0xA0..0x2FF) {
                runCatching { out.append(String(Character.toChars(code))) }
            }
            return
        }
        // No mapping: fall back to the legacy encoding the file was written in.
        out.append(String(byteArrayOf(code.toByte()), fallback))
    }

    /** The character a glyph stands for, from the embedded font's own names. */
    private fun glyphText(code: Int): String? {
        val names = glyphNames ?: return null
        val glyph = cidToGlyph?.getOrNull(code) ?: code
        val name = names.getOrNull(glyph) ?: return null
        return glyphNameToText(name)
    }

    companion object {
        private val WIN_ANSI: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
        private val MAC_ROMAN: Charset = runCatching { Charset.forName("x-MacRoman") }.getOrDefault(WIN_ANSI)

        fun from(dict: PdfObject.Dict?, document: PdfDocument): PdfFont {
            if (dict == null) return PdfFont(false, emptyMap(), emptyMap(), 500f, WIN_ANSI, "")
            val subtype = dict.name("Subtype").orEmpty()
            val baseFont = dict.name("BaseFont").orEmpty()
            val isType0 = subtype == "Type0"

            val unicode = document.decodedStream(dict["ToUnicode"])?.let { parseToUnicode(it) }.orEmpty()

            val descendants = dict.array("DescendantFonts")?.items.orEmpty()
            val descendant = document.resolveDict(descendants.firstOrNull())

            val encodingEntry = document.resolve(dict["Encoding"])
            val encodingName = (encodingEntry as? PdfObject.Name)?.value
                ?: (encodingEntry as? PdfObject.Dict)?.name("BaseEncoding")

            val twoByte = isType0 && (
                encodingName == null || encodingName == "Identity-H" || encodingName == "Identity-V" ||
                    encodingName.orEmpty().endsWith("-V")
                )

            val fallback = if (encodingName?.startsWith("Mac") == true) MAC_ROMAN else WIN_ANSI

            var widths = if (isType0) cidWidths(descendant, document) else simpleWidths(dict, document)
            if (widths.isEmpty() && unicode.isNotEmpty()) {
                widths = emptyMap()
            }

            // /Differences names specific glyphs for specific codes.
            val differences = (encodingEntry as? PdfObject.Dict)?.let { guideline ->
                differencesMap(document, guideline)
            }.orEmpty()

            val merged = if (differences.isEmpty()) unicode else differences + unicode
            val defaultWidth = descendant?.number("DW")?.toFloat()
                ?: if (isType0) 1000f else 500f

            // Type0 fonts can hide ligatures in the private-use area. The
            // embedded font still names them, so read its glyph table.
            val glyphNames = if (isType0) embeddedGlyphNames(descendant, document) else null
            val cidToGlyph = if (isType0) cidToGlyph(descendant, document) else null

            return PdfFont(
                twoByte = twoByte,
                unicode = merged,
                widths = widths,
                defaultWidth = defaultWidth,
                fallback = fallback,
                name = baseFont,
                glyphNames = glyphNames,
                cidToGlyph = cidToGlyph,
            )
        }

        /** The glyph names of the font program embedded in `FontFile2`. */
        private fun embeddedGlyphNames(
            descendant: PdfObject.Dict?,
            document: PdfDocument,
        ): List<String>? {
            val descriptor = document.resolveDict(descendant?.get("FontDescriptor")) ?: return null
            val program = document.decodedStream(descriptor["FontFile2"]) ?: return null
            return runCatching { PdfTrueType.glyphNames(program) }.getOrNull()
        }

        /** `/CIDToGIDMap` maps a CID to a glyph index; "Identity" means they match. */
        private fun cidToGlyph(descendant: PdfObject.Dict?, document: PdfDocument): IntArray? {
            val mapping = document.resolve(descendant?.get("CIDToGIDMap"))
            if (mapping is PdfObject.Name) return null
            val bytes = document.decodedStream(descendant?.get("CIDToGIDMap")) ?: return null
            if (bytes.size < 2) return null
            val count = bytes.size / 2
            return IntArray(count) { index ->
                ((bytes[index * 2].toInt() and 0xFF) shl 8) or (bytes[index * 2 + 1].toInt() and 0xFF)
            }
        }

        private fun simpleWidths(dict: PdfObject.Dict, document: PdfDocument): Map<Int, Float> {
            val first = dict.int("FirstChar") ?: 0
            val widths = document.resolve(dict["Widths"]) as? PdfObject.ArrayObj ?: return emptyMap()
            val result = HashMap<Int, Float>(widths.items.size * 2)
            widths.items.forEachIndexed { index, item ->
                (document.resolve(item) as? PdfObject.Num)?.let { result[first + index] = it.value.toFloat() }
            }
            return result
        }

        /** CID fonts describe widths as ranges: `c [w…]` or `cFirst cLast w`. */
        private fun cidWidths(descendant: PdfObject.Dict?, document: PdfDocument): Map<Int, Float> {
            val array = document.resolve(descendant?.get("W")) as? PdfObject.ArrayObj ?: return emptyMap()
            val result = HashMap<Int, Float>()
            val items = array.items
            var index = 0
            while (index < items.size) {
                val first = (document.resolve(items[index]) as? PdfObject.Num)?.toInt() ?: break
                val next = document.resolve(items.getOrNull(index + 1))
                when (next) {
                    is PdfObject.ArrayObj -> {
                        next.items.forEachIndexed { offset, width ->
                            (document.resolve(width) as? PdfObject.Num)?.let {
                                result[first + offset] = it.value.toFloat()
                            }
                        }
                        index += 2
                    }
                    is PdfObject.Num -> {
                        val last = next.toInt()
                        val width = (document.resolve(items.getOrNull(index + 2)) as? PdfObject.Num)?.value?.toFloat()
                        if (width != null && last >= first && last - first < 65_536) {
                            for (code in first..last) result[code] = width
                        }
                        index += 3
                    }
                    else -> break
                }
            }
            return result
        }

        /** `/Differences [ 1 /A /B … ]`: a glyph name per code, in sequence. */
        private fun differencesMap(document: PdfDocument, encoding: PdfObject.Dict): Map<Int, String> {
            val array = document.resolve(encoding["Differences"]) as? PdfObject.ArrayObj ?: return emptyMap()
            val result = HashMap<Int, String>()
            var code = 0
            for (item in array.items) {
                when (val value = document.resolve(item)) {
                    is PdfObject.Num -> code = value.toInt()
                    is PdfObject.Name -> {
                        glyphToUnicode(value.value)?.let { result[code] = it }
                        code++
                    }
                    else -> Unit
                }
            }
            return result
        }

        /**
         * The `bfchar` and `bfrange` sections of a ToUnicode CMap.
         *
         * Entries are written as `<code> <unicode>` pairs, or as `<first> <last>
         * <unicode>` ranges that walk forward one character at a time. Codes the
         * map omits are left out, which is normal: a CMap only needs entries
         * where the code is not already the character.
         */
        fun parseToUnicode(cmap: ByteArray): Map<Int, String> {
            val lexer = PdfLexer(cmap)
            val result = HashMap<Int, String>()
            var mode: String? = null
            val pending = mutableListOf<PdfObject>()

            while (lexer.hasMore) {
                lexer.skipWhitespace()
                if (!lexer.hasMore) break
                val byte = lexer.peekByte()
                if (byte == '/'.code) {
                    lexer.nextObject() // names like /CMapName and /Registry are noise
                    continue
                }
                val startsObject = byte == '('.code || byte == '<'.code || byte == '['.code ||
                    byte == '-'.code || byte == '+'.code || byte == '.'.code || byte in '0'.code..'9'.code
                if (startsObject) {
                    val value = lexer.nextObject() ?: continue
                    if (mode != null) pending += value
                    continue
                }
                // Otherwise it is a keyword: begincmap, endcmap, begincodespacerange…
                val start = lexer.position
                while (lexer.hasMore) {
                    val current = lexer.peekByte()
                    val isBreak = current == 0x20 || current == 0x0A || current == 0x0D ||
                        current == 0x09 || current == '/'.code || current == '<'.code ||
                        current == '>'.code || current == '['.code || current == ']'.code ||
                        current == '('.code || current == ')'.code
                    if (isBreak) break
                    lexer.position++
                }
                if (lexer.position == start) {
                    lexer.position++
                    continue
                }
                val keyword = String(cmap, start, lexer.position - start, Charsets.ISO_8859_1)
                when (keyword) {
                    "beginbfchar" -> {
                        mode = "char"
                        pending.clear()
                    }
                    "beginbfrange" -> {
                        mode = "range"
                        pending.clear()
                    }
                    "endbfchar" -> {
                        expandChars(pending, result)
                        pending.clear()
                        mode = null
                    }
                    "endbfrange" -> {
                        expandRanges(pending, result)
                        pending.clear()
                        mode = null
                    }
                }
            }
            return result
        }

        private fun expandChars(items: List<PdfObject>, into: MutableMap<Int, String>) {
            var index = 0
            while (index + 1 < items.size) {
                val source = items[index] as? PdfObject.Str
                if (source == null) {
                    index++
                    continue
                }
                val code = codeOf(source.bytes)
                val text = (items[index + 1] as? PdfObject.Str)?.let { utf16(it.bytes) }
                if (text != null) into[code] = text
                index += 2
            }
        }

        private fun expandRanges(items: List<PdfObject>, into: MutableMap<Int, String>) {
            var index = 0
            while (index + 2 < items.size) {
                val start = (items[index] as? PdfObject.Str)?.let { codeOf(it.bytes) }
                val end = (items[index + 1] as? PdfObject.Str)?.let { codeOf(it.bytes) }
                if (start == null || end == null || end < start || end - start > 65_535) {
                    index += 3
                    continue
                }
                when (val target = items[index + 2]) {
                    is PdfObject.Str -> {
                        val base = utf16(target.bytes)
                        if (base.isNotEmpty()) {
                            val baseCode = base.codePointAt(0)
                            for (offset in 0..(end - start)) {
                                into[start + offset] = String(Character.toChars(baseCode + offset))
                            }
                        }
                    }
                    is PdfObject.ArrayObj -> target.items.forEachIndexed { offset, item ->
                        val text = (item as? PdfObject.Str)?.let { utf16(it.bytes) }
                        if (text != null) into[start + offset] = text
                    }
                    else -> Unit
                }
                index += 3
            }
        }

        private fun codeOf(bytes: ByteArray): Int = when {
            bytes.isEmpty() -> 0
            bytes.size == 1 -> bytes[0].toInt() and 0xFF
            else -> ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        }

        /** CMap targets are UTF-16BE. */
        private fun utf16(bytes: ByteArray): String {
            if (bytes.size == 1) return (bytes[0].toInt() and 0xFF).toChar().toString()
            return String(bytes, Charsets.UTF_16BE)
        }

        /** Glyph names that appear in `/Differences`, and the characters they mean. */
        private val GLYPHS: Map<String, String> = buildMap {
            val ascii = listOf(
                "space" to " ", "exclam" to "!", "quotedbl" to "\"", "numbersign" to "#",
                "dollar" to "$", "percent" to "%", "ampersand" to "&", "quotesingle" to "'",
                "quoteright" to "’", "parenleft" to "(", "parenright" to ")",
                "asterisk" to "*", "plus" to "+", "comma" to ",", "hyphen" to "-",
                "period" to ".", "slash" to "/", "colon" to ":", "semicolon" to ";",
                "less" to "<", "equal" to "=", "greater" to ">", "question" to "?",
                "at" to "@", "bracketleft" to "[", "backslash" to "\\",
                "bracketright" to "]", "asciicircum" to "^", "underscore" to "_",
                "grave" to "`", "quoteleft" to "‘", "braceleft" to "{", "bar" to "|",
                "braceright" to "}", "asciitilde" to "~", "endash" to "–", "emdash" to "—",
                "bullet" to "•", "ellipsis" to "…", "quotedblleft" to "“",
                "quotedblright" to "”", "quotesinglbase" to "‚", "quotedblbase" to "„",
                "dagger" to "†", "daggerdbl" to "‡", "perthousand" to "‰",
                "guilsinglleft" to "‹", "guilsinglright" to "›", "guillemotleft" to "«",
                "guillemotright" to "»", "florin" to "ƒ", "fraction" to "⁄",
                "trademark" to "™", "copyright" to "©", "registered" to "®",
                "degree" to "°", "plusminus" to "±", "multiply" to "×", "divide" to "÷",
                "minus" to "−", "section" to "§", "paragraph" to "¶", "periodcentered" to "·",
                "germandbls" to "ß", "ae" to "æ", "AE" to "Æ", "oe" to "œ", "OE" to "Œ",
                "oslash" to "ø", "Oslash" to "Ø", "dotlessi" to "ı", "lslash" to "ł",
                "Lslash" to "Ł", "ccedilla" to "ç", "Ccedilla" to "Ç",
                "fi" to "fi", "fl" to "fl", "ff" to "ff", "ffi" to "ffi", "ffl" to "ffl",
                "nbspace" to " ", "nonbreakingspace" to " ",
            )
            putAll(ascii)
            for (letter in 'A'..'Z') put(letter.toString(), letter.toString())
            for (letter in 'a'..'z') put(letter.toString(), letter.toString())
            for (digit in '0'..'9') put(digit.toString(), digit.toString())
            // Accented Latin letters are named `<letter><accent>` in the Adobe table.
            val accents = mapOf(
                "acute" to "\u0301", "grave" to "\u0300", "circumflex" to "\u0302",
                "dieresis" to "\u0308", "tilde" to "\u0303", "ring" to "\u030A",
                "cedilla" to "\u0327", "caron" to "\u030C", "breve" to "\u0306",
                "ogonek" to "\u0328", "dotaccent" to "\u0307", "hungarumlaut" to "\u030B",
                "macron" to "\u0304", "slash" to "\u0338",
            )
            for (letter in "AaEeIiOoUuNnCcYySsZzGgLlRrTtDdHhKkPpWw") {
                for ((accent, combining) in accents) {
                    val name = when (accent) {
                        "dieresis" -> "${letter}dieresis"
                        else -> "${letter}${accent}"
                    }
                    val base = letter.toString()
                    runCatching { java.text.Normalizer.normalize(base + combining, java.text.Normalizer.Form.NFC) }
                        .getOrNull()
                        ?.let { put(name, it) }
                }
            }
        }

        private fun isPrivateUse(text: String): Boolean =
            text.length == 1 && (text[0].code in 0xE000..0xF8FF || text[0].code in 0xF0000..0x10FFFD)

        /** Ligature code points stand for the letters they print. */
        fun expandLigatures(text: String): String {
            if (text.none { it.code in 0xFB00..0xFB06 }) return text
            val out = StringBuilder(text.length + 4)
            for (ch in text) {
                when (ch.code) {
                    0xFB00 -> out.append("ff")
                    0xFB01 -> out.append("fi")
                    0xFB02 -> out.append("fl")
                    0xFB03 -> out.append("ffi")
                    0xFB04 -> out.append("ffl")
                    0xFB05, 0xFB06 -> out.append("st")
                    else -> out.append(ch)
                }
            }
            return out.toString()
        }

        /** Glyph names for ligatures are written `T_h`, `f_f_i`, `c_t`. */
        private fun glyphNameToText(name: String): String? {
            glyphToUnicode(name)?.let { return it }
            if (!name.contains('_')) return null
            val parts = name.split('_')
            if (parts.size < 2) return null
            val out = StringBuilder(parts.size)
            for (part in parts) {
                val piece = glyphToUnicode(part) ?: return null
                out.append(piece)
            }
            return out.toString()
        }

        fun glyphToUnicode(name: String): String? {
            GLYPHS[name]?.let { return it }
            val trimmed = name.substringBefore('.')
            GLYPHS[trimmed]?.let { return it }
            // `uni0041` and `u0041` style names encode the code point directly.
            if (trimmed.startsWith("uni") && trimmed.length >= 7) {
                val hex = trimmed.substring(3, 7)
                hex.toIntOrNull(16)?.let { code ->
                    return runCatching { String(Character.toChars(code)) }.getOrNull()
                }
            }
            if (trimmed.startsWith('u') && trimmed.length in 5..7) {
                trimmed.substring(1).toIntOrNull(16)?.let { code ->
                    if (code in 0x20..0x10FFFF) {
                        return runCatching { String(Character.toChars(code)) }.getOrNull()
                    }
                }
            }
            return null
        }
    }
}
