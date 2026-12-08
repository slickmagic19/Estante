package dev.estante.app.ui

import dev.estante.core.zlib.SearchBook

/** What the "Get books" screen needs to know. */
data class SearchUiState(
    val query: String = "",
    val results: List<SearchBook> = emptyList(),
    val busy: Boolean = false,
    val status: String = "",
    val searched: Boolean = false,
    val signedIn: Boolean = false,
    val email: String = "",
    val domain: String = "",
    val page: Int = 1,
    val totalPages: Int = 0,
    /** File type filter: "" for any format, else an extension. */
    val ext: String = "",
    /** Language filter sent as `languages[]`; English by default. */
    val language: String = DEFAULT_SEARCH_LANGUAGE,
)

enum class DownloadPhase(val label: String) {
    Queued("Waiting"),
    Downloading("Downloading"),
    Importing("Adding to library"),
    Done("In your library"),
    Failed("Failed"),
}

/** One book being fetched from a mirror. */
data class DownloadTask(
    val id: String,
    val title: String,
    val format: String,
    val phase: DownloadPhase = DownloadPhase.Queued,
    val bytes: Long = 0,
    val alreadyKnown: Long = 0,
    val bookId: String? = null,
    val error: String? = null,
    /** What to ask for again when the download fails. */
    val book: SearchBook? = null,
) {
    val percent: Int
        get() = if (phase == DownloadPhase.Done) 100 else {
            if (alreadyKnown <= 0L) 0 else ((bytes * 100) / alreadyKnown).toInt().coerceIn(0, 100)
        }

    val active: Boolean
        get() = phase == DownloadPhase.Queued || phase == DownloadPhase.Downloading ||
            phase == DownloadPhase.Importing
}

/** A transient notification, optionally carrying the book it can restore. */
/** What the Settings page knows about updates. */
data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.Idle,
    val version: String = "",
    val notes: String = "",
    val pageUrl: String = "",
    val error: String = "",
)

enum class UpdatePhase { Idle, Checking, UpToDate, Available, Downloading, Ready, Failed }

data class Toast(
    val id: Long = System.nanoTime(),
    val message: String,
    val undoBookId: String? = null,
)

fun downloadSummary(tasks: List<DownloadTask>): String {
    if (tasks.isEmpty()) return ""
    val active = tasks.count { it.active }
    val failed = tasks.count { it.phase == DownloadPhase.Failed }
    val done = tasks.count { it.phase == DownloadPhase.Done }
    val parts = mutableListOf<String>()
    if (active > 0) parts += "$active downloading"
    if (done > 0) parts += "$done added"
    if (failed > 0) parts += "$failed failed"
    return parts.joinToString(" · ")
}
