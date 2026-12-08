package dev.estante.app.data

import java.io.File
import java.security.MessageDigest

/**
 * Cover art that lives on a mirror rather than in a book file.
 *
 * Search results and the recommended shelf both show artwork the mirror serves,
 * which is refetched every time unless it is kept: bytes go in a memory map for
 * the current screen and on disk for the next launch, and a title that has once
 * been matched to a cover URL remembers which URL that was so the extra search
 * behind it happens only once.
 */
class CoverStore(
    private val storage: AppStorage,
    private val fetch: (String) -> ByteArray?,
) {
    private val memory = LinkedHashMap<String, ByteArray?>()
    private val resolved = HashMap<String, String>()

    private val cacheDir: File get() = File(storage.coversDir, "remote").also { it.mkdirs() }
    private val indexFile: File get() = File(storage.coversDir, "remote-covers.txt")

    /** The bytes for one cover URL, from memory, disk, or the mirror. */
    fun image(url: String): ByteArray? {
        if (url.isBlank()) return null
        if (memory.containsKey(url)) return memory[url]
        val file = File(cacheDir, digest(url))
        val bytes = when {
            file.isFile -> runCatching { file.readBytes() }.getOrNull()
            else -> fetch(url)?.also { fresh ->
                if (fresh.isNotEmpty()) runCatching { file.writeBytes(fresh) }
            }
        }
        if (memory.size > MAX_IN_MEMORY) memory.clear()
        memory[url] = bytes
        return bytes
    }

    /** The cover URL a title was matched to before, if it was. */
    fun knownUrl(title: String): String? {
        if (resolved.isEmpty()) loadIndex()
        return resolved[key(title)]
    }

    fun rememberUrl(title: String, url: String) {
        if (resolved.isEmpty()) loadIndex()
        resolved[key(title)] = url
        saveIndex()
    }

    /** Read a book's own artwork, or fetch one for a title the mirror knows. */
    fun coverBytes(url: String): ByteArray? = image(url)

    private fun key(title: String): String = title.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun loadIndex() {
        val file = indexFile
        if (!file.isFile) return
        runCatching {
            file.forEachLine { line ->
                val cut = line.indexOf('\t')
                if (cut > 0) resolved[line.substring(0, cut)] = line.substring(cut + 1)
            }
        }
    }

    private fun saveIndex() {
        runCatching {
            indexFile.parentFile?.mkdirs()
            indexFile.writeText(resolved.entries.joinToString("\n") { "${it.key}\t${it.value}" })
        }
    }

    private fun digest(url: String): String =
        MessageDigest.getInstance("MD5").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        /** Covers are small; this is a shelf's worth of screens before a refetch. */
        const val MAX_IN_MEMORY = 60
    }
}
