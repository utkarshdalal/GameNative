package app.gamenative.neuralscale

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.gamenative.service.SteamService
import app.gamenative.utils.AssetUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Whether the NeuralScale payload really installs from the places the app fetches it from, and
 * whether a bad download can cost a payload that already works.
 *
 * The hosts mirror `SteamService.fetchFileWithFallback` and the name comes from
 * [NeuralScalePayload.ARCHIVE], so bumping [NeuralScalePayload.VERSION] without publishing that
 * archive fails here instead of on a user's first launch. A missing archive, a wrong body or a
 * host that stopped mirroring it is a failure; no network at all is a skip.
 *
 * The upscaler is only as good as this archive: a tree without `dll/` makes `isReady` false and
 * the feature silently off, and a tree without the layer `.so` is a payload that looks installed
 * and dispatches nothing.
 */
@RunWith(RobolectricTestRunner::class)
class NeuralScalePayloadDownloadTest {

    @Test
    fun theArchiveIsPublishedOnBothHosts() {
        assumeNetwork()

        val responses = HOSTS.map { host -> host to head("$host/${NeuralScalePayload.ARCHIVE}") }

        responses.forEach { (host, rsp) ->
            assertEquals("$host did not serve ${NeuralScalePayload.ARCHIVE}", 200, rsp.code)
            assertTrue(
                "$host served a ${rsp.contentType} (${rsp.length} B), not the archive",
                rsp.length >= MIN_ARCHIVE_BYTES,
            )
        }
        assertEquals(
            "the two hosts serve different archives",
            responses[0].second.length,
            responses[1].second.length,
        )

        HOSTS.forEach { host ->
            val magic = firstBytes("$host/${NeuralScalePayload.ARCHIVE}", ZSTD_MAGIC.size)
            assertTrue(
                "$host did not serve a zstd frame (first bytes ${magic.toHex()})",
                magic.contentEquals(ZSTD_MAGIC),
            )
        }
    }

    @Test
    fun theArchiveDownloadsAndInstallsFromTheServer() {
        assumeNetwork()

        val context: Context = ApplicationProvider.getApplicationContext()
        val filesDir = context.filesDir
        val archive = File(filesDir, NeuralScalePayload.ARCHIVE)
        freshPayload(context)

        // Downloaded through the app's own fetch, so a host that 404s, truncates or serves a page
        // instead of the archive fails here; not via the APK asset, which would hide that.
        val progress = mutableListOf<Float>()
        runBlocking {
            SteamService.fetchFile("${HOSTS[0]}/${NeuralScalePayload.ARCHIVE}", archive) {
                progress.add(it)
            }
        }

        val published = head("${HOSTS[0]}/${NeuralScalePayload.ARCHIVE}").length
        assertEquals("the download is not the published archive", published, archive.length())
        assertTrue("the download reported no progress", progress.isNotEmpty())
        assertTrue("the download never completed", progress.max() > 0.99f)

        val installed = NeuralScalePayload.install(archive, filesDir)

        assertEquals(NeuralScalePayload.directory(filesDir), installed)
        assertTrue(
            "the payload carries no dll/, so isReady would refuse it",
            File(installed, "dll").isDirectory,
        )
        val layer = File(installed, "layer/$LAYER_SONAME")
        assertTrue("the payload carries no $LAYER_SONAME", layer.isFile)
        assertEquals(
            "the layer is not an ELF shared object, so the loader could not dlopen it",
            ELF_MAGIC.toList(),
            layer.inputStream().use { it.readNBytes(ELF_MAGIC.size) }.toList(),
        )
        assertEquals(
            NeuralScalePayload.VERSION,
            File(installed, ".payload.version").readText().trim(),
        )
        assertTrue(NeuralScalePayload.isReady(filesDir))
        assertTrue("installing must arm the QuickMenu's ready state", NeuralScalePayload.ready.value)
        assertFalse(
            "the archive should not outlive the install",
            File(filesDir, NeuralScalePayload.ARCHIVE).exists(),
        )
        assertFalse(
            "the staging directory should not outlive the install",
            File(filesDir, "${NeuralScalePayload.directory(filesDir).name}.tmp").exists(),
        )
    }

    @Test
    fun anInstalledPayloadIsNotDownloadedAgain() {
        preparedPayload(ApplicationProvider.getApplicationContext())

        val context: Context = ApplicationProvider.getApplicationContext()
        val progress = mutableListOf<Float>()
        val installed = runBlocking { NeuralScalePayload.ensure(context) { progress.add(it) } }

        assertEquals(NeuralScalePayload.directory(context.filesDir), installed)
        assertTrue("a ready payload must not report download progress", progress.isEmpty())
        assertFalse(File(context.filesDir, NeuralScalePayload.ARCHIVE).exists())
    }

    /**
     * The normal first launch: the archive is in the APK, so `ensure` copies it out and never
     * reaches the network. Copying reports exactly one progress step, which is what tells this
     * apart from a download that also happens to succeed.
     */
    @Test
    fun theBundledArchiveInstallsWithoutTheNetwork() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assumeTrue(
            "No bundled ${NeuralScalePayload.ARCHIVE}: the APK path cannot be checked",
            runCatching { context.assets.open(NeuralScalePayload.ARCHIVE).close() }.isSuccess,
        )
        freshPayload(context)

