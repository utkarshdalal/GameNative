package app.gamenative.utils

import java.io.File
import kotlin.math.abs
import timber.log.Timber

/**
 * Manages caching of Custom Game app IDs and their folder paths.
 * Provides fast lookups; kept current by [syncWithFolders] on each library scan and by
 * [invalidate] when a folder is added, moved or removed.
 */
internal object CustomGameCache {
    // Cache: appId (Int) -> folder path (String)
    // Read/written concurrently by many IO coroutines (one per library card).
    @Volatile private var appIdCache: Map<Int, String>? = null
    @Volatile private var cacheManualFolders: Set<String>? = null

    /**
     * Builds the appId cache by scanning all Custom Game manual folders.
     * Returns a map of appId (Int) -> folder path (String).
     */
    fun buildCache(
        getManualFolders: () -> Set<String>,
        readGameIdFromFile: (File) -> Int?
    ): Map<Int, String> {
        val cache = mutableMapOf<Int, String>()
        
        val manualFolders = getManualFolders()
        for (path in manualFolders) {
            val folder = File(path)
            if (!folder.exists() || !folder.isDirectory) continue

            val folderId = readGameIdFromFile(folder)
                ?: abs(folder.absolutePath.hashCode()).let { if (it == 0) 1 else it }

            cache[folderId] = folder.absolutePath
        }

        Timber.tag("CustomGameCache").d("Built appId cache with ${cache.size} entries")
        return cache
    }

    /**
     * Returns the appId cache, building it from [getManualFolders] only when there is none.
     *
     * An existing cache is returned as is: listing the Custom Game folders to validate it on
     * every lookup costs one directory listing per call, and a library pass makes one call
     * per game. Callers that hold a fresh listing bring the cache up to date with
     * [syncWithFolders] instead.
     */
    @Synchronized
    fun getOrRebuildCache(
        getManualFolders: () -> Set<String>,
        readGameIdFromFile: (File) -> Int?
    ): Map<Int, String> {
        appIdCache?.let { return it }
        return rebuild(getManualFolders(), readGameIdFromFile)
    }

    /**
     * Brings the cache in line with [currentFolders], a listing the caller has just taken.
     * Rebuilds only when the set of folders differs from the one the cache was built from.
     */
    @Synchronized
    fun syncWithFolders(
        currentFolders: Set<String>,
        readGameIdFromFile: (File) -> Int?
    ): Map<Int, String> {
        val existing = appIdCache
        if (existing != null && cacheManualFolders == currentFolders) return existing
        return rebuild(currentFolders, readGameIdFromFile)
    }

    private fun rebuild(folders: Set<String>, readGameIdFromFile: (File) -> Int?): Map<Int, String> {
        val rebuilt = buildCache({ folders }, readGameIdFromFile)
        appIdCache = rebuilt
        cacheManualFolders = folders
        return rebuilt
    }

    /**
     * Invalidates the appId cache, forcing a rebuild on next access.
     * Call this when Custom Game paths change, after deletion, or after manual refresh.
     */
    @Synchronized
    fun invalidate() {
        appIdCache = null
        cacheManualFolders = null
        Timber.tag("CustomGameCache").d("AppId cache invalidated")
    }

    /**
     * Updates the cache with a new entry.
     * Removes any stale entries with the same path but different appId to maintain consistency.
     * Used for incremental updates when scanning new games.
     */
    @Synchronized
    fun addEntry(appId: Int, folderPath: String) {
        val current = appIdCache
        if (current != null) {
            appIdCache = current.toMutableMap().apply {
                // Remove any stale entries with the same path but different appId
                val staleEntries = filter { it.value == folderPath && it.key != appId }.keys
                staleEntries.forEach { remove(it) }
                
                // Add or update the entry with the correct appId
                put(appId, folderPath)
            }
        }
    }

    /**
     * Gets the current cache (without rebuilding).
     * Returns null if cache is not built yet.
     */
    fun getCache(): Map<Int, String>? = appIdCache
}

