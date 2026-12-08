package dev.estante.core.pdf

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * Stream filters: the compression and encoding layers a PDF puts between its
 * syntax and the bytes the reader wants.
 *
 * Only the filters that carry text are implemented; an unknown one makes the
 * stream undecodable, which the caller treats as "this page has no text" and
 * falls back to page images.
 */
object PdfFilters {

    fun decode(stream: PdfObject.StreamObj, resolve: (PdfObject?) -> PdfObject?): ByteArray {
        val filters = when (val filter = resolve(stream.dict["Filter"])) {
            null -> return stream.raw
            is PdfObject.Name -> listOf(filter.value)
            is PdfObject.ArrayObj -> filter.items.mapNotNull { (resolve(it) as? PdfObject.Name)?.value }
            else -> return stream.raw
        }
        val parmsList = when (val parms = resolve(stream.dict["DecodeParms"] ?: stream.dict["DP"])) {
            null -> emptyList()
            is PdfObject.Dict -> listOf(parms)
            is PdfObject.ArrayObj -> parms.items.map { resolve(it) as? PdfObject.Dict }
            else -> emptyList()
        }

        var data = stream.raw
        filters.forEachIndexed { index, filter ->
            val parms = parmsList.getOrNull(index)
            data = when (filter) {
                "FlateDecode", "Fl" -> applyPredictor(inflate(data), parms)
                "LZWDecode", "LZW" -> applyPredictor(lzw(data, (parms?.number("EarlyChange") ?: 1.0).toInt()), parms)
                "ASCIIHexDecode", "AHx" -> asciiHex(data)
                "ASCII85Decode", "A85" -> ascii85(data)
                "RunLengthDecode", "RL" -> runLength(data)
                "Crypt" -> data
                else -> throw PdfError("unsupported stream filter $filter")
            }
        }
        return data
    }

    /** zlib, and the occasional stream that was written raw. */
    fun inflate(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        fun run(nowrap: Boolean): ByteArray {
            val inflater = Inflater(nowrap)
            inflater.setInput(data)
            val out = ByteArrayOutputStream(data.size * 4)
            val buffer = ByteArray(16 * 1024)
            try {
                while (!inflater.finished()) {
                    val read = inflater.inflate(buffer)
                    if (read == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    } else {
                        out.write(buffer, 0, read)
                    }
                }
            } catch (_: Exception) {
                // Truncated or damaged stream: keep whatever inflated cleanly.
            } finally {
                inflater.end()
            }
            return out.toByteArray()
        }
        val zlib = run(nowrap = false)
        if (zlib.isNotEmpty()) return zlib
        return run(nowrap = true)
    }

    /** PNG and TIFF predictors, which wrap the data in per-row filter bytes. */
    fun applyPredictor(data: ByteArray, parms: PdfObject.Dict?): ByteArray {
        if (parms == null) return data
        val predictor = parms.int("Predictor") ?: 1
        if (predictor <= 1) return data
        val colors = (parms.int("Colors") ?: 1).coerceAtLeast(1)
        val bitsPerComponent = (parms.int("BitsPerComponent") ?: 8).coerceAtLeast(1)
        val columns = (parms.int("Columns") ?: 1).coerceAtLeast(1)
        val bytesPerPixel = ((colors * bitsPerComponent) + 7) / 8
        val rowLength = ((columns * colors * bitsPerComponent) + 7) / 8

        if (predictor == 2) {
            // TIFF predictor: each component is the difference from the one before.
            if (bitsPerComponent != 8) return data
            val out = data.copyOf()
            for (row in out.indices step rowLength) {
                for (index in row + bytesPerPixel until minOf(row + rowLength, out.size)) {
                    out[index] = (out[index] + out[index - bytesPerPixel]).toByte()
                }
            }
            return out
        }

        // PNG predictors: one filter byte per row.
        val out = ByteArrayOutputStream(data.size)
        var previous = ByteArray(rowLength)
        var position = 0
        while (position + 1 <= data.size) {
            val filter = data[position].toInt() and 0xFF
            position++
            val row = ByteArray(rowLength) { index ->
                if (position + index < data.size) data[position + index] else 0
            }
            position += rowLength
            for (index in row.indices) {
                val left = if (index >= bytesPerPixel) row[index - bytesPerPixel].toInt() and 0xFF else 0
                val up = previous[index].toInt() and 0xFF
                val upLeft = if (index >= bytesPerPixel) previous[index - bytesPerPixel].toInt() and 0xFF else 0
                val value = row[index].toInt() and 0xFF
                row[index] = when (filter) {
                    1 -> (value + left).toByte()
                    2 -> (value + up).toByte()
                    3 -> (value + ((left + up) / 2)).toByte()
                    4 -> (value + paeth(left, up, upLeft)).toByte()
                    else -> value.toByte()
                }
            }
            out.write(row)
            previous = row
        }
        return out.toByteArray()
    }

