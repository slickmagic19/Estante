package dev.estante.core.book

import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.math.roundToInt

/** A book counts as finished at roughly 100%, allowing for rounding. */
const val FINISHED_THRESHOLD: Float = 0.999f

/** A single book stored in the user's library. */
@Serializable
data class BookEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val author: String = "Unknown",
    val format: String,
    val filePath: String,
    val coverPath: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long? = null,
    /** Reading progress in the range 0.0..=1.0. */
    val progress: Float = 0f,
    val favorite: Boolean = false,
    val tags: List<String> = emptyList(),
    val pageCount: Int = 0,
    val currentPage: Int = 0,
    /**
     * How far into [currentPage] the reader had scrolled, as a fraction of the
     * chapter's scrollable height. Reopening the book lands on this spot rather
     * than at the chapter's first line.
     */
    val chapterOffset: Float = 0f,
) {
    /** Clamp progress into 0.0..=1.0 and keep `currentPage` consistent. */
    fun withProgress(progress: Float, pageCount: Int): BookEntry {
        val clamped = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)
        val page = if (pageCount > 0) {
            (clamped * pageCount).roundToInt().coerceAtMost(pageCount - 1)
        } else {
            0
        }
        return copy(progress = clamped, pageCount = pageCount, currentPage = page)
    }

    fun progressPercent(): Int = (progress.coerceIn(0f, 1f) * 100f).roundToInt()

    val isFinished: Boolean get() = progress >= FINISHED_THRESHOLD

    val isInProgress: Boolean get() = progress > 0f && progress < FINISHED_THRESHOLD

    /** The resume timestamp used for sorting, falling back to when it was added. */
    val activityAt: Long get() = lastReadAt ?: addedAt

    /** The label on the card's full-width action. */
    val readLabel: String
        get() = when {
            isFinished -> "Read again"
            progress > 0f -> "Continue"
            else -> "Read"
        }
}
