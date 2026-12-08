package dev.estante.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import dev.estante.core.update.Updates
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checking GitHub for a newer Estante and installing one.
 *
 * The app is not on a store, so an update is a release asset: the APK is
 * downloaded to the app's own cache, checked to be an APK, and handed to the
 * system installer through a FileProvider. Nothing is installed silently — the
 * person sees Android's own install prompt for the package they already have.
 */
class UpdateInstaller(private val context: Context, private val storage: AppStorage) {

    /** The newest published release, or null when GitHub cannot be reached. */
    fun latestRelease(): Updates.Release? {
        val body = runCatching { get(Updates.LATEST_RELEASE_URL) }.getOrNull() ?: return null
        return Updates.parseRelease(body)
    }

    /** Whether this build is behind [release]. */
    fun isUpdate(release: Updates.Release, current: String = currentVersion()): Boolean =
        Updates.isNewer(release.version, current)

    fun currentVersion(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    /**
     * Download the release's APK, replacing any earlier download.
     *
     * The file is checked for the ZIP signature every APK starts with, so a
     * mirror error page or a half-finished download is refused rather than being
     * offered to the installer.
     */
    fun download(release: Updates.Release): File? {
        val url = release.asset(extension = ".apk", mustContain = "estante") ?: return null
        val directory = File(storage.root, "updates").apply { mkdirs() }
        val target = File(directory, "estante-${release.version}.apk")
        val temp = File(directory, "estante-${release.version}.part")
        val ok = runCatching {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", "application/octet-stream")
                if (connection.responseCode !in 200..299) {
                    error("download failed (HTTP ${connection.responseCode})")
                }
                connection.inputStream.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                }
            } finally {
                connection.disconnect()
            }
        }.isSuccess
        if (!ok || !isApk(temp)) {
            temp.delete()
            return null
        }
        target.delete()
        return if (temp.renameTo(target)) target else null
    }

    /** Hand the APK to Android's installer; false when it cannot be opened. */
    fun install(apk: File): Boolean = runCatching {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    private fun isApk(file: File): Boolean {
        if (!file.isFile || file.length() < MIN_APK_BYTES) return false
        val head = ByteArray(4)
        val read = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        return read == 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
    }

    private fun get(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 12_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val USER_AGENT = "Estante-Android-Updater"
        /** Anything smaller than this cannot hold an APK's manifest. */
        const val MIN_APK_BYTES = 64 * 1024L
    }
}