    private fun paeth(left: Int, up: Int, upLeft: Int): Int {
        val estimate = left + up - upLeft
        val toLeft = Math.abs(estimate - left)
        val toUp = Math.abs(estimate - up)
        val toUpLeft = Math.abs(estimate - upLeft)
        return when {
            toLeft <= toUp && toLeft <= toUpLeft -> left
            toUp <= toUpLeft -> up
            else -> upLeft
        }
    }

    fun asciiHex(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size / 2)
        var high: Int? = null
        for (byte in data) {
            val value = when (val ch = byte.toInt() and 0xFF) {
                '>'.code -> break
                in '0'.code..'9'.code -> ch - '0'.code
                in 'a'.code..'f'.code -> ch - 'a'.code + 10
                in 'A'.code..'F'.code -> ch - 'A'.code + 10
                else -> continue
            }
            if (high == null) {
                high = value
            } else {
                out.write((high shl 4) or value)
                high = null
            }
        }
        high?.let { out.write(it shl 4) }
        return out.toByteArray()
    }

    fun ascii85(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        val group = IntArray(5)
        var count = 0
        var index = 0
        // Skip an optional '<~' prefix.
        if (data.size >= 2 && data[0].toInt() == '<'.code && data[1].toInt() == '~'.code) index = 2
        while (index < data.size) {
            val ch = data[index].toInt() and 0xFF
            index++
            if (ch == '~'.code) break
            if (ch == 'z'.code && count == 0) {
                repeat(4) { out.write(0) }
                continue
            }
            if (ch < '!'.code || ch > 'u'.code) continue
            group[count++] = ch - '!'.code
            if (count == 5) {
                var value = 0L
                for (digit in group) value = value * 85 + digit
                out.write((value shr 24).toInt() and 0xFF)
                out.write((value shr 16).toInt() and 0xFF)
                out.write((value shr 8).toInt() and 0xFF)
                out.write(value.toInt() and 0xFF)
                count = 0
            }
        }
        if (count > 0) {
            for (slot in count until 5) group[slot] = 84
            var value = 0L
            for (digit in group) value = value * 85 + digit
            val bytes = ByteArray(4) { ((value shr (24 - it * 8)).toInt() and 0xFF).toByte() }
            out.write(bytes, 0, count - 1)
        }
        return out.toByteArray()
    }

    fun runLength(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        var index = 0
        while (index < data.size) {
            val length = data[index].toInt() and 0xFF
            index++
            when {
                length == 128 -> break
                length < 128 -> {
                    val count = minOf(length + 1, data.size - index)
                    out.write(data, index, count)
                    index += count
                }
                else -> {
                    if (index >= data.size) break
                    val value = data[index]
                    index++
                    repeat(257 - length) { out.write(value.toInt() and 0xFF) }
                }
            }
        }
        return out.toByteArray()
    }

    /** LZW with variable code width, the compressor PDF uses for its own streams. */
    fun lzw(data: ByteArray, earlyChange: Int): ByteArray {
        val out = ByteArrayOutputStream(data.size * 3)
        var dictionary = mutableListOf<ByteArray>()
        fun reset() {
            dictionary = mutableListOf()
            for (code in 0 until 256) dictionary += byteArrayOf(code.toByte())
            dictionary += ByteArray(0) // 256: clear
            dictionary += ByteArray(0) // 257: end
        }
        reset()

        var codeWidth = 9
        var bitBuffer = 0L
        var bitCount = 0
        var index = 0
        var previous: ByteArray? = null

        while (index < data.size || bitCount >= codeWidth) {
            while (bitCount < codeWidth && index < data.size) {
                bitBuffer = (bitBuffer shl 8) or (data[index].toLong() and 0xFF)
                bitCount += 8
                index++
            }
            if (bitCount < codeWidth) break
            val code = ((bitBuffer shr (bitCount - codeWidth)) and ((1L shl codeWidth) - 1)).toInt()
            bitCount -= codeWidth

            if (code == 256) {
                reset()
                codeWidth = 9
                previous = null
                continue
            }
            if (code == 257) break

            val entry = when {
                code < dictionary.size -> dictionary[code]
                previous != null -> previous + previous[0]
                else -> break
            }
            out.write(entry)
            if (previous != null && dictionary.size < 4096) {
                dictionary += previous + entry[0]
            }
            previous = entry

            if (dictionary.size + earlyChange >= (1 shl codeWidth) && codeWidth < 12) {
                codeWidth++
            }
        }
        return out.toByteArray()
    }
}
