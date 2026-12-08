package dev.estante.app.ui

import dev.estante.app.Screen
import kotlin.test.Test
import kotlin.test.assertEquals

/** Back must never drop the user out of the app while they are still inside it. */
class NavigationTest {

    @Test
    fun `back closes a book before it leaves the reader`() {
        assertEquals(BackAction.CloseReader, backAction(reading = true, screen = Screen.Library))
        assertEquals(BackAction.CloseReader, backAction(reading = true, screen = Screen.Search))
    }

    @Test
    fun `back returns every tab to the shelf`() {
        assertEquals(BackAction.GoToLibrary, backAction(reading = false, screen = Screen.Search))
        assertEquals(BackAction.GoToLibrary, backAction(reading = false, screen = Screen.Downloads))
        assertEquals(BackAction.GoToLibrary, backAction(reading = false, screen = Screen.Settings))
    }

    @Test
    fun `back leaves the app only from the shelf`() {
        assertEquals(BackAction.LeaveApp, backAction(reading = false, screen = Screen.Library))
    }
}
