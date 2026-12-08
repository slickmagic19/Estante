package dev.estante.core.pdf

/**
 * Just enough of a TrueType font to learn what its glyphs are called.
 *
 * A PDF's ToUnicode map is allowed to be incomplete: codes that need no
 * translation are simply left out, and ligatures are often mapped into the
 * private-use area, where they mean nothing on their own. The embedded font
 * still knows: its `post` table names every glyph, and those names (`T_h`,
 * `f_f_i`, `quoteright`) are understood by [PdfFont.glyphToUnicode]. Reading
 * that table is what turns a page that prints "e Sphinx" back into "The Sphinx".
 */
object PdfTrueType {

    /** Glyph index → glyph name, or null when the font has no usable names. */
    fun glyphNames(font: ByteArray): List<String>? {
        val directory = tableDirectory(font) ?: return null
        val post = directory["post"]?.let { (offset, length) -> readPost(font, offset, length) }
        if (post == null) return null
        val cmap = directory["cmap"]
        val numberOfGlyphs = post.size
        if (numberOfGlyphs == 0) return null
        if (cmap != null) Unit
        return post
    }

    private fun tableDirectory(font: ByteArray): Map<String, Pair<Int, Int>>? {
        if (font.size < 12) return null
        val version = readU32(font, 0)
        // 0x00010000 (TrueType), 'true', or 'ttcf' collections which we skip.
        if (version != 0x00010000L && version != 0x74727565L) return null
        val tables = readU16(font, 4)
        if (tables == 0 || tables > 512) return null
        val result = mutableMapOf<String, Pair<Int, Int>>()
        for (index in 0 until tables) {
            val base = 12 + index * 16
            if (base + 16 > font.size) break
            val tag = String(font, base, 4, Charsets.ISO_8859_1)
            val offset = readU32(font, base + 8).toInt()
            val length = readU32(font, base + 12).toInt()
            if (offset in 0 until font.size && length > 0 && offset + length <= font.size) {
                result[tag] = offset to length
            }
        }
        return result
    }

    /** The `post` table's glyph name list (format 2.0 only). */
    private fun readPost(font: ByteArray, offset: Int, length: Int): List<String>? {
        if (length < 34 || offset + 34 > font.size) return null
        val version = readU32(font, offset)
        if (version != 0x00020000L) return null
        val numberOfGlyphs = readU16(font, offset + 32)
        if (numberOfGlyphs == 0 || numberOfGlyphs > 65_535) return null
        val indexesStart = offset + 34
        if (indexesStart + numberOfGlyphs * 2 > offset + length) return null

        val indexes = IntArray(numberOfGlyphs) { readU16(font, indexesStart + it * 2) }
        // Names past 257 are stored as Pascal strings after the index array.
        var cursor = indexesStart + numberOfGlyphs * 2
        val custom = mutableListOf<String>()
        while (cursor < offset + length) {
            val size = font[cursor].toInt() and 0xFF
            cursor++
            if (size == 0 || cursor + size > offset + length) break
            custom += String(font, cursor, size, Charsets.ISO_8859_1)
            cursor += size
        }

        return indexes.map { index ->
            when {
                index < MAC_GLYPHS.size -> MAC_GLYPHS[index]
                index - 258 in custom.indices -> custom[index - 258]
                else -> ""
            }
        }
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int {
        if (offset + 2 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long {
        if (offset + 4 > bytes.size) return 0
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    /** The 258 standard Macintosh glyph names that `post` indexes by number. */
    private val MAC_GLYPHS: List<String> = listOf(
        ".notdef", ".null", "nonmarkingreturn", "space", "exclam", "quotedbl", "numbersign",
        "dollar", "percent", "ampersand", "quotesingle", "parenleft", "parenright", "asterisk",
        "plus", "comma", "hyphen", "period", "slash", "zero", "one", "two", "three", "four",
        "five", "six", "seven", "eight", "nine", "colon", "semicolon", "less", "equal",
        "greater", "question", "at", "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K",
        "L", "M", "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z",
        "bracketleft", "backslash", "bracketright", "asciicircum", "underscore", "grave",
        "a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m", "n", "o", "p", "q",
        "r", "s", "t", "u", "v", "w", "x", "y", "z", "braceleft", "bar", "braceright",
        "asciitilde", "Adieresis", "Aring", "Ccedilla", "Eacute", "Ntilde", "Odieresis",
        "Udieresis", "aacute", "agrave", "acircumflex", "adieresis", "atilde", "aring",
        "ccedilla", "eacute", "egrave", "ecircumflex", "edieresis", "iacute", "igrave",
        "icircumflex", "idieresis", "ntilde", "oacute", "ograve", "ocircumflex", "odieresis",
        "otilde", "uacute", "ugrave", "ucircumflex", "udieresis", "dagger", "degree", "cent",
        "sterling", "section", "bullet", "paragraph", "germandbls", "registered", "copyright",
        "trademark", "acute", "dieresis", "notequal", "AE", "Oslash", "infinity", "plusminus",
        "lessequal", "greaterequal", "yen", "mu", "partialdiff", "summation", "product", "pi",
        "integral", "ordfeminine", "ordmasculine", "Omega", "ae", "oslash", "questiondown",
        "exclamdown", "logicalnot", "radical", "florin", "approxequal", "Delta", "guillemotleft",
        "guillemotright", "ellipsis", "nonbreakingspace", "Agrave", "Atilde", "Otilde", "OE",
        "oe", "endash", "emdash", "quotedblleft", "quotedblright", "quoteleft", "quoteright",
        "divide", "lozenge", "ydieresis", "Ydieresis", "fraction", "currency", "guilsinglleft",
        "guilsinglright", "fi", "fl", "daggerdbl", "periodcentered", "quotesinglbase",
        "quotedblbase", "perthousand", "Acircumflex", "Ecircumflex", "Aacute", "Edieresis",
        "Egrave", "Iacute", "Icircumflex", "Idieresis", "Igrave", "Oacute", "Ocircumflex",
        "apple", "Ograve", "Uacute", "Ucircumflex", "Ugrave", "dotlessi", "circumflex",
        "tilde", "macron", "breve", "dotaccent", "ring", "cedilla", "hungarumlaut", "ogonek",
        "caron", "Lslash", "lslash", "Scaron", "scaron", "Zcaron", "zcaron", "brokenbar",
        "Eth", "eth", "Yacute", "yacute", "Thorn", "thorn", "minus", "multiply",
        "onesuperior", "twosuperior", "threesuperior", "onehalf", "onequarter",
        "threequarters", "franc", "Gbreve", "gbreve", "Idotaccent", "Scedilla", "scedilla",
        "Cacute", "cacute", "Ccaron", "ccaron", "dcroat",
    )
}
