package app.gamenative.launch

import app.gamenative.data.SteamApp
import app.gamenative.enums.AppType
import app.gamenative.service.SteamService.Companion.INVALID_APP_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BaseAppResolverTest {

    private val base = SteamApp(id = 105600, name = "Base", type = AppType.game)
    private val addOn = SteamApp(id = 1281930, name = "Add-on", type = AppType.game, mustOwnAppToPurchase = 105600)

    private fun lookup(vararg apps: SteamApp): (Int) -> SteamApp? = { id -> apps.firstOrNull { it.id == id } }

    @Test
    fun `an installed game base is linked`() {
        assertEquals(105600, BaseAppResolver.baseAppToLink(addOn, lookup(addOn, base)) { true })
    }

    @Test
    fun `tools and applications may declare a base`() {
        listOf(AppType.tool, AppType.application).forEach { type ->
            assertEquals(105600, BaseAppResolver.declaredBaseAppId(addOn.copy(type = type), lookup(base)))
        }
    }

    @Test
    fun `dlc and other types are never add-ons`() {
        listOf(AppType.dlc, AppType.demo, AppType.music, AppType.config).forEach { type ->
            assertNull(BaseAppResolver.declaredBaseAppId(addOn.copy(type = type), lookup(base)))
        }
    }

    @Test
    fun `a target that is not a game is ignored`() {
        val tool = base.copy(type = AppType.tool)
        assertNull(BaseAppResolver.declaredBaseAppId(addOn, lookup(tool)))
    }

    @Test
    fun `self reference, zero and invalid ids are ignored`() {
        listOf(addOn.id, 0, INVALID_APP_ID).forEach { target ->
            assertNull(BaseAppResolver.declaredBaseAppId(addOn.copy(mustOwnAppToPurchase = target), lookup(base)))
        }
    }

    @Test
    fun `a base that is not installed is declared but not linked`() {
        assertEquals(105600, BaseAppResolver.declaredBaseAppId(addOn, lookup(base)))
        assertNull(BaseAppResolver.baseAppToLink(addOn, lookup(base)) { false })
    }

    @Test
    fun `a base without a row is declared but not linked`() {
        assertEquals(105600, BaseAppResolver.declaredBaseAppId(addOn, lookup()))
        assertNull(BaseAppResolver.baseAppToLink(addOn, lookup()) { true })
    }

    @Test
    fun `runsOn matches only add-ons of the given base`() {
        assertTrue(BaseAppResolver.runsOn(addOn, base))
        assertFalse(BaseAppResolver.runsOn(addOn.copy(type = AppType.dlc), base))
        assertFalse(BaseAppResolver.runsOn(addOn, base.copy(id = 1)))
    }
}
