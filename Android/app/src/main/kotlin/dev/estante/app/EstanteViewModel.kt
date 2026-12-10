package dev.estante.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.documentfile.provider.DocumentFile
import dev.estante.app.data.AppStorage
import dev.estante.app.data.BookImporter
import dev.estante.app.data.CoverStore
import dev.estante.app.data.ImportHints
import dev.estante.app.data.PdfPageRasterizer
import dev.estante.app.data.UpdateInstaller
import dev.estante.app.ui.DEFAULT_SEARCH_LANGUAGE
import dev.estante.app.ui.DownloadPhase
import dev.estante.app.ui.DownloadTask
import dev.estante.app.ui.ReaderPage
import dev.estante.app.ui.SearchGroup
import dev.estante.app.ui.SearchUiState
import dev.estante.app.ui.Toast
import dev.estante.app.ui.UpdatePhase
import dev.estante.app.ui.UpdateUiState
import dev.estante.app.ui.searchOptions
import dev.estante.app.ui.searchRows
import dev.estante.core.book.BookEntry
import dev.estante.core.config.Config
import dev.estante.core.config.JsonConfigStore
import dev.estante.core.config.ReaderSettings
import dev.estante.core.library.JsonLibraryStore
import dev.estante.core.library.Library
import dev.estante.core.reader.ReaderSession
import dev.estante.core.zlib.SearchBook
import dev.estante.core.zlib.SearchOptions
import dev.estante.core.zlib.ZlibClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** How long the library file waits after a scroll before it is written. */
private const val LIBRARY_SAVE_DELAY_MS = 700L

enum class Screen { Library, Search, Downloads, Settings }

/**
 * The single source of truth for the app.
 *
 * Anything that parses a book, touches the network or writes a file runs off the
 * main thread; the UI only ever sees finished state.
 */
class EstanteViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = AppStorage(application).also { it.ensureDirectories() }
    private val configStore = JsonConfigStore(storage.configFile)
    private val libraryStore = JsonLibraryStore(storage.libraryFile)
    private val importer = BookImporter(storage)
    private val rasterizer = PdfPageRasterizer()

    var config by mutableStateOf(configStore.load())
        private set

    var library by mutableStateOf(libraryStore.load())
        private set

    var screen by mutableStateOf(Screen.Library)
        private set

    var page by mutableStateOf<ReaderPage?>(null)
        private set

    var opening by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var update by mutableStateOf(UpdateUiState())
        private set

    /** The version this build reports, shown in Settings next to the check. */
    val appVersion: String get() = updates.currentVersion()

    var toasts by mutableStateOf<List<Toast>>(emptyList())
        private set

    var search by mutableStateOf(SearchUiState(email = config.zlibEmail, domain = config.zlibDomain))
        private set

    var downloads by mutableStateOf<List<DownloadTask>>(emptyList())
        private set

    private var session: ReaderSession? = null
    private val pendingRestore = mutableMapOf<String, BookEntry>()

    private var zlib: ZlibClient = ZlibClient(
        domain = config.zlibDomain,
        email = config.zlibEmail,
        password = config.zlibPassword,
    ).also { client ->
        if (config.hasSavedSession()) client.setSession(config.zlibUserId, config.zlibUserKey)
    }

    private val covers = CoverStore(storage) { url -> zlib.coverImage(url) }
    private val updates = UpdateInstaller(application, storage)
    private var pendingUpdate: dev.estante.core.update.Updates.Release? = null

    val isReading: Boolean get() = page != null

    init {
        val pruned = library.pruneMissing { File(it).isFile }
        if (pruned.books.size != library.books.size) {
            library = pruned
            libraryStore.save(pruned)
        }
        if (config.hasSavedSession() || (config.zlibAutoSignIn && config.zlibPassword.isNotEmpty())) {
            search = search.copy(signedIn = zlib.isLoggedIn(), email = config.zlibEmail)
            if (!zlib.isLoggedIn()) signInSilently()
        }
        backfillCovers()
    }

    /**
     * Books added before a format's artwork was read (or before covers were kept
     * at all) get theirs now, so the shelf always shows real covers when the file
     * has one. Runs once, off the main thread, and only touches entries without.
     */
    private fun backfillCovers() {
        val missing = library.books.filter { it.coverPath.isNullOrBlank() }
        if (missing.isEmpty()) return
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                missing.mapNotNull { entry -> importer.coverFor(entry)?.let { entry.id to it } }
            }
            if (found.isEmpty()) return@launch
            var updated = library
            for ((id, path) in found) updated = updated.withCover(id, path)
            library = updated
            libraryStore.save(updated)
        }
    }

    // ---- Reading ----

    fun openBook(id: String) {
        // Taps that land inside one frame of each other must not stack up: the
        // first open wins and the overlay takes over from there.
        if (opening) return
        val entry = library.get(id) ?: return
        error = null
        opening = true
        viewModelScope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching { ReaderSession.open(entry, rasterizer) }
            }
            opening = false
            opened.fold(
                onSuccess = { opened ->
                    session = opened
                    page = ReaderPage.of(opened)
                    library = library.recordProgress(
                        opened.bookId,
                        opened.chapter,
                        opened.total(),
                        opened.chapterOffset,
                    )
                    persistLibrary()
                    config = config.copy(lastBookId = entry.id)
                    configStore.save(config)
                },
                onFailure = { failure ->
                    val message = failure.message ?: "Could not open “${entry.title}”."
                    error = message
                    pushToast(message)
                },
            )
        }
    }

    fun goToChapter(index: Int) {
        val current = session ?: return
        recordReadingPosition()
        if (!current.goTo(index)) return
        page = ReaderPage.of(current)
        library = library.recordProgress(
            current.bookId,
            current.chapter,
            current.total(),
            current.chapterOffset,
        )
        persistLibrary()
    }

    /**
     * Remember how far into the chapter the reader has scrolled.
     *
     * The library in memory is kept current on every move; the file is written
     * once scrolling settles, so a scroll gesture does not become dozens of
     * disk writes.
     */
    fun reportReadingPosition(fraction: Float) {
        val current = session ?: return
        current.setChapterOffset(fraction)
        if (sessionReadingFraction == fraction) return
        sessionReadingFraction = fraction
        library = library.recordProgress(
            current.bookId,
            current.chapter,
            current.total(),
            current.chapterOffset,
        )
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(LIBRARY_SAVE_DELAY_MS)
            persistLibrary()
        }
    }

    private var sessionReadingFraction: Float = 0f
    private var saveJob: Job? = null

    /** Write the current reading position now; used when the reader closes. */
    private fun recordReadingPosition() {
        saveJob?.cancel()
        val current = session ?: return
        library = library.recordProgress(
            current.bookId,
            current.chapter,
            current.total(),
            current.chapterOffset,
        )
        persistLibrary()
    }

    fun nextChapter() {
        val current = session ?: return
        if (current.canGoNext()) goToChapter(current.chapter + 1)
    }

    fun previousChapter() {
        val current = session ?: return
        if (current.canGoPrev()) goToChapter(current.chapter - 1)
    }

    fun closeReader() {
        recordReadingPosition()
        sessionReadingFraction = 0f
        session = null
        page = null
        screen = Screen.Library
    }

    // ---- Shelf ----

    fun toggleFavorite(id: String) {
        val (updated, nowFavorite) = library.toggleFavorite(id)
        library = updated
        persistLibrary()
        val title = library.get(id)?.title ?: "Book"
        pushToast(if (nowFavorite) "Added “$title” to favorites." else "Removed “$title” from favorites.")
    }

    fun removeBook(id: String) {
        val (updated, removed) = library.remove(id)
        if (removed == null) return
        library = updated
        persistLibrary()
        pendingRestore[removed.id] = removed
        pushToast("Removed “${removed.title}” from your library.", undoBookId = removed.id)
    }

    fun undoRemove(id: String) {
        val restored = pendingRestore.remove(id) ?: return
        library = library.add(restored)
        persistLibrary()
        pushToast("Restored “${restored.title}” to your library.")
    }

    fun dismissToast(id: Long) {
        toasts = toasts.filterNot { it.id == id }
    }

    fun dismissError() {
        error = null
    }

    // ---- Import ----

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            var imported = 0
            val failures = mutableListOf<String>()
            for (uri in uris) {
                val name = displayName(uri)
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = getApplication<Application>().contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("cannot read $name")
                        importer.importStream(stream, name)
                    }
                }
                result.fold(
                    onSuccess = { entry ->
                        library = library.add(entry)
                        imported++
                    },
                    onFailure = { failures += "$name: ${it.message}" },
                )
            }
            if (imported > 0) {
                persistLibrary()
                pushToast("Imported $imported book${if (imported == 1) "" else "s"}.")
            }
            if (failures.isNotEmpty()) {
                error = failures.joinToString(" · ")
                pushToast(error!!, error = true)
            }
        }
    }

    /** Import every ebook in a folder the user picked. */
    fun importTree(uri: Uri) {
        viewModelScope.launch {
            val resolver = getApplication<Application>().contentResolver
            val imported = withContext(Dispatchers.IO) {
                val root = DocumentFile.fromTreeUri(getApplication(), uri) ?: return@withContext emptyList<BookEntry>()
                val found = mutableListOf<BookEntry>()
                val queue = ArrayDeque(listOf(root))
                while (queue.isNotEmpty()) {
                    val current = queue.removeFirst()
                    if (current.isDirectory) {
                        current.listFiles().forEach { queue.add(it) }
                    } else if (isEbookName(current.name)) {
                        runCatching {
                            val stream = resolver.openInputStream(current.uri) ?: return@runCatching null
                            importer.importStream(stream, current.name ?: "book")
                        }.getOrNull()?.let { found += it }
                    }
                }
                found
            }
            if (imported.isEmpty()) {
                pushToast("No books found in that folder.", error = true)
            } else {
                imported.forEach { library = library.add(it) }
                persistLibrary()
                pushToast("Imported ${imported.size} book${if (imported.size == 1) "" else "s"}.")
                screen = Screen.Library
            }
        }
    }

    private fun isEbookName(name: String?): Boolean {
        val extension = name?.substringAfterLast('.', "")?.lowercase() ?: return false
        return extension in setOf("epub", "pdf", "mobi", "azw3", "azw", "prc", "fb2", "txt")
    }

    private fun displayName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0) return cursor.getString(column)
                }
            }
        }
        return uri.lastPathSegment ?: "book.epub"
    }

    // ---- Settings ----

    fun updateConfig(next: Config) {
        config = next
        configStore.save(next)
    }

    fun updateReaderSettings(settings: ReaderSettings) {
        updateConfig(config.copy(reader = settings))
    }

    fun navigate(target: Screen) {
        screen = target
    }

    /** Cover art for a search result or recommendation, fetched from the mirror. */
    suspend fun coverBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        covers.coverBytes(url)
    }

    /**
     * The cover for a recommended title. The shelf lists titles, not mirror rows,
     * so the mirror is asked for each one once; the answer is remembered, and the
     * artwork itself is cached, so this costs a search per title for good.
     */
    suspend fun recommendationCover(book: SearchBook): ByteArray? = withContext(Dispatchers.IO) {
        val known = covers.knownUrl(book.title)
        if (known != null) return@withContext covers.coverBytes(known)
        val found = runCatching {
            zlib.search(
                book.title,
                SearchOptions(count = 5, languages = listOf("english")),
            ).books.firstOrNull { it.cover.isNotBlank() }
        }.getOrNull() ?: return@withContext null
        covers.rememberUrl(book.title, found.cover)
        covers.coverBytes(found.cover)
    }

    /**
     * Give a downloaded book the mirror's cover when its own file has none, which
     * is what a PDF arrives with.
     */
    private suspend fun withMirrorCover(entry: dev.estante.core.book.BookEntry, url: String): dev.estante.core.book.BookEntry {
        if (!entry.coverPath.isNullOrBlank() || url.isBlank()) return entry
        val path = withContext(Dispatchers.IO) {
            covers.coverBytes(url)?.let { importer.saveCoverFor(entry.id, it) }
        } ?: return entry
        return entry.copy(coverPath = path)
    }

    // ---- Updates ----

    /**
     * Ask GitHub for the newest release. Nothing is downloaded until the person
     * asks for it, and nothing is installed without Android's own prompt.
     */
    fun checkForUpdates() {
        if (update.phase == UpdatePhase.Checking || update.phase == UpdatePhase.Downloading) return
        update = update.copy(phase = UpdatePhase.Checking, error = "")
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { updates.latestRelease() } }
            val release = result.getOrNull()
            val failure = result.exceptionOrNull()
            when {
                failure != null -> update = update.copy(
                    phase = UpdatePhase.Failed,
                    error = failure.message ?: "Could not reach GitHub.",
                )
                release == null -> update = update.copy(
                    phase = UpdatePhase.Failed,
                    error = "GitHub did not answer with a release.",
                )
                !updates.isUpdate(release) -> {
                    pendingUpdate = null
                    update = update.copy(
                        phase = UpdatePhase.UpToDate,
                        version = release.version,
                        pageUrl = release.pageUrl,
                    )
                }
                else -> {
                    pendingUpdate = release
                    update = update.copy(
                        phase = UpdatePhase.Available,
                        version = release.version,
                        notes = release.notes,
                        pageUrl = release.pageUrl,
                    )
                }
            }
        }
    }

    /** Fetch the new APK and hand it to the system installer. */
    fun installUpdate() {
        val release = pendingUpdate ?: return
        if (update.phase == UpdatePhase.Downloading) return
        update = update.copy(phase = UpdatePhase.Downloading, error = "")
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) { updates.download(release) }
            if (file == null) {
                update = update.copy(
                    phase = UpdatePhase.Failed,
                    error = "The update could not be downloaded.",
                )
                return@launch
            }
            update = update.copy(phase = UpdatePhase.Ready, version = release.version)
            if (!updates.install(file)) {
                update = update.copy(
                    phase = UpdatePhase.Failed,
                    error = "Android would not open the installer. Allow installing unknown apps for Estante and try again.",
                )
            }
        }
    }

    fun openReleasesPage() {
        val url = update.pageUrl.ifBlank { dev.estante.core.update.Updates.RELEASES_PAGE }
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            getApplication<Application>().startActivity(intent)
        }
    }

    fun storageSummary(): String {
        val count = library.books.size
        val megabytes = storage.booksSizeBytes() / (1024.0 * 1024.0)
        return "$count book${if (count == 1) "" else "s"} · %.1f MB in %s".format(megabytes, storage.booksDir.absolutePath)
    }

    // ---- Z-Library ----

    private fun signInSilently() {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { zlib.login() } }
            result.onSuccess {
                rememberSession()
                search = search.copy(signedIn = true, email = config.zlibEmail)
            }
        }
    }

    fun signIn(email: String, password: String, domain: String) {
        viewModelScope.launch {
            search = search.copy(busy = true, status = "Signing in…")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    zlib = ZlibClient(domain.ifBlank { config.zlibDomain }, email, password)
                    zlib.login()
                    zlib
                }
            }
            result.fold(
                onSuccess = {
                    config = config.copy(
                        zlibEmail = email,
                        zlibPassword = password,
                        zlibDomain = zlib.domain,
                        zlibAutoSignIn = true,
                    )
                    rememberSession()
                    search = search.copy(signedIn = true, email = email, busy = false, status = "")
                    pushToast("Signed in to Z-Library.")
                },
                onFailure = { failure ->
                    search = search.copy(
                        busy = false,
                        signedIn = false,
                        status = failure.message ?: "Sign in failed.",
                    )
                },
            )
        }
    }

    fun signOut() {
        zlib.clearSession()
        config = config.copy(
            zlibUserId = "",
            zlibUserKey = "",
            zlibPassword = "",
            zlibAutoSignIn = false,
        )
        configStore.save(config)
        search = search.copy(signedIn = false, results = emptyList(), status = "")
        pushToast("Signed out of Z-Library.")
    }

    private fun rememberSession() {
        val session = zlib.session() ?: return
        config = config.copy(zlibUserId = session.first, zlibUserKey = session.second, zlibDomain = zlib.domain)
        configStore.save(config)
    }

    /** The results, folded into one row per title with its shelf state attached. */
    val searchGroups: List<SearchGroup>
        get() = searchRows(search.results, library.books, downloads)

    fun setSearchExtension(extension: String) {
        search = search.copy(ext = extension)
    }

    fun setSearchLanguage(language: String) {
        search = search.copy(language = language)
    }

    /** Clear the query, both filters, and the results shown. */
    fun clearSearch() {
        search = search.copy(
            query = "",
            ext = "",
            language = DEFAULT_SEARCH_LANGUAGE,
            results = emptyList(),
            searched = false,
            status = "",
        )
    }

    /** Search for a recommendation: no file type filter, English, like the desktop's tiles. */
    fun searchRecommended(title: String) {
        if (title.isBlank()) return
        search = search.copy(query = title, ext = "", language = DEFAULT_SEARCH_LANGUAGE)
        searchBooks(title)
    }

    /** Search, from the first page unless a page is named. */
    fun searchBooks(query: String, page: Int = 1) {
        if (query.isBlank()) return
        if (!zlib.isLoggedIn()) {
            search = search.copy(status = "Sign in to search Z-Library.", signedIn = false)
            return
        }
        val options = searchOptions(search.ext, search.language).copy(page = page.coerceAtLeast(1))
        viewModelScope.launch {
            search = search.copy(busy = true, status = "Searching…", query = query)
            val result = withContext(Dispatchers.IO) {
                runCatching { zlib.search(query, options) }
            }
            result.fold(
                onSuccess = { found ->
                    search = search.copy(
                        busy = false,
                        results = found.books,
                        page = found.page,
                        totalPages = found.totalPages,
                        searched = true,
                        status = "",
                    )
                },
                onFailure = { failure ->
                    search = search.copy(
                        busy = false,
                        searched = true,
                        status = failure.message ?: "Search failed.",
                    )
                },
            )
        }
    }

    /** The mirror pages its results; these move through them. */
    fun nextSearchPage() = goToSearchPage(search.page + 1)

    fun previousSearchPage() = goToSearchPage(search.page - 1)

    fun goToSearchPage(page: Int) {
        if (search.busy || search.query.isBlank()) return
        val target = page.coerceIn(1, search.totalPages.coerceAtLeast(1))
        if (target == search.page) return
        searchBooks(search.query, target)
    }

    fun download(book: dev.estante.core.zlib.SearchBook) {
        if (book.downloadUrl.isBlank()) {
            pushToast("This result has no download link.", error = true)
            return
        }
        val task = DownloadTask(
            id = "${book.id}-${System.nanoTime()}",
            title = book.title,
            format = book.extension.uppercase(),
            phase = DownloadPhase.Queued,
            alreadyKnown = parseSize(book.size),
            book = book,
        )
        downloads = downloads + task
        screen = Screen.Downloads

        viewModelScope.launch {
            updateDownload(task.id) { it.copy(phase = DownloadPhase.Downloading) }
            val temp = File.createTempFile("estante-download", ".book", storage.root)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    zlib.downloadBook(book, temp.outputStream()) { copied ->
                        viewModelScope.launch { updateDownload(task.id) { it.copy(bytes = copied) } }
                    }
                    importer.importFile(
                        temp,
                        displayName = "${book.title}.${book.extension.ifBlank { "epub" }}",
                        hints = ImportHints(title = book.title, author = book.author, format = book.extension.uppercase()),
                    )
                }.also { temp.delete() }
            }
            result.fold(
                onSuccess = { stored ->
                    val entry = withMirrorCover(stored, book.cover)
                    library = library.add(entry)
                    persistLibrary()
                    updateDownload(task.id) {
                        it.copy(phase = DownloadPhase.Done, bookId = entry.id, bytes = it.alreadyKnown)
                    }
                    pushToast("Added “${entry.title}” to your library.")
                },
                onFailure = { failure ->
                    val message = failure.message ?: "Download failed."
                    updateDownload(task.id) { it.copy(phase = DownloadPhase.Failed, error = message) }
                    pushToast(message, error = true)
                },
            )
        }
    }

    private fun updateDownload(id: String, transform: (DownloadTask) -> DownloadTask) {
        downloads = downloads.map { if (it.id == id) transform(it) else it }
    }

    private fun parseSize(raw: String): Long {
        val match = Regex("([0-9.]+)\\s*([KMGT]?B)", RegexOption.IGNORE_CASE).find(raw) ?: return 0
        val value = match.groupValues[1].toDoubleOrNull() ?: return 0
        val multiplier = when (match.groupValues[2].uppercase()) {
            "KB" -> 1024.0
            "MB" -> 1024.0 * 1024
            "GB" -> 1024.0 * 1024 * 1024
            else -> 1.0
        }
        return (value * multiplier).toLong()
    }

    // ---- Plumbing ----

    private fun persistLibrary() {
        libraryStore.save(library)
    }

    private fun pushToast(message: String, undoBookId: String? = null, error: Boolean = false) {
        val toast = Toast(message = message, undoBookId = undoBookId)
        toasts = (toasts + toast).takeLast(3)
        viewModelScope.launch {
            kotlinx.coroutines.delay(if (error) 8000 else 5000)
            dismissToast(toast.id)
        }
    }
}
