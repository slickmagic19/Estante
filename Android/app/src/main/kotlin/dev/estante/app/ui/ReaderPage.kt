package dev.estante.app.ui

import dev.estante.core.reader.ReaderSession
import dev.estante.core.text.ChapterImage
import dev.estante.core.text.Paragraph

/**
 * An immutable snapshot of the open book for one chapter.
 *
 * The reader renders from this rather than from the live session, so the same
 * state is easy to test and cannot change halfway through a frame.
 */
data class ReaderPage(
    val bookTitle: String,
    val author: String,
    val format: String,
    val chapterTitles: List<String>,
    val index: Int,
    val chapterTitle: String,
    val paragraphs: List<Paragraph>,
    val images: List<ChapterImage>,
    val pageImage: ByteArray?,
    val percent: Int,
    /** Where in the chapter the reader last sat, as a fraction of its height. */
    val chapterOffset: Float = 0f,
) {
    val total: Int get() = chapterTitles.size

    val canGoPrev: Boolean get() = index > 0

    val canGoNext: Boolean get() = index + 1 < total

    val isEmpty: Boolean get() = total == 0

    companion object {
        fun of(session: ReaderSession): ReaderPage {
            val chapter = session.current()
            return ReaderPage(
                bookTitle = session.book.title,
                author = session.book.author,
                format = session.format.label,
                chapterTitles = session.toc(),
                index = session.chapter,
                chapterTitle = chapter?.title.orEmpty(),
                paragraphs = chapter?.paragraphs.orEmpty(),
                images = chapter?.images.orEmpty(),
                pageImage = chapter?.image?.bytes,
                percent = session.progressPercent(),
                chapterOffset = session.chapterOffset,
            )
        }
    }
}
