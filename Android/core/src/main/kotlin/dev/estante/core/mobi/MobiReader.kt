package dev.estante.core.mobi

import dev.estante.core.text.Chapter
import dev.estante.core.text.CoverImage
import dev.estante.core.text.EpubBook
import dev.estante.core.text.Markup
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

class MobiError(message: String) : Exception(message)

/**
 * MOBI / PalmDOC support.
 *
 * A MOBI file is a Palm Database: a record table followed by a PalmDOC header
 * and a MOBI header in the first record, then the book's text split across
 * records, compressed with PalmDOC LZ77. The text is HTML, which is flattened
 * into the same chapters the reader renders for every other format.
 *
 * AZW3 files that use Amazon's HUFF/CDIC dictionary compression are recognised
 * and reported instead of being decoded into garbage.
 */
object MobiReader {

    /** Paragraphs grouped into one "page". */
    const val PARAGRAPHS_PER_PAGE: Int = 24

    private const val COMPRESSION_NONE = 1
    private const val COMPRESSION_PALMDOC = 2
    private const val COMPRESSION_HUFFCDIC = 17480

    fun open(path: File): EpubBook {
        val database = Pdb(path.readBytes())
        if (database.recordCount < 2) throw MobiError("not a MOBI file")

        val record0 = database.record(0)
        if (record0.size < 16) throw MobiError("truncated header")

        val compression = readU16(record0, 0)
        val textRecordCount = readU16(record0, 8)
        val encryption = readU16(record0, 12)
        if (encryption != 0) {
            throw MobiError("this book is DRM-protected and cannot be opened")
        }

        val header = MobiHeader.parse(record0)

        // Some KF8 files carry a non-zero huffman offset with no dictionary at
        // all; only a real HUFF/CDIC pair cannot be decoded here.
        if (compression == COMPRESSION_HUFFCDIC && header.huffRecordCount > 0) {
            throw MobiError("this AZW3 uses HUFF/CDIC compression, which Estante cannot open yet")
        }

        val charset = if (header.textEncoding == 65001) {
            Charsets.UTF_8
        } else {
            runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
        }

        val text = ByteArrayOutputStream()
        val last = minOf(textRecordCount, database.recordCount - 1)
        for (index in 1..last) {
            val record = database.record(index)
            val decompressed = when (compression) {
                COMPRESSION_NONE -> record
                COMPRESSION_PALMDOC, COMPRESSION_HUFFCDIC -> decompressPalmDoc(record)
                else -> throw MobiError("unsupported compression ($compression)")
            }
            text.write(stripTrailingEntries(decompressed, header.extraDataFlags))
        }

        val assembled = text.toByteArray()
        // The PalmDOC header states how long the text really is; entries some
        // writers append past that point are not part of the book.
        val declaredLength = readU32(record0, 4)
        val bytes = if (declaredLength in 1..assembled.size) {
            assembled.copyOfRange(0, declaredLength)
        } else {
            assembled
        }
        val html = bytes.toString(charset)
        val paragraphs = Markup.paragraphs(html)
        val chapters = paragraphs.chunked(PARAGRAPHS_PER_PAGE)
            .filter { it.isNotEmpty() }
            .map { group -> Chapter.text("", group) }

        val title = header.fullName.takeIf { it.isNotBlank() }
            ?: header.exth["503"].orEmpty().takeIf { it.isNotBlank() }
            ?: fileStem(path.name)
        val author = header.exth["100"]?.takeIf { it.isNotBlank() } ?: "Unknown"

        return EpubBook(
            title = title,
            author = author,
            publisher = header.exth["108"].orEmpty(),
            chapters = chapters,
            cover = coverImage(database, header),
        )
    }

    /**
     * The cover image, from the EXTH cover (or thumbnail) offset: a record number
     * counted from the first image record, holding a JPEG or PNG.
     */
    private fun coverImage(database: Pdb, header: MobiHeader): CoverImage? {
        val offset = header.coverOffset ?: header.thumbOffset ?: return null
        val index = header.firstImageIndex + offset
        if (header.firstImageIndex <= 0 || index >= database.recordCount) return null
        val record = runCatching { database.record(index) }.getOrNull() ?: return null
        val image = imageIn(record) ?: return null
        return CoverImage(image.first, image.second)
    }

