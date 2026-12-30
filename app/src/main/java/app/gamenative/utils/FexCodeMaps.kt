package app.gamenative.utils

import android.content.Context
import android.os.Build
import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import app.gamenative.api.ApiResult
import app.gamenative.api.CodeMapApi
import app.gamenative.data.GameSource
import app.gamenative.optimize.OptimizeIdentity
import com.winlator.container.Container
import com.winlator.contents.ContentsManager
import com.winlator.core.GPUInformation
import com.winlator.core.WineInfo
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/**
 * FEX code maps: the list of guest blocks FEX compiled for one process, written with
 * FEX_ENABLECODECACHINGWIP=1 to AppData/Local/fex-emu/codemap/new/ in the prefix. They are the
 * input to the offline code cache compiler and do not depend on the FEX build that wrote them,
 * so the app uploads them after a session when the container's FEXCore pack supports caching (it ships
 * the offline compiler) and the user has not turned the feature off.
 */
object FexCodeMaps {

    private const val TAG = "FexCodeMaps"
    private const val CODEMAP_DIR = ".wine/drive_c/users/xuser/AppData/Local/fex-emu/codemap/new"
    internal const val ENTRY_BYTES = 12
    internal const val MAX_MAP_BYTES = 32L * 1024 * 1024

    // Kind 1 records (about 1 byte per executed block) may add this much to a map on top of
    // MAX_MAP_BYTES, so they alone never make a map too large to read.
    internal const val MAX_EXECUTED_BLOCK_BYTES = 8L * 1024 * 1024
    internal const val MAX_FILE_BYTES = MAX_MAP_BYTES + MAX_EXECUTED_BLOCK_BYTES

    // A delta over this size after gzip is sent without its kind 1 records.
    private const val MAX_UPLOAD_BYTES = 8L * 1024 * 1024
    private const val MAX_FILES_PER_SESSION = 32

    // Reserved file id that introduces a record instead of a block, and the record kinds.
    internal const val RESERVED_FILE_ID = -1L
    internal const val LOAD_EXTERNAL_LIBRARY = -1
    private const val SET_EXECUTABLE_32 = -18
    private const val SET_EXECUTABLE_64 = -17
    internal const val INDIRECT_BRANCH = -35
    internal const val PAIR_BYTES = 2 * ENTRY_BYTES

    // 0xffffffdc: extension record. After the entry: u8 kind, u8 version, u16 0, u32 payload length, then
    // the payload. FEX pads the record with zero bytes to a multiple of 12; the length includes that
    // padding. A reader skips exactly that many bytes, so it skips a kind, version or length it does not know.
    internal const val EXTENSION = -36
    internal const val EXTENSION_HEADER_BYTES = 8
    internal const val EXTENSION_EXECUTED_BLOCKS = FexExecutedBlocks.KIND
    internal const val EXTENSION_ENTRY_FLAGS = 2
    internal const val EXTENSION_CODE_WRITE = 3
    internal const val EXTENSION_VERSION = 1
    private const val EXTENSION_RUN_COUNTS = 4

    // Kind 8: managed method records, {assembly id u64, method token u32, count u32}.
    internal const val EXTENSION_MANAGED_METHODS = 8

    private const val MANAGED_COUNT_RESEND_FACTOR = 10L
    private const val RUN_COUNTS_LAUNCH_FILE = ".gamenative/fex-codemap-run-counts-launch"
    private const val EXTENSION_PAYLOAD_BYTES = 16

    // Kinds the app reads, deduplicates and merges, as FEX's CodeMapExtensions mask (bit kind - 1). Other
    // kinds, and these kinds at another version, go up unchanged when the server lists their kind.
    internal const val EXECUTED_BLOCKS_BIT = 1 shl (EXTENSION_EXECUTED_BLOCKS - 1)
    internal const val KNOWN_EXTENSIONS =
        EXECUTED_BLOCKS_BIT or (1 shl (EXTENSION_ENTRY_FLAGS - 1)) or (1 shl (EXTENSION_CODE_WRITE - 1))

    // The most executed blocks the sent ledger of one container holds: about 2.2 MB on disk and
    // 4 MB (2 bytes per block) plus about 100 bytes per page in memory while an upload runs. Blocks
    // past it are not sent.
    internal const val MAX_SENT_EXECUTED_BLOCKS = 2 * 1024 * 1024

    private const val SESSIONS_DIR = ".gamenative/fex-codemap-sessions"

    // FILETIME (100 ns since 1601) of the Unix epoch; map names end in the process start as a FILETIME.
    private const val FILETIME_UNIX_EPOCH = 116444736000000000L

    /**
     * A FEXCore pack that can write usable maps and load caches ships its offline compiler next to the
     * DLLs (GameNative series gn-6 and later). Checking for that file is the capability test; no
     * version string is parsed. Bundled upstream packs have no compiler and get nothing.
     */
    @JvmStatic
    fun packSupportsCodeCaches(installDir: File?): Boolean =
        installDir != null && File(installDir, "system32/FEXOfflineCompiler64.exe").isFile

    @JvmStatic
    fun supportsCodeMaps(context: Context, container: Container): Boolean =
        supportsCodeMaps(context, ContentsManager(context), container)

    /**
     * Same check with a caller's [ContentsManager], which has already scanned the installed packs.
     * An arm64ec Wine runs 64-bit code on FEX whatever the container's emulator setting says: that
     * setting only picks the emulator for 32-bit code.
     */
    @JvmStatic
    fun supportsCodeMaps(context: Context, contentsManager: ContentsManager, container: Container): Boolean {
        if (!WineInfo.fromIdentifier(context, contentsManager, container.wineVersion).isArm64EC) return false
        val profile = contentsManager.getProfileByEntryName("fexcore-${container.fexCoreVersion}") ?: return false
        return packSupportsCodeCaches(ContentsManager.getInstallDir(context, profile))
    }

    /** Whether this launch should have FEX write code maps: the user has the upload on and the pack supports it. */
    @JvmStatic
    fun captureEnabled(context: Context, container: Container): Boolean =
        PrefManager.fexCodeMapUploadEnabled && supportsCodeMaps(context, container)

    @JvmStatic
    fun captureEnabled(context: Context, contentsManager: ContentsManager, container: Container): Boolean =
        PrefManager.fexCodeMapUploadEnabled && supportsCodeMaps(context, contentsManager, container)

    fun codeMapDir(container: Container): File = File(container.rootDir, CODEMAP_DIR)

    /** Whether FEX should record indirect branch targets: only once the server has shown it takes them. */
    @JvmStatic
    fun indirectBranchesEnabled(): Boolean = PrefManager.fexCodeMapIndirectAccepted

    /**
     * The CodeMapExtensions mask for FEX: exactly the extension kinds the server has said it takes
     * (bit kind - 1). 0 when there are none: FEX then writes no extension records.
     */
    @JvmStatic
    fun extensionsEnabled(): Int = PrefManager.fexCodeMapExtensions

