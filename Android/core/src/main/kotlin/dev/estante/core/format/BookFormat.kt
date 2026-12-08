package dev.estante.core.format

import java.io.File
import java.io.RandomAccessFile

/** The document formats Estante can open. */
enum class BookFormat(
    /** The canonical lower-case extension for this format. */
    val extension: String,
    /** Human-facing name used in messages and the library. */
    val label: String,
    /** Whether the reader has a parser for this format. */
    val readable: Boolean = true,
) {
    Epub("epub", "EPUB"),
    Pdf("pdf", "PDF"),
    Mobi("mobi", "MOBI"),
    Azw3("azw3", "AZW3"),
    Fb2("fb2", "FB2"),
    Txt("txt", "TXT"),
    Djvu("djvu", "DJVU", readable = false),
    ;

    companion object {
        /**
         * Map a file extension onto a format. Case-insensitive and tolerant of
         * a leading dot, because extensions arrive from file names verbatim.
         */
        fun fromExtension(ext: String?): BookFormat? {
            if (ext == null) return null
            return when (ext.trim().trimStart('.').lowercase()) {
                "epub" -> Epub
                "pdf" -> Pdf
                "mobi", "prc", "palmbook" -> Mobi
                "azw3", "azw" -> Azw3
                "fb2", "fb2.zip" -> Fb2
                "txt", "text", "md", "markdown", "rst" -> Txt
                "djvu", "djv" -> Djvu
                else -> null
            }
        }

        /** Every extension the import picker offers. */
        val importableExtensions: List<String> =
            listOf("epub", "pdf", "mobi", "azw3", "azw", "prc", "fb2", "txt", "text")
    }
}

/** How a format was decided, so the caller can explain itself. */
enum class DetectionSource {
    /** The bytes matched a known signature. */
    Magic,

    /** The bytes were inconclusive; the extension decided. */
    Extension,

    /** Nothing matched; the file is treated as plain text. */
    Fallback,
}

data class Detected(val format: BookFormat, val source: DetectionSource)

/**
 * Working out what a book file actually is.
 *
 * A file's extension is a claim, not a fact. Downloads get renamed, mirror
 * sites serve `.epub` files that are really PDFs, and plenty of books arrive
 * with no extension at all. The bytes decide; the extension only breaks a tie.
 */
object BookFormats {

    fun detect(fileName: String?, bytes: ByteArray): Detected {
        sniffMagic(bytes)?.let { return Detected(it, DetectionSource.Magic) }

        // ZIP without an EPUB mimetype: could be an FB2 archive, or a plain zip.
        // Trust the extension if it names a format we can read.
        extensionFormat(fileName)?.let { return Detected(it, DetectionSource.Extension) }

        // No usable extension. Text is the safe reading of last resort: it opens
        // and shows the reader something, and the parser never writes anything.
        return Detected(BookFormat.Txt, DetectionSource.Fallback)
    }

    /** Identify a book from a file on disk. */
    fun detectFile(path: File): Detected = detect(path.name, readHead(path, 4096))

    private fun readHead(path: File, limit: Int): ByteArray {
        if (!path.isFile) throw java.io.IOException("cannot read ${path.name}")
        RandomAccessFile(path, "r").use { file ->
            val size = minOf(limit.toLong(), file.length()).toInt()
            val buffer = ByteArray(size)
            file.readFully(buffer)
            return buffer
        }
    }

    private fun extensionFormat(fileName: String?): BookFormat? {
        val name = fileName?.substringAfterLast('/') ?: return null
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return null
        return BookFormat.fromExtension(name.substring(dot + 1))
    }

