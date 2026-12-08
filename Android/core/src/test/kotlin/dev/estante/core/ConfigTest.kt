package dev.estante.core

import dev.estante.core.config.AppTheme
import dev.estante.core.config.Config
import dev.estante.core.config.JsonConfigStore
import dev.estante.core.config.LineSpacing
import dev.estante.core.config.ReaderFont
import dev.estante.core.config.ReaderSettings
import dev.estante.core.config.ReaderTheme
import dev.estante.core.config.ReaderWidth
import dev.estante.core.library.SortMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {

    @Test
    fun `font size is clamped to the readable range`() {
        var settings = ReaderSettings()
        settings = settings.withFontSize(99f)
        assertEquals(ReaderSettings.MAX_FONT_SIZE, settings.fontSize)
        settings = settings.withFontSize(1f)
        assertEquals(ReaderSettings.MIN_FONT_SIZE, settings.fontSize)
        settings = settings.withFontSize(Float.NaN)
        assertEquals(ReaderSettings.MIN_FONT_SIZE, settings.fontSize)
    }

    @Test
    fun `larger and smaller step once`() {
        val start = ReaderSettings()
        val larger = start.largerFont()
        assertEquals(start.fontSize + ReaderSettings.FONT_STEP, larger.fontSize)
        assertEquals(start.fontSize, larger.smallerFont().fontSize)
    }

    @Test
    fun `the reader theme cycles without repeating`() {
        assertEquals(ReaderTheme.Light, ReaderTheme.Sepia.next())
        assertEquals(ReaderTheme.Dark, ReaderTheme.Light.next())
        assertEquals(ReaderTheme.Sepia, ReaderTheme.Dark.next())
        assertEquals("Sepia", ReaderTheme.Sepia.label)
    }

    @Test
    fun `the typeface toggles both ways`() {
        assertEquals(ReaderFont.Sans, ReaderSettings().toggledFont().font)
        assertEquals(ReaderFont.Serif, ReaderSettings().copy(font = ReaderFont.Sans).toggledFont().font)
    }

    @Test
    fun `line spacing maps to the nearest named choice`() {
        assertEquals(LineSpacing.Tight, ReaderSettings(lineHeight = 1.5f).lineChoice())
        assertEquals(LineSpacing.Normal, ReaderSettings(lineHeight = 1.7f).lineChoice())
        assertEquals(LineSpacing.Loose, ReaderSettings(lineHeight = 2.0f).lineChoice())
        assertEquals(LineSpacing.Normal, ReaderSettings(lineHeight = 1.72f).lineChoice())
    }

    @Test
    fun `retired mirrors move to the current default and custom ones stay`() {
        val retired = Config(zlibDomain = "https://z-lib.gd").migrate()
        assertEquals(Config.DEFAULT_DOMAIN, retired.zlibDomain)

        val empty = Config(zlibDomain = "").migrate()
        assertEquals(Config.DEFAULT_DOMAIN, empty.zlibDomain)

        val custom = Config(zlibDomain = "https://my-mirror.example").migrate()
        assertEquals("https://my-mirror.example", custom.zlibDomain)
    }

    @Test
    fun `a saved config round trips`() {
        val dir = Fixtures.tempDir()
        val file = File(dir, Config.FILE_NAME)
        val store = JsonConfigStore(file)

        val config = Config(
            theme = AppTheme.Light,
            reader = ReaderSettings(fontSize = 24f, theme = ReaderTheme.Dark, font = ReaderFont.Sans, justify = true),
            zlibEmail = "reader@example.com",
            zlibUserId = "42",
            zlibUserKey = "userkey",
            lastBookId = "abc",
            defaultSort = SortMode.Author,
        )
        store.save(config)

        val loaded = store.load()
        assertEquals(AppTheme.Light, loaded.theme)
        assertEquals(24f, loaded.reader.fontSize)
        assertEquals(ReaderTheme.Dark, loaded.reader.theme)
        assertEquals(ReaderFont.Sans, loaded.reader.font)
        assertTrue(loaded.reader.justify)
        assertEquals("reader@example.com", loaded.zlibEmail)
        assertTrue(loaded.hasSavedSession())
        assertEquals("abc", loaded.lastBookId)
        assertEquals(SortMode.Author, loaded.defaultSort)
    }

    @Test
    fun `older config files receive the new defaults`() {
        val dir = Fixtures.tempDir()
        val file = File(dir, Config.FILE_NAME)
        file.writeText(
            """
            {
              "theme": "Light",
              "reader": { "fontSize": 20.0, "lineHeight": 1.7, "theme": "Sepia", "font": "Serif", "justify": false },
              "zlibDomain": "https://z-lib.gd",
              "zlibEmail": "reader@example.com",
              "zlibPassword": "secret",
              "downloadDir": ""
            }
            """.trimIndent(),
        )

        val loaded = JsonConfigStore(file).load()
        assertEquals("reader@example.com", loaded.zlibEmail)
        assertEquals(ReaderWidth.Standard, loaded.reader.pageWidth)
        assertEquals(SortMode.Recent, loaded.defaultSort)
        assertFalse(loaded.hasSavedSession())
        assertTrue(loaded.zlibAutoSignIn)
        assertEquals(Config.DEFAULT_DOMAIN, loaded.zlibDomain)
    }

    @Test
    fun `a missing or corrupt config reads as defaults`() {
        val dir = Fixtures.tempDir()
        assertEquals(Config().theme, JsonConfigStore(File(dir, "absent.json")).load().theme)

        val corrupt = File(dir, "config.json").apply { writeText("{ nope") }
        assertNull(JsonConfigStore(corrupt).load().lastBookId)
    }
}