    private const val CAPTURE_OPTION_PREFIX = "FEX_CODEMAP"
    private const val MAX_CAPTURE_OPTIONS = 16
    private const val MAX_CAPTURE_OPTION_NAME = 64
    private const val MAX_CAPTURE_OPTION_VALUE = 64

    // Set by the app itself from the upload replies; a capture option never overrides them.
    private val APP_CAPTURE_OPTIONS = setOf("FEX_CODEMAPINDIRECTBRANCHES", "FEX_CODEMAPEXTENSIONS")

    /**
     * Extra FEX options for a capture launch, from the server's last upload reply: only names that
     * start with FEX_CODEMAP (upper case, digits, underscores) with short printable ASCII values.
     */
    @JvmStatic
    fun captureOptions(): Map<String, String> = parseCaptureOptions(PrefManager.fexCodeMapCaptureOptions)

    internal fun parseCaptureOptions(stored: String): Map<String, String> {
        if (stored.isEmpty()) return emptyMap()
        val json = runCatching { JSONObject(stored) }.getOrNull() ?: return emptyMap()
        return filterCaptureOptions(json.keys().asSequence().associateWith { json.optString(it) })
    }

    internal fun filterCaptureOptions(options: Map<String, String>): Map<String, String> =
        options.filter { (name, value) -> isCaptureOption(name, value) }.entries.take(MAX_CAPTURE_OPTIONS)
            .associate { it.key to it.value }

    internal fun isCaptureOption(name: String, value: String): Boolean =
        name.length in CAPTURE_OPTION_PREFIX.length + 1..MAX_CAPTURE_OPTION_NAME &&
            name.startsWith(CAPTURE_OPTION_PREFIX) &&
            name !in APP_CAPTURE_OPTIONS &&
            name.all { it in 'A'..'Z' || it in '0'..'9' || it == '_' } &&
            value.length in 1..MAX_CAPTURE_OPTION_VALUE &&
            value.all { it.code in 0x20..0x7e }

    /** Stores a reply's capture options (filtered); a reply without them clears the stored ones. */
    private fun storeCaptureOptions(options: Map<String, String>?) {
        val filtered = filterCaptureOptions(options.orEmpty())
        val stored = if (filtered.isEmpty()) "" else JSONObject(filtered).toString()
        if (stored != PrefManager.fexCodeMapCaptureOptions) PrefManager.fexCodeMapCaptureOptions = stored
    }

    /**
     * Whether FEX records the blocks that ran (kind 1). This bit changes the code FEX generates, so the
     * code caches are built with it too (see FexCodeCaches).
     */
    @JvmStatic
    fun executedBlocksEnabled(): Boolean = (extensionsEnabled() and EXECUTED_BLOCKS_BIT) != 0

    /** Whether FEX records block run counts (kind 4): code run from a code cache records none. */
    fun runCountsEnabled(): Boolean = (extensionsEnabled() and extensionBit(EXTENSION_RUN_COUNTS)) != 0

    /** Whether the server takes managed method records (kind 8). */
    fun managedMethodsEnabled(): Boolean = (extensionsEnabled() and extensionBit(EXTENSION_MANAGED_METHODS)) != 0

    /**
     * Marks the first game launch of a container that records run counts; returns whether this call
     * set the mark. That launch runs without code caches once, so all of its code records them.
     */
    internal fun markFirstRunCountLaunch(marker: File): Boolean {
        marker.parentFile?.mkdirs()
        return marker.createNewFile()
    }

    /** Removes the mark, so the next launch with run counts runs without code caches once more. */
    internal fun clearFirstRunCountLaunch(marker: File): Boolean = marker.delete()

    private fun clearFirstRunCountLaunch(container: Container) {
        runCatching { clearFirstRunCountLaunch(File(container.rootDir, RUN_COUNTS_LAUNCH_FILE)) }
            .onFailure { Timber.tag(TAG).w(it, "Could not clear the first launch with run counts") }
    }

    fun markFirstRunCountLaunch(container: Container): Boolean =
        runCatching { markFirstRunCountLaunch(File(container.rootDir, RUN_COUNTS_LAUNCH_FILE)) }
            .onFailure { Timber.tag(TAG).w(it, "Could not mark the first launch with run counts") }
            .getOrDefault(false)

    internal fun extensionBit(kind: Int): Int = if (kind in 1..31) 1 shl (kind - 1) else 0

    data class MapInfo(
        val mainExe: String,
        val mainFileId: String,
        val bitness: Int,
        val entries: Int,
        val libraries: Int,
        val indirectBranches: Int = 0,
        // Extension records of kind 2 (entry flags) and kind 3 (code writes) at a version the app reads.
        val entryFlags: Int = 0,
        val codeWrites: Int = 0,
        // Extension records of a kind or version the app does not read; they are uploaded unchanged only
        // when the server lists their kind, so in a delta they are the ones passed through.
        val otherExtensions: Int = 0,
        // Kind 1 records (blocks that ran) and the blocks in them, counted once per record.
        val executedBlockRecords: Int = 0,
        val executedBlocks: Int = 0,
        val managedMethods: Int = 0,
    ) {
        val extensions: Int get() = entryFlags + codeWrites + executedBlockRecords + otherExtensions + managedMethods
    }

