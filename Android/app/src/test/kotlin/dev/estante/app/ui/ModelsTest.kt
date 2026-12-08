package dev.estante.app.ui

import dev.estante.core.book.BookEntry
import dev.estante.core.reader.ReaderSession
import dev.estante.core.text.Chapter
import dev.estante.core.text.EpubBook
import dev.estante.core.text.Paragraph
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelsTest {

    @Test
    fun `download progress is a percentage of the known size`() {
        val task = DownloadTask(id = "1", title = "A", format = "EPUB", bytes = 50, alreadyKnown = 200)
        assertEquals(25, task.percent)
        assertEquals(100, task.copy(phase = DownloadPhase.Done).percent)
        assertEquals(0, task.copy(alreadyKnown = 0).percent)
        assertEquals(100, task.copy(bytes = 500).percent)
    }

    @Test
    fun `a task is active until it is finished or has failed`() {
        assertTrue(DownloadTask("1", "A", "EPUB", DownloadPhase.Queued).active)
        assertTrue(DownloadTask("1", "A", "EPUB", DownloadPhase.Downloading).active)
        assertTrue(DownloadTask("1", "A", "EPUB", DownloadPhase.Importing).active)
        assertFalse(DownloadTask("1", "A", "EPUB", DownloadPhase.Done).active)
        assertFalse(DownloadTask("1", "A", "EPUB", DownloadPhase.Failed).active)
    }

    @Test
    fun `the summary skips empty groups`() {
        assertEquals("", downloadSummary(emptyList()))
        assertEquals(
            "2 downloading",
            downloadSummary(
                listOf(
                    DownloadTask("1", "A", "EPUB", DownloadPhase.Downloading),
                    DownloadTask("2", "B", "EPUB", DownloadPhase.Queued),
                ),
            ),
        )
        assertEquals(
            "1 added",
            downloadSummary(listOf(DownloadTask("1", "A", "EPUB", DownloadPhase.Done))),
        )
    }

    @Test
    fun `a reader page mirrors the open session`() {
        val book = EpubBook(
            title = "Piranesi",
            author = "Susanna Clarke",
            chapters = listOf(
                Chapter.text("The Hall", listOf(Paragraph("First body."))),
                Chapter.text("", listOf(Paragraph("Second body."))),
            ),
        )
        val session = ReaderSession.fromBook("id", book, 1)
        val page = ReaderPage.of(session)

        assertEquals("Piranesi", page.bookTitle)
        assertEquals("Susanna Clarke", page.author)
        assertEquals(listOf("The Hall", "Chapter 2"), page.chapterTitles)
        assertEquals(1, page.index)
        assertEquals("", page.chapterTitle)
        assertEquals(listOf("Second body."), page.paragraphs.map { it.text })
        assertEquals(100, page.percent)
        assertTrue(page.canGoPrev)
        assertFalse(page.canGoNext)
        assertEquals(2, page.total)
    }

    @Test
    fun `book ids are unique`() {
        val a = BookEntry(title = "A", format = "EPUB", filePath = "a")
        val b = BookEntry(title = "B", format = "EPUB", filePath = "b")
        assertTrue(a.id != b.id)
    }
}
