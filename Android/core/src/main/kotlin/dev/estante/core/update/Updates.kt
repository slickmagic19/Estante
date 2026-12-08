package dev.estante.core.update

/**
 * Which release is newer, and which file to fetch from it.
 *
 * Releases are cut on GitHub with a `v0.2.0`-style tag and carry one asset per
 * platform. Nothing here touches the network, so the ordering rules — the part
 * that decides whether the user is offered an update at all — can be tested on
 * their own.
 */
object Updates {

    /** The repository releases are published to. */
    const val REPOSITORY: String = "slickmagic19/Estante"

    /** The endpoint that names the newest published release. */
    const val LATEST_RELEASE_URL: String = "https://api.github.com/repos/$REPOSITORY/releases/latest"

    /** The page a person can open in a browser. */
    const val RELEASES_PAGE: String = "https://github.com/$REPOSITORY/releases"

    /** One published release, as much of it as the app needs. */
    data class Release(
        val version: String,
        val tag: String,
        val notes: String,
        val assets: Map<String, String>,
        val pageUrl: String,
    ) {
        /** The asset for a platform: Android wants the `.apk`. */
        fun asset(extension: String, mustContain: String = ""): String? =
            assets.entries.firstOrNull { (name, url) ->
                name.endsWith(extension, ignoreCase = true) &&
                    url.isNotBlank() &&
                    (mustContain.isEmpty() || name.contains(mustContain, ignoreCase = true))
            }?.value
    }

    /**
     * Whether `candidate` is a version worth installing over [current].
     *
     * Versions are compared part by part as numbers, so `0.10.0` is newer than
     * `0.9.0`, and anything unreadable counts as not newer — an update prompt is
     * not worth guessing about.
     */
    fun isNewer(candidate: String, current: String): Boolean {
        val left = numbers(candidate)
        val right = numbers(current)
        if (left.isEmpty() || right.isEmpty()) return false
        for (index in 0 until maxOf(left.size, right.size)) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** `v0.2.0` and `0.2.0` both read as [0, 2, 0]; junk reads as nothing. */
    fun numbers(version: String): List<Int> {
        val cleaned = version.trim().removePrefix("v").removePrefix("V")
        val head = cleaned.takeWhile { it.isDigit() || it == '.' }.trim('.')
        if (head.isEmpty()) return emptyList()
        return head.split('.').map { part -> part.toIntOrNull() ?: return emptyList() }
    }

    /**
     * Read the newest-release payload.
     *
     * A release published as a draft or pre-release never reaches this endpoint,
     * so whatever comes back is installable; an asset list is optional because a
     * release can still be checked before its builds finish uploading.
     */
    fun parseRelease(json: String, readJson: (String) -> Map<String, String>? = ::flatFields): Release? {
        val fields = readJson(json) ?: return null
        val tag = fields["tag_name"].orEmpty()
        val version = tag.trim().removePrefix("v").removePrefix("V")
        if (version.isBlank()) return null
        return Release(
            version = version,
            tag = tag,
            notes = fields["body"].orEmpty(),
            assets = parseAssets(fields["assets"]),
            pageUrl = fields["html_url"].orEmpty().ifBlank { RELEASES_PAGE },
        )
    }

    /** `name`/`browser_download_url` pairs inside the `assets` array. */
    private fun parseAssets(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val names = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").findAll(raw).map { it.groupValues[1] }.toList()
        val urls = Regex("\"browser_download_url\"\\s*:\\s*\"([^\"]+)\"").findAll(raw)
            .map { it.groupValues[1] }.toList()
        return names.zip(urls).toMap()
    }

    /**
     * Pick the string fields this app needs out of the payload.
     *
     * The app has a real JSON parser; this flat reader exists so the release
     * rules stay in core, away from Android, and it only ever looks for the few
     * names above.
     */
    fun flatFields(json: String): Map<String, String>? {
        if (json.isBlank() || !json.trimStart().startsWith("{")) return null
        val fields = mutableMapOf<String, String>()
        for (name in listOf("tag_name", "name", "body", "html_url")) {
            Regex("\"$name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.let { match ->
                fields[name] = unescape(match.groupValues[1])
            }
        }
        val assetsStart = json.indexOf("\"assets\"")
        if (assetsStart >= 0) {
            val open = json.indexOf('[', assetsStart)
            val close = json.lastIndexOf(']')
            if (open in 0 until close) fields["assets"] = json.substring(open, close + 1)
        }
        return fields.ifEmpty { null }
    }

    private fun unescape(value: String): String =
        value.replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")
}
