package dev.estante.core.config

import dev.estante.core.EstanteJson
import dev.estante.core.library.SortMode
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
enum class AppTheme {
    Dark,
    Light,
    ;

    fun other(): AppTheme = if (this == Dark) Light else Dark
}

@Serializable
enum class ReaderTheme(val label: String) {
    Sepia("Sepia"),
    Light("Light"),
    Dark("Dark"),
    ;

    fun next(): ReaderTheme = when (this) {
        Sepia -> Light
        Light -> Dark
        Dark -> Sepia
    }
}

@Serializable
enum class ReaderFont {
    Serif,
    Sans,
    ;

    fun toggled(): ReaderFont = if (this == Serif) Sans else Serif
}

@Serializable
enum class ReaderWidth(val label: String) {
    Narrow("Narrow"),
    Standard("Standard"),
    Wide("Wide"),
    ;

    val identifier: String
        get() = name.lowercase()
}

@Serializable
data class ReaderSettings(
    val fontSize: Float = 20f,
    val lineHeight: Float = 1.7f,
    val theme: ReaderTheme = ReaderTheme.Sepia,
    val font: ReaderFont = ReaderFont.Serif,
    val justify: Boolean = false,
    val pageWidth: ReaderWidth = ReaderWidth.Standard,
) {
    fun withFontSize(size: Float): ReaderSettings {
        val clamped = if (!size.isFinite()) MIN_FONT_SIZE else size.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
        return copy(fontSize = clamped)
    }

    fun largerFont(): ReaderSettings = withFontSize(fontSize + FONT_STEP)

    fun smallerFont(): ReaderSettings = withFontSize(fontSize - FONT_STEP)

    fun nextTheme(): ReaderSettings = copy(theme = theme.next())

    fun toggledFont(): ReaderSettings = copy(font = font.toggled())

    /** Whether the line height matches one of the three named choices. */
    fun lineChoice(): LineSpacing = LineSpacing.nearest(lineHeight)

    companion object {
        const val MIN_FONT_SIZE: Float = 15f
        const val MAX_FONT_SIZE: Float = 30f
        const val FONT_STEP: Float = 1f
    }
}

enum class LineSpacing(val value: Float, val label: String) {
    Tight(1.5f, "Tight"),
    Normal(1.7f, "Normal"),
    Loose(2.0f, "Loose"),
    ;

    companion object {
        fun nearest(height: Float): LineSpacing =
            entries.minByOrNull { kotlin.math.abs(it.value - height) } ?: Normal
    }
}

@Serializable
data class Config(
    val theme: AppTheme = AppTheme.Dark,
    val reader: ReaderSettings = ReaderSettings(),
    /** Z-Library mirror domain, e.g. "https://z-library.sk". */
    val zlibDomain: String = DEFAULT_DOMAIN,
    val zlibEmail: String = "",
    val zlibPassword: String = "",
    /** Saved Z-Library session cookies, so a sign-in survives a restart. */
    val zlibUserId: String = "",
    val zlibUserKey: String = "",
    val zlibAutoSignIn: Boolean = true,
    /** Directory (relative to the app's files) downloaded books are saved to. */
    val downloadDir: String = "",
    /** Places books are imported from, kept for re-import. */
    val extraDirs: List<String> = emptyList(),
    val lastBookId: String? = null,
    val defaultSort: SortMode = SortMode.default,
    /** Keep the screen awake while a book is open. */
    val keepScreenOn: Boolean = true,
) {
    /**
     * Mirrors pointing at a domain that has since died are moved to the current
     * default, so an old config does not strand the user on a dead mirror.
     */
    fun migrate(): Config {
        val domain = zlibDomain.trim()
        val next = if (domain.isEmpty() || domain in RETIRED_DOMAINS) DEFAULT_DOMAIN else zlibDomain
        return copy(zlibDomain = next)
    }

    fun hasSavedSession(): Boolean = zlibUserId.isNotBlank() && zlibUserKey.isNotBlank()

    companion object {
        const val DEFAULT_DOMAIN: String = "https://z-library.sk"
        const val FILE_NAME: String = "config.json"
        val RETIRED_DOMAINS: Set<String> = setOf("https://z-lib.gd")
    }
}

/** Reads and writes the settings file. */
interface ConfigStore {
    fun load(): Config
    fun save(config: Config)
}

class JsonConfigStore(private val file: File) : ConfigStore {

    override fun load(): Config {
        if (!file.isFile) return Config()
        val loaded = runCatching {
            EstanteJson.instance.decodeFromString(Config.serializer(), file.readText())
        }.getOrElse { Config() }
        return loaded.migrate()
    }

    override fun save(config: Config) {
        file.parentFile?.mkdirs()
        file.writeText(EstanteJson.instance.encodeToString(Config.serializer(), config))
    }
}