    /** Match the leading bytes against the signatures of the formats we read. */
    fun sniffMagic(bytes: ByteArray): BookFormat? {
        if (bytes.isEmpty()) return null

        // PDF: "%PDF-" may be preceded by junk in some generators, but the header
        // must appear within the first kilobyte.
        val pdfWindow = bytes.copyOfRange(0, minOf(bytes.size, 1024))
        if (indexOf(pdfWindow, "%PDF-".toByteArray()) >= 0) return BookFormat.Pdf

        // DJVU: "AT&T" magic.
        if (bytes.startsWithAscii("AT&TFORM")) return BookFormat.Djvu

        // PalmDOC / MOBI / AZW: the record header carries a type and creator.
        if (bytes.size >= 68) {
            when (bytes.copyOfRange(60, 68).toString(Charsets.ISO_8859_1)) {
                "BOOKMOBI" -> return if (palmDocIsKf8(bytes)) BookFormat.Azw3 else BookFormat.Mobi
                "TEXtREAd" -> return BookFormat.Mobi
            }
        }

        // ZIP container: an EPUB's first entry is a stored "mimetype".
        if (bytes.startsWithAscii("PK\u0003\u0004")) {
            if (zipIsEpub(bytes)) return BookFormat.Epub
            // An FB2 archive is a zip too; the extension decides.
            return null
        }

        sniffFb2(bytes)?.let { return it }

        return null
    }

    /**
     * A Palm database with `BOOKMOBI` holds either an old Mobipocket book
     * (header version 6) or a Kindle Format 8 file (header version 8), the
     * container AZW3 names. Read the version out of the first record.
     */
    private fun palmDocIsKf8(bytes: ByteArray): Boolean {
        if (bytes.size < 82) return false
        val recordCount = ((bytes[76].toInt() and 0xFF) shl 8) or (bytes[77].toInt() and 0xFF)
        if (recordCount < 2) return false
        val record0 = ((bytes[78].toInt() and 0xFF) shl 24) or
            ((bytes[79].toInt() and 0xFF) shl 16) or
            ((bytes[80].toInt() and 0xFF) shl 8) or
            (bytes[81].toInt() and 0xFF)
        val mobi = record0 + 16
        if (mobi + 0x18 > bytes.size) return false
        if (bytes.copyOfRange(mobi, mobi + 4).toString(Charsets.ISO_8859_1) != "MOBI") return false
        val version = ((bytes[mobi + 0x14].toInt() and 0xFF) shl 24) or
            ((bytes[mobi + 0x15].toInt() and 0xFF) shl 16) or
            ((bytes[mobi + 0x16].toInt() and 0xFF) shl 8) or
            (bytes[mobi + 0x17].toInt() and 0xFF)
        return version == 8
    }

    /**
     * Confirm an EPUB by finding the `mimetype` entry the spec requires to be the
     * first file in the archive, stored uncompressed.
     */
    private fun zipIsEpub(bytes: ByteArray): Boolean {
        if (bytes.size < 30) return false
        val nameLength = (bytes[26].toInt() and 0xFF) or ((bytes[27].toInt() and 0xFF) shl 8)
        val extraLength = (bytes[28].toInt() and 0xFF) or ((bytes[29].toInt() and 0xFF) shl 8)
        val nameStart = 30
        val nameEnd = nameStart + nameLength
        if (bytes.size < nameEnd) return false
        val name = bytes.copyOfRange(nameStart, nameEnd).toString(Charsets.ISO_8859_1)
        val mediaType = "application/epub+zip".toByteArray()
        if (name != "mimetype") {
            // Some writers put the mimetype elsewhere; scan the head instead.
            return indexOf(bytes, mediaType) >= 0
        }
        val dataStart = nameEnd + extraLength
        val dataEnd = dataStart + mediaType.size
        if (bytes.size < dataEnd) return false
        return bytes.copyOfRange(dataStart, dataEnd).contentEquals(mediaType)
    }

    /** Detect an FB2 document, which is XML with a `<FictionBook>` root. */
    private fun sniffFb2(bytes: ByteArray): BookFormat? {
        // The root element can sit behind an XML declaration or a BOM, but never
        // far into the file.
        val head = bytes.copyOfRange(0, minOf(bytes.size, 2048))
        val text = head.toString(Charsets.UTF_8).lowercase()
        return if (text.contains("<fictionbook")) BookFormat.Fb2 else null
    }

    private fun ByteArray.startsWithAscii(prefix: String): Boolean {
        val bytesPrefix = prefix.toByteArray(Charsets.ISO_8859_1)
        if (size < bytesPrefix.size) return false
        return bytesPrefix.indices.all { this[it] == bytesPrefix[it] }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (start in 0..haystack.size - needle.size) {
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) continue@outer
            }
            return start
        }
        return -1
    }
}
