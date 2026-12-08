package dev.estante.core.pdf

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

/**
 * A PDF file opened far enough to read its pages and their text.
 *
 * The cross-reference table maps object numbers to byte offsets. Plenty of files
 * have a broken or missing one, so when it cannot be read the whole file is
 * scanned for `n g obj` headers instead: slower, but it opens the file the reader
 * actually has. Nothing here throws for a merely odd file; callers treat a
 * throw as "no text layer" and fall back to page images.
 */
class PdfDocument private constructor(
    private val data: ByteArray,
    private val offsets: Map<Int, Int>,
    private val compressed: Map<Int, Pair<Int, Int>>,
    trailerDict: PdfObject.Dict?,
    /** Every `n g obj` position found by scanning, used when the table is wrong. */
    private val scanOffsets: Map<Int, List<Int>> = emptyMap(),
) {
    private val cache = mutableMapOf<Int, PdfObject?>()
    private val objectStreamCache = mutableMapOf<Int, List<Pair<Int, PdfObject>>>()
    private val trailer: PdfObject.Dict? = trailerDict


    val isEncrypted: Boolean get() = trailer?.containsKey("Encrypt") == true

    /** The document information dictionary: title, author, and so on. */
    val info: PdfObject.Dict? get() = resolveDict(trailer?.get("Info"))

    fun resolve(value: PdfObject?): PdfObject? = when (value) {
        is PdfObject.Ref -> objectAt(value.number)
        else -> value
    }

    fun resolveDict(value: PdfObject?): PdfObject.Dict? = resolve(value) as? PdfObject.Dict

    /** A stream, resolved and still encoded. */
    fun resolveStream(value: PdfObject?): PdfObject.StreamObj? = resolve(value) as? PdfObject.StreamObj

    /** A stream's bytes with its filters undone. */
    fun decodedStream(value: PdfObject?): ByteArray? {
        val stream = resolveStream(value) ?: return null
        return try {
            PdfFilters.decode(stream, ::resolve)
        } catch (_: Exception) {
            null
        }
    }

    /** Every page, in document order, with inheritable attributes folded in. */
    fun pages(): List<PdfObject.Dict> {
        val result = mutableListOf<PdfObject.Dict>()
        val root = resolveDict(trailer?.get("Root")) ?: return result
        val pagesNode = resolveDict(root["Pages"]) ?: return result
        walkPages(pagesNode, emptyMap(), result, mutableSetOf())
        return result
    }

    private fun walkPages(
        node: PdfObject.Dict,
        inherited: Map<String, PdfObject>,
        result: MutableList<PdfObject.Dict>,
        visited: MutableSet<Int>,
    ) {
        if (result.size >= MAX_PAGES) return
        val attributes = inherited.toMutableMap()
        for (key in INHERITABLE) node[key]?.let { attributes[key] = it }

        val type = node.name("Type")
        val kids = node.array("Kids")
        if (type == "Page" || (kids == null && type == null && node["Contents"] != null)) {
            result += merge(node, attributes)
            return
        }
        if (kids == null) return
        val kidsValue = resolve(node["Kids"]) as? PdfObject.ArrayObj ?: kids
        for (kid in kidsValue.items) {
            val ref = kid as? PdfObject.Ref
            if (ref != null && !visited.add(ref.number)) continue
            val child = resolveDict(kid) ?: continue
            walkPages(child, attributes, result, visited)
        }
    }

    private fun merge(page: PdfObject.Dict, inherited: Map<String, PdfObject>): PdfObject.Dict {
        if (inherited.isEmpty()) return page
        val entries = inherited.toMutableMap()
        entries.putAll(page.entries)
        return PdfObject.Dict(entries)
    }

    /** The decoded bytes of a page's content streams, concatenated. */
    fun pageContent(page: PdfObject.Dict): ByteArray {
        val contents = page["Contents"] ?: return ByteArray(0)
        val out = ByteArrayOutputStream()
        fun append(item: PdfObject?) {
            val stream = resolveStream(item) ?: return
            val bytes = try {
                PdfFilters.decode(stream, ::resolve)
            } catch (_: Exception) {
                return
            }
            out.write(bytes)
            // Keep separate content streams from gluing tokens together.
            out.write('\n'.code)
        }
        when (val resolved = contents) {
            is PdfObject.ArrayObj -> resolved.items.forEach(::append)
            else -> append(contents)
        }
        return out.toByteArray()
    }

    private fun objectAt(number: Int): PdfObject? {
        if (cache.containsKey(number)) return cache[number]
        cache[number] = null // breaks reference cycles while parsing
        val value = loadObject(number)
        cache[number] = value
        return value
    }

    private fun loadObject(number: Int): PdfObject? {
        compressed[number]?.let { (streamNumber, index) ->
            val members = objectStream(streamNumber) ?: return null
            return members.getOrNull(index)?.second
        }
        val candidates = buildList {
            offsets[number]?.let(::add)
            scanOffsets[number]?.let { addAll(it) }
        }
        var lastStream: PdfObject? = null
        for (candidate in candidates) {
            if (candidate < 0 || candidate >= data.size) continue
            val value = parseObjectAt(candidate, number) ?: continue
            if (value !is PdfObject.StreamObj) return value
            // A stream whose bytes will not decode is a stranger at this offset:
            // files that have been re-saved can carry duplicates of a number.
            if (decodes(value)) return value
            if (lastStream == null) lastStream = value
        }
        return lastStream
    }

    internal fun candidatesFor(number: Int): List<Int> = buildList {
        offsets[number]?.let(::add)
        scanOffsets[number]?.let { addAll(it) }
    }

    internal fun describeObjectAt(offset: Int): String {
        val value = parseObjectAt(offset, -1) ?: return "offset=$offset unparsable"
        return "offset=$offset -> ${value::class.simpleName}" + when (value) {
            is PdfObject.StreamObj -> " stream(${value.dict.entries.keys}) raw=${value.raw.size}"
            is PdfObject.Dict -> " dict(${value.entries.keys})"
            else -> ""
        }
    }

    private fun decodes(stream: PdfObject.StreamObj): Boolean =
        runCatching { PdfFilters.decode(stream, ::resolve) }.isSuccess

    /**
     * Read the object that starts at `offset`.
     *
     * The header must claim the object number we asked for: plenty of PDFs are
     * re-saved with a stale cross-reference table, and reading whatever happens
     * to sit at the recorded offset is how a reader ends up with an empty page.
     */
    private fun parseObjectAt(offset: Int, expected: Int): PdfObject? {
        val lexer = PdfLexer(data, offset)
        lexer.skipWhitespace()
        // "num gen obj" — and some writers run the dictionary straight onto the
        // keyword (`2571 0 obj<<`), so read the tokens rather than skipping runs.
        val objectNumber = (lexer.nextObject() as? PdfObject.Num)?.toInt()
        lexer.nextObject()
        lexer.skipWhitespace()
        if (matchesAt(lexer.position, "obj")) {
            lexer.position += 3
        } else {
            // A slightly wrong offset: find the keyword nearby and start after it.
            val keyword = indexOfFrom("obj", lexer.position)
            if (keyword in 0..(lexer.position + 32)) lexer.position = keyword + 3
        }
        lexer.skipWhitespace()
        if (objectNumber != expected) return null
        val value = lexer.nextObject() ?: return null
        if (value is PdfObject.Dict) {
            val save = lexer.position
            lexer.skipWhitespace()
            if (matchesKeyword(lexer, "stream")) {
                return PdfObject.StreamObj(value, rawStream(lexer.position, value))
            }
            lexer.position = save
        }
        return value
    }

    private fun rawStream(afterKeyword: Int, dict: PdfObject.Dict): ByteArray {
        var start = afterKeyword
        if (start < data.size && data[start].toInt() == '\r'.code) start++
        if (start < data.size && data[start].toInt() == '\n'.code) start++
        // /Length is often indirect; fall back to searching for "endstream".
        val declared = when (val length = dict["Length"]) {
            is PdfObject.Num -> length.toInt()
            is PdfObject.Ref -> (objectAt(length.number) as? PdfObject.Num)?.toInt()
            else -> null
        }
        // Trust /Length when it fits: the keyword that follows it may be padded
        // with any number of spaces or CRs, and reading past the declared end
        // corrupts the compressed bytes.
        if (declared != null && declared >= 0 && start + declared <= data.size) {
            return data.copyOfRange(start, start + declared)
        }
        val end = indexOfFrom("endstream", start)
        val stop = if (end < 0) data.size else end
        return data.copyOfRange(start, trimEol(stop))
    }

    private fun objectStream(number: Int): List<Pair<Int, PdfObject>>? {
        objectStreamCache[number]?.let { return it }
        val stream = resolveStream(PdfObject.Ref(number, 0)) ?: return null
        val bytes = try {
            PdfFilters.decode(stream, ::resolve)
        } catch (_: Exception) {
            return null
        }
        val count = stream.dict.int("N") ?: return null
        val first = stream.dict.int("First") ?: return null
        val header = PdfLexer(bytes)
        val numbers = mutableListOf<Int>()
        val memberOffsets = mutableListOf<Int>()
        repeat(count) {
            val objectNumber = (header.nextObject() as? PdfObject.Num)?.toInt() ?: return null
            val offset = (header.nextObject() as? PdfObject.Num)?.toInt() ?: return null
            numbers += objectNumber
            memberOffsets += offset
        }
        val members = numbers.mapIndexed { index, objectNumber ->
            val body = PdfLexer(bytes, (first + memberOffsets[index]).coerceIn(0, bytes.size))
            objectNumber to (body.nextObject() ?: PdfObject.Null)
        }
        objectStreamCache[number] = members
        return members
    }

    private fun matchesKeyword(lexer: PdfLexer, keyword: String): Boolean {
        if (!matchesAt(lexer.position, keyword)) return false
        lexer.position += keyword.length
        return true
    }

    private fun matchesAt(position: Int, keyword: String): Boolean {
        if (position < 0 || position + keyword.length > data.size) return false
        for (index in keyword.indices) {
            if (data[position + index] != keyword[index].code.toByte()) return false
        }
        return true
    }

    private fun trimEol(index: Int): Int {
        var stop = index
        if (stop > 0 && data[stop - 1].toInt() == '\n'.code) stop--
        if (stop > 0 && data[stop - 1].toInt() == '\r'.code) stop--
        return stop
    }

    private fun indexOfFrom(needle: String, from: Int): Int {
        var index = maxOf(0, from)
        while (index + needle.length <= data.size) {
            if (matchesAt(index, needle)) return index
            index++
        }
        return -1
    }

    companion object {
        private const val MAX_PAGES = 5_000

        /** A cross-reference table header starts at the beginning of a line. */
        private val NEWLINE_XREF: String = 10.toChar().toString() + "xref"
        private val INHERITABLE = listOf("Resources", "MediaBox", "Rotate", "CropBox")

        fun open(file: File): PdfDocument {
            val data = file.readBytes()
            if (data.size < 16) throw PdfError("the file is too small to be a PDF")
            val header = String(data, 0, minOf(1024, data.size), Charsets.ISO_8859_1)
            if (!header.contains("%PDF-")) throw PdfError("this file has no PDF header")

            val builder = Builder(data)
            val document = builder.build()
            if (document.trailer == null) throw PdfError("this PDF has no trailer")
            if (document.isEncrypted) throw PdfError("this PDF is encrypted")
            return document
        }

        /** Walks the cross-reference chain, or scans the file when that fails. */
        private class Builder(private val data: ByteArray) {
            private val offsets = mutableMapOf<Int, Int>()
            private val compressed = mutableMapOf<Int, Pair<Int, Int>>()
            private val scanOffsets = mutableMapOf<Int, MutableList<Int>>()
            private var trailer: PdfObject.Dict? = null


            fun build(): PdfDocument {
                val startxref = findStartXref()
                if (startxref > 0) {
                    try {
                        var offset = startxref
                        val seen = mutableSetOf<Int>()
                        while (offset > 0 && seen.add(offset)) {
                            val previous = readSection(offset) ?: break
                            offset = previous
                        }
                    } catch (_: Exception) {

                        offsets.clear()
                        compressed.clear()
                        trailer = null
                    }
                }
                // The table is a claim like any other: many files are re-saved
                // with offsets that no longer point at their objects, so keep a
                // scan of the real `n g obj` positions as a second opinion.
                scanObjects()
                if (trailer == null) trailer = findTrailerDict()
                return PdfDocument(data, offsets, compressed, trailer, scanOffsets)
            }

            private fun findStartXref(): Int {
                val from = maxOf(0, data.size - 4096)
                val tail = String(data, from, data.size - from, Charsets.ISO_8859_1)
                val marker = tail.lastIndexOf("startxref")
                if (marker >= 0) {
                    val digits = tail.substring(marker + 9)
                        .dropWhile { it.isWhitespace() }
                        .takeWhile { it.isDigit() }
                    val value = digits.toIntOrNull() ?: -1
                    if (value in 0 until data.size) return value
                }
                // No usable pointer: some files are saved with a stale startxref
                // (or a broken byte range) and still carry a good table. Find it.
                val text = String(data, Charsets.ISO_8859_1)
                val table = text.lastIndexOf(NEWLINE_XREF)
                if (table >= 0) return table + 1
                return -1
            }

            /** Returns the offset of the previous xref section, if the file has one. */
            private fun readSection(offset: Int): Int? {
                if (offset < 0 || offset >= data.size) return null
                val lexer = PdfLexer(data, offset)
                lexer.skipWhitespace()
                if (matches(lexer.position, "xref")) {
                    lexer.position += 4
                    readTable(lexer)
                    val dict = readTrailer(lexer) ?: return null
                    if (trailer == null) trailer = dict
                    dict.int("XRefStm")?.let { hybrid -> readXrefStreamAt(hybrid) }
                    return dict.int("Prev")
                }
                return readXrefStreamAt(offset)
            }

            private fun readTable(lexer: PdfLexer) {
                while (lexer.hasMore) {
                    lexer.skipWhitespace()
                    val save = lexer.position
                    if (matches(save, "trailer")) {
                        lexer.position = save
                        return
                    }
                    val startNumber = (lexer.nextObject() as? PdfObject.Num)?.toInt() ?: return
                    val count = (lexer.nextObject() as? PdfObject.Num)?.toInt() ?: return
                    var index = 0
                    while (index < count) {
                        val offset = (lexer.nextObject() as? PdfObject.Num)?.toInt() ?: return
                        lexer.nextObject() // generation
                        val type = lexer.nextObject() as? PdfObject.Name
                        if (type?.value != "f" && offset > 0) {
                            offsets.putIfAbsent(startNumber + index, offset)
                        }
                        index++
                    }
                }
            }

            private fun readTrailer(lexer: PdfLexer): PdfObject.Dict? {
                lexer.skipWhitespace()
                if (!matches(lexer.position, "trailer")) return null
                lexer.position += "trailer".length
                return lexer.nextObject() as? PdfObject.Dict
            }

            /** An xref stream at `offset`: its own dictionary is the trailer. */
            private fun readXrefStreamAt(offset: Int): Int? {
                if (offset < 0 || offset >= data.size) return null
                val lexer = PdfLexer(data, offset)
                val number = (lexer.nextObject() as? PdfObject.Num)?.toInt() ?: return null
                lexer.nextObject()
                lexer.skipWhitespace()
                while (lexer.hasMore && !matches(lexer.position, "obj")) lexer.nextObject()
                if (lexer.hasMore) lexer.position += 3
                lexer.skipWhitespace()

                val dict = lexer.nextObject() as? PdfObject.Dict ?: return null
                lexer.skipWhitespace()
                if (!matches(lexer.position, "stream")) return null
                lexer.position += "stream".length
                val raw = rawStreamBytes(lexer.position, dict)
                offsets.putIfAbsent(number, offset)
                // The xref stream's own entries are direct values, so the filter
                // names can be read without resolving anything.
                val body = try {
                    PdfFilters.decode(PdfObject.StreamObj(dict, raw)) { value -> value }
                } catch (_: Exception) {
                    return null
                }
                if (trailer == null) trailer = dict
                readXrefStreamEntries(dict, body)
                return dict.int("Prev")
            }

            private fun rawStreamBytes(afterKeyword: Int, dict: PdfObject.Dict): ByteArray {
                var start = afterKeyword
                if (start < data.size && data[start].toInt() == '\r'.code) start++
                if (start < data.size && data[start].toInt() == '\n'.code) start++
                val declared = (dict["Length"] as? PdfObject.Num)?.toInt()
                if (declared != null && declared >= 0 && start + declared <= data.size) {
                    return data.copyOfRange(start, start + declared)
                }
                var index = start
                while (index + 9 <= data.size) {
                    if (matches(index, "endstream")) {
                        var stop = index
                        if (stop > start && data[stop - 1].toInt() == '\n'.code) stop--
                        if (stop > start && data[stop - 1].toInt() == '\r'.code) stop--
                        return data.copyOfRange(start, stop)
                    }
                    index++
                }
                return data.copyOfRange(start, data.size)
            }

            private fun readXrefStreamEntries(dict: PdfObject.Dict, body: ByteArray) {
                val widths = dict.array("W")?.items?.mapNotNull { (it as? PdfObject.Num)?.toInt() } ?: return
                if (widths.size < 3) return
                val size = dict.int("Size") ?: return
                val index = dict.array("Index")?.items?.mapNotNull { (it as? PdfObject.Num)?.toInt() }
                    ?: listOf(0, size)
                val rowLength = widths.sum()
                if (rowLength <= 0) return
                var position = 0

                fun field(width: Int): Int {
                    var value = 0
                    repeat(width) {
                        value = (value shl 8) or (if (position < body.size) body[position].toInt() and 0xFF else 0)
                        position++
                    }
                    return value
                }

                var pair = 0
                while (pair + 1 < index.size) {
                    val first = index[pair]
                    val count = index[pair + 1]
                    pair += 2
                    var row = 0
                    while (row < count) {
                        if (position + rowLength > body.size) return
                        val type = if (widths[0] == 0) 1 else field(widths[0])
                        val second = field(widths[1])
                        val third = field(widths[2])
                        val number = first + row
                        when (type) {
                            1 -> if (second > 0) offsets.putIfAbsent(number, second)
                            2 -> compressed.putIfAbsent(number, second to third)
                        }
                        row++
                    }
                }
            }

            private fun scanObjects() {
                val text = String(data, Charsets.ISO_8859_1)
                val pattern = Regex("(\\d{1,7})\\s+(\\d{1,5})\\s+obj\\b")
                var position = 0
                while (position < text.length) {
                    val match = pattern.find(text, position) ?: break
                    val number = match.groupValues[1].toIntOrNull()
                    if (number != null) offsets.putIfAbsent(number, match.range.first)
                    position = match.range.last + 1
                }
            }

            /** The last trailer dictionary in the file, or an xref stream's own dict. */
            private fun findTrailerDict(): PdfObject.Dict? {
                val text = String(data, Charsets.ISO_8859_1)
                var position = text.length
                while (position > 0) {
                    val marker = text.lastIndexOf("trailer", position)
                    if (marker < 0) break
                    val lexer = PdfLexer(data, marker + "trailer".length)
                    val dict = lexer.nextObject() as? PdfObject.Dict
                    if (dict != null && dict["Root"] != null) return dict
                    position = marker
                }
                // No classic trailer: look for an /XRef stream dictionary.
                val objectHeader = Regex("(\\d{1,7})\\s+(\\d{1,5})\\s+obj")
                var scan = 0
                var candidate: PdfObject.Dict? = null
                while (scan < text.length) {
                    val match = objectHeader.find(text, scan) ?: break
                    scan = match.range.last + 1
                    val lexer = PdfLexer(data, scan)
                    val dict = lexer.nextObject() as? PdfObject.Dict ?: continue
                    if (dict["Root"] != null && (dict.name("Type") == "XRef" || dict["Size"] != null)) {
                        candidate = dict
                    }
                }
                return candidate
            }

            private fun matches(position: Int, keyword: String): Boolean {
                if (position < 0 || position + keyword.length > data.size) return false
                for (index in keyword.indices) {
                    if (data[position + index] != keyword[index].code.toByte()) return false
                }
                return true
            }
        }
    }
}
