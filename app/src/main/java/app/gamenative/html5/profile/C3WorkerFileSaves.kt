package app.gamenative.html5.profile

import app.gamenative.html5.host.Html5DiskPath
import app.gamenative.html5.host.WebViewScreenViewModel
import app.gamenative.html5.packed.C3Bundle
import app.gamenative.html5.packed.PackedArchive
import app.gamenative.html5.packed.ZipPackedArchive
import app.gamenative.runtime.WebViewContainer
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.apache.commons.compress.archivers.zip.ZipFile
import timber.log.Timber

internal object C3WorkerFileSaves {
    private const val TAG = "C3WorkerFileSaves"
    private const val MAX_SCRIPT_BYTES = 32L * 1024 * 1024

    private val WORKER_ON = Regex("""(?:enableWorker\s*=|useWorker\s*:)\s*(?:true\b|!0)""")
    private val FILE_WRITE = Regex("""C3\.Plugins\.NodeWebkit\.Acts\.(?:Write|Append)\w*File\b""")
    private val MAIN_SCRIPTS = listOf("scripts/main.js", "scripts/c3main.js", "c3main.js")
    private val RUNTIME_SCRIPTS = listOf("scripts/c3runtime.js", "c3runtime.js")

    val overrides = PatchOverrides(
        patches = listOf(
            Patch.ResponseBodyReplace(
                pathPattern = """(scripts/(c3runtime|main|c3main)|c3runtime|c3main)\.js$""",
                find = "exportType:\"html5\"",
                replace = "exportType:\"nwjs\"",
            ),
        ),
        saves = SaveSpec(sync = SaveSyncSpec(mechanism = "opfs-mirror", pcOrigin = "file://")),
        workerShim = true,
    )

    private val cache = ConcurrentHashMap<String, Boolean>()

    fun matches(mainJs: String?, runtimeJs: String?): Boolean =
        mainJs != null && runtimeJs != null &&
            WORKER_ON.containsMatchIn(mainJs) && FILE_WRITE.containsMatchIn(runtimeJs)

    fun appliesTo(appId: String): Boolean = runCatching {
        val container = WebViewScreenViewModel.slugFromAppId(appId)?.let { WebViewContainer.load(it) }
            ?: return false
        appliesTo(container.installPath, container.webRoot)
    }.getOrDefault(false)

    fun appliesTo(installPath: String, webRoot: String): Boolean {
        val anchor = if (PackedArchive.isPackedWebRoot(webRoot)) {
            File(installPath, webRoot.substringAfter(':'))
        } else {
            File(installPath, webRoot)
        }
        val key = "${anchor.absolutePath}|${anchor.lastModified()}|${anchor.length()}"
        return cache.getOrPut(key) {
            runCatching { scan(installPath, webRoot) }
                .onFailure { Timber.tag(TAG).w(it, "scan failed for %s", anchor.absolutePath) }
                .getOrDefault(false)
                .also { Timber.tag(TAG).i("worker file saves=%s for %s", it, anchor.absolutePath) }
        }
    }

    private fun scan(installPath: String, webRoot: String): Boolean = when {
        webRoot.startsWith(PackedArchive.ZIP_PREFIX) -> {
            val zip = File(installPath, webRoot.removePrefix(PackedArchive.ZIP_PREFIX))
            ZipPackedArchive(ZipFile.builder().setFile(zip).get()).use { archive -> hasSignals { archive.readScript(it) } }
        }
        webRoot.startsWith(PackedArchive.C3_BUNDLE_PREFIX) -> {
            val bundle = File(installPath, webRoot.removePrefix(PackedArchive.C3_BUNDLE_PREFIX))
            C3Bundle.open(bundle).use { archive -> hasSignals { archive.readScript(it) } }
        }
        else -> {
            val root = File(installPath, webRoot)
            hasSignals { name ->
                Html5DiskPath.resolveCaseInsensitive(root, name)
                    ?.takeIf { it.isFile && it.length() <= MAX_SCRIPT_BYTES }
                    ?.readText()
            }
        }
    }

    private fun hasSignals(read: (String) -> String?): Boolean {
        val main = MAIN_SCRIPTS.firstNotNullOfOrNull(read) ?: return false
        if (!WORKER_ON.containsMatchIn(main)) return false
        val runtime = RUNTIME_SCRIPTS.firstNotNullOfOrNull(read) ?: return false
        return FILE_WRITE.containsMatchIn(runtime)
    }

    private fun PackedArchive.readScript(name: String): String? {
        val size = size(name) ?: return null
        if (size > MAX_SCRIPT_BYTES) return null
        return open(name)?.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
