package app.gamenative.utils

import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * SHA-256 of whole files, cached in [cacheFile] by absolute path with the size and modification time
 * they were hashed at, so a file is read again only after it changes. Not thread safe; one upload
 * pass uses one instance on an IO thread.
 */
internal class FexFileHashes(private val cacheFile: File) {

    private val entries: JSONObject =
        runCatching { if (cacheFile.isFile) JSONObject(cacheFile.readText()) else null }.getOrNull() ?: JSONObject()
    private var changed = false

    /** Files hashed (read in full) by this instance; cache hits do not count. */
    var hashed = 0
        private set

    /** The file's SHA-256 as lowercase hex; null when it is not a readable file or is over [MAX_FILE_BYTES]. */
    fun sha256(file: File): String? {
        if (!file.isFile) return null
        val key = file.absolutePath
        val size = file.length()
        val modified = file.lastModified()
        entries.optJSONObject(key)
            ?.takeIf { it.optLong("size", -1) == size && it.optLong("modified", -1) == modified }
            ?.optString("sha256")?.takeIf { it.length == 64 }
            ?.let { return it }
        if (size > MAX_FILE_BYTES) return null
        val hash = runCatching { hashFile(file) }
            .onFailure { Timber.tag(TAG).w(it, "Could not hash ${file.name}") }
            .getOrNull() ?: return null
        hashed++
        entries.put(key, JSONObject().put("size", size).put("modified", modified).put("sha256", hash))
        changed = true
        return hash
    }

    /** Writes the cache when it changed, without entries for files that are gone. */
    fun save() {
        if (!changed) return
        runCatching {
            entries.keys().asSequence().toList().filter { !File(it).isFile }.forEach { entries.remove(it) }
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(entries.toString())
            changed = false
        }.onFailure { Timber.tag(TAG).w(it, "Could not write the file hash cache") }
    }

    private fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "FexFileHashes"
        internal const val MAX_FILE_BYTES = 4L * 1024 * 1024 * 1024
    }
}