    /**
     * Walks the map (FEXCore CodeMap): 12-byte entries {file id u64, block offset u32}, little
     * endian. The reserved file id (all ones) introduces a record instead of a block: offset
     * 0xffffffff = library load (u64 file id, NUL-terminated path padded to 4 bytes), offset
     * 0xffffffee / 0xffffffef = the main executable's file id for a 32-bit / 64-bit process,
     * offset 0xffffffdd = indirect branch: {file id, offset} of the jump or call, then of its target,
     * offset 0xffffffdc = extension record (see [EXTENSION]). An extension record cut off at the end of
     * the file ends the map: FEX writes the file in blocks, so the last record can be incomplete.
     * The [MAX_MAP_BYTES] limit applies to the map without its kind 1 records, which can add up to
     * [MAX_EXECUTED_BLOCK_BYTES]. The file name is "<exe>-<fileid>.<time>.bin" (CodeMap::GetBaseFilename).
     */
    fun readInfo(file: File): MapInfo? {
        if (file.length() < 2L * ENTRY_BYTES || file.length() > MAX_FILE_BYTES) return null
        val buf = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var blocks = 0
        var libraries = 0
        var indirectBranches = 0
        var entryFlags = 0
        var codeWrites = 0
        var otherExtensions = 0
        var executedBlockRecords = 0
        var executedBlocks = 0
        var executedBlockBytes = 0L
        var managedMethods = 0
        var mainFileId: Long? = null
        var bitness = 0
        var cutOff = false
        while (buf.remaining() >= ENTRY_BYTES) {
            val fileId = buf.long
            val blockOffset = buf.int
            if (fileId != -1L) {
                blocks++
                continue
            }
            when (blockOffset) {
                -1 -> { // 0xffffffff: library load
                    if (buf.remaining() < 8) return null
                    buf.long
                    var end = buf.position()
                    while (end < buf.limit() && buf.get(end) != 0.toByte()) end++
                    if (end >= buf.limit()) return null
                    val next = (end + 1 + 3) and 3.inv()
                    if (next > buf.limit()) return null // padding cut off: not a complete record
                    buf.position(next)
                    libraries++
                }
                -18, -17 -> { // 0xffffffee / 0xffffffef: main executable
                    if (buf.remaining() < 8) return null
                    mainFileId = buf.long
                    bitness = if (blockOffset == -18) 32 else 64
                }
                INDIRECT_BRANCH -> {
                    if (buf.remaining() < PAIR_BYTES) return null
                    buf.position(buf.position() + PAIR_BYTES)
                    indirectBranches++
                }
                EXTENSION -> {
                    val start = buf.position() - ENTRY_BYTES
                    val ext = readExtension(buf)
                    if (ext == null) {
                        cutOff = true
                        break
                    }
                    if (ext.kind == EXTENSION_EXECUTED_BLOCKS) executedBlockBytes += buf.position() - start
                    when {
                        !ext.known -> otherExtensions++
                        ext.kind == EXTENSION_EXECUTED_BLOCKS -> {
                            executedBlockRecords++
                            executedBlocks += ext.executed!!.blocks
                        }
                        ext.kind == EXTENSION_ENTRY_FLAGS -> entryFlags++
                        ext.kind == EXTENSION_MANAGED_METHODS -> managedMethods++
                        else -> codeWrites++
                    }
                }
                else -> return null
            }
        }
        if ((buf.hasRemaining() && !cutOff) || mainFileId == null) return null
        if (file.length() - executedBlockBytes > MAX_MAP_BYTES || executedBlockBytes > MAX_EXECUTED_BLOCK_BYTES) return null
        if (blocks == 0 && indirectBranches == 0 && entryFlags == 0 && codeWrites == 0 && executedBlockRecords == 0 && otherExtensions == 0 && managedMethods == 0) return null
        return MapInfo(
            mapExe(file), "%016x".format(mainFileId), bitness, blocks, libraries, indirectBranches, entryFlags, codeWrites, otherExtensions,
            executedBlockRecords, executedBlocks, managedMethods,
        )
    }

    /** The executable a map was written for, from its name "<exe>-<fileid>.<time>.bin". */
    internal fun mapExe(map: File): String {
        val base = map.name.removeSuffix(".bin").substringBeforeLast('.')
        return base.substringBeforeLast('-').ifEmpty { base }
    }

    internal const val RECORDER_SUFFIX = ".gnm"

    /** Recorder records attached to [map]: "<map name>.gnm" next to it. */
    internal fun recorderSidecar(map: File) = File(map.parentFile, map.name + RECORDER_SUFFIX)

    /**
     * Appends each recorder file ("<exe>.<time>.gnm") to the sidecar of the newest of [maps] with the same
     * executable, then deletes it. Unmatched recorder files and sidecars without a map are deleted.
     */
    internal fun attachRecorderFiles(dir: File, maps: List<File>) {
        for (f in dir.listFiles { f -> f.isFile && f.name.endsWith(RECORDER_SUFFIX) }.orEmpty()) {
            if (f.name.endsWith(".bin$RECORDER_SUFFIX")) {
                if (!File(dir, f.name.removeSuffix(RECORDER_SUFFIX)).isFile) f.delete()
                continue
            }
            val exe = f.name.removeSuffix(RECORDER_SUFFIX).substringBeforeLast('.')
            val map = maps.filter { mapExe(it).equals(exe, ignoreCase = true) }.maxByOrNull { mapStartMs(it) ?: 0L }
            runCatching { if (map != null) recorderSidecar(map).appendBytes(recorderRecords(f.readBytes())) }
                .onFailure { Timber.tag(TAG).w(it, "Could not attach recorder file ${f.name}") }
            f.delete()
        }
    }

    /** The library load and kind 8 records of a recorder file, up to the first record that does not parse. */
    internal fun recorderRecords(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        forEachRecord(bytes) { fileId, blockOffset, raw ->
            if (fileId == RESERVED_FILE_ID && (blockOffset == LOAD_EXTERNAL_LIBRARY ||
                    (blockOffset == EXTENSION && parseExtension(raw)?.kind == EXTENSION_MANAGED_METHODS))
            ) {
                out.write(raw)
            }
        }
        return out.toByteArray()
    }

    /** [map] with its sidecar's records appended, written to [tmp]; [map] itself when it has none. */
    internal fun withRecorderRecords(map: File, tmp: File): File {
        val sidecar = recorderSidecar(map)
        if (!sidecar.isFile) return map
        val out = ByteArrayOutputStream()
        forEachRecord(map.readBytes()) { _, _, raw -> out.write(raw) }
        out.write(sidecar.readBytes())
        tmp.writeBytes(out.toByteArray())
        return tmp
    }

    /**
     * Uploads every map FEX wrote for this container and deletes the ones the server took.
     * Runs after the game has exited and the environment is down, on an IO thread.
     */
    fun uploadAfterSession(context: Context, container: Container, containerId: String, sessionLengthSec: Int?) {
        if (!captureEnabled(context, container)) return
        val dir = codeMapDir(container)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".bin") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        attachRecorderFiles(dir, files)
        if (files.isEmpty()) return

        // A custom game's maps only feed its own code caches, which have their copies by now.
        if (ContainerUtils.extractGameSourceFromContainerId(containerId) == GameSource.CUSTOM_GAME) {
            files.forEach { it.delete() }
            return
        }

        // Keep the newest few; a backlog from failed uploads must not grow without bound.
        files.drop(MAX_FILES_PER_SESSION).forEach {
            Timber.tag(TAG).w("Dropping old code map ${it.name}: more than $MAX_FILES_PER_SESSION pending")
            it.delete()
        }

