package dev.estante.core.pdf

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** Anything the parser can throw when a file is malformed; callers fall back to page images. */
class PdfError(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The PDF object model: the seven types the syntax defines, each parsed into
 * something the rest of the code can read without looking at bytes again.
 */
sealed interface PdfObject {
    data class Num(val value: Double) : PdfObject {
        val isInteger: Boolean get() = value == Math.floor(value) && !value.isInfinite()
        fun toInt(): Int = value.toInt()
    }

    data class Bool(val value: Boolean) : PdfObject

    data object Null : PdfObject

    data class Name(val value: String) : PdfObject

    /** A string object: shown to the reader as text, so the bytes are kept as they came. */
    data class Str(val bytes: ByteArray) : PdfObject {
        override fun equals(other: Any?): Boolean = other is Str && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()

        fun text(): String = String(bytes, Charsets.ISO_8859_1)
    }

    data class ArrayObj(val items: List<PdfObject>) : PdfObject

    data class Dict(val entries: Map<String, PdfObject>) : PdfObject {
        operator fun get(key: String): PdfObject? = entries[key]

        fun containsKey(key: String): Boolean = entries.containsKey(key)

        fun dict(key: String): Dict? = entries[key] as? Dict
        fun array(key: String): ArrayObj? = entries[key] as? ArrayObj
        fun name(key: String): String? = (entries[key] as? Name)?.value
        fun number(key: String): Double? = (entries[key] as? Num)?.value
        fun int(key: String): Int? = (entries[key] as? Num)?.toInt()
    }

    /** An indirect reference: `12 0 R`. */
    data class Ref(val number: Int, val generation: Int) : PdfObject

    /** A stream: a dictionary plus the bytes after `stream`…`endstream`, still encoded. */
    data class StreamObj(val dict: Dict, val raw: ByteArray) : PdfObject
}

/**
 * A tolerant reader for PDF syntax.
 *
 * PDF files in the wild are frequently a byte or two out of spec, so nothing
 * here throws on a strange byte unless the caller asks it to: unknown tokens are
 * skipped and the parser keeps going.
 */
class PdfLexer(private val data: ByteArray, var position: Int = 0) {

    val hasMore: Boolean get() = position < data.size

    fun peekByte(): Int = if (position < data.size) data[position].toInt() and 0xFF else -1

    fun skipWhitespace() {
        while (position < data.size) {
            when (data[position].toInt() and 0xFF) {
                0x00, 0x09, 0x0A, 0x0C, 0x0D, 0x20 -> position++
                '%'.code -> {
                    while (position < data.size && data[position].toInt() != '\n'.code && data[position].toInt() != '\r'.code) {
                        position++
                    }
                }
                else -> return
            }
        }
    }

    /** Read one value, or null at the end of the data. */
    fun nextObject(): PdfObject? {
        skipWhitespace()
        if (position >= data.size) return null
        return when (val byte = data[position].toInt() and 0xFF) {
            '/'.code -> parseName()
            '('.code -> parseLiteralString()
            '<'.code -> if (position + 1 < data.size && data[position + 1].toInt() == '<'.code) {
                parseDict()
            } else {
                parseHexString()
            }
            '['.code -> parseArray()
            ']'.code, '>'.code, ')'.code, '{'.code, '}'.code -> {
                position++
                nextObject()
            }
            else -> when {
                byte == '-'.code || byte == '+'.code || byte == '.'.code ||
                    byte in '0'.code..'9'.code -> parseNumberOrReference()
                else -> parseKeywordOrNumber()
            }
        }
    }

    private fun parseName(): PdfObject {
        position++ // '/'
        val start = position
        while (position < data.size) {
            val byte = data[position].toInt() and 0xFF
            if (byte in delimiterSet || byte == 0x20 || byte == 0x0A || byte == 0x0D || byte == 0x09) break
            position++
        }
        val raw = String(data, start, position - start, Charsets.ISO_8859_1)
        // '#xx' escapes inside names, used for spaces and punctuation.
        val name = if (raw.indexOf('#') >= 0) decodeNameEscapes(raw) else raw
        return PdfObject.Name(name)
    }

    private fun decodeNameEscapes(value: String): String {
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch == '#' && index + 2 < value.length) {
                val hex = value.substring(index + 1, index + 3)
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    out.append(code.toChar())
                    index += 3
                    continue
                }
            }
            out.append(ch)
            index++
        }
        return out.toString()
    }

    private fun parseLiteralString(): PdfObject {
        position++ // '('
        val out = ByteArrayOutputStream()
        var depth = 1
        while (position < data.size) {
            val byte = data[position].toInt() and 0xFF
            position++
            when (byte) {
                '('.code -> {
                    depth++
                    out.write(byte)
                }
                ')'.code -> {
                    depth--
                    if (depth == 0) return PdfObject.Str(out.toByteArray())
                    out.write(byte)
                }
                '\\'.code -> {
                    if (position >= data.size) break
                    val escaped = data[position].toInt() and 0xFF
                    position++
                    when (escaped) {
                        'n'.code -> out.write('\n'.code)
                        'r'.code -> out.write('\r'.code)
                        't'.code -> out.write('\t'.code)
                        'b'.code -> out.write('\b'.code)
                        'f'.code -> out.write(0x0C)
                        '('.code, ')'.code, '\\'.code -> out.write(escaped)
                        '\r'.code -> if (position < data.size && data[position].toInt() == '\n'.code) position++
                        '\n'.code -> Unit
                        else -> {
                            if (escaped in '0'.code..'7'.code) {
                                var value = escaped - '0'.code
                                var digits = 1
                                while (digits < 3 && position < data.size) {
                                    val next = data[position].toInt() and 0xFF
                                    if (next !in '0'.code..'7'.code) break
                                    value = value * 8 + (next - '0'.code)
                                    position++
                                    digits++
                                }
                                out.write(value and 0xFF)
                            } else {
                                out.write(escaped)
                            }
                        }
                    }
                }
                else -> out.write(byte)
            }
        }
        return PdfObject.Str(out.toByteArray())
    }

    private fun parseHexString(): PdfObject {
        position++ // '<'
        val digits = StringBuilder()
        while (position < data.size && data[position].toInt() != '>'.code) {
            val ch = data[position].toInt().toChar()
            if (ch.isLetterOrDigit()) digits.append(ch)
            position++
        }
        if (position < data.size) position++ // '>'
        if (digits.length % 2 == 1) digits.append('0')
        val bytes = ByteArray(digits.length / 2)
        for (index in bytes.indices) {
            val pair = digits.substring(index * 2, index * 2 + 2)
            bytes[index] = (pair.toIntOrNull(16) ?: 0).toByte()
        }
        return PdfObject.Str(bytes)
    }

    private fun parseArray(): PdfObject {
        position++ // '['
        val items = mutableListOf<PdfObject>()
        while (true) {
            skipWhitespace()
            if (position >= data.size) break
            if (data[position].toInt() == ']'.code) {
                position++
                break
            }
            val item = nextObject() ?: break
            items += item
        }
        return PdfObject.ArrayObj(items)
    }

    private fun parseDict(): PdfObject {
        position += 2 // '<<'
        val entries = mutableMapOf<String, PdfObject>()
        while (true) {
            skipWhitespace()
            if (position >= data.size) break
            if (data[position].toInt() == '>'.code &&
                position + 1 < data.size && data[position + 1].toInt() == '>'.code
            ) {
                position += 2
                break
            }
            val key = nextObject() as? PdfObject.Name ?: continue
            val value = nextObject() ?: break
            entries[key.value] = value
        }
        return PdfObject.Dict(entries)
    }

    private fun parseNumberOrReference(): PdfObject? {
        val first = readNumberToken() ?: return skipStrayToken()
        // A number can be half of an indirect reference: "12 0 R".
        if (first.isInteger && first.value >= 0) {
            val save = position
            skipWhitespace()
            val second = readNumberToken()
            if (second != null && second.isInteger) {
                skipWhitespace()
                if (position < data.size && data[position].toInt() == 'R'.code &&
                    (position + 1 >= data.size || !isRegular(data[position + 1].toInt() and 0xFF))
                ) {
                    position++
                    return PdfObject.Ref(first.value.toInt(), second.value.toInt())
                }
            }
            position = save
        }
        return first
    }

    private fun parseKeywordOrNumber(): PdfObject? {
        val start = position
        while (position < data.size) {
            val byte = data[position].toInt() and 0xFF
            if (byte in delimiterSet || byte == 0x20 || byte == 0x0A || byte == 0x0D || byte == 0x09) break
            position++
        }
        if (position == start) {
            position++
            return nextObject()
        }
        val word = String(data, start, position - start, Charsets.ISO_8859_1)
        return when (word) {
            "true" -> PdfObject.Bool(true)
            "false" -> PdfObject.Bool(false)
            "null" -> PdfObject.Null
            else -> null
        }
    }

    private fun skipStrayToken(): PdfObject? {
        position++
        return nextObject()
    }

    private fun readNumberToken(): PdfObject.Num? {
        skipWhitespace()
        val start = position
        if (position < data.size) {
            val byte = data[position].toInt() and 0xFF
            if (byte == '-'.code || byte == '+'.code) position++
        }
        var seenDot = false
        while (position < data.size) {
            val byte = data[position].toInt() and 0xFF
            when {
                byte in '0'.code..'9'.code -> position++
                byte == '.'.code && !seenDot -> {
                    seenDot = true
                    position++
                }
                else -> return finishNumber(start)
            }
        }
        return finishNumber(start)
    }

    private fun finishNumber(start: Int): PdfObject.Num? {
        if (position == start) return null
        val text = String(data, start, position - start, Charsets.ISO_8859_1)
        val value = text.trimEnd('.').toDoubleOrNull() ?: return null
        return PdfObject.Num(value)
    }

    private fun isRegular(byte: Int): Boolean = byte !in delimiterSet &&
        byte != 0x20 && byte != 0x0A && byte != 0x0D && byte != 0x09

    companion object {
        private val delimiterSet = setOf(
            '('.code, ')'.code, '<'.code, '>'.code, '['.code, ']'.code,
            '{'.code, '}'.code, '/'.code, '%'.code,
        )
    }
}
