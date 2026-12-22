package app.gamenative.utils

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class ManifestRefreshTest {

    private val hour = 60 * 60 * 1000L
    private val cached = ManifestData(1, "old", mapOf("proton" to listOf(ManifestEntry("proton-11.0-3-arm64ec-8", "8", "u8"))))
    private val freshJson = """{"version":2,"updatedAt":"new","items":{"proton":[{"id":"proton-11.0-3-arm64ec-9","name":"9","url":"u9"}]}}"""
    private val lists9: (ManifestData) -> Boolean = { m -> m.items["proton"].orEmpty().any { it.id == "proton-11.0-3-arm64ec-9" } }

    private var fetches = 0
    private var stored: String? = null

    @Before
    fun setUp() {
        ManifestRepository.lastForcedFetchAt = 0L
        fetches = 0
        stored = null
    }

    private fun refresh(lists: (ManifestData) -> Boolean, now: Long, answer: String?, fetchedAt: Long = 0L) = runBlocking {
        ManifestRepository.refreshIfMissing(
            cached, lists, now, fetchedAt, online = true,
            fetch = { fetches++; answer },
            store = { json, _ -> stored = json },
        )
    }

    @Test
    fun foundInCacheDoesNotFetch() {
        assertSame(cached, refresh({ true }, 10 * hour, freshJson))
        assertEquals(0, fetches)
    }

    @Test
    fun missingFetchesOnceAnHour() {
        val fresh = refresh(lists9, 10 * hour, freshJson)
        assertEquals(1, fetches)
        assertEquals(true, lists9(fresh))
        assertEquals(freshJson, stored)

        assertSame(cached, refresh(lists9, 10 * hour + hour / 2, freshJson))
        assertEquals(1, fetches)

        refresh(lists9, 11 * hour + 1, freshJson)
        assertEquals(2, fetches)
    }

    @Test
    fun recentNormalFetchCountsAsFresh() {
        assertSame(cached, refresh(lists9, 10 * hour, freshJson, fetchedAt = 10 * hour - 60_000L))
        assertEquals(0, fetches)
    }

    @Test
    fun failedFetchKeepsCachedCopy() {
        assertSame(cached, refresh(lists9, 10 * hour, null))
        assertSame(cached, refresh(lists9, 12 * hour, "not json"))
        assertEquals(2, fetches)
        assertNull(stored)
    }

    @Test
    fun offlineDoesNotFetch() = runBlocking {
        val result = ManifestRepository.refreshIfMissing(cached, lists9, 10 * hour, 0L, online = false, fetch = { fetches++; freshJson }, store = { _, _ -> })
        assertSame(cached, result)
        assertEquals(0, fetches)
    }
}
