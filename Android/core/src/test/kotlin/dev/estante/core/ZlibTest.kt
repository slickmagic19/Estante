package dev.estante.core

import dev.estante.core.zlib.HttpResponse
import dev.estante.core.zlib.HttpTransport
import dev.estante.core.zlib.SearchBook
import dev.estante.core.zlib.SearchOptions
import dev.estante.core.zlib.ZlibClient
import dev.estante.core.zlib.ZlibException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZlibTest {

    private class FakeTransport(
        private val handler: (url: String, body: String, headers: Map<String, String>) -> HttpResponse,
    ) : HttpTransport {
        val posts = mutableListOf<Pair<String, Map<String, String>>>()
        var lastFields: List<Pair<String, String>> = emptyList()
        var downloadBody: ByteArray = ByteArray(0)

        override fun postForm(url: String, fields: List<Pair<String, String>>, headers: Map<String, String>): HttpResponse {
            posts += url to headers
            lastFields = fields
            return handler(url, fields.joinToString("&") { "${it.first}=${it.second}" }, headers)
        }

        override fun get(url: String, headers: Map<String, String>): HttpResponse = handler(url, "", headers)

        var streams: MutableMap<String, ByteArray> = mutableMapOf()
        val streamed: MutableList<String> = mutableListOf()

        override fun openStream(url: String, headers: Map<String, String>): InputStream {
            streamed += url
            return ByteArrayInputStream(streams[url] ?: downloadBody)
        }
    }

    private val loginOk = """{"success":1,"user":{"id":42,"remix_userkey":"userkey"}}"""

    private fun searchPayload(title: String = "Piranesi") = """
        {"success":1,"books":[{"id":"123","hash":"abc","title":"$title","author":"Susanna Clarke",
        "year":"2020","language":"english","cover":"https://x/c.jpg","extension":"epub",
        "filesize_string":"2 MB","filesize":2097152}],
        "pagination":{"current":1,"total_pages":3}}
    """.trimIndent()

    @Test
    fun `a successful login stores the session cookies`() {
        val transport = FakeTransport { _, _, _ -> HttpResponse(200, loginOk.toByteArray()) }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        client.login()

        assertTrue(client.isLoggedIn())
        assertEquals("42" to "userkey", client.session())
    }

    @Test
    fun `rejected credentials surface the server message`() {
        val transport = FakeTransport { _, _, _ ->
            HttpResponse(200, """{"success":0,"error":"invalid credentials"}""".toByteArray())
        }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "wrong", transport)
        val error = assertFailsWith<ZlibException> { client.login() }
        assertTrue(error.message!!.contains("invalid credentials"))
        assertFalse(client.isLoggedIn())
    }

    @Test
    fun `empty bodies are treated as dead mirrors and the next one is tried`() {
        val transport = FakeTransport { url, _, _ ->
            if (url.contains("z-library.sk")) {
                HttpResponse(200, ByteArray(0))
            } else {
                HttpResponse(200, loginOk.toByteArray())
            }
        }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        client.login()
        assertTrue(client.isLoggedIn())
        assertTrue(client.domain.contains("z-library.ec"), "adopted ${client.domain}")
    }

    @Test
    fun `an html challenge page is not mistaken for json`() {
        val transport = FakeTransport { _, _, _ -> HttpResponse(403, "<html>challenge</html>".toByteArray()) }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        val error = assertFailsWith<ZlibException> { client.login() }
        assertTrue(error.message!!.startsWith("login failed"))
    }

    @Test
    fun `search parses books and builds a download url on the mirror that answered`() {
        val transport = FakeTransport { _, _, _ -> HttpResponse(200, searchPayload().toByteArray()) }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        client.setSession("42", "userkey")

        val result = client.search("piranesi", SearchOptions(extensions = listOf("EPUB"), languages = listOf("English")))
        assertEquals(1, result.books.size)
        val book = result.books.single()
        assertEquals("Piranesi", book.title)
        assertEquals("Susanna Clarke", book.author)
        assertEquals("epub", book.extension)
        assertEquals("2 MB", book.size)
        assertEquals("https://z-library.sk/eapi/book/123/abc/file", book.downloadUrl)
        assertEquals(1, result.page)
        assertEquals(3, result.totalPages)

        // The search request carries the query, the page and the filters.
        assertTrue(transport.lastFields.contains("message" to "piranesi"))
        assertTrue(transport.lastFields.contains("extensions[]" to "epub"))
        assertTrue(transport.lastFields.contains("languages[]" to "english"))
        // And the saved session goes out as cookies.
        val cookie = transport.posts.last().second["Cookie"].orEmpty()
        assertTrue(cookie.contains("remix_userid=42"), cookie)
    }

    @Test
    fun `searching without a session is refused before any request`() {
        val transport = FakeTransport { _, _, _ -> HttpResponse(200, searchPayload().toByteArray()) }
        val client = ZlibClient("https://z-library.sk", "", "", transport)
        assertFailsWith<ZlibException> { client.search("anything") }
        assertTrue(transport.posts.isEmpty())
    }

    @Test
    fun `a rejected search reports its error instead of retrying`() {
        val transport = FakeTransport { _, _, _ ->
            HttpResponse(200, """{"success":0,"error":"too many requests"}""".toByteArray())
        }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        client.setSession("42", "userkey")
        val error = assertFailsWith<ZlibException> { client.search("x") }
        assertTrue(error.message!!.contains("too many requests"))
        assertEquals(1, transport.posts.size)
    }

    @Test
    fun `signing out clears the session`() {
        val transport = FakeTransport { _, _, _ -> HttpResponse(200, loginOk.toByteArray()) }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        client.login()
        client.clearSession()
        assertFalse(client.isLoggedIn())
        assertNull(client.session())
    }

    @Test
    fun `a download streams to the target with progress`() {
        val transport = FakeTransport { _, _, _ -> HttpResponse(200, ByteArray(0)) }.apply {
            downloadBody = ByteArray(200_000) { (it % 251).toByte() }
        }
        val client = ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport)
        val target = ByteArrayOutputStream()
        var lastProgress = 0L

        val copied = client.download("https://z-library.sk/file", target) { lastProgress = it }

        assertEquals(200_000L, copied)
        assertEquals(200_000L, lastProgress)
        assertTrue(target.toByteArray().contentEquals(transport.downloadBody))
    }

    private fun signedInClient(transport: FakeTransport): ZlibClient =
        ZlibClient("https://z-library.sk", "reader@example.com", "secret", transport).also {
            it.setSession("42", "userkey")
        }

    private fun book(extension: String = "epub") = SearchBook(
        id = "123",
        hash = "abc",
        title = "Atomic Habits",
        author = "James Clear",
        extension = extension,
        downloadUrl = "https://z-library.sk/eapi/book/123/abc/file",
    )

    private val epubBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(200) { 7 }

    @Test
    fun `a json answer is followed to the file it points at`() {
        val payload = """{"success":1,"file":{"downloadLink":"https://cdn.example/dl/abc","allowDownload":true}}"""
        val transport = FakeTransport { url, _, _ ->
            if (url.startsWith("https://cdn.example")) {
                HttpResponse(200, epubBytes)
            } else {
                HttpResponse(200, payload.toByteArray())
            }
        }.apply { streams["https://cdn.example/dl/abc"] = epubBytes }
        val client = signedInClient(transport)

        assertEquals("https://cdn.example/dl/abc", client.resolveDownloadUrl(book()))

        val target = ByteArrayOutputStream()
        val copied = client.downloadBook(book(), target)
        assertEquals(204L, copied)
        assertTrue(target.toByteArray().contentEquals(epubBytes))
        assertEquals(listOf("https://cdn.example/dl/abc"), transport.streamed)
    }

    @Test
    fun `a relative download link is resolved against the mirror`() {
        val transport = FakeTransport { _, _, _ ->
            HttpResponse(200, """{"success":1,"downloadLink":"/dl/xyz"}""".toByteArray())
        }
        val client = signedInClient(transport)
        assertEquals("https://z-library.sk/dl/xyz", client.resolveDownloadUrl(book()))
    }

    @Test
    fun `a mirror that streams the file itself is used as is`() {
        val transport = FakeTransport { url, _, _ ->
            if (url.endsWith("/file")) HttpResponse(200, epubBytes) else HttpResponse(500, ByteArray(0))
        }.apply { streams["https://z-library.sk/eapi/book/123/abc/file"] = epubBytes }
        val client = signedInClient(transport)

        assertEquals("https://z-library.sk/eapi/book/123/abc/file", client.resolveDownloadUrl(book()))
        assertEquals(204L, client.downloadBook(book(), ByteArrayOutputStream()))
    }

    @Test
    fun `a session json saved as a book is refused instead of imported`() {
        // The exact shape that reached a shelf once: an API answer named .epub.
        val saved = """{"success":1,"file":{"downloadLink":"https://cdl.ncdn.ec/books/x/redirection?filename=a.epub"}}"""
        val transport = FakeTransport { _, _, _ -> HttpResponse(200, ByteArray(0)) }
            .apply {
                streams["https://cdl.ncdn.ec/books/x/redirection?filename=a.epub"] = saved.toByteArray()
                downloadBody = saved.toByteArray()
            }
        val client = signedInClient(transport)

        val target = ByteArrayOutputStream()
        val failure = assertFailsWith<ZlibException> { client.downloadBook(book(), target) }
        assertTrue(failure.message.orEmpty().contains("error page"), failure.message.orEmpty())
    }

    @Test
    fun `a book that is not the format it claims is refused`() {
        val client = signedInClient(
            FakeTransport { _, _, _ -> HttpResponse(200, ByteArray(0)) }
                .apply { downloadBody = "<!DOCTYPE html><html><body>Sign in</body></html>".toByteArray() },
        )

        val failure = assertFailsWith<ZlibException> { client.downloadBook(book(), ByteArrayOutputStream()) }
        assertTrue(failure.message.orEmpty().isNotBlank())
    }

    @Test
    fun `an empty response is an error, not an empty book`() {
        val client = signedInClient(FakeTransport { _, _, _ -> HttpResponse(200, ByteArray(0)) })
        val failure = assertFailsWith<ZlibException> { client.downloadBook(book(), ByteArrayOutputStream()) }
        assertTrue(failure.message.orEmpty().contains("empty"), failure.message.orEmpty())
    }

    @Test
    fun `signatures are checked per format`() {
        val client = signedInClient(FakeTransport { _, _, _ -> HttpResponse(200, ByteArray(0)) })
        assertNull(client.signatureProblem(epubBytes, "epub"))
        assertNull(client.signatureProblem("%PDF-1.7 rest".toByteArray(), "pdf"))
        val mobi = ByteArray(80) { 0 }.also { bytes ->
            "BOOKMOBI".toByteArray().copyInto(bytes, 60)
        }
        assertNull(client.signatureProblem(mobi, "azw3"))
        assertNull(client.signatureProblem("just text".toByteArray(), "txt"))
        assertTrue(client.signatureProblem("{}".toByteArray(), "epub")!!.contains("error page"))
        assertTrue(client.signatureProblem("not a zip".toByteArray(), "epub")!!.contains("valid EPUB"))
    }

    @Test
    fun `domains are normalised and duplicates are dropped from the candidate list`() {
        assertEquals("https://z-library.sk", ZlibClient.normalizeDomain(" z-library.sk/ "))
        assertEquals("http://mirror.local", ZlibClient.normalizeDomain("http://mirror.local"))

        val candidates = ZlibClient.loginCandidates("https://1lib.sk")
        assertEquals("https://1lib.sk", candidates.first())
        assertEquals(candidates.size, candidates.toSet().size)
        assertTrue(candidates.contains("https://z-library.sk"))
    }

    @Test
    fun `cover art is fetched from the mirror and an error page is refused`() {
        val png = ByteArray(120) { 0x40 }.also { bytes ->
            byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).copyInto(bytes, 0)
        }
        val html = "<html>not a cover</html>".toByteArray()
        val transport = FakeTransport { url, _, _ ->
            when {
                url.endsWith("/img/good.jpg") -> HttpResponse(200, png)
                url.contains("missing") -> HttpResponse(404, html)
                else -> HttpResponse(200, html)
            }
        }
        val client = ZlibClient(domain = "mirror.test", email = "", password = "", transport = transport)

        assertContentEquals(png, client.coverImage("https://mirror.test/img/good.jpg"))
        assertNull(client.coverImage("https://mirror.test/img/missing.jpg"))
        assertNull(client.coverImage("https://mirror.test/img/error.jpg"))
        assertNull(client.coverImage(""))
    }

    @Test
    fun `a relative cover path is fetched from the mirror that answered`() {
        val png = ByteArray(120) { 0x40 }.also { bytes ->
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()).copyInto(bytes, 0)
        }
        val asked = mutableListOf<String>()
        val transport = FakeTransport { url, _, _ ->
            asked += url
            HttpResponse(if (url.contains("/img/books/1.jpg")) 200 else 404, png)
        }
        val client = ZlibClient(domain = "mirror.test", email = "", password = "", transport = transport)

        assertContentEquals(png, client.coverImage("/img/books/1.jpg"))
        assertTrue(asked.any { it.startsWith("https://") && it.endsWith("/img/books/1.jpg") }, asked.toString())
    }
}