    /** Slice the image out of a record, which may carry padding before it. */
    private fun imageIn(record: ByteArray): Pair<ByteArray, String>? {
        for (start in 0..minOf(96, record.size - 4)) {
            val mime = when {
                record[start] == 0xFF.toByte() && record[start + 1] == 0xD8.toByte() -> "image/jpeg"
                record[start] == 0x89.toByte() && record[start + 1] == 'P'.code.toByte() &&
                    record[start + 2] == 'N'.code.toByte() -> "image/png"
                record[start] == 'G'.code.toByte() && record[start + 1] == 'I'.code.toByte() -> "image/gif"
                else -> null
            }
            if (mime != null) return record.copyOfRange(start, record.size) to mime
        }
        return null
    }

    private fun fileStem(name: String): String =
        name.substringBeforeLast('.', name).trim().ifEmpty { "Untitled" }

    // ---- Palm database ----

    private class Pdb(private val data: ByteArray) {
        val recordCount: Int = readU16(data, 76)
        private val offsets: IntArray = IntArray(recordCount) { index ->
            readU32(data, 78 + index * 8)
        }

        fun record(index: Int): ByteArray {
            val start = offsets.getOrNull(index) ?: data.size
            val stop = offsets.getOrNull(index + 1) ?: data.size
            if (start < 0 || start > stop || stop > data.size) {
                throw MobiError("corrupt record table")
            }
            return data.copyOfRange(start, stop)
        }
    }

    private class MobiHeader(
        val textEncoding: Int,
        val fullName: String,
        val huffRecordOffset: Int,
        val huffRecordCount: Int,
        val extraDataFlags: Int,
        val exth: Map<String, String>,
        val firstImageIndex: Int = 0,
        val coverOffset: Int? = null,
        val thumbOffset: Int? = null,
    ) {
        companion object {
            fun parse(record0: ByteArray): MobiHeader {
                val hasMobiHeader = record0.size >= 24 &&
                    record0.copyOfRange(16, 20).toString(Charsets.ISO_8859_1) == "MOBI"
                if (!hasMobiHeader) {
                    return MobiHeader(1252, "", 0, 0, 0, emptyMap())
                }

                val headerLength = readU32(record0, 20)
                val textEncoding = readU32(record0, 28)
                val fullNameOffset = if (record0.size >= 0x58) readU32(record0, 0x54) else 0
                val fullNameLength = if (record0.size >= 0x5C) readU32(record0, 0x58) else 0
                val huffRecordOffset = if (record0.size >= 0x74) readU32(record0, 0x70) else 0
                val huffRecordCount = if (record0.size >= 0x78) readU32(record0, 0x74) else 0
                val exthFlags = if (record0.size >= 0x84) readU32(record0, 0x80) else 0
                val extraDataFlags = if (headerLength >= 0xE4 && record0.size >= 0xF4) {
                    readU16(record0, 0xF2)
                } else {
                    0
                }

                val charset = if (textEncoding == 65001) {
                    Charsets.UTF_8
                } else {
                    runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
                }

                val fullName = if (fullNameOffset > 0 && fullNameLength > 0 &&
                    fullNameOffset + fullNameLength <= record0.size
                ) {
                    record0.copyOfRange(fullNameOffset, fullNameOffset + fullNameLength)
                        .toString(charset)
                        .trim('\u0000', ' ')
                } else {
                    ""
                }

                val exth = if (exthFlags and 0x40 != 0) {
                    parseExth(record0, 16 + headerLength, charset)
                } else {
                    emptyMap()
                }

                val exthStart = 16 + headerLength
                return MobiHeader(
                    textEncoding = textEncoding,
                    fullName = fullName,
                    huffRecordOffset = huffRecordOffset,
                    huffRecordCount = huffRecordCount,
                    extraDataFlags = extraDataFlags,
                    exth = exth,
                    firstImageIndex = if (record0.size >= 0x70) readU32(record0, 0x6C) else 0,
                    coverOffset = if (exthFlags and 0x40 != 0) numericExth(record0, exthStart, 201) else null,
                    thumbOffset = if (exthFlags and 0x40 != 0) numericExth(record0, exthStart, 202) else null,
                )
            }

            /** An EXTH entry whose payload is a number, such as the cover offset. */
            private fun numericExth(record0: ByteArray, start: Int, wanted: Int): Int? {
                if (start + 12 > record0.size) return null
                if (record0.copyOfRange(start, start + 4).toString(Charsets.ISO_8859_1) != "EXTH") return null
                val count = readU32(record0, start + 8)
                var cursor = start + 12
                repeat(count) {
                    if (cursor + 8 > record0.size) return null
                    val type = readU32(record0, cursor)
                    val length = readU32(record0, cursor + 4)
                    if (length < 8 || cursor + length > record0.size) return null
                    if (type == wanted && length - 8 >= 4) return readU32(record0, cursor + 8)
                    cursor += length
                }
                return null
            }

            /** Read the EXTH metadata block: author, publisher, updated title. */
            private fun parseExth(
                record0: ByteArray,
                start: Int,
                charset: Charset,
            ): Map<String, String> {
                if (start + 12 > record0.size) return emptyMap()
                val magic = record0.copyOfRange(start, start + 4).toString(Charsets.ISO_8859_1)
                if (magic != "EXTH") return emptyMap()

                val count = readU32(record0, start + 8)
                val values = mutableMapOf<String, String>()
                var cursor = start + 12
                repeat(count) {
                    if (cursor + 8 > record0.size) return values
                    val type = readU32(record0, cursor)
                    val length = readU32(record0, cursor + 4)
                    if (length < 8 || cursor + length > record0.size) return values
                    val data = record0.copyOfRange(cursor + 8, cursor + length).toString(charset).trim()
                    if (data.isNotEmpty()) values.putIfAbsent(type.toString(), data)
                    cursor += length
                }
                return values
            }
        }
    }

