package dev.estante.core.zlib

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ZlibException(message: String) : Exception(message)

data class SearchOptions(
    val page: Int = 1,
    val count: Int = 20,
    val extensions: List<String> = emptyList(),
    /** Language names (e.g. "english") passed as `languages[]`. */
    val languages: List<String> = emptyList(),
    val exact: Boolean = false,
)

data class SearchBook(
    val id: String = "",
    val hash: String = "",
    val title: String = "",
    val author: String = "",
    val year: String = "",
    val language: String = "",
    val cover: String = "",
    val extension: String = "",
    val size: String = "",
    val downloadUrl: String = "",
)

data class SearchResult(
    val books: List<SearchBook>,
    val page: Int,
    val totalPages: Int,
)

data class HttpResponse(val status: Int, val body: ByteArray) {
    val text: String get() = body.toString(Charsets.UTF_8)
}

/** The small part of HTTP this client needs, so tests can answer without a network. */
interface HttpTransport {
    fun postForm(url: String, fields: List<Pair<String, String>>, headers: Map<String, String>): HttpResponse

    fun get(url: String, headers: Map<String, String>): HttpResponse

    /** Stream a download body, for books too large to hold in memory twice. */
    fun openStream(url: String, headers: Map<String, String>): InputStream
}

/** The real transport: one connection per request, redirects followed. */
class UrlConnectionTransport(
    private val userAgent: String = DEFAULT_USER_AGENT,
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 30_000,
) : HttpTransport {

    override fun postForm(
        url: String,
        fields: List<Pair<String, String>>,
        headers: Map<String, String>,
    ): HttpResponse {
        val connection = open(url, "POST", headers)
        val body = fields.joinToString("&") { (name, value) ->
            "${encode(name)}=${encode(value)}"
        }.toByteArray(Charsets.UTF_8)
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
        return read(connection)
    }

    override fun get(url: String, headers: Map<String, String>): HttpResponse =
        read(open(url, "GET", headers))

    override fun openStream(url: String, headers: Map<String, String>): InputStream {
        val connection = open(url, "GET", headers)
        val status = connection.responseCode
        if (status !in 200..299) {
            val detail = runCatching {
                connection.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull().orEmpty()
            connection.disconnect()
            throw ZlibException("download failed (HTTP $status)${if (detail.isBlank()) "" else ": $detail"}")
        }
        return connection.inputStream
    }

    private fun open(url: String, method: String, headers: Map<String, String>): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", userAgent)
        for ((name, value) in headers) connection.setRequestProperty(name, value)
        return connection
    }

    private fun read(connection: HttpURLConnection): HttpResponse = try {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.use { it.readBytes() } ?: ByteArray(0)
        HttpResponse(status, body)
    } finally {
        connection.disconnect()
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val DEFAULT_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}

/**
 * A Z-Library client for the small JSON API the mirrors expose.
 *
 * Mirrors get blocked and retired, so every request walks the candidate list:
 * the configured domain first, then the known fallbacks. A mirror that answers
 * with something that is not JSON is treated as dead, not as a rejection.
 */
class ZlibClient(
    domain: String,
    private val email: String,
    private val password: String,
    private val transport: HttpTransport = UrlConnectionTransport(),
) {
    var domain: String = normalizeDomain(domain)
        private set

    private val cookies = linkedMapOf<String, String>()
    private var loggedIn = false

    fun isLoggedIn(): Boolean = loggedIn

    /** Restore a session saved from a previous launch, with no network round trip. */
    fun setSession(userId: String, userKey: String) {
        clearSession()
        if (userId.isNotBlank() && userKey.isNotBlank()) {
            cookies["remix_userid"] = userId
            cookies["remix_userkey"] = userKey
            loggedIn = true
        }
    }

    fun clearSession() {
        cookies.remove("remix_userid")
        cookies.remove("remix_userkey")
        loggedIn = false
    }

    /** The cookie pair worth persisting so the next launch can skip signing in. */
    fun session(): Pair<String, String>? {
        val id = cookies["remix_userid"].orEmpty()
        val key = cookies["remix_userkey"].orEmpty()
        return if (id.isNotEmpty() && key.isNotEmpty()) id to key else null
    }

    fun login() {
        if (email.isBlank() || password.isBlank()) {
            throw ZlibException("login failed: missing email or password")
        }
        var lastError: Exception? = null
        for (candidate in loginCandidates(domain)) {
            val response = try {
                transport.postForm(
                    "$candidate$LOGIN_PATH",
                    listOf("email" to email, "password" to password),
                    mapOf("Accept" to "application/json", "source" to "android"),
                )
            } catch (error: Exception) {
                lastError = error
                continue
            }

            val payload = parseObject(response.text)
            if (payload == null) {
                lastError = ZlibException("login failed: $candidate did not answer with JSON")
                continue
            }
            val success = payload.int("success") ?: 0
            if (success != 1) {
                // The server answered and rejected the credentials; trying other
                // mirrors would only repeat the same rejection.
                throw ZlibException("login failed: ${payload.string("error").ifBlank { "login rejected" }}")
            }
            val user = payload["user"] as? JsonObject
            val key = user?.string("remix_userkey").orEmpty()
                .ifEmpty { user?.string("legacy_remix_key").orEmpty() }
            val userId = user?.let { valueToString(it["id"]) }.orEmpty()
            if (userId.isEmpty() || key.isEmpty()) throw ZlibException("login failed: no credentials")

            domain = candidate
            clearSession()
            cookies["remix_userid"] = userId
            cookies["remix_userkey"] = key
            loggedIn = true
            return
        }
        throw ZlibException("login failed: ${lastError?.message ?: "could not reach any Z-Library mirror"}")
    }

    fun search(query: String, options: SearchOptions = SearchOptions()): SearchResult {
        if (!loggedIn) throw ZlibException("not logged in")
        val page = if (options.page <= 0) 1 else options.page
        val count = options.count.coerceIn(1, 50)

        val fields = mutableListOf(
            "message" to query,
            "page" to page.toString(),
            "limit" to count.toString(),
        )
        if (options.exact) fields += "e" to "1"
        for (extension in options.extensions) fields += "extensions[]" to extension.lowercase()
        for (language in options.languages) fields += "languages[]" to language.lowercase()

        var lastError: Exception? = null
        for (candidate in loginCandidates(domain)) {
            val response = try {
                transport.postForm(
                    "$candidate$SEARCH_PATH",
                    fields,
                    headers(acceptJson = true),
                )
            } catch (error: Exception) {
                lastError = error
                continue
            }

            // Some mirrors answer with an empty body or an HTML challenge page;
            // treat anything that is not JSON as a dead mirror and move on.
            val payload = parseObject(response.text)
            if (payload == null) {
                lastError = ZlibException("$candidate did not answer with JSON")
                continue
            }
            val success = payload.int("success") ?: 0
            if (success != 1) {
                throw ZlibException("search failed: ${payload.string("error").ifBlank { "search rejected" }}")
            }

            val books = (payload["books"] as? JsonArray).orEmpty().mapNotNull { element ->
                (element as? JsonObject)?.let { mapBook(it, candidate, options) }
            }
            val pagination = payload["pagination"] as? JsonObject
            val current = pagination?.int("current") ?: 0
            val totalPages = pagination?.int("total_pages") ?: 0

            // Remember the mirror that answered so downloads reuse it.
            domain = candidate
            return SearchResult(books, if (current == 0) page else current, totalPages)
        }
        throw ZlibException("search failed: ${lastError?.message ?: "could not reach any Z-Library mirror"}")
    }

    fun openDownload(url: String): InputStream = transport.openStream(url, headers(acceptJson = false))

    /**
     * A book's cover art, which mirrors serve next to the search results.
     *
     * Covers live on the same host as the results and are often behind the same
     * session cookies, so the request goes through this client rather than a bare
     * image loader. A mirror that cannot be reached is skipped, and anything that
     * is not an image is refused so an HTML error page never becomes a cover.
     */
    fun coverImage(url: String): ByteArray? {
        if (url.isBlank()) return null
        for (candidate in coverCandidates(url)) {
            val response = try {
                transport.get(candidate, headers(acceptJson = false))
            } catch (_: Exception) {
                continue
            }
            if (response.status in 200..299 && isImage(response.body)) return response.body
        }
        return null
    }

    /** Cover URLs arrive absolute or as a path on the mirror that answered. */
    private fun coverCandidates(url: String): List<String> {
        val absolute = if (url.startsWith("http://") || url.startsWith("https://")) {
            url
        } else {
            val base = loginCandidates(domain).firstOrNull() ?: return emptyList()
            base + (if (url.startsWith("/")) url else "/$url")
        }
        return candidateUrls(absolute)
    }

    private fun isImage(bytes: ByteArray): Boolean =
        bytes.size > 64 && (
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) ||
                (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()) ||
                (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte()) ||
                (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte())
            )

    /**
     * The URL that actually serves the bytes.
     *
     * A mirror's `/file` endpoint normally answers with JSON pointing at a CDN,
     * but some mirrors stream the book itself. Both shapes are handled; a mirror
     * that cannot be reached is skipped in favour of the next one.
     */
    fun resolveDownloadUrl(book: SearchBook): String {
        if (!loggedIn) throw ZlibException("not logged in")
        if (book.downloadUrl.isBlank()) throw ZlibException("download failed: missing url")

        var lastError: Exception? = null
        for (candidate in candidateUrls(book.downloadUrl)) {
            val response = try {
                transport.get(candidate, headers(acceptJson = true))
            } catch (error: Exception) {
                lastError = error
                continue
            }
            if (response.status !in 200..299) {
                lastError = ZlibException("download failed (HTTP ${response.status})")
                continue
            }
            val text = response.text
            if (!looksLikeJson(text)) return candidate

            val payload = parseObject(text)
            if (payload == null) {
                lastError = ZlibException("the mirror did not answer with JSON")
                continue
            }
            val link = downloadLink(payload)
            if (link.isNullOrBlank()) {
                lastError = ZlibException("the mirror's answer held no download link")
                continue
            }
            return absolutize(link, candidate)
        }
        throw ZlibException(lastError?.message ?: "download failed: no reachable mirror")
    }

    /**
     * Download a book: resolve the real file URL, stream it to `target`, and
     * check as it arrives that the bytes are the container they claim to be.
     */
    fun downloadBook(book: SearchBook, target: OutputStream, onProgress: (Long) -> Unit = {}): Long {
        onProgress(0)
        val url = resolveDownloadUrl(book)
        val head = HeadCapture(target)
        val copied = download(url, head, onProgress)
        if (copied <= 0L) throw ZlibException("download failed: the mirror sent an empty file")
        signatureProblem(head.prefix(), book.extension)?.let { throw ZlibException(it) }
        return copied
    }

    /** Copy a book's body from an already resolved URL to `target`. */
    fun download(url: String, target: OutputStream, onProgress: (Long) -> Unit = {}): Long {
        val source = openDownload(url)
        var copied = 0L
        source.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                target.write(buffer, 0, read)
                copied += read
                onProgress(copied)
            }
        }
        return copied
    }

    /** The first kilobyte of a download, kept so its signature can be checked. */
    private class HeadCapture(private val target: OutputStream) : OutputStream() {
        private val head = java.io.ByteArrayOutputStream()

        fun prefix(): ByteArray = head.toByteArray()

        override fun write(byte: Int) {
            if (head.size() < 1024) head.write(byte)
            target.write(byte)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (head.size() < 1024) {
                val take = minOf(length, 1024 - head.size())
                head.write(bytes, offset, take)
            }
            target.write(bytes, offset, length)
        }

        override fun flush() = target.flush()

        override fun close() {
            target.flush()
        }
    }

    /**
     * Why a downloaded file cannot be the format it claims, or null when it can.
     * An error page saved as `title.epub` is the failure this catches.
     */
    fun signatureProblem(prefix: ByteArray, extension: String): String? {
        if (prefix.isEmpty()) return "download failed: the mirror sent an empty file"
        val head = prefix.toString(Charsets.ISO_8859_1)
        if (head.startsWith("<!DOCTYPE") || head.startsWith("<html") || head.trimStart().startsWith("{")) {
            return "the mirror sent an error page instead of the book (HTTP error, or the session expired)"
        }
        return when (extension.trim().lowercase()) {
            "epub" -> if (prefix.size >= 2 && prefix[0] == 'P'.code.toByte() && prefix[1] == 'K'.code.toByte()) {
                null
            } else {
                "downloaded file is not a valid EPUB (missing ZIP signature)"
            }
            "pdf" -> if (head.startsWith("%PDF")) null else "downloaded file is not a valid PDF"
            "mobi", "azw3", "prc", "azw" -> if (prefix.size >= 68 &&
                prefix.copyOfRange(60, 68).toString(Charsets.ISO_8859_1) == "BOOKMOBI"
            ) {
                null
            } else {
                "downloaded file is not a valid Kindle book"
            }
            else -> null
        }
    }

    /** The book's URL, then the same path on each other mirror worth trying. */
    private fun candidateUrls(url: String): List<String> {
        val candidates = mutableListOf(url)
        val absolute = runCatching { java.net.URI(url) }.getOrNull() ?: return candidates
        if (!absolute.isAbsolute) return candidates
        val path = (absolute.rawPath ?: "") + (absolute.rawQuery?.let { "?$it" } ?: "")
        for (mirror in loginCandidates(domain)) {
            if (mirror == "${absolute.scheme}://${absolute.host}") continue
            val candidate = "$mirror$path"
            if (candidate !in candidates) candidates += candidate
        }
        return candidates
    }

    private fun looksLikeJson(text: String): Boolean {
        val trimmed = text.trimStart()
        return trimmed.startsWith("{") || trimmed.startsWith("[")
    }

    /** The file URL inside a mirror's answer; the shapes differ between mirrors. */
    private fun downloadLink(payload: JsonObject): String? {
        val file = payload["file"] as? JsonObject
        val nested = (file?.get("downloadLink") as? JsonPrimitive)?.contentOrNull
        if (!nested.isNullOrBlank()) return nested
        val top = (payload["downloadLink"] as? JsonPrimitive)?.contentOrNull
        if (!top.isNullOrBlank()) return top
        val dl = (payload["dl"] as? JsonPrimitive)?.contentOrNull
        return dl?.takeIf { it.isNotBlank() }
    }

    private fun absolutize(link: String, mirror: String): String {
        if (link.startsWith("http://") || link.startsWith("https://")) return link
        val base = runCatching { java.net.URI(mirror) }.getOrNull() ?: return link
        val origin = "${base.scheme}://${base.authority}"
        return if (link.startsWith("/")) "$origin$link" else "$origin/$link"
    }

    private fun headers(acceptJson: Boolean): Map<String, String> {
        val result = mutableMapOf("User-Agent" to UrlConnectionTransport.DEFAULT_USER_AGENT)
        if (acceptJson) result["Accept"] = "application/json"
        if (cookies.isNotEmpty()) {
            result["Cookie"] = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
        return result
    }

    private fun mapBook(item: JsonObject, mirror: String, options: SearchOptions): SearchBook? {
        val title = item.string("title")
        if (title.isBlank()) return null
        val id = valueToString(item["id"])
        val hash = item.string("hash")
        val downloadUrl = if (id.isNotEmpty() && hash.isNotEmpty()) {
            "$mirror/eapi/book/$id/$hash/file"
        } else {
            item.string("dl")
        }
        val extension = item.string("extension").ifEmpty {
            item.string("filesize_string").substringAfterLast('.', "")
        }
        val size = item.string("filesize_string").ifEmpty { valueToString(item["filesize"]) }
        return SearchBook(
            id = id,
            hash = hash,
            title = title,
            author = item.string("author").ifBlank { "Unknown" },
            year = valueToString(item["year"]),
            language = item.string("language"),
            cover = item.string("cover"),
            extension = extension,
            size = size,
            downloadUrl = downloadUrl,
        )
    }

    companion object {
        const val LOGIN_PATH: String = "/eapi/user/login"
        const val SEARCH_PATH: String = "/eapi/book/search"

        /** Public mirrors tried, in order, when the configured domain fails. */
        val FALLBACK_DOMAINS: List<String> = listOf(
            "https://z-library.sk",
            "https://z-library.ec",
            "https://1lib.sk",
        )

        private val json = Json { ignoreUnknownKeys = true }

        fun normalizeDomain(domain: String): String {
            var value = domain.trim().trimEnd('/')
            if (value.isEmpty()) return ""
            if (!value.startsWith("http://") && !value.startsWith("https://")) value = "https://$value"
            return value
        }

        fun loginCandidates(configured: String): List<String> {
            val candidates = mutableListOf<String>()
            val first = normalizeDomain(configured)
            if (first.isNotEmpty()) candidates += first
            for (fallback in FALLBACK_DOMAINS) {
                val domain = normalizeDomain(fallback)
                if (domain !in candidates) candidates += domain
            }
            return candidates
        }

        fun parseObject(body: String): JsonObject? {
            if (body.isBlank()) return null
            val trimmed = body.trimStart()
            if (!trimmed.startsWith("{")) return null
            return runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
        }

        fun valueToString(element: JsonElement?): String = when (element) {
            null -> ""
            is JsonPrimitive -> element.content
            else -> element.toString()
        }

        fun JsonObject.string(name: String): String = valueToString(this[name])

        fun JsonObject.int(name: String): Int? =
            (this[name] as? JsonPrimitive)?.intOrNull
    }
}
