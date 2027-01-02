package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomGameCacheTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ids = mutableMapOf<String, Int>()
    private val readId: (File) -> Int? = { ids[it.absolutePath] }

    @Before
    fun setUp() {
        CustomGameCache.invalidate()
        ids.clear()
    }

    private fun game(name: String, id: Int): String {
        val path = tmp.newFolder(name).absolutePath
        ids[path] = id
        return path
    }

    @Test
    fun lookupsDoNotListFoldersOnceCacheIsBuilt() {
        val a = game("a", 1)
        var listings = 0
        val list = { listings++; setOf(a) }

        repeat(50) { CustomGameCache.getOrRebuildCache(list, readId) }

        assertEquals(1, listings)
        assertEquals(mapOf(1 to a), CustomGameCache.getCache())
    }

    @Test
    fun syncKeepsCacheWhenFoldersAreUnchanged() {
        val a = game("a", 1)
        val first = CustomGameCache.syncWithFolders(setOf(a), readId)

        assertSame(first, CustomGameCache.syncWithFolders(setOf(a), readId))
    }

    @Test
    fun syncRebuildsWhenAFolderIsAddedOrRemoved() {
        val a = game("a", 1)
        val first = CustomGameCache.syncWithFolders(setOf(a), readId)

        val b = game("b", 2)
        val added = CustomGameCache.syncWithFolders(setOf(a, b), readId)
        assertNotSame(first, added)
        assertEquals(mapOf(1 to a, 2 to b), added)

        assertEquals(mapOf(2 to b), CustomGameCache.syncWithFolders(setOf(b), readId))
    }

    @Test
    fun lookupAfterInvalidateRebuildsFromAFreshListing() {
        val a = game("a", 1)
        CustomGameCache.syncWithFolders(setOf(a), readId)
        val b = game("b", 2)

        CustomGameCache.invalidate()

        assertEquals(mapOf(1 to a, 2 to b), CustomGameCache.getOrRebuildCache({ setOf(a, b) }, readId))
    }
}
