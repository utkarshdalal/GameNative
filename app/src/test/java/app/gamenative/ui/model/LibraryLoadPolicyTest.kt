package app.gamenative.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLoadPolicyTest {

    @Test
    fun loadingOnlyWhileNothingIsShown() {
        assertTrue(LibraryLoadPolicy.showLoading(shownItemCount = 0))
        assertFalse(LibraryLoadPolicy.showLoading(shownItemCount = 1))
        assertFalse(LibraryLoadPolicy.showLoading(shownItemCount = 240))
    }

    private fun slot(
        resolved: Boolean,
        freshFeatured: String? = null,
        freshRec: String? = null,
        cachedFeatured: String? = null,
        cachedRec: String? = null,
    ) = LibraryLoadPolicy.heroSlot(resolved, freshFeatured, freshRec, cachedFeatured, cachedRec)

    @Test
    fun cachedSlotStandsInUntilTheFetchResolves() {
        assertEquals(null to "rec-yesterday", slot(resolved = false, cachedRec = "rec-yesterday"))
        assertEquals("ad" to null, slot(resolved = false, cachedFeatured = "ad", cachedRec = "rec"))
        assertEquals(null to null, slot(resolved = false))
    }

    @Test
    fun freshPickReplacesTheCachedSlot() {
        assertEquals(null to "rec-today", slot(resolved = true, freshRec = "rec-today", cachedRec = "rec-yesterday"))
        assertEquals("ad" to null, slot(resolved = true, freshFeatured = "ad", freshRec = "rec", cachedRec = "rec-yesterday"))
        // A resolved fetch with nothing to show clears the slot rather than keeping a stale card.
        assertEquals(null to null, slot(resolved = true, cachedFeatured = "old-ad", cachedRec = "rec"))
    }

    @Test
    fun teaserDayRule() {
        fun teaser(featured: Boolean = false, show: Boolean = true, consent: Boolean = false, dismissed: Long = 0L, day: Long = 100L) =
            LibraryLoadPolicy.isTeaserDay(featured, show, consent, dismissed, day)
        assertTrue(teaser())
        assertFalse(teaser(featured = true))
        assertFalse(teaser(show = false))
        assertFalse(teaser(consent = true))
        assertTrue(teaser(dismissed = 100L, day = 100L))
        assertFalse(teaser(dismissed = 99L, day = 100L))
        assertTrue(teaser(dismissed = 99L, day = 102L))
    }

    private fun loaded(all: List<Int>, hero: Int?, page: Int, pageSize: Int = 50) =
        LibraryLoadPolicy.loadedItems(all, hero, page, pageSize) { it + 1000 }

    @Test
    fun loadedItemsGrowByOnePagePerPage() {
        val all = (0 until 120).toList()
        assertEquals((0 until 50).toList(), loaded(all, hero = null, page = 0))
        assertEquals((0 until 100).toList(), loaded(all, hero = null, page = 1))
        assertEquals(all, loaded(all, hero = null, page = 2))
        assertEquals(all, loaded(all, hero = null, page = 9))
        assertEquals(emptyList<Int>(), loaded(emptyList(), hero = null, page = 0))
    }

    @Test
    fun heroLeadsTheLoadedItemsAndPushesThemDown() {
        val all = (0 until 120).toList()
        val shown = loaded(all, hero = -1, page = 0)
        assertEquals(51, shown.size)
        assertEquals(-1, shown.first())
        assertEquals((1000 until 1050).toList(), shown.drop(1))
    }

    @Test
    fun nextPageIsRequestedBeforeTheEndOfTheLoadedItems() {
        val ahead = LibraryLoadPolicy.LOAD_MORE_AHEAD
        assertFalse(LibraryLoadPolicy.shouldLoadMore(lastVisibleIndex = 49 - ahead - 1, loadedCount = 50, totalCount = 423))
        assertTrue(LibraryLoadPolicy.shouldLoadMore(lastVisibleIndex = 49 - ahead, loadedCount = 50, totalCount = 423))
        assertTrue(LibraryLoadPolicy.shouldLoadMore(lastVisibleIndex = 49, loadedCount = 50, totalCount = 423))
    }

    @Test
    fun nothingMoreIsRequestedOnceEverythingIsLoaded() {
        assertFalse(LibraryLoadPolicy.shouldLoadMore(lastVisibleIndex = 422, loadedCount = 423, totalCount = 423))
        assertFalse(LibraryLoadPolicy.shouldLoadMore(lastVisibleIndex = 0, loadedCount = 0, totalCount = 0))
    }
}
