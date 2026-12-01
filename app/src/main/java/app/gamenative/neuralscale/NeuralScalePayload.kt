package app.gamenative.neuralscale

import android.content.Context
import app.gamenative.service.SteamService
import app.gamenative.utils.AssetUtils
import com.winlator.core.FileUtils
import com.winlator.core.TarCompressorUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

private const val MODE_0755 = 493

object NeuralScalePayload {
    const val VERSION = "20261130.1"
    const val ARCHIVE = "neuralscale-$VERSION.tzst"

    private const val STAMP = ".payload.version"
    private const val DIR = "neuralscale"

    fun directory(filesDir: File): File = File(filesDir, DIR)

    fun isReady(filesDir: File): Boolean {
        val dir = directory(filesDir)
        return File(dir, "dll").isDirectory &&
            runCatching { File(dir, STAMP).readText().trim() }.getOrNull() == VERSION
    }

    suspend fun ensure(context: Context, onProgress: (Float) -> Unit = {}): File =
        withContext(Dispatchers.IO) { prepare(context, onProgress) }

    @JvmStatic
    fun installBlocking(context: Context): Boolean =
        runCatching { prepare(context) }.isSuccess

    private fun prepare(context: Context, onProgress: (Float) -> Unit = {}): File {
        val filesDir = context.filesDir
        if (isReady(filesDir)) return directory(filesDir)
        val archive = File(filesDir, ARCHIVE)
        if (!archive.isFile || archive.length() == 0L) {
            archive.delete()
            if (copyFromAssets(context, archive)) {
                onProgress(1.0f)
            } else {
                try {
                    runBlocking { SteamService.fetchFileWithFallback(ARCHIVE, archive, context, onProgress) }
                } catch (e: Exception) {
                    archive.delete()
                    throw e
                }
            }
        }
        return install(archive, filesDir)
    }

    private fun copyFromAssets(context: Context, dest: File): Boolean {
        val assets = context.assets
        val present = runCatching { assets.open(ARCHIVE).close() }.isSuccess
        if (!present) return false
        return runCatching {
            assets.open(ARCHIVE).use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        }
            .onFailure {
                Timber.w(it, "Failed to copy $ARCHIVE from assets")
                dest.delete()
            }
            .isSuccess
    }

    @Synchronized
    internal fun install(archive: File, filesDir: File): File {
        val target = directory(filesDir)
        if (isReady(filesDir)) return target
        val tempDir = File(target.parentFile, "${target.name}.tmp")
        AssetUtils.deleteTree(tempDir)
        tempDir.mkdirs()
        if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, archive, tempDir)) {
            AssetUtils.deleteTree(tempDir)
            archive.delete()
            error("Failed to extract $ARCHIVE")
        }
        tempDir.walkTopDown().filter { it.isFile && it.name.endsWith(".so") }.forEach {
            runCatching { FileUtils.chmod(it, MODE_0755) }
        }
        File(tempDir, STAMP).writeText(VERSION)
        AssetUtils.deleteTree(target)
        if (!tempDir.renameTo(target)) {
            AssetUtils.deleteTree(tempDir)
            error("Failed to promote $ARCHIVE")
        }
        archive.delete()
        Timber.i("NeuralScale payload $VERSION ready at ${target.absolutePath}")
        return target
    }
}
