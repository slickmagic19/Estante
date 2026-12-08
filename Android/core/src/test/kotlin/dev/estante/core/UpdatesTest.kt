package dev.estante.core

import dev.estante.core.update.Updates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Update ordering decides whether a person is asked to install something, so it
 * has to be right about which way round the versions go.
 */
class UpdatesTest {

    @Test
    fun `a later version is newer`() {
        assertTrue(Updates.isNewer("0.2.0", "0.1.0"))
        assertTrue(Updates.isNewer("v0.2.1", "0.2.0"))
        assertTrue(Updates.isNewer("1.0.0", "0.99.9"))
        // Numbers, not text: ten beats nine.
        assertTrue(Updates.isNewer("0.10.0", "0.9.0"))
    }

    @Test
    fun `the same or an older version is not an update`() {
        assertFalse(Updates.isNewer("0.1.0", "0.1.0"))
        assertFalse(Updates.isNewer("v0.1.0", "0.1.0"))
        assertFalse(Updates.isNewer("0.0.9", "0.1.0"))
        assertFalse(Updates.isNewer("", "0.1.0"))
        assertFalse(Updates.isNewer("latest", "0.1.0"))
    }

    @Test
    fun `a release payload becomes a version and its assets`() {
        val json = """
            {
              "tag_name": "v0.2.0",
              "name": "Estante 0.2.0",
              "body": "Skeletons, pagination, updates.",
              "html_url": "https://github.com/slickmagic19/Estante/releases/tag/v0.2.0",
              "assets": [
                {"name": "Estante-v0.2.0-windows-x64-portable.zip", "browser_download_url": "https://example.test/win.zip"},
                {"name": "Estante-v0.2.0-android.apk", "browser_download_url": "https://example.test/app.apk"}
              ]
            }
        """.trimIndent()

        val release = Updates.parseRelease(json)
        assertEquals("0.2.0", release?.version)
        assertEquals("v0.2.0", release?.tag)
        assertTrue(release!!.notes.contains("Skeletons"))
        assertEquals("https://example.test/app.apk", release.asset(".apk"))
        assertEquals("https://example.test/win.zip", release.asset(".zip"))
        assertTrue(release.pageUrl.contains("/releases/tag/v0.2.0"))
    }

    @Test
    fun `a payload without a version is refused`() {
        assertNull(Updates.parseRelease(""))
        assertNull(Updates.parseRelease("<html>rate limited</html>"))
        assertNull(Updates.parseRelease("""{"name":"no tag"}"""))
    }
}