    // ---- Decompression ----

    /** PalmDOC LZ77, including the space-plus-character shortcut. */
    fun decompressPalmDoc(input: ByteArray): ByteArray {
        val output = GrowableBuffer(input.size * 2)
        var index = 0
        while (index < input.size) {
            val byte = input[index].toInt() and 0xFF
            index++
            when {
                byte == 0x00 -> output.write(0x00)
                byte <= 0x08 -> {
                    for (offset in 0 until byte) {
                        if (index >= input.size) break
                        output.write(input[index].toInt() and 0xFF)
                        index++
                    }
                }
                byte <= 0x7F -> output.write(byte)
                byte <= 0xBF -> {
                    if (index >= input.size) break
                    val next = input[index].toInt() and 0xFF
                    index++
                    val pair = (byte shl 8) or next
                    val distance = (pair shr 3) and 0x07FF
                    val length = (pair and 0x07) + 3
                    // A distance that reaches past the start of the record is
                    // impossible; pad instead of throwing the whole book away.
                    var from = output.size - distance
                    if (distance <= 0 || from < 0) {
                        repeat(length) { output.write(0x20) }
                    } else {
                        repeat(length) {
                            output.write(output.data[from].toInt() and 0xFF)
                            from++
                        }
                    }
                }
                else -> {
                    output.write(0x20)
                    output.write(byte xor 0x80)
                }
            }
        }
        return output.toByteArray()
    }

    /** A byte buffer that grows on demand and allows reading what was written. */
    private class GrowableBuffer(initial: Int) {
        var data: ByteArray = ByteArray(maxOf(initial, 64))
            private set
        var size: Int = 0
            private set

        fun write(value: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value.toByte()
        }

        fun toByteArray(): ByteArray = data.copyOf(size)
    }

    /**
     * Each text record can carry trailing entries — index tables, and for some
     * writers an overlap of bytes shared with the next record — that are not part
     * of the book's text.
     *
     * `flags` is a bitmap: bit 0 is the multibyte overlap whose length lives in
     * the low two bits of the record's last byte, and every higher bit is one
     * trailing entry whose own length is a back-to-front seven-bit integer ending
     * the record.
     */
    fun stripTrailingEntries(data: ByteArray, flags: Int): ByteArray {
        if (flags == 0 || data.isEmpty()) return data
        var text = data
        var trailers = 0
        var bits = flags
        while (bits > 1) {
            if (bits and 2 != 0) trailers++
            bits = bits shr 1
        }
        repeat(trailers) {
            if (text.isEmpty()) return text
            val size = trailingEntrySize(text)
            if (size <= 0 || size > text.size) return text
            text = text.copyOfRange(0, text.size - size)
        }
        if (flags and 1 != 0 && text.isNotEmpty()) {
            val size = (text[text.size - 1].toInt() and 0x03) + 1
            if (size <= text.size) text = text.copyOfRange(0, text.size - size)
        }
        return text
    }

    /** The size of one trailing entry, read from the last four bytes as seven-bit groups. */
    private fun trailingEntrySize(data: ByteArray): Int {
        var value = 0
        for (index in maxOf(0, data.size - 4) until data.size) {
            val byte = data[index].toInt() and 0xFF
            if (byte and 0x80 != 0) value = 0
            value = (value shl 7) or (byte and 0x7F)
        }
        return value
    }

    // ---- Byte helpers ----

    private fun readU16(bytes: ByteArray, offset: Int): Int {
        if (offset + 2 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun readU32(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }
}
