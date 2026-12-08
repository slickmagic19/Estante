package dev.estante.core

import dev.estante.core.text.Markup
import dev.estante.core.text.ParagraphStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkupTest {

    @Test
    fun `block elements become paragraphs and containers are not duplicated`() {
        val html = "<html><body><div><p>One.</p><p>Two.</p></div><section><p>Three.</p></section></body></html>"
        val texts = Markup.paragraphs(html).map { it.text }
        assertEquals(listOf("One.", "Two.", "Three."), texts)
    }

    @Test
    fun `a br keeps the two lines apart`() {
        val paragraphs = Markup.paragraphs("<p>First line.<br/>Second line.</p>")
        assertEquals("First line.\nSecond line.", paragraphs.single().text)
    }

    @Test
    fun `preformatted text keeps every space and blank line`() {
        val paragraphs = Markup.paragraphs("<pre>    Dear Sir,\n\n  Indented.</pre>")
        val verbatim = paragraphs.single()
        assertEquals(ParagraphStyle.Verbatim, verbatim.style)
        assertTrue(verbatim.text.startsWith("    Dear Sir,"))
        assertTrue(verbatim.text.contains("\n\n"))
    }

    @Test
    fun `a blockquote is marked as a quote`() {
        val paragraphs = Markup.paragraphs("<blockquote>A quoted passage.</blockquote>")
        assertEquals(ParagraphStyle.Quote, paragraphs.single().style)
        assertEquals("A quoted passage.", paragraphs.single().text)
    }

    @Test
    fun `entities are decoded`() {
        val paragraphs = Markup.paragraphs("<p>Caf&eacute; &amp; cr&#232;me &#x2014; done</p>")
        assertEquals("Café & crème — done", paragraphs.single().text)
    }

    @Test
    fun `script and style content is not prose`() {
        val html = "<body><style>p { color: red }</style><script>var x = 1;</script><p>Real text.</p></body>"
        assertEquals(listOf("Real text."), Markup.paragraphs(html).map { it.text })
    }

    @Test
    fun `alt text never leaks into the prose`() {
        val html = """<p>Before.</p><p><img src="a.png" alt="A picture"/></p><p>After.</p>"""
        assertEquals(listOf("Before.", "After."), Markup.paragraphs(html).map { it.text })
    }

    @Test
    fun `the heading becomes the title and is removed from the body`() {
        val (heading, paragraphs) = Markup.extractChapter("<h1>Chapter One</h1><p>Body.</p>")
        assertEquals("Chapter One", heading)
        assertEquals(listOf("Body."), paragraphs.map { it.text })
    }

    @Test
    fun `a chapter with no block elements still yields its text`() {
        val (_, paragraphs) = Markup.extractChapter("<body><div>Just a sentence with no paragraph around it.</div></body>")
        assertEquals("Just a sentence with no paragraph around it.", paragraphs.single().text)
    }

    @Test
    fun `images are collected with their alt text`() {
        val images = Markup.images("""<img src="../Images/a.png" alt="Square"/>""")
        assertEquals(listOf(Markup.ImageReference("../Images/a.png", "Square")), images)
    }

    @Test
    fun `repeated lines are kept because refrains repeat on purpose`() {
        val paragraphs = Markup.paragraphs("<p>Never again.</p><p>Never again.</p>")
        assertEquals(2, paragraphs.size)
    }

    @Test
    fun `unclosed tags and stray end tags do not lose text`() {
        val html = "<body><p>One<p>Two</div><p>Three</p></span></body>"
        assertEquals(listOf("One", "Two", "Three"), Markup.paragraphs(html).map { it.text })
    }

    @Test
    fun `cdata is carried as literal text`() {
        val paragraphs = Markup.paragraphs("<pre><![CDATA[  a < b & c  ]]></pre>")
        assertTrue(paragraphs.single().text.contains("a < b & c"))
    }
}