        val sent = readSentBlocks(container)
        val sentPairs = readSentPairs(container)
        val sentExtensions = readSentExtensions(container)
        val sentExecuted = readSentExecutedBlocks(container)
        val meta = sessionMeta(context, container, containerId, sessionLengthSec)
        val sessions = sessionsDir(container)
        val fileHashes = FexFileHashes(fileHashesFile(container))
        // Cleared for the rest of the batch on a refusal; the saved preference is written asynchronously.
        var pairsAllowed = indirectBranchesEnabled()
        var extensionsAllowed = extensionsEnabled()
        var extensionsRefused = false
        for (file in files.take(MAX_FILES_PER_SESSION)) {
            // The user may turn the feature off while a batch runs; stop before the next request.
            if (!PrefManager.fexCodeMapUploadEnabled) return
            var delta: File? = null
            var gz: File? = null
            var merged: File? = null
            try {
                merged = File.createTempFile("codemap-", ".merged", context.cacheDir)
                val source = withRecorderRecords(file, merged)
                val info = readInfo(source)
                if (info == null) {
                    Timber.tag(TAG).w("Dropping unreadable code map ${file.name} (${file.length()} B)")
                    file.delete()
                    continue
                }
                // Only blocks this device has never sent go up; FEX re-records cached code as nothing, so
                // with a cache in place a session's map is already just the misses.
                delta = File.createTempFile("codemap-", ".delta", context.cacheDir)
                var newBlocks = writeDelta(source, delta, sent, sentPairs, pairsAllowed, extensionsAllowed, sentExtensions, sentExecuted)
                var deltaInfo = readInfo(delta)
                if (newBlocks == 0 && (deltaInfo?.indirectBranches ?: 0) == 0 && (deltaInfo?.extensions ?: 0) == 0) {
                    Timber.tag(TAG).i(
                        "Code map ${file.name}: ${info.entries} entries, ${info.indirectBranches} indirect branches, " +
                            "${info.extensions} extension records, none new",
                    )
                    file.delete()
                    continue
                }
                if (deltaInfo == null) {
                    Timber.tag(TAG).w("Code map ${file.name}: delta unreadable")
                    file.delete()
                    continue
                }
                gz = File.createTempFile("codemap-", ".gz", context.cacheDir)
                var sha256 = gzipAndHash(delta, gz)
                if (gz.length() > MAX_UPLOAD_BYTES && deltaInfo.executedBlockRecords > 0) {
                    // Too large with the blocks that ran: send the rest of the map without them.
                    Timber.tag(TAG).w("Code map ${file.name}: ${gz.length()} B with ${deltaInfo.executedBlocks} executed blocks; sending it without them")
                    newBlocks = writeDelta(source, delta, sent, sentPairs, pairsAllowed, extensionsAllowed and EXECUTED_BLOCKS_BIT.inv(), sentExtensions)
                    deltaInfo = readInfo(delta)
                    if (deltaInfo == null) {
                        file.delete()
                        continue
                    }
                    sha256 = gzipAndHash(delta, gz)
                }
                val fileMeta = JSONObject(meta.toString()).apply {
                    put("mainExe", deltaInfo.mainExe)
                    put("mainFileId", deltaInfo.mainFileId)
                    put("bitness", deltaInfo.bitness)
                    put("entries", deltaInfo.entries)
                    put("libraries", deltaInfo.libraries)
                    put("indirectBranches", deltaInfo.indirectBranches)
                    put("size", delta.length())
                    put("sha256", sha256)
                    putSessionOptions(this, sessionOptionsFor(sessions, file))
                    val hashes = runCatching {
                        libraryHashes(delta.readBytes(), { FexCodePages.hostFile(container.rootDir, container.drives, it) }, fileHashes)
                    }.onFailure { Timber.tag(TAG).w(it, "Could not hash the libraries of ${file.name}") }.getOrNull()
                    fileHashes.save()
                    if (hashes != null && hashes.length() > 0) put("libraryHashes", hashes)
                }
                when (val result = CodeMapApi.upload(fileMeta, gz)) {
                    is ApiResult.Success -> {
                        Timber.tag(TAG).i(
                            "Uploaded code map ${file.name}: $newBlocks new of ${info.entries} entries, " +
                                "${deltaInfo.indirectBranches} new of ${info.indirectBranches} indirect branches, " +
                                "${deltaInfo.extensions} new of ${info.extensions} extension records, " +
                                "${deltaInfo.executedBlocks} new of ${info.executedBlocks} executed blocks -> ${result.data.key}",
                        )
                        file.delete()
                        appendSentBlocks(container, delta, sent)
                        appendSentPairs(container, delta, sentPairs)
                        appendSentExtensions(container, delta, sentExtensions)
                        appendSentExecutedBlocks(container, delta, sentExecuted)
                        if (result.data.indirectBranches != null && !PrefManager.fexCodeMapIndirectAccepted) {
                            PrefManager.fexCodeMapIndirectAccepted = true
                        }
                        // The batch's maps were written with the earlier setting, so a reply only narrows what it keeps.
                        result.data.extensions?.let { accepted ->
                            if (!extensionsRefused && accepted != PrefManager.fexCodeMapExtensions) PrefManager.fexCodeMapExtensions = accepted
                            extensionsAllowed = extensionsAllowed and accepted
                        }
                        storeCaptureOptions(result.data.captureOptions)
                        if (result.data.resetCapture && runCountsEnabled()) clearFirstRunCountLaunch(container)
                    }
                    is ApiResult.HttpError -> {
                        Timber.tag(TAG).w("Code map ${file.name} rejected: HTTP ${result.code} ${result.message}")
                        if (result.code == 400 && deltaInfo.extensions > 0) {
                            // Kept: the next pass sends it without the extension records.
                            extensionsAllowed = 0
                            extensionsRefused = true
                            PrefManager.fexCodeMapExtensions = 0
                        } else if (result.code == 400 && deltaInfo.indirectBranches > 0) {
                            // Kept: the next pass sends its blocks without the pairs.
                            pairsAllowed = false
                            PrefManager.fexCodeMapIndirectAccepted = false
                        } else if (result.code == 400 || result.code == 413) {
                            // A map the server validated and refused will be refused again; anything else may be transient.
                            file.delete()
                        }
                    }
                    is ApiResult.NetworkError -> {
                        Timber.tag(TAG).w("Code map ${file.name} not uploaded: ${result.exception.message}")
                        // Unreachable server: the rest would only wait out the same timeout. A bad
                        // response for this one map is not a reason to skip the others.
                        if (result.exception is IOException) return
                    }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Code map ${file.name} failed")
            } finally {
                gz?.delete()
                delta?.delete()
                merged?.delete()
            }
        }
    }

    /** Content hashes of the files code maps name, by host path, size and modification time (see [FexFileHashes]). */
    private fun fileHashesFile(container: Container) = File(container.rootDir, ".gamenative/fex-codemap-file-hashes.json")

    private const val MAX_LIBRARY_HASHES = 512

    /**
     * {fileId, size, sha256} for each library a map's load records name, once per file id, at most
     * [MAX_LIBRARY_HASHES]. [resolve] maps the recorded path to the host file; paths it cannot resolve
     * and files [hashes] does not hash are left out.
     */
    internal fun libraryHashes(map: ByteArray, resolve: (String) -> File?, hashes: FexFileHashes): JSONArray {
        val out = JSONArray()
        val seen = HashSet<Long>()
        forEachRecord(map) { fileId, blockOffset, raw ->
            if (fileId != RESERVED_FILE_ID || blockOffset != LOAD_EXTERNAL_LIBRARY || out.length() >= MAX_LIBRARY_HASHES) return@forEachRecord
            val libraryId = ByteBuffer.wrap(raw, ENTRY_BYTES, 8).order(ByteOrder.LITTLE_ENDIAN).long
            if (!seen.add(libraryId)) return@forEachRecord
            val host = resolve(FexCodeCaches.recordPath(raw)) ?: return@forEachRecord
            val sha256 = hashes.sha256(host) ?: return@forEachRecord
            out.put(JSONObject().put("fileId", "%016x".format(libraryId)).put("size", host.length()).put("sha256", sha256))
        }
        return out
    }

