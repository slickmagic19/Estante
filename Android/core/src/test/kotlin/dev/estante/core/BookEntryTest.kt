package dev.estante.core

import dev.estante.core.book.BookEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BookEntryTest {

    private fun book() = BookEntry(title = "T", author = "A", format = "EPUB", filePath = "x.epub")

    @Test
    fun `progress is clamped into the readable range`() {
        val high = book().withProgress(1.8f, 100)
        assertEquals(1f, high.progress)
        assertEquals(99, high.currentPage)

        val low = book().withProgress(-0.5f, 100)
        assertEquals(0f, low.progress)
        assertEquals(0, low.currentPage)
    }

    @Test
    fun `percent rounds to whole numbers`() {
        assertEquals(33, book().copy(progress = 0.333f).progressPercent())
        assertEquals(100, book().copy(progress = 1f).progressPercent())
    }

    @Test
    fun `a book with no pages keeps page zero`() {
        val empty = book().withProgress(0.5f, 0)
        assertEquals(0, empty.currentPage)
        assertEquals(0, empty.pageCount)
    }

    @Test
    fun `finished and in-progress states respect the threshold`() {
        assertFalse(book().copy(progress = 0.5f).isFinished)
        assertTrue(book().copy(progress = 0.5f).isInProgress)
        assertTrue(book().copy(progress = 1f).isFinished)
        assertFalse(book().copy(progress = 1f).isInProgress)
        assertFalse(book().copy(progress = 0f).isFinished)
        assertFalse(book().copy(progress = 0f).isInProgress)
    }

    @Test
    fun `the card action follows progress`() {
        assertEquals("Read", book().readLabel)
        assertEquals("Continue", book().copy(progress = 0.4f).readLabel)
        assertEquals("Read again", book().copy(progress = 1f).readLabel)
    }

    @Test
    fun `activity falls back to the import date`() {
        val added = book().copy(addedAt = 1000L)
        assertEquals(1000L, added.activityAt)
        assertEquals(2000L, added.copy(lastReadAt = 2000L).activityAt)
    }
}