        val progress = mutableListOf<Float>()
        val installed = runBlocking { NeuralScalePayload.ensure(context) { progress.add(it) } }

        assertEquals(listOf(1.0f), progress)
        assertTrue(File(installed, "dll").isDirectory)
        assertTrue(File(installed, "layer/$LAYER_SONAME").isFile)
        assertTrue(NeuralScalePayload.isReady(context.filesDir))
        assertFalse(
            "the copied archive should not outlive the install",
            File(context.filesDir, NeuralScalePayload.ARCHIVE).exists(),
        )
    }

    /**
     * A truncated or wrong-body download must cost nothing: `install` extracts into a staging
     * directory and only replaces the live one once extraction produced a payload, so the tree a
     * user was already running with keeps working and its own stamp is left alone.
     *
     * The live payload is deliberately an older version — `install` returns early on a ready one,
     * which would never reach the extraction this test is about.
     */
    @Test
    fun aCorruptArchiveKeepsTheInstalledPayload() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val filesDir = context.filesDir
        freshPayload(context)
        val installed = NeuralScalePayload.directory(filesDir)
        File(installed, "dll").mkdirs()
        File(installed, "layer").mkdirs()
        File(installed, "dll/wl_ngx.dll").writeText("previous payload")
        File(installed, ".payload.version").writeText(STALE_VERSION)

        val junk = File(filesDir, NeuralScalePayload.ARCHIVE)
        junk.writeText("not a zstd frame")

        val failure = runCatching { NeuralScalePayload.install(junk, filesDir) }

        assertTrue("a corrupt archive must fail the install", failure.isFailure)
        assertEquals(
            "a failed install must leave the previous tree alone",
            setOf(".payload.version", "dll/wl_ngx.dll"),
            installed.walkTopDown().filter { it.isFile }.map { it.relativeTo(installed).path }.toSet(),
        )
        assertEquals(
            "a failed install must not rewrite the stamp",
            STALE_VERSION,
            File(installed, ".payload.version").readText().trim(),
        )
        assertFalse(
            "a corrupt archive must be dropped, not retried on every launch",
            junk.exists(),
        )
        assertFalse(
            "a failed extract must not leave its staging directory",
            File(filesDir, "${installed.name}.tmp").exists(),
        )
    }

    /// An installed payload with the two things `isReady` reads, and nothing else.
    private fun preparedPayload(context: Context): Context {
        freshPayload(context)
        val installed = NeuralScalePayload.directory(context.filesDir)
        File(installed, "dll").mkdirs()
        File(installed, ".payload.version").writeText(NeuralScalePayload.VERSION)
        return context
    }

    private fun freshPayload(context: Context) {
        File(context.filesDir, NeuralScalePayload.ARCHIVE).delete()
        AssetUtils.deleteTree(NeuralScalePayload.directory(context.filesDir))
        AssetUtils.deleteTree(
            File(context.filesDir, "${NeuralScalePayload.directory(context.filesDir).name}.tmp"),
        )
    }

    /// The response of a `HEAD`, with the length the archive claims and the type it was served as.
    private data class Head(val code: Int, val length: Long, val contentType: String)

    private fun head(url: String): Head {
        val connection = open(url, "HEAD")
        try {
            return Head(
                code = connection.responseCode,
                length = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L,
                contentType = connection.contentType.orEmpty(),
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun firstBytes(url: String, count: Int): ByteArray {
        val connection = open(url, "GET", ranged = true)
        try {
            assertEquals("$url did not serve a range", 206, connection.responseCode)
            return connection.inputStream.readNBytes(count)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, method: String, ranged: Boolean = false): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            if (ranged) setRequestProperty("Range", "bytes=0-${ZSTD_MAGIC.size - 1}")
            instanceFollowRedirects = true
        }

    /// Skips the test on a machine with no network, where the check would say nothing.
    private fun assumeNetwork() {
        val reachable = runCatching { head("${HOSTS[0]}/${NeuralScalePayload.ARCHIVE}").code }.isSuccess
        assumeTrue("No network: the published payload cannot be checked", reachable)
    }

    private fun ByteArray.toHex(): String = joinToString(" ") { "%02x".format(it) }

    private companion object {
        val HOSTS = listOf(
            "https://downloads.gamenative.app",
            "https://pub-9fcd5294bd0d4b85a9d73615bf98f3b5.r2.dev",
        )
        const val LAYER_SONAME = "libVkLayer_gamescope_npu.so"
        /// An older stamp: `install` returns early on a ready payload, so a stale one is what
        /// reaches the extraction path a corrupt archive has to fail.
        const val STALE_VERSION = "20260101.0"
        /// A zstd frame header: the archive is a `.tzst`, and an error page never starts with it.
        val ZSTD_MAGIC = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte())
        /// An ELF header: the layer must be a shared object, not a placeholder. Checked instead of
        /// the file mode -- Robolectric's `Os.chmod` is a shadow that never touches POSIX bits, and
        /// the extractor already chmods every entry 0771 on device.
        val ELF_MAGIC = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
        /// The payload is ~66 MB of shaders, weights and the QNN runtime; a stub or a page is far below this.
        const val MIN_ARCHIVE_BYTES = 32L shl 20
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 20_000
    }
}