    /** Every (file id, block offset) this container has uploaded, as 12-byte records like the maps themselves. */
    internal fun sentBlocksFile(container: Container) = File(container.rootDir, ".gamenative/fex-codemap-sent.bin")

    private fun readSentBlocks(container: Container): HashSet<Long> {
        val set = HashSet<Long>()
        val file = sentBlocksFile(container)
        if (!file.isFile) return set
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= ENTRY_BYTES) {
            set.add(blockKey(buf.long, buf.int))
        }
        // Duplicates from maps that overlapped only inflate the file; rewrite it with each block once.
        val records = bytes.size / ENTRY_BYTES
        if (records > set.size + set.size / 10) {
            runCatching {
                val out = ByteBuffer.allocate(set.size * ENTRY_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                val seen = HashSet<Long>(set.size)
                buf.rewind()
                while (buf.remaining() >= ENTRY_BYTES) {
                    val fileId = buf.long
                    val blockOffset = buf.int
                    if (seen.add(blockKey(fileId, blockOffset))) out.putLong(fileId).putInt(blockOffset)
                }
                file.writeBytes(out.array())
                Timber.tag(TAG).i("Compacted the sent-block file: $records -> ${seen.size} records")
            }.onFailure { Timber.tag(TAG).w(it, "Could not compact the sent-block file") }
        }
        return set
    }

    /** Keys of every block entry in a map (its records are skipped). */
    internal fun blockKeysOf(map: File): Set<Long> {
        val keys = HashSet<Long>()
        forEachRecord(map.readBytes()) { fileId, blockOffset, _ ->
            if (fileId != RESERVED_FILE_ID) keys.add(blockKey(fileId, blockOffset))
        }
        return keys
    }

    /**
     * Appends the block entries of a delta map to the sent-block file (its records are skipped) and
     * adds them to [sent], so the same pass does not send them again from another map.
     */
    private fun appendSentBlocks(container: Container, delta: File, sent: MutableSet<Long>) {
        runCatching {
            val out = ByteArrayOutputStream()
            forEachRecord(delta.readBytes()) { fileId, blockOffset, _ ->
                if (fileId != RESERVED_FILE_ID) {
                    sent.add(blockKey(fileId, blockOffset))
                    out.write(ByteBuffer.allocate(ENTRY_BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(fileId).putInt(blockOffset).array())
                }
            }
            sentBlocksFile(container).apply { parentFile?.mkdirs() }.appendBytes(out.toByteArray())
        }.onFailure { Timber.tag(TAG).w(it, "Could not update the sent-block file") }
    }

    /** Every indirect branch pair this container has uploaded, as 24-byte {site, target} records. */
    internal fun sentPairsFile(container: Container) = File(container.rootDir, ".gamenative/fex-codemap-sent-indirect.bin")

    private fun readSentPairs(container: Container): HashSet<Long> {
        val set = HashSet<Long>()
        val file = sentPairsFile(container)
        if (!file.isFile) return set
        val buf = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= PAIR_BYTES) {
            set.add(pairKey(buf.long, buf.int, buf.long, buf.int))
        }
        return set
    }

    /** Keys of every indirect branch pair in a map. */
    internal fun pairKeysOf(map: File): Set<Long> {
        val keys = HashSet<Long>()
        forEachRecord(map.readBytes()) { fileId, blockOffset, raw ->
            if (fileId == RESERVED_FILE_ID && blockOffset == INDIRECT_BRANCH) keys.add(pairKey(raw))
        }
        return keys
    }

    private fun appendSentPairs(container: Container, delta: File, sent: MutableSet<Long>) {
        runCatching {
            val out = ByteArrayOutputStream()
            forEachRecord(delta.readBytes()) { fileId, blockOffset, raw ->
                if (fileId == RESERVED_FILE_ID && blockOffset == INDIRECT_BRANCH) {
                    sent.add(pairKey(raw))
                    out.write(raw, ENTRY_BYTES, PAIR_BYTES)
                }
            }
            if (out.size() > 0) sentPairsFile(container).apply { parentFile?.mkdirs() }.appendBytes(out.toByteArray())
        }.onFailure { Timber.tag(TAG).w(it, "Could not update the sent indirect branch file") }
    }

    private fun pairKey(record: ByteArray): Long {
        val buf = ByteBuffer.wrap(record, ENTRY_BYTES, PAIR_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        return pairKey(buf.long, buf.int, buf.long, buf.int)
    }

    /** Whether the jump or call of an indirect branch record, or its target, lies in one of [fileIds]. */
    private fun pairTouches(record: ByteArray, fileIds: Set<Long>): Boolean {
        if (fileIds.isEmpty() || record.size < ENTRY_BYTES + PAIR_BYTES) return false
        val buf = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN)
        return buf.getLong(ENTRY_BYTES) in fileIds || buf.getLong(2 * ENTRY_BYTES) in fileIds
    }

    private fun pairKey(siteFileId: Long, siteOffset: Int, targetFileId: Long, targetOffset: Int): Long {
        var key = siteFileId
        key = key * 1_000_003 + siteOffset.toLong().and(0xffffffffL)
        key = key * 1_000_003 + targetFileId
        return key * 1_000_003 + targetOffset.toLong().and(0xffffffffL)
    }

    /**
     * Every extension record this container has uploaded, as 20-byte {file id u64, offset u32, kind u32,
     * bits u32} records. A later record with the same kind, file id and offset goes up again only
     * when it has bits that were not sent.
     */
    internal fun sentExtensionsFile(container: Container) = File(container.rootDir, ".gamenative/fex-codemap-sent-ext.bin")

    private const val SENT_EXTENSION_BYTES = 20

    private fun readSentExtensions(container: Container): HashMap<Long, Int> {
        val sent = HashMap<Long, Int>()
        val file = sentExtensionsFile(container)
        if (!file.isFile) return sent
        runCatching { addSentExtensions(sent, file.readBytes()) }
            .onFailure { Timber.tag(TAG).w(it, "Could not read the sent extension file") }
        return sent
    }

