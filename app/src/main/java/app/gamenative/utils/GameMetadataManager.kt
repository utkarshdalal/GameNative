package app.gamenative.utils

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import timber.log.Timber
import org.json.JSONObject

/**
 * Data class representing the metadata stored in a .gamenative file.
 * This metadata is used for all game sources (Custom Games, Steam, etc.).
 */
data class GameMetadata(
    val appId: Int,
    val steamgriddbFetched: Boolean = false,
    val releaseDate: Long? = null,
    val customName: String? = null,
    val containerCustomCoverType: Int? = null
)

/**
 * Utility for reading and writing game metadata to/from .gamenative files.
 * Consolidates all game metadata (appId, SteamGridDB fetch status, release date) into a single JSON file.
 * Works for all game sources (Custom Games, Steam, and future sources).
 */
object GameMetadataManager {
    private const val FILE_NAME = ".gamenative"
    private const val CUSTOM_NAME = "custom.container.name"
    private const val CUSTOM_NAME_ENABLED = "custom.container.name.enabled"

    /**
     * Reads metadata from the .gamenative file in the given folder.
     * Returns null if the file doesn't exist or is invalid.
     */
    fun read(folder: File): GameMetadata? {
        val gamenativeFile = File(folder, FILE_NAME)
        if (!gamenativeFile.exists() || !gamenativeFile.isFile) {
            return null
        }

        return try {
            val content = gamenativeFile.readText().trim()
            if (content.isEmpty()) {
                return null
            }
            
            // Try to parse as JSON
            try {
                val json = JSONObject(content)
                
                // Handle legacy format: if it's just a number, treat it as appId only
                if (json.length() == 1 && json.has("appId")) {
                    val appId = json.optInt("appId", -1)
                    if (appId > 0) {
                        return GameMetadata(appId = appId)
                    }
                }
                
                // Parse full metadata
                val appId = json.optInt("appId", -1)
                if (appId <= 0) {
                    return null
                }
                
                val steamgriddbFetched = json.optBoolean("steamgriddbFetched", false)
                val releaseDate = json.optLong("releaseDate", -1).takeIf { it > 0 }
                
                GameMetadata(
                    appId = appId,
                    steamgriddbFetched = steamgriddbFetched,
                    releaseDate = releaseDate,
                    customName = json.optString(CUSTOM_NAME).trim()
                        .takeIf { json.optBoolean(CUSTOM_NAME_ENABLED) && it.isNotEmpty() },
                    containerCustomCoverType = json.optInt("containerCustomCoverType", -1).takeIf { it in 0..2 },
                )
            } catch (e: Exception) {
                // If not JSON, try parsing as plain integer (legacy format)
                val appId = content.toIntOrNull()?.takeIf { it > 0 }
                if (appId != null) {
                    return GameMetadata(appId = appId)
                }
                null
            }
        } catch (e: Exception) {
            Timber.tag("GameMetadataManager").w(e, "Failed to read .gamenative file: ${gamenativeFile.absolutePath}")
            null
        }
    }

    /**
     * Writes metadata to the .gamenative file in the given folder.
     * Merges with existing metadata if the file already exists.
     */
    @Synchronized
    fun write(folder: File, metadata: GameMetadata): Boolean {
        val gamenativeFile = File(folder, FILE_NAME)
        return try {
            // Read existing metadata to merge
            val existing = read(folder)
            val merged = existing?.let { existingMetadata ->
                GameMetadata(
                    appId = metadata.appId, // appId always takes precedence
                    steamgriddbFetched = metadata.steamgriddbFetched || existingMetadata.steamgriddbFetched,
                    releaseDate = metadata.releaseDate ?: existingMetadata.releaseDate,
                    customName = metadata.customName ?: existingMetadata.customName,
                    containerCustomCoverType = metadata.containerCustomCoverType ?: existingMetadata.containerCustomCoverType
                )
            } ?: metadata
            
            val json = if (gamenativeFile.isFile) {
                runCatching { JSONObject(gamenativeFile.readText()) }.getOrElse { JSONObject() }
            } else {
                JSONObject()
            }
            json.apply {
                put("appId", merged.appId)
                if (merged.steamgriddbFetched) {
                    put("steamgriddbFetched", true)
                }
                if (merged.releaseDate != null) {
                    put("releaseDate", merged.releaseDate)
                }
                if (merged.customName != null) {
                    if (merged.customName.isBlank()) remove(CUSTOM_NAME) else put(CUSTOM_NAME, merged.customName)
                    put(CUSTOM_NAME_ENABLED, merged.customName.isNotBlank())
                }
                merged.containerCustomCoverType?.let { put("containerCustomCoverType", it) }
            }
            
            val pending = Files.createTempFile(folder.toPath(), ".gamenative-", ".tmp")
            try {
                pending.toFile().writeText(json.toString())
                Files.move(pending, gamenativeFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(pending)
            }
            Timber.tag("GameMetadataManager").d("Wrote metadata to ${gamenativeFile.absolutePath}: appId=${merged.appId}, fetched=${merged.steamgriddbFetched}, releaseDate=${merged.releaseDate}")
            true
        } catch (e: Exception) {
            Timber.tag("GameMetadataManager").w(e, "Failed to write .gamenative file: ${gamenativeFile.absolutePath}")
            false
        }
    }

    /**
     * Updates specific fields in the metadata without overwriting others.
     * If appId is not provided and no existing metadata exists, the update will fail.
     * For new metadata, use write() instead.
     */
    fun update(folder: File, appId: Int? = null, steamgriddbFetched: Boolean? = null, releaseDate: Long? = null) {
        val existing = read(folder)
        val finalAppId = appId ?: existing?.appId
        if (finalAppId == null) {
            Timber.tag("GameMetadataManager").w("Cannot update metadata: no appId provided and no existing metadata found for ${folder.absolutePath}")
            return
        }
        
        val updated = GameMetadata(
            appId = finalAppId
        ).let { base ->
            base.copy(
                steamgriddbFetched = steamgriddbFetched ?: existing?.steamgriddbFetched ?: false,
                releaseDate = releaseDate ?: existing?.releaseDate
            )
        }
        write(folder, updated)
    }

    /**
     * Gets the appId from metadata.
     * Returns null if the metadata doesn't exist or doesn't contain a valid appId.
     */
    fun getAppId(folder: File): Int? {
        return read(folder)?.appId
    }

    /**
     * Checks if SteamGridDB images have been fetched for this game.
     */
    fun isSteamGridDBFetched(folder: File): Boolean {
        return read(folder)?.steamgriddbFetched ?: false
    }

    /**
     * Gets the release date from metadata.
     */
    fun getReleaseDate(folder: File): Long? {
        return read(folder)?.releaseDate
    }
}

