package dev.estante.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookImporterTest {

    private lateinit var storage: AppStorage
    private lateinit var importer: BookImporter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        storage = AppStorage(context)
        storage.ensureDirectories()
        // Start each test from an empty shelf directory.
        storage.booksDir.listFiles()?.forEach { it.delete() }
        storage.coversDir.listFiles()?.forEach { it.delete() }
        importer = BookImporter(storage)
    }

    @Test
    fun `an epub is stored with the metadata and cover from the file`() {
        val entry = importer.importStream(ByteArrayInputStream(epubBytes()), "night.epub")

        assertEquals("A Night Book", entry.title)
        assertEquals("Ada Lovelace", entry.author)
        assertEquals("EPUB", entry.format)
        assertEquals(2, entry.pageCount)
        assertTrue(File(entry.filePath).isFile)
        assertTrue(entry.filePath.endsWith(".epub"))
        assertTrue(File(entry.coverPath!!).isFile)
    }

    @Test
    fun `a pdf served with an epub name is stored as a pdf`() {
        val entry = importer.importStream(ByteArrayInputStream(pdfBytes()), "mislabelled.epub")
        assertEquals("PDF", entry.format)
        assertTrue(entry.filePath.endsWith(".pdf"))
        assertEquals("mislabelled", entry.title)
    }

    @Test
    fun `a plain text file keeps its name as the title`() {
        val entry = importer.importStream(
            ByteArrayInputStream("Just some words.\n\nAnother paragraph.".toByteArray()),
            "notes.txt",
        )
        assertEquals("TXT", entry.format)
        assertEquals("notes", entry.title)
        assertEquals("Unknown", entry.author)
    }

    @Test
    fun `search metadata wins over the file name`() {
        val entry = importer.importStream(
            ByteArrayInputStream(pdfBytes()),
            "download.tmp",
            ImportHints(title = "Piranesi", author = "Susanna Clarke", format = "PDF"),
        )
        assertEquals("Piranesi", entry.title)
        assertEquals("Susanna Clarke", entry.author)
        assertEquals("PDF", entry.format)
    }

    @Test
    fun `each import gets its own file`() {
        val first = importer.importStream(ByteArrayInputStream(pdfBytes()), "one.pdf")
        val second = importer.importStream(ByteArrayInputStream(pdfBytes()), "one.pdf")
        assertTrue(first.filePath != second.filePath)
        assertTrue(storage.booksSizeBytes() > 0)
    }

    @Test
    fun `deleting a book removes its file and cover`() {
        val entry = importer.importStream(ByteArrayInputStream(epubBytes()), "night.epub")
        importer.deleteBookFiles(entry)
        assertTrue(!File(entry.filePath).exists())
        assertTrue(!File(entry.coverPath!!).exists())
    }

    // ---- Fixtures ----

    private fun epubBytes(): ByteArray = TestBooks.epubBytes()

    private fun pdfBytes(): ByteArray = TestBooks.pdfBytes()
}