    internal fun addSentExtensions(sent: MutableMap<Long, Int>, ledger: ByteArray) {
        val buf = ByteBuffer.wrap(ledger).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= SENT_EXTENSION_BYTES) {
            val fileId = buf.long
            val offset = buf.int
            val kind = buf.int
            val bits = buf.int
            val key = extensionKey(kind, fileId, offset)
            sent[key] = mergeExtensionBits(kind, sent[key] ?: 0, bits)
        }
    }

    /** The extension records of a map as ledger records: what a successful upload of it adds. */
    internal fun sentExtensionRecordsOf(map: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        forEachRecord(map) { fileId, blockOffset, raw ->
            if (fileId != RESERVED_FILE_ID || blockOffset != EXTENSION) return@forEachRecord
            val ext = parseExtension(raw)?.takeIf { it.known && it.kind != EXTENSION_EXECUTED_BLOCKS } ?: return@forEachRecord
            out.write(
                ByteBuffer.allocate(SENT_EXTENSION_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(ext.fileId).putInt(ext.offset).putInt(ext.kind).putInt(ext.bits).array(),
            )
        }
        return out.toByteArray()
    }

    private fun appendSentExtensions(container: Container, delta: File, sent: MutableMap<Long, Int>) {
        runCatching {
            val records = sentExtensionRecordsOf(delta.readBytes())
            if (records.isEmpty()) return@runCatching
            addSentExtensions(sent, records)
            sentExtensionsFile(container).apply { parentFile?.mkdirs() }.appendBytes(records)
        }.onFailure { Timber.tag(TAG).w(it, "Could not update the sent extension file") }
    }

    /**
     * Every executed block (kind 1) this container has uploaded, as kind 1 records like the ones in
     * the deltas: about 1 byte per block, at most [MAX_SENT_EXECUTED_BLOCKS] blocks.
     */
    internal fun sentExecutedBlocksFile(container: Container) = File(container.rootDir, ".gamenative/fex-codemap-sent-exec.bin")

    private fun readSentExecutedBlocks(container: Container): FexExecutedBlocks.BlockSet {
        val file = sentExecutedBlocksFile(container)
        if (!file.isFile) return FexExecutedBlocks.BlockSet()
        val bytes = runCatching { file.readBytes() }
            .onFailure { Timber.tag(TAG).w(it, "Could not read the sent executed block file") }
            .getOrNull() ?: return FexExecutedBlocks.BlockSet()
        val sent = executedBlocksOf(bytes)
        // Records of several uploads repeat page headers; rewrite the file as one run per file when that saves a quarter.
        if (bytes.size > 64 * 1024) {
            runCatching {
                val compact = sent.encode()
                if (compact.size < bytes.size * 3 / 4) {
                    file.writeBytes(compact)
                    Timber.tag(TAG).i("Compacted the sent executed block file: ${bytes.size} -> ${compact.size} B")
                }
            }.onFailure { Timber.tag(TAG).w(it, "Could not compact the sent executed block file") }
        }
        return sent
    }

    /** The blocks of every kind 1 record in [map], OR-ed. Records that do not decode are skipped. */
    internal fun executedBlocksOf(map: ByteArray): FexExecutedBlocks.BlockSet {
        val set = FexExecutedBlocks.BlockSet()
        forEachRecord(map) { fileId, blockOffset, raw ->
            if (fileId != RESERVED_FILE_ID || blockOffset != EXTENSION) return@forEachRecord
            parseExtension(raw)?.executed?.let { set.add(it) }
        }
        return set
    }

    private fun appendSentExecutedBlocks(container: Container, delta: File, sent: FexExecutedBlocks.BlockSet) {
        runCatching {
            val records = ByteArrayOutputStream()
            forEachRecord(delta.readBytes()) { fileId, blockOffset, raw ->
                if (fileId != RESERVED_FILE_ID || blockOffset != EXTENSION) return@forEachRecord
                val executed = parseExtension(raw)?.executed ?: return@forEachRecord
                sent.add(executed)
                records.write(raw)
            }
            if (records.size() > 0) sentExecutedBlocksFile(container).apply { parentFile?.mkdirs() }.appendBytes(records.toByteArray())
        }.onFailure { Timber.tag(TAG).w(it, "Could not update the sent executed block file") }
    }

    /** Flags and reasons are OR-ed; kind 8 counts (unsigned) keep the largest. */
    internal fun mergeExtensionBits(kind: Int, a: Int, b: Int): Int =
        if (kind == EXTENSION_MANAGED_METHODS) maxOf(a.toUInt(), b.toUInt()).toInt() else a or b

    /** Whether a merged record differs from what was sent: new bits, or a kind 8 count [MANAGED_COUNT_RESEND_FACTOR] times the sent one. */
    internal fun extensionIsNew(kind: Int, bits: Int, sentBits: Int?): Boolean = when {
        sentBits == null -> true
        kind == EXTENSION_MANAGED_METHODS -> bits.toUInt().toLong() >= sentBits.toUInt().toLong() * MANAGED_COUNT_RESEND_FACTOR
        else -> (bits and sentBits.inv()) != 0
    }

    private fun extensionKey(kind: Int, fileId: Long, offset: Int): Long = blockKey(fileId, offset) * 7 + kind

    /**
     * One extension record. [known] is set for a kind, version and length the app reads (kind 2 or 3
     * at [EXTENSION_VERSION] with a 16-byte payload); only then are [fileId], [offset] and [bits] read
     * from the payload. Kind 2 (entry flags): {file id u64, offset u32, flags u32}. Kind 3 (code write):
     * {file id u64, page offset u32, reasons u8, three 0 bytes}. Flags and reasons are bit sets; FEX
     * writes one bit per record, so the records of one entry or page can be OR-ed. Kind 1 (blocks
     * that ran, see [FexExecutedBlocks]) is known only when its payload decodes; [executed] then holds it.
     */
    internal class Extension(
        val kind: Int,
        val version: Int,
        val known: Boolean,
        val fileId: Long,
        val offset: Int,
        val bits: Int,
        val executed: FexExecutedBlocks.Record? = null,
    )

    /**
     * Reads the extension record that starts after the 12-byte entry at [buf]'s position and moves
     * past its payload (the length includes FEX's padding). Returns null when the record is cut off;
     * the position is then not defined. The reserved u16 is not checked.
     */
    internal fun readExtension(buf: ByteBuffer): Extension? {
        if (buf.remaining() < EXTENSION_HEADER_BYTES) return null
        val kind = buf.get().toInt() and 0xff
        val version = buf.get().toInt() and 0xff
        buf.short // reserved, 0
        val payloadBytes = buf.int.toLong() and 0xffffffffL
        if (payloadBytes > buf.remaining()) return null
        val payload = buf.position()
        buf.position(payload + payloadBytes.toInt())
        if (kind == EXTENSION_EXECUTED_BLOCKS) {
            val executed = if (version == FexExecutedBlocks.VERSION) {
                FexExecutedBlocks.decode(buf.array(), buf.arrayOffset() + payload, payloadBytes.toInt())
            } else {
                null
            }
            return if (executed == null) {
                Extension(kind, version, false, 0L, 0, 0)
            } else {
                Extension(kind, version, true, executed.fileId, 0, 0, executed)
            }
        }
        val known = (kind == EXTENSION_ENTRY_FLAGS || kind == EXTENSION_CODE_WRITE || kind == EXTENSION_MANAGED_METHODS) &&
            version == EXTENSION_VERSION && payloadBytes == EXTENSION_PAYLOAD_BYTES.toLong()
        if (!known) return Extension(kind, version, false, 0L, 0, 0)
        val fileId = buf.getLong(payload)
        val offset = buf.getInt(payload + 8)
        val bits = if (kind != EXTENSION_CODE_WRITE) buf.getInt(payload + 12) else buf.get(payload + 12).toInt() and 0xff
        return Extension(kind, version, true, fileId, offset, bits)
    }

    /**
     * Whether [ext] is a kind or version the app does not read, so it is uploaded unchanged when listed:
     * any kind but 1-3, or kind 1-3 at a version other than the one the app reads.
     */
    internal fun isOpaque(ext: Extension): Boolean = when (ext.kind) {
        EXTENSION_EXECUTED_BLOCKS -> ext.version != FexExecutedBlocks.VERSION
        EXTENSION_ENTRY_FLAGS, EXTENSION_CODE_WRITE, EXTENSION_MANAGED_METHODS -> ext.version != EXTENSION_VERSION
        else -> true
    }

    /** The extension record in [raw], a whole record as [forEachRecord] hands it over. */
    internal fun parseExtension(raw: ByteArray): Extension? =
        if (raw.size < ENTRY_BYTES) null else readExtension(ByteBuffer.wrap(raw, ENTRY_BYTES, raw.size - ENTRY_BYTES).order(ByteOrder.LITTLE_ENDIAN))

    /** A version [EXTENSION_VERSION] record of kind 2 or 3 with [bits] as its flags or reasons. */
    internal fun extensionRecord(kind: Int, fileId: Long, offset: Int, bits: Int): ByteArray {
        val buf = ByteBuffer.allocate(ENTRY_BYTES + EXTENSION_HEADER_BYTES + EXTENSION_PAYLOAD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(RESERVED_FILE_ID).putInt(EXTENSION)
        buf.put(kind.toByte()).put(EXTENSION_VERSION.toByte()).putShort(0).putInt(EXTENSION_PAYLOAD_BYTES)
        buf.putLong(fileId).putInt(offset)
        if (kind != EXTENSION_CODE_WRITE) buf.putInt(bits) else buf.put(bits.toByte()).put(0.toByte()).putShort(0)
        return buf.array()
    }

    private class PendingExtension(val kind: Int, val fileId: Long, val offset: Int, var bits: Int)

    /** Mixes a file id and block offset into one set key (file ids are hashes, so the low bits vary). */
    private fun blockKey(fileId: Long, blockOffset: Int): Long = fileId * 31 + blockOffset.toLong().and(0xffffffffL)

    /**
     * Writes [source] to [target] keeping the main executable and library load records but only the
     * blocks not in [sent], and the indirect branch pairs not in [sentPairs] when [keepPairs] is set.
     * Returns the number of blocks written. Library records are kept because the compiler resolves
     * file ids to paths through them.
     *
     * Extension records are kept only for the kinds in [keepExtensions] (bit kind - 1); the others are
     * removed. Kept records of kinds 1-3 at the version the app reads are merged, one record per kind,
     * file id and offset: kind 2 flags and kind 3 reasons are OR-ed. A merged record is written at the
     * end when it is not in [sentExtensions] or has bits that were not sent; one of those kinds and
     * versions that does not parse is removed. A kept record of any other kind or version is copied
     * unchanged, in place, as opaque bytes.
     *
     * Kind 1 records (blocks that ran) are OR-ed per file and page; only blocks not in [sentExecuted]
     * are written, encoded again at the end, while [sentExecuted] stays under [maxSentExecuted].
     *
     * Regions of generated code (kind 9, see [FexGeneratedCode]) are judged on the whole of [source]:
     * a region is sent only when its code was made once and then run, and the kind is in
     * [keepExtensions]. A region that is left out goes with everything that points into it (its
     * blocks, its records, branch pairs from or to it), so a game whose engine compiles as it runs
     * has nothing new to send after every session. A region that is sent has its last record written
     * at the end, and only when the delta holds a block of it: its counters alone are not news.
     */
    internal fun writeDelta(
        source: File,
        target: File,
        sent: Set<Long>,
        sentPairs: Set<Long> = emptySet(),
        keepPairs: Boolean = false,
        keepExtensions: Int = 0,
        sentExtensions: Map<Long, Int> = emptyMap(),
        sentExecuted: FexExecutedBlocks.BlockSet = FexExecutedBlocks.BlockSet(),
        maxSentExecuted: Int = MAX_SENT_EXECUTED_BLOCKS,
    ): Int {
        val bytes = source.readBytes()
        val out = ByteArrayOutputStream(bytes.size)
        var blocks = 0
        val extensions = LinkedHashMap<Long, PendingExtension>()
        val executed = FexExecutedBlocks.BlockSet()
        val keepKinds = keepExtensions
        val scan = FexGeneratedCode.Scan()
        forEachRecordAt(bytes) { fileId, blockOffset, start, end ->
            if (fileId != RESERVED_FILE_ID) {
                scan.entry(fileId, blockOffset)
            } else if (blockOffset == EXTENSION) {
                scan.record(bytes.copyOfRange(start, end))
            }
        }
        val regions = scan.regions((keepKinds and FexGeneratedCode.BIT) != 0)
        val regionsWithBlocks = LinkedHashSet<Long>()
        forEachRecord(bytes) { fileId, blockOffset, raw ->
            if (fileId == RESERVED_FILE_ID && blockOffset == EXTENSION) {
                val ext = parseExtension(raw) ?: return@forEachRecord
                if ((extensionBit(ext.kind) and keepKinds) == 0) return@forEachRecord
                if (ext.kind == FexGeneratedCode.KIND && FexGeneratedCode.parse(raw) != null) return@forEachRecord
                if ((ext.executed != null || ext.known) && ext.fileId in regions.left) return@forEachRecord
                if (ext.executed != null) {
                    executed.add(ext.executed)
                } else if (ext.known) {
                    val pending = extensions.getOrPut(extensionKey(ext.kind, ext.fileId, ext.offset)) {
                        PendingExtension(ext.kind, ext.fileId, ext.offset, 0)
                    }
                    pending.bits = mergeExtensionBits(ext.kind, pending.bits, ext.bits)
                } else if (isOpaque(ext)) {
                    out.write(raw)
                }
                return@forEachRecord
            }
            val keep = when {
                fileId != RESERVED_FILE_ID -> fileId !in regions.left && blockKey(fileId, blockOffset) !in sent
                blockOffset == INDIRECT_BRANCH -> keepPairs && !pairTouches(raw, regions.left) && pairKey(raw) !in sentPairs
                else -> true
            }
            if (keep) {
                out.write(raw)
                if (fileId != RESERVED_FILE_ID) {
                    blocks++
                    if (fileId in regions.sent) regionsWithBlocks.add(fileId)
                }
            }
        }
        for (id in regionsWithBlocks) out.write(regions.sent.getValue(id).record)
        for ((key, ext) in extensions) {
            if (!extensionIsNew(ext.kind, ext.bits, sentExtensions[key])) continue
            out.write(extensionRecord(ext.kind, ext.fileId, ext.offset, ext.bits))
        }
        if (executed.size > 0) out.write(sentExecuted.missingFrom(executed, maxSentExecuted - sentExecuted.size).encode())
        target.writeBytes(out.toByteArray())
        return blocks
    }

    /** Walks a map and hands each entry or record to [visit] with its raw bytes. */
    internal fun forEachRecord(bytes: ByteArray, visit: (fileId: Long, blockOffset: Int, raw: ByteArray) -> Unit) =
        forEachRecordAt(bytes) { fileId, blockOffset, start, end -> visit(fileId, blockOffset, bytes.copyOfRange(start, end)) }

    /** [forEachRecord] without the copy: each entry or record is bytes [start, end) of [bytes]. */
    internal fun forEachRecordAt(bytes: ByteArray, visit: (fileId: Long, blockOffset: Int, start: Int, end: Int) -> Unit) {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= ENTRY_BYTES) {
            val start = buf.position()
            val fileId = buf.long
            val blockOffset = buf.int
            if (fileId == RESERVED_FILE_ID) {
                when (blockOffset) {
                    LOAD_EXTERNAL_LIBRARY -> {
                        if (buf.remaining() < 8) return
                        buf.long
                        var end = buf.position()
                        while (end < buf.limit() && buf.get(end) != 0.toByte()) end++
                        if (end >= buf.limit()) return
                        val next = (end + 1 + 3) and 3.inv()
                        if (next > buf.limit()) return
                        buf.position(next)
                    }
                    SET_EXECUTABLE_32, SET_EXECUTABLE_64 -> {
                        if (buf.remaining() < 8) return
                        buf.long
                    }
                    INDIRECT_BRANCH -> {
                        if (buf.remaining() < PAIR_BYTES) return
                        buf.position(buf.position() + PAIR_BYTES)
                    }
                    EXTENSION -> readExtension(buf) ?: return
                    else -> return
                }
            }
            visit(fileId, blockOffset, start, buf.position())
        }
    }

    private fun sessionMeta(context: Context, container: Container, containerId: String, sessionLengthSec: Int?) = JSONObject().apply {
        put("store", ContainerUtils.extractGameSourceFromContainerId(containerId).name)
        put("gameId", runCatching { ContainerUtils.extractGameIdFromContainerId(containerId) }.getOrDefault(0))
        put("gameName", runCatching { ContainerUtils.resolveGameName(containerId) }.getOrDefault("Unknown"))
        put("fexVersion", container.fexCoreVersion)
        put("deviceModel", Build.MODEL)
        put("deviceManufacturer", Build.MANUFACTURER)
        put("socName", HardwareUtils.getSOCName() ?: JSONObject.NULL)
        put("gpuName", GPUInformation.getRenderer(context)?.takeIf { it.isNotBlank() } ?: "unknown")
        put("androidVersion", Build.VERSION.RELEASE)
        put("appVersion", BuildConfig.VERSION_NAME)
        put("sessionLengthSec", sessionLengthSec ?: JSONObject.NULL)
        put("generatedCodeRule", FexGeneratedCode.RULE)
        val source = ContainerUtils.extractGameSourceFromContainerId(containerId)
        runCatching {
            val install = container.drives?.let { ContainerUtils.getADrivePath(it) }?.let { File(it) }
            OptimizeIdentity.build(source, ContainerUtils.extractGameIdFromContainerId(containerId), install)
        }.getOrNull()?.let { put("storeBuildId", it) }
        container.dxWrapper?.takeIf { it.isNotEmpty() }?.let { put("dxWrapper", it.take(64)) }
        container.graphicsDriver?.takeIf { it.isNotEmpty() }?.let { put("graphicsDriver", it.take(64)) }
    }

    /** Puts the session's FEX preset and options into upload metadata; null for each one not known. */
    internal fun putSessionOptions(meta: JSONObject, fex: JSONObject?) {
        meta.put("fexPreset", fex?.optString("preset")?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
        for ((key, option) in SESSION_OPTIONS) {
            meta.put(key, fex?.optString(option)?.let { if (it == "1") true else if (it == "0") false else null } ?: JSONObject.NULL)
        }
    }

    private fun sessionsDir(container: Container) = File(container.rootDir, SESSIONS_DIR)

    /** Start of the process that wrote [map] in Unix milliseconds, from its name (CodeMap::GetBaseFilename + time). */
    internal fun mapStartMs(map: File): Long? =
        map.name.removeSuffix(".bin").substringAfterLast('.').toLongOrNull()
            ?.let { (it - FILETIME_UNIX_EPOCH) / 10_000 }

    /**
     * The options of the launch that started last before [map]'s process, or null when none is
     * stored (the launch predates this or its file was pruned): never another launch's options.
     */
    internal fun sessionOptionsFor(sessionsDir: File, map: File): JSONObject? {
        val start = mapStartMs(map) ?: return null
        val session = sessionsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> f.name.removeSuffix(".json").toLongOrNull()?.let { it to f } }
            .filter { it.first <= start }
            .maxByOrNull { it.first }
            ?.second ?: return null
        return runCatching { JSONObject(session.readText()) }.getOrNull()
    }

    private val SESSION_OPTIONS = listOf(
        "fexTsoEnabled" to "TSOEnabled",
        "fexVectorTsoEnabled" to "VectorTSOEnabled",
        "fexMemcpySetTsoEnabled" to "MemcpySetTSOEnabled",
        "fexHalfBarrierTsoEnabled" to "HalfBarrierTSOEnabled",
        "fexMultiblock" to "Multiblock",
    )

    /**
     * Stores the FEX preset and memory-ordering options a game launch runs with, so the maps of that
     * session are uploaded with them. [options] are keyed by FEX option name, as in Config.json.
     */
    fun writeSessionConfig(container: Container, preset: String?, options: Map<String, String>) {
        runCatching { writeSessionOptions(sessionsDir(container), System.currentTimeMillis(), preset, options) }
            .onFailure { Timber.tag(TAG).w(it, "Could not store the session's FEX options") }
    }

    /**
     * Writes one launch's options as <startMs>.json. Only the newest few are kept: as many as the
     * maps that can wait for upload, so an older map finds no file rather than a newer launch's.
     */
    internal fun writeSessionOptions(dir: File, startMs: Long, preset: String?, options: Map<String, String>) {
        val json = JSONObject().put("preset", preset ?: "")
        for ((_, option) in SESSION_OPTIONS) options[option]?.let { json.put(option, it) }
        dir.mkdirs()
        File(dir, "$startMs.json").writeText(json.toString())
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
            .sortedByDescending { it.name.removeSuffix(".json").toLongOrNull() ?: 0L }
            .drop(MAX_FILES_PER_SESSION)
            .forEach { it.delete() }
    }

    private fun gzipAndHash(source: File, target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(source).use { input ->
            GZIPOutputStream(FileOutputStream(target)).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
