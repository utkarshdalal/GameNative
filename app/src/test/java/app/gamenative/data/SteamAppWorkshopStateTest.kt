package app.gamenative.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamAppWorkshopStateTest {
    @Test
    fun refreshedRowKeepsTheWorkshopSelection() {
        val previous = SteamApp(
            id = 1794680,
            name = "Old name",
            workshopMods = true,
            enabledWorkshopItemIds = "3848803917,3849568294",
            workshopDownloadPending = true,
        )
        val refreshed = SteamApp(id = 1794680, name = "New name").withWorkshopStateOf(previous)

        assertEquals("New name", refreshed.name)
        assertTrue(refreshed.workshopMods)
        assertEquals("3848803917,3849568294", refreshed.enabledWorkshopItemIds)
        assertTrue(refreshed.workshopDownloadPending)
    }

    @Test
    fun newRowStartsWithWorkshopOff() {
        val created = SteamApp(id = 1794680, name = "New name").withWorkshopStateOf(null)

        assertFalse(created.workshopMods)
        assertEquals("", created.enabledWorkshopItemIds)
        assertFalse(created.workshopDownloadPending)
    }
}
