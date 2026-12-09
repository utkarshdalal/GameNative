package app.gamenative.service.cloud

import app.gamenative.data.GameSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitCloudSyncTest {

    private fun ready(
        source: GameSource,
        hasInternet: Boolean = true,
        steamLoggedIn: Boolean = false,
        gogRunning: Boolean = false,
        epicRunning: Boolean = false,
    ) = ExitCloudSync.isReady(source, hasInternet, steamLoggedIn, gogRunning, epicRunning)

    @Test
    fun noStoreIsReadyWithoutInternet() {
        GameSource.entries.forEach { source ->
            assertFalse(ready(source, hasInternet = false, steamLoggedIn = true, gogRunning = true, epicRunning = true))
        }
    }

    @Test
    fun steamWaitsForItsLogin() {
        assertFalse(ready(GameSource.STEAM))
        assertTrue(ready(GameSource.STEAM, steamLoggedIn = true))
    }

    @Test
    fun gogAndEpicWaitForTheirService() {
        assertFalse(ready(GameSource.GOG))
        assertTrue(ready(GameSource.GOG, gogRunning = true))
        assertFalse(ready(GameSource.EPIC))
        assertTrue(ready(GameSource.EPIC, epicRunning = true))
    }

    @Test
    fun otherStoresNeedOnlyInternet() {
        assertTrue(ready(GameSource.EA))
        assertTrue(ready(GameSource.UBISOFT))
    }
}
