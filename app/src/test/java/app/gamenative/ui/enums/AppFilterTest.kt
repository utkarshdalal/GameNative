package app.gamenative.ui.enums

import java.util.EnumSet
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFilterTest {
    @Test
    fun nonSteamGamesShowWhenGameTypeIsSelected() {
        assertTrue(AppFilter.includesNonSteamGames(EnumSet.of(AppFilter.GAME)))
        assertTrue(AppFilter.includesNonSteamGames(EnumSet.of(AppFilter.GAME, AppFilter.DEMO, AppFilter.SHARED)))
    }

    @Test
    fun nonSteamGamesHideWhenOnlyOtherTypesAreSelected() {
        assertFalse(AppFilter.includesNonSteamGames(EnumSet.of(AppFilter.DEMO)))
        assertFalse(AppFilter.includesNonSteamGames(EnumSet.of(AppFilter.DEMO, AppFilter.INSTALLED, AppFilter.SHARED)))
        assertFalse(AppFilter.includesNonSteamGames(EnumSet.of(AppFilter.APPLICATION, AppFilter.TOOL, AppFilter.PLAYTEST)))
        assertFalse(AppFilter.includesNonSteamGames(EnumSet.noneOf(AppFilter::class.java)))
    }
}
