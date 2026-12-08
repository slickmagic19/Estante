package dev.estante.app.ui

import dev.estante.core.book.BookEntry
import dev.estante.core.library.Library
import dev.estante.core.text.Paragraph
import dev.estante.core.text.ParagraphStyle

/** Books and pages shared by the UI tests. */
object SampleData {

    fun book(
        id: String,
        title: String,
        author: String = "Someone",
        progress: Float = 0f,
        favorite: Boolean = false,
        format: String = "EPUB",
        lastReadAt: Long? = null,
    ) = BookEntry(
        id = id,
        title = title,
        author = author,
        format = format,
        filePath = "/books/$id.epub",
        progress = progress,
        favorite = favorite,
        pageCount = 100,
        currentPage = (progress * 100).toInt(),
        lastReadAt = lastReadAt,
    )

    fun library(): Library = Library(
        listOf(
            book("1", "Piranesi", author = "Susanna Clarke", progress = 0.42f, lastReadAt = 3000L),
            book("2", "Dune", author = "Frank Herbert", favorite = true),
            book("3", "Beloved", author = "Toni Morrison", progress = 1f, lastReadAt = 1000L),
            book("4", "Solaris", author = "Stanisław Lem"),
        ),
    )

    /** A chapter with enough prose to look like a real page. */
    fun readerPage() = ReaderPage(
        bookTitle = "Piranesi",
        author = "Susanna Clarke",
        format = "EPUB",
        chapterTitles = listOf(
            "The Hall",
            "The Statues",
            "The Flood",
            "The Prophet",
            "The Other",
        ),
        index = 1,
        chapterTitle = "The Statues",
        paragraphs = listOf(
            Paragraph(
                "The statues were the first thing I understood about the House, and the last thing " +
                    "I understood about myself. There are nine of them in the Hall alone, and each one " +
                    "holds an object that I have spent years naming.",
            ),
            Paragraph("I came back to the Hall at noon, as I always do."),
            Paragraph(
                "“Beware the tide,” the Other said, and then he was gone again, leaving " +
                    "only the smell of the sea and a question I could not answer.",
                ParagraphStyle.Quote,
            ),
            Paragraph(
                "   THE HALL\n   nine statues, nine objects\n   the tide at the sixth hour",
                ParagraphStyle.Verbatim,
            ),
            Paragraph(
                "I wrote it all down, because a thing that is written is a thing that happened.",
            ),
        ),
        images = emptyList(),
        pageImage = null,
        percent = 40,
    )

    fun page(
        index: Int = 1,
        chapters: List<String> = listOf("One", "Two", "Three"),
        paragraphs: List<Paragraph> = listOf(
            Paragraph("The letter arrived on a Tuesday."),
            Paragraph("Never again.", ParagraphStyle.Quote),
        ),
        pageImage: ByteArray? = null,
    ) = ReaderPage(
        bookTitle = "Piranesi",
        author = "Susanna Clarke",
        format = "EPUB",
        chapterTitles = chapters,
        index = index,
        chapterTitle = chapters.getOrElse(index) { "" },
        paragraphs = paragraphs,
        images = emptyList(),
        pageImage = pageImage,
        percent = if (chapters.isEmpty()) 0 else ((index + 1) * 100) / chapters.size,
    )
}
