package app.gamenative.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.gamenative.PrefManager
import app.gamenative.api.ApiResult
import app.gamenative.api.CodePageApi
import app.gamenative.data.GameSource
import com.winlator.container.Container
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPOutputStream

/**
 * Pages of game code that ran are uploaded once. An image named in the session's code maps (a
 * 64-bit PE that is not a Windows, temp or Steam client file) offers the image pages (RVA
 * `[p * 4096, p * 4096 + 4096)`) of its headers and exception directory and, for each recorded block
 * inside an executable section's raw data, the pages of the exception-table function holding it or,
 * without one, the block's page and the next. Only pages with file data behind them are offered.
 *
 * Pages are keyed by unit, not by image: one unit per section with raw data, plus one for the
 * headers. A section unit's id is SHA-256 over u32 VirtualAddress, VirtualSize, SizeOfRawData and
 * its `SizeOfRawData` raw bytes (zeros past the end of the file), exactly that section's share of the
 * image's `codeSha256` (the same over every section but .rsrc and .reloc); the headers unit's id is
 * SHA-256 over "GNHDR" and the first SizeOfHeaders bytes. Unit page `u` is the unit's raw bytes at
 * `[u * 4096, u * 4096 + 4096)`, zero-filled, and lies at RVA `rva + u * 4096`, so an image whose
 * sections do not start on a page boundary is skipped. A section shared by several images is offered
 * and uploaded once, and each image names every unit its offered pages fall in once in a lookup, with
 * an empty bitmap when it has nothing new for it.
 *
 * Offers go to a lookup as bitmaps over unit pages (bit `u` = byte `u >> 3`, mask `1 << (u & 7)`,
 * base64); the pages it answers as needed go up as gzip blobs of at most [MAX_PAGES_PER_UPLOAD]
 * pages: "GNCP", u32 version 1, u32 count, count u32 ascending unit page indices, count x 4096 page
 * bytes, little endian. Pages known to be held are kept per unit id in a state file next to the
 * sent-block file and are never offered again. Runs where code maps are uploaded, for store games, on
 * an unmetered network only; an HTTP error ends the pass with no state change.
 *
 * The list of the game's program files (every `.exe` and `.dll` under the install folder, with its
 * size and PE header fields) is sent once per game build, in the first lookup of a pass, which is
 * made with no images when there is nothing else to send. A fingerprint of the files' paths, sizes
 * and modified times in the state file tells when the build changed; it is stored when an answer
 * names the build.
 */
object FexCodePages {

    private const val TAG = "FexCodePages"
    internal const val PAGE_SIZE = 4096
    internal const val MAX_PAGES_PER_UPLOAD = 2048
    private const val MAX_LOOKUP_IMAGES = 40
    internal const val MAX_LOOKUP_UNITS = 32
    internal const val HEADERS = -1
    private const val BLOB_VERSION = 1
    private const val STATE_FILE = ".gamenative/fex-codepages.json"
    private const val MAX_SECTIONS = 96
    private const val MAX_SIZE_OF_IMAGE = 0x7fffffffL
    private const val MAX_EXCEPTION_BYTES = 64L * 1024 * 1024
    private const val FUNCTION_ENTRY_BYTES = 12
    private const val FUNCTIONS_PER_READ = 64 * 1024
    private const val PE32_PLUS_MAGIC = 0x20b
    private const val EXCEPTION_DIRECTORY = 3
    private const val SCN_MEM_EXECUTE = 0x20000000L
    private const val U32 = 0xffffffffL
    private const val HASH_BUFFER_BYTES = 256 * 1024
    private const val MAX_PROGRAM_FILES = 20000
    internal const val MAX_PROGRAM_PATH_BYTES = 512
    private const val MAX_LOOKUP_BYTES = 4 * 1024 * 1024
    private const val PE32_MAGIC = 0x10b
    private val SKIPPED_IN_IDENTITY = setOf(".rsrc", ".reloc")
    private val HEADERS_PREFIX = "GNHDR".toByteArray(Charsets.US_ASCII)

    /** Candidate image paths and their recorded block offsets by file id, read before the map upload deletes the maps. */
    class Snapshot internal constructor(internal val paths: Map<Long, String>, internal val offsets: Map<Long, IntArray>)

    internal class Section(
        val name: String,
        val virtualAddress: Long,
        val virtualSize: Long,
        val rawSize: Long,
        val rawPointer: Long,
        val executable: Boolean,
    )

    /** RVAs `[rva, rva + length)` read from the file at [fileOffset]; never past the end of the file. */
    internal class RawRange(val rva: Long, val length: Long, val fileOffset: Long) {
        fun contains(address: Long) = address >= rva && address < rva + length
    }

    internal class PeImage(
        val timeDateStamp: Long,
        val sizeOfImage: Long,
        val sizeOfHeaders: Long,
        val exceptionRva: Long,
        val exceptionSize: Long,
        val sections: List<Section>,
        val raw: List<RawRange>,
        val executableRaw: List<RawRange>,
    ) {
        val pageCount: Int get() = ((sizeOfImage + PAGE_SIZE - 1) / PAGE_SIZE).toInt()
    }

    /** The headers ([section] = [HEADERS]) or one section's raw data, as unit pages from RVA [rva]. */
    internal class CodeUnit(val section: Int, val rva: Long, val rawSize: Long, val rawPointer: Long) {
        val pageCount: Int get() = ((rawSize + PAGE_SIZE - 1) / PAGE_SIZE).toInt()
    }

    internal class UnitOffer(val unit: CodeUnit, val id: String, val offer: ByteArray) {
        val offered: Int get() = countBits(offer)
    }

    internal class Candidate(val file: File, val name: String, val pe: PeImage, val codeSha256: String, val units: List<UnitOffer>) {
        val offered: Int get() = units.sumOf { it.offered }
    }

    /** codeSha256 and unit ids of an image; a section id is empty for .rsrc and .reloc, which are hashed only when needed. */
    internal class Identity(val codeSha256: String, val headersId: String, val sectionIds: List<String>)

    /** A `.exe` or `.dll` under the install folder; [path] is relative to it, `/`-separated, case as on disk. */
    internal class ProgramFile(val path: String, val file: File, val size: Long, val modified: Long)

    internal class ProgramHeader(
        val timeDateStamp: Long,
        val sizeOfImage: Long,
        val machine: Int,
        val imageBase: String,
        val characteristics: Int,
        val dllCharacteristics: Int,
    )

    /** A program file as listed; [header] is null for a file that is not a PE image. */
    internal class ProgramEntry(val path: String, val size: Long, val header: ProgramHeader?)

    /** The program files of a game build, in path order, with the fingerprint they were listed under. */
    internal class ProgramList(val fingerprint: String, val mainExe: String?, val files: List<ProgramEntry>) {
        val buildId: String get() = sha256Hex(canonicalText(files))

        fun json(): JSONObject {
            val entries = JSONArray()
            for (entry in files) {
                val item = JSONObject().put("path", entry.path).put("size", entry.size)
                entry.header?.let { h ->
                    item.put("timeDateStamp", h.timeDateStamp)
                        .put("sizeOfImage", h.sizeOfImage)
                        .put("machine", h.machine)
                        .put("imageBase", h.imageBase)
                        .put("characteristics", h.characteristics)
                        .put("dllCharacteristics", h.dllCharacteristics)
                }
                entries.put(item)
            }
            return JSONObject().put("mainExe", mainExe ?: JSONObject.NULL).put("files", entries)
        }
    }

    /**
     * Per container: an install id, cached identities by host path, and the pages held per unit id.
     * Held pages from the image-keyed format are dropped.
     */
    internal class State(val json: JSONObject) {
        init {
            json.remove("held")
        }

        private fun section(key: String): JSONObject = json.optJSONObject(key) ?: JSONObject().also { json.put(key, it) }

        val hashes: JSONObject get() = section("hashes")

        /** Image paths by file id from earlier sessions: a session that loads a code cache writes no record for a covered image. */
        fun paths(): Map<Long, String> {
            val stored = section("paths")
            return stored.keys().asSequence().mapNotNull { key ->
                key.toULongOrNull(16)?.toLong()?.let { it to stored.optString(key) }
            }.toMap()
        }

        fun addPaths(paths: Map<Long, String>) {
            val stored = section("paths")
            for ((fileId, path) in paths) stored.put("%016x".format(fileId), path)
        }

        val installId: String
            get() = json.optString("installId").ifEmpty { UUID.randomUUID().toString().also { json.put("installId", it) } }

        fun held(unitId: String): ByteArray =
            section("heldUnits").optString(unitId).takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                ?: ByteArray(0)

        fun addHeld(unitId: String, pages: ByteArray) {
            if (countBits(pages) == 0) return
            section("heldUnits").put(unitId, encode(or(held(unitId), pages)))
        }

        /** Unit ids a lookup has already listed under the image [codeSha256]. */
        fun reported(codeSha256: String): Set<String> {
            val ids = section("reportedUnits").optJSONArray(codeSha256) ?: return emptySet()
            return (0 until ids.length()).map { ids.optString(it) }.toSet()
        }

        fun addReported(codeSha256: String, unitIds: Collection<String>) {
            val known = reported(codeSha256)
            if (known.containsAll(unitIds)) return
            section("reportedUnits").put(codeSha256, JSONArray((known + unitIds).sorted()))
        }

        val programFingerprint: String get() = json.optString("programFingerprint")

        fun setProgramList(fingerprint: String, buildId: String) {
            json.put("programFingerprint", fingerprint).put("programBuildId", buildId)
        }
    }

    private class Totals(val considered: Int) {
        var units = 0
        var offered = 0
        var needed = 0
        var uploaded = 0
        var bytes = 0L
        var programFiles: Int? = null
    }

    /** Reads the image paths and blocks of the maps FEX wrote this session. Call before [FexCodeMaps.uploadAfterSession]. */
    fun collect(context: Context, container: Container): Snapshot? {
        if (!FexCodeMaps.captureEnabled(context, container)) return null
        return runCatching { collect(FexCodeMaps.codeMapDir(container)) }
            .onFailure { Timber.tag(TAG).w(it, "Could not read the session's code maps") }
            .getOrNull()
    }

    internal fun collect(dir: File): Snapshot {
        val paths = HashMap<Long, String>()
        val blocks = HashMap<Long, FexCodeCaches.Offsets>()
        val maps = dir.listFiles { f -> f.isFile && f.name.endsWith(".bin") }.orEmpty()
        for (map in maps) {
            if (map.length() > FexCodeMaps.MAX_FILE_BYTES) continue
            val bytes = runCatching { map.readBytes() }.getOrNull() ?: continue
            FexCodeMaps.forEachRecord(bytes) { fileId, blockOffset, raw ->
                when {
                    fileId != FexCodeMaps.RESERVED_FILE_ID -> blocks.getOrPut(fileId) { FexCodeCaches.Offsets() }.add(blockOffset)
                    blockOffset == FexCodeMaps.LOAD_EXTERNAL_LIBRARY -> {
                        val path = FexCodeCaches.recordPath(raw)
                        if (isCandidatePath(path)) {
                            paths[ByteBuffer.wrap(raw, FexCodeMaps.ENTRY_BYTES, 8).order(ByteOrder.LITTLE_ENDIAN).long] = path
                        }
                    }
                }
            }
        }
        return Snapshot(paths, paths.keys.associateWith { blocks[it]?.sortedDistinct() ?: IntArray(0) })
    }

    internal fun isCandidatePath(path: String): Boolean {
        val p = path.replace('/', '\\').lowercase(Locale.ROOT)
        if (FexCodeCaches.isWineBuiltin(p)) return false
        if (p.contains("\\temp\\") || p.contains("\\tmp\\")) return false
        return !(p.contains("\\steam\\") && !p.contains("\\steamapps\\"))
    }

    /** Resolves an absolute Windows path, preferring the container's configured drive mapping. */
    internal fun hostPath(containerRoot: File, drives: String?, path: String): File? =
        resolveHostPath(containerRoot, drives, path, preferConfiguredDrive = true)

    /** The host file of a Windows path as FEX records it (`\\??\\c:\\...`), through prefix drive links. */
    internal fun hostFile(containerRoot: File, drives: String?, path: String): File? =
        resolveHostPath(containerRoot, drives, path, preferConfiguredDrive = false)?.takeIf { it.isFile }

    private fun resolveHostPath(
        containerRoot: File,
        drives: String?,
        path: String,
        preferConfiguredDrive: Boolean,
    ): File? {
        val p = path.replace('/', '\\').removePrefix("\\??\\").removePrefix("\\\\?\\")
        if (p.length < 4 || !p[0].isLetter() || p[1] != ':' || p[2] != '\\') return null
        val letter = p[0].lowercaseChar()
        val configuredDrive = drives?.let { all ->
            Container.drivesIterator(all).firstOrNull { it[0].equals(letter.toString(), ignoreCase = true) }?.let { File(it[1]) }
        }
        val prefixDrive = File(containerRoot, ".wine/dosdevices/$letter:").takeIf { it.exists() }
            ?: File(containerRoot, ".wine/drive_c").takeIf { letter == 'c' && it.isDirectory }
        val drive = (if (preferConfiguredDrive) configuredDrive ?: prefixDrive else prefixDrive ?: configuredDrive)
            ?: return null
        return FileUtils.resolveCaseInsensitive(drive, p.substring(3))
    }

    /**
     * Uploads the pages the server lacks for the images in [snapshot], with the blocks of the
     * sent-block file added. Runs after the map upload, on an IO thread; never throws for an HTTP error.
     */
    fun uploadAfterSession(context: Context, container: Container, containerId: String, snapshot: Snapshot?) {
        if (snapshot == null || !FexCodeMaps.captureEnabled(context, container)) return
        val source = ContainerUtils.extractGameSourceFromContainerId(containerId)
        if (source == GameSource.CUSTOM_GAME) return
        if (!isUnmetered(context)) return

        val stateFile = File(container.rootDir, STATE_FILE)
        val state = readState(stateFile)
        val known = withKnownPaths(snapshot, state, FexCodeCaches.imagePaths(container))
        val offsets = withSentBlocks(known, FexCodeMaps.sentBlocksFile(container))
        val candidates = LinkedHashMap<String, Candidate>()
        for ((fileId, path) in known.paths) {
            val file = hostFile(container.rootDir, container.drives, path) ?: continue
            val name = FexCodeCaches.imageName(path).lowercase(Locale.ROOT)
            val candidate = runCatching { plan(file, name, offsets[fileId] ?: IntArray(0), state) }
                .onFailure { Timber.tag(TAG).w(it, "Could not read $name for code pages") }
                .getOrNull() ?: continue
            candidates.putIfAbsent(candidate.codeSha256, candidate)
        }
        pruneHashes(state)
        val programs = ContainerUtils.getADrivePath(container.drives)?.let { File(it) }?.takeIf { it.isDirectory }?.let { dir ->
            runCatching { programList(dir, container.executablePath, state) }
                .onFailure { Timber.tag(TAG).w(it, "Could not list the game's program files") }
                .getOrNull()
        }

        val offering = dedupe(candidates.values.toList())
        if (offering.isEmpty() && programs == null) {
            writeState(stateFile, state)
            Timber.tag(TAG).i("Code pages for ${container.id}: ${candidates.size} images considered, nothing new to offer")
            return
        }
        val base = JSONObject()
            .put("store", source.name)
            .put("gameId", runCatching { ContainerUtils.extractGameIdFromContainerId(containerId) }.getOrDefault(0).toString())
            .put("installId", state.installId)
        val totals = Totals(candidates.size)
        try {
            send(context, base, state, stateFile, offering, programs, totals)
        } finally {
            writeState(stateFile, state)
            Timber.tag(TAG).i(
                "Code pages for ${container.id}: ${totals.considered} images considered, ${totals.units} units, ${totals.offered} pages offered, " +
                    "${totals.needed} needed, ${totals.uploaded} uploaded, ${totals.bytes} B sent" +
                    totals.programFiles?.let { ", build list sent ($it files)" }.orEmpty(),
            )
        }
    }

    private fun send(
        context: Context,
        base: JSONObject,
        state: State,
        stateFile: File,
        offering: List<Candidate>,
        programs: ProgramList?,
        totals: Totals,
    ) {
        totals.units = offering.flatMap { candidate -> candidate.units.map { it.id } }.toSet().size
        totals.offered = offering.sumOf { it.offered }
        val needs = LinkedHashMap<String, ByteArray>()
        for ((index, batch) in lookupBatches(offering, programs).withIndex()) {
            if (!PrefManager.fexCodeMapUploadEnabled) return
            var carried = programs.takeIf { index == 0 }
            var body = lookupBody(base, batch, carried)
            if (carried != null && body.toString().toByteArray(Charsets.UTF_8).size > MAX_LOOKUP_BYTES) {
                Timber.tag(TAG).i("Program file list not sent: the lookup would be over $MAX_LOOKUP_BYTES bytes")
                carried = null
                if (batch.isEmpty()) return
                body = lookupBody(base, batch, null)
            }
            when (val result = CodePageApi.lookup(body)) {
                is ApiResult.Success -> {
                    if (carried != null && applyProgramAnswer(state, carried, result.data)) totals.programFiles = carried.files.size
                    val answered = if (batch.isEmpty()) emptyMap<String, ByteArray>() else applyLookup(state, batch, result.data)
                    if (answered == null) {
                        Timber.tag(TAG).w("Code page lookup answer unreadable")
                        return
                    }
                    writeState(stateFile, state)
                    answered.filterTo(needs) { countBits(it.value) > 0 }
                }
                is ApiResult.HttpError -> {
                    Timber.tag(TAG).w("Code page lookup rejected: HTTP ${result.code} ${result.message}")
                    return
                }
                is ApiResult.NetworkError -> {
                    Timber.tag(TAG).w("Code page lookup failed: ${result.exception.message}")
                    return
                }
            }
        }
        totals.needed = needs.values.sumOf { countBits(it) }

        val sources = HashMap<String, Pair<Candidate, CodeUnit>>()
        offering.forEach { candidate -> candidate.units.forEach { sources.putIfAbsent(it.id, candidate to it.unit) } }
        for ((unitId, need) in needs) {
            val (candidate, unit) = sources[unitId] ?: continue
            RandomAccessFile(candidate.file, "r").use { raf ->
                for (chunk in pagesOf(need, unit.pageCount).asList().chunked(MAX_PAGES_PER_UPLOAD)) {
                    if (!PrefManager.fexCodeMapUploadEnabled) return
                    val pages = chunk.toIntArray()
                    val gz = File.createTempFile("codepages-", ".gz", context.cacheDir)
                    try {
                        val sha256 = writeBlob(raf, unit, pages, gz)
                        val meta = JSONObject(base.toString())
                            .put("unitId", unitId)
                            .put("rva", unit.rva)
                            .put("rawSize", unit.rawSize)
                            .put("pageCount", pages.size)
                            .put("sha256", sha256)
                        totals.bytes += gz.length()
                        when (val result = CodePageApi.upload(meta, gz)) {
                            is ApiResult.Success -> {
                                state.addHeld(unitId, bitmapOf(pages, unit.pageCount))
                                writeState(stateFile, state)
                                totals.uploaded += pages.size
                            }
                            is ApiResult.HttpError -> {
                                Timber.tag(TAG).w("Code pages of ${candidate.name} rejected: HTTP ${result.code} ${result.message}")
                                return
                            }
                            is ApiResult.NetworkError -> {
                                Timber.tag(TAG).w("Code pages of ${candidate.name} not uploaded: ${result.exception.message}")
                                return
                            }
                        }
                    } finally {
                        gz.delete()
                    }
                }
            }
        }
    }

    internal fun lookupImage(candidate: Candidate): JSONObject {
        val units = JSONArray()
        for (offer in candidate.units) {
            units.put(
                JSONObject()
                    .put("id", offer.id)
                    .put("rva", offer.unit.rva)
                    .put("rawSize", offer.unit.rawSize)
                    .put("pages", encode(offer.offer)),
            )
        }
        return JSONObject()
            .put("codeSha256", candidate.codeSha256)
            .put("name", candidate.name)
            .put("timeDateStamp", candidate.pe.timeDateStamp)
            .put("sizeOfImage", candidate.pe.sizeOfImage)
            .put("units", units)
    }

    /** The lookups of a pass by images; one with no images when only [programs] is to be sent. */
    internal fun lookupBatches(offering: List<Candidate>, programs: ProgramList?): List<List<Candidate>> =
        offering.chunked(MAX_LOOKUP_IMAGES).ifEmpty { if (programs != null) listOf(emptyList()) else emptyList() }

    internal fun lookupBody(base: JSONObject, batch: List<Candidate>, programs: ProgramList?): JSONObject {
        val images = JSONArray()
        batch.forEach { images.put(lookupImage(it)) }
        val body = JSONObject(base.toString()).put("images", images)
        if (programs != null) body.put("build", programs.json())
        return body
    }

    /** Records [programs] as sent when the answer names its build; true when it does. */
    internal fun applyProgramAnswer(state: State, programs: ProgramList, response: JSONObject): Boolean {
        val buildId = (response.opt("build") as? String)?.takeIf { it.isNotEmpty() } ?: return false
        if (buildId != programs.buildId) Timber.tag(TAG).w("Build id answered for the program file list differs from the local one")
        state.setProgramList(programs.fingerprint, buildId)
        return true
    }

    /**
     * The program files under [installDir] with their headers, when their fingerprint differs from the
     * one [state] recorded; null when unchanged, empty or over the list limits.
     */
    internal fun programList(installDir: File, executablePath: String, state: State): ProgramList? {
        val found = programFiles(installDir)
        if (found.isEmpty()) return null
        if (found.size > MAX_PROGRAM_FILES || found.any { it.path.toByteArray(Charsets.UTF_8).size > MAX_PROGRAM_PATH_BYTES }) {
            Timber.tag(TAG).i("Program file list not sent: over $MAX_PROGRAM_FILES files or a path over $MAX_PROGRAM_PATH_BYTES bytes")
            return null
        }
        val fingerprint = programFingerprint(found)
        if (fingerprint == state.programFingerprint) return null
        val entries = found.map { ProgramEntry(it.path, it.size, readProgramHeader(it.file)) }
        return ProgramList(fingerprint, mainExe(executablePath, entries), entries)
    }

    /**
     * Regular `.exe` and `.dll` files under [root], symbolic links not followed, sorted by
     * [UTF8_ORDER]; a path with a control character or a backslash is left out. Stops after
     * [MAX_PROGRAM_FILES] + 1 files.
     */
    internal fun programFiles(root: File): List<ProgramFile> {
        val base = root.toPath().toRealPath()
        val found = ArrayList<ProgramFile>()
        Files.walkFileTree(
            base,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val name = file.fileName?.toString().orEmpty()
                    if (attrs.isRegularFile && (name.endsWith(".exe", ignoreCase = true) || name.endsWith(".dll", ignoreCase = true))) {
                        val path = base.relativize(file).joinToString("/")
                        if (path.any { it < ' ' || it == '\\' }) return FileVisitResult.CONTINUE
                        found += ProgramFile(path, file.toFile(), attrs.size(), attrs.lastModifiedTime().toMillis())
                        if (found.size > MAX_PROGRAM_FILES) return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return found.sortedWith(compareBy<ProgramFile, String>(UTF8_ORDER) { it.path })
    }

    /** Unsigned bytewise order of the UTF-8 bytes. */
    internal val UTF8_ORDER = Comparator<String> { a, b ->
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
            if (d != 0) return@Comparator d
        }
        x.size - y.size
    }

    internal fun programFingerprint(files: List<ProgramFile>): String =
        sha256Hex(files.joinToString("") { "${it.path}\t${it.size}\t${it.modified}\n" })

    /** One line per entry: path, size and the six header fields, tab-separated, empty for a non-PE file. */
    internal fun canonicalText(files: List<ProgramEntry>): String = buildString {
        for (entry in files) {
            append(entry.path).append('\t').append(entry.size)
            val h = entry.header
            val fields: List<Any> = if (h == null) {
                List(6) { "" }
            } else {
                listOf(h.timeDateStamp, h.sizeOfImage, h.machine, h.imageBase, h.characteristics, h.dllCharacteristics)
            }
            fields.forEach { append('\t').append(it) }
            append('\n')
        }
    }

    /** The listed path of the launched executable, a path relative to the install folder or on A:, ignoring case. */
    internal fun mainExe(executablePath: String, files: List<ProgramEntry>): String? {
        val path = executablePath.replace('\\', '/')
        val relative = if (path.length >= 3 && path[1] == ':' && path[2] == '/') {
            if (!path[0].equals('A', ignoreCase = true)) return null
            path.substring(3)
        } else {
            path.trimStart('/')
        }
        if (relative.isEmpty()) return null
        return files.firstOrNull { it.path.equals(relative, ignoreCase = true) }?.path
    }

    internal fun readProgramHeader(file: File): ProgramHeader? {
        val head = ByteArray(PAGE_SIZE)
        var length = 0
        file.inputStream().use { input ->
            while (length < head.size) {
                val n = input.read(head, length, head.size - length)
                if (n < 0) break
                length += n
            }
        }
        return programHeader(head, length)
    }

    /** Header fields of a PE image whose headers lie in the first [length] bytes of [head]; null otherwise. */
    internal fun programHeader(head: ByteArray, length: Int): ProgramHeader? {
        if (length < 0x40 || head[0] != 'M'.code.toByte() || head[1] != 'Z'.code.toByte()) return null
        val nt = u32(head, 0x3c)
        if (nt + 24 + 72 > length) return null
        val coff = nt.toInt()
        val optional = coff + 24
        if (u32(head, coff) != 0x00004550L) return null
        val imageBase = when (u16(head, optional)) {
            PE32_MAGIC -> u32(head, optional + 28).toString()
            PE32_PLUS_MAGIC -> ByteBuffer.wrap(head, optional + 24, 8).order(ByteOrder.LITTLE_ENDIAN).long.toULong().toString()
            else -> return null
        }
        return ProgramHeader(
            timeDateStamp = u32(head, coff + 8),
            sizeOfImage = u32(head, optional + 56),
            machine = u16(head, coff + 4),
            imageBase = imageBase,
            characteristics = u16(head, coff + 22),
            dllCharacteristics = u16(head, optional + 70),
        )
    }

    /**
     * [candidates] with a unit listed by several images offering pages under the first of them only,
     * holding the union of every image's offer for it; the others keep it with an empty bitmap so each
     * image still names it. Images with no unit are dropped.
     */
    internal fun dedupe(candidates: List<Candidate>): List<Candidate> {
        val union = HashMap<String, ByteArray>()
        val owner = HashMap<String, Int>()
        candidates.forEachIndexed { index, candidate ->
            for (offer in candidate.units) {
                union[offer.id] = or(union[offer.id] ?: ByteArray(0), offer.offer)
                owner.putIfAbsent(offer.id, index)
            }
        }
        return candidates.mapIndexedNotNull { index, candidate ->
            val units = candidate.units.map {
                UnitOffer(it.unit, it.id, if (owner[it.id] == index) union.getValue(it.id) else ByteArray(it.offer.size))
            }
            if (units.isEmpty()) null else Candidate(candidate.file, candidate.name, candidate.pe, candidate.codeSha256, units)
        }
    }

    /**
     * Records the offered pages a lookup did not ask for as held and the listed units as reported for
     * their images, and returns the needed pages per unit id of [batch] (a unit left out needs none).
     * Null, with nothing changed, for an answer without a unit list or with an entry that does not decode.
     */
    internal fun applyLookup(state: State, batch: List<Candidate>, response: JSONObject): Map<String, ByteArray>? {
        val units = response.optJSONArray("units") ?: return null
        val needById = HashMap<String, ByteArray>()
        for (i in 0 until units.length()) {
            val unit = units.optJSONObject(i) ?: return null
            val need = runCatching { Base64.getDecoder().decode(unit.getString("need")) }.getOrNull() ?: return null
            needById[unit.optString("id")] = need
        }
        val needs = LinkedHashMap<String, ByteArray>()
        for (candidate in batch) {
            for (offer in candidate.units) {
                val need = and(offer.offer, needById[offer.id] ?: ByteArray(0))
                state.addHeld(offer.id, andNot(offer.offer, need))
                needs[offer.id] = or(needs[offer.id] ?: ByteArray(0), need)
            }
            state.addReported(candidate.codeSha256, candidate.units.map { it.id })
        }
        return needs
    }

    /** [snapshot] with the candidate images earlier sessions and the code cache state named; the state keeps them all. */
    internal fun withKnownPaths(snapshot: Snapshot, state: State, cached: Map<Long, String>): Snapshot {
        val paths = cached.filterValues(::isCandidatePath) + state.paths() + snapshot.paths
        state.addPaths(paths)
        return Snapshot(paths, snapshot.offsets)
    }

    internal fun withSentBlocks(snapshot: Snapshot, sentBlocks: File): Map<Long, IntArray> {
        if (!sentBlocks.isFile) return snapshot.offsets
        val sent = HashMap<Long, FexCodeCaches.Offsets>()
        runCatching {
            val buf = ByteBuffer.wrap(sentBlocks.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            while (buf.remaining() >= FexCodeMaps.ENTRY_BYTES) {
                val fileId = buf.long
                val blockOffset = buf.int
                if (fileId in snapshot.paths) sent.getOrPut(fileId) { FexCodeCaches.Offsets() }.add(blockOffset)
            }
        }.onFailure { Timber.tag(TAG).w(it, "Could not read the sent-block file") }
        return snapshot.paths.keys.associateWith { fileId ->
            val merged = FexCodeCaches.Offsets()
            snapshot.offsets[fileId]?.forEach { merged.add(it) }
            sent[fileId]?.let { extra -> for (i in 0 until extra.size) merged.add(extra.values[i]) }
            merged.sortedDistinct()
        }
    }

    /**
     * The image's offer per unit with [state]'s held pages taken out, for the units its offered pages
     * fall in that have pages left or that no lookup has listed for this image yet (with an empty
     * bitmap), at most [MAX_LOOKUP_UNITS]; null when it is not a readable 64-bit PE or a section does
     * not start on a page boundary.
     */
    internal fun plan(file: File, name: String, offsets: IntArray, state: State): Candidate? {
        RandomAccessFile(file, "r").use { raf ->
            val pe = readPe(raf) ?: return null
            if (pe.sections.any { it.virtualAddress % PAGE_SIZE != 0L }) return null
            val entry = cachedIdentity(file, raf, pe, state) ?: return null
            val codeSha256 = entry.getString("codeSha256")
            val reported = state.reported(codeSha256)
            val image = offeredPages(pe, readFunctions(raf, pe), offsets)
            val units = unitPages(pe, image).mapNotNull { (unit, pages) ->
                val id = unitId(raf, pe, entry, unit) ?: return@mapNotNull null
                UnitOffer(unit, id, andNot(pages, state.held(id))).takeIf { it.offered > 0 || id !in reported }
            }.take(MAX_LOOKUP_UNITS)
            return Candidate(file, name, pe, codeSha256, units)
        }
    }

    /** The cached identity entry of [file], computed in one pass over it when missing or stale. */
    private fun cachedIdentity(file: File, raf: RandomAccessFile, pe: PeImage, state: State): JSONObject? {
        val key = file.absolutePath
        val size = file.length()
        val modified = file.lastModified()
        state.hashes.optJSONObject(key)
            ?.takeIf {
                it.optLong("size", -1) == size && it.optLong("modified", -1) == modified &&
                    it.optString("codeSha256").length == 64 && it.optJSONArray("sections")?.length() == pe.sections.size
            }
            ?.let { return it }
        val computed = identity(raf, pe) ?: return null
        val entry = JSONObject()
            .put("size", size)
            .put("modified", modified)
            .put("codeSha256", computed.codeSha256)
            .put("headers", computed.headersId)
            .put("sections", JSONArray(computed.sectionIds))
        state.hashes.put(key, entry)
        return entry
    }

    /** Id of [unit] from the identity [entry]; a section left out of the identity is hashed now and stored there. */
    private fun unitId(raf: RandomAccessFile, pe: PeImage, entry: JSONObject, unit: CodeUnit): String? {
        if (unit.section == HEADERS) return entry.optString("headers").takeIf { it.length == 64 }
        val sections = entry.getJSONArray("sections")
        sections.optString(unit.section).takeIf { it.length == 64 }?.let { return it }
        val id = sectionId(raf, pe.sections[unit.section]) ?: return null
        sections.put(unit.section, id)
        return id
    }

    /** The headers unit and one unit per section with raw data, in section table order. */
    internal fun units(pe: PeImage): List<CodeUnit> {
        val units = ArrayList<CodeUnit>()
        if (pe.sizeOfHeaders > 0) units += CodeUnit(HEADERS, 0, pe.sizeOfHeaders, 0)
        pe.sections.forEachIndexed { index, section ->
            if (section.rawSize > 0) units += CodeUnit(index, section.virtualAddress, section.rawSize, section.rawPointer)
        }
        return units
    }

    /** [imagePages] as unit page bitmaps, for the units holding at least one of them; other pages are dropped. */
    internal fun unitPages(pe: PeImage, imagePages: ByteArray): List<Pair<CodeUnit, ByteArray>> =
        units(pe).mapNotNull { unit ->
            val first = unit.rva / PAGE_SIZE
            val bits = ByteArray(bitmapBytes(unit.pageCount))
            for (page in 0 until unit.pageCount) {
                val imagePage = first + page
                if (imagePage >= pe.pageCount) break
                if (isSet(imagePages, imagePage.toInt())) setBit(bits, page)
            }
            if (countBits(bits) > 0) unit to bits else null
        }

    private fun pruneHashes(state: State) {
        val hashes = state.hashes
        hashes.keys().asSequence().toList().filter { !File(it).isFile }.forEach { hashes.remove(it) }
    }

    /** Headers and section table of a PE32+ image; null for anything else, a 32-bit image included. */
    internal fun readPe(raf: RandomAccessFile): PeImage? {
        val length = raf.length()
        val dos = read(raf, 0, 0x40, length) ?: return null
        if (dos[0] != 'M'.code.toByte() || dos[1] != 'Z'.code.toByte()) return null
        val ntOffset = u32(dos, 0x3c)
        val coff = read(raf, ntOffset, 24, length) ?: return null
        if (u32(coff, 0) != 0x00004550L) return null
        val sectionCount = u16(coff, 6)
        val timeDateStamp = u32(coff, 8)
        val optionalSize = u16(coff, 20)
        if (sectionCount > MAX_SECTIONS || optionalSize < 112) return null
        val optional = read(raf, ntOffset + 24, optionalSize, length) ?: return null
        if (u16(optional, 0) != PE32_PLUS_MAGIC) return null
        val sizeOfImage = u32(optional, 56)
        val sizeOfHeaders = u32(optional, 60)
        if (sizeOfImage == 0L || sizeOfImage > MAX_SIZE_OF_IMAGE) return null
        val directory = 112 + EXCEPTION_DIRECTORY * 8
        val hasExceptions = u32(optional, 108) > EXCEPTION_DIRECTORY && optionalSize >= directory + 8
        val exceptionRva = if (hasExceptions) u32(optional, directory) else 0L
        val exceptionSize = if (hasExceptions) u32(optional, directory + 4) else 0L
        val table = read(raf, ntOffset + 24 + optionalSize, sectionCount * 40, length) ?: return null

        val sections = (0 until sectionCount).map { i ->
            val at = i * 40
            val nameEnd = (0 until 8).firstOrNull { table[at + it] == 0.toByte() } ?: 8
            Section(
                name = String(table, at, nameEnd, Charsets.ISO_8859_1),
                virtualAddress = u32(table, at + 12),
                virtualSize = u32(table, at + 8),
                rawSize = u32(table, at + 16),
                rawPointer = u32(table, at + 20),
                executable = (u32(table, at + 36) and SCN_MEM_EXECUTE) != 0L,
            )
        }
        val raw = ArrayList<RawRange>()
        val executable = ArrayList<RawRange>()
        minOf(sizeOfHeaders, length).takeIf { it > 0 }?.let { raw += RawRange(0, it, 0) }
        for (section in sections) {
            val available = (length - section.rawPointer).coerceIn(0, section.rawSize)
            if (available == 0L) continue
            val range = RawRange(section.virtualAddress, available, section.rawPointer)
            raw += range
            if (section.executable) executable += range
        }
        return PeImage(timeDateStamp, sizeOfImage, sizeOfHeaders, exceptionRva, exceptionSize, sections, raw, executable)
    }

    /** `length` bytes at [rva] as the image would hold them without relocations. */
    internal fun readRva(raf: RandomAccessFile, pe: PeImage, rva: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        val end = rva + length
        for (range in pe.raw) {
            val from = maxOf(rva, range.rva)
            val to = minOf(end, range.rva + range.length)
            if (to <= from) continue
            raf.seek(range.fileOffset + (from - range.rva))
            raf.readFully(out, (from - rva).toInt(), (to - from).toInt())
        }
        return out
    }

    /** Unit page [page]: the unit's raw bytes at `page * 4096`, zeros past its raw size and past the end of the file. */
    internal fun unitPageBytes(raf: RandomAccessFile, unit: CodeUnit, page: Int): ByteArray {
        val out = ByteArray(PAGE_SIZE)
        val start = page.toLong() * PAGE_SIZE
        val take = minOf(PAGE_SIZE.toLong(), unit.rawSize - start, raf.length() - (unit.rawPointer + start))
        if (take > 0) {
            raf.seek(unit.rawPointer + start)
            raf.readFully(out, 0, take.toInt())
        }
        return out
    }

    /** Exception-table functions as `BeginAddress << 32 | EndAddress`, sorted; empty ranges are left out. */
    internal fun readFunctions(raf: RandomAccessFile, pe: PeImage): LongArray {
        val count = (minOf(pe.exceptionSize, MAX_EXCEPTION_BYTES) / FUNCTION_ENTRY_BYTES).toInt()
        val functions = LongArray(count)
        var n = 0
        var index = 0
        while (index < count) {
            val take = minOf(FUNCTIONS_PER_READ, count - index)
            val bytes = readRva(raf, pe, pe.exceptionRva + index.toLong() * FUNCTION_ENTRY_BYTES, take * FUNCTION_ENTRY_BYTES)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            repeat(take) {
                val begin = buf.int.toLong() and U32
                val end = buf.int.toLong() and U32
                buf.int
                if (end > begin && begin < pe.sizeOfImage) functions[n++] = (begin shl 32) or end
            }
            index += take
        }
        return functions.copyOf(n).also { it.sort() }
    }

    /** Index in [functions] of the function holding [rva], or -1. */
    internal fun functionAt(functions: LongArray, rva: Long): Int {
        var lo = 0
        var hi = functions.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if ((functions[mid] ushr 32) <= rva) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return if (found >= 0 && rva < (functions[found] and U32)) found else -1
    }

    internal fun offeredPages(pe: PeImage, functions: LongArray, offsets: IntArray): ByteArray {
        val pageCount = pe.pageCount
        val offered = ByteArray(bitmapBytes(pageCount))
        markRange(offered, pageCount, 0, pe.sizeOfHeaders)
        markRange(offered, pageCount, pe.exceptionRva, pe.exceptionRva + pe.exceptionSize)
        var lastFunction = -1
        for (offset in offsets) {
            val rva = offset.toLong() and U32
            if (pe.executableRaw.none { it.contains(rva) }) continue
            val function = functionAt(functions, rva)
            if (function >= 0) {
                if (function == lastFunction) continue
                lastFunction = function
                markRange(offered, pageCount, functions[function] ushr 32, functions[function] and U32)
            } else {
                val page = rva / PAGE_SIZE * PAGE_SIZE
                markRange(offered, pageCount, page, page + 2L * PAGE_SIZE)
            }
        }
        val backed = ByteArray(offered.size)
        pe.raw.forEach { markRange(backed, pageCount, it.rva, it.rva + it.length) }
        return and(offered, backed)
    }

    /**
     * codeSha256 of the image with the headers id and every identity section's id, all from one pass
     * over the file; null when a section claims more raw data than the file holds.
     */
    internal fun identity(raf: RandomAccessFile, pe: PeImage): Identity? {
        val length = raf.length()
        val code = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_BUFFER_BYTES)
        val ids = MutableList(pe.sections.size) { "" }
        pe.sections.forEachIndexed { index, section ->
            if (section.name in SKIPPED_IN_IDENTITY) return@forEachIndexed
            if (section.rawSize > length) return null
            val own = MessageDigest.getInstance("SHA-256")
            val fields = sectionFields(section)
            code.update(fields)
            own.update(fields)
            feed(raf, section.rawPointer, section.rawSize, buffer, code, own)
            ids[index] = hex(own.digest())
        }
        val headersId = if (pe.sizeOfHeaders <= length) {
            val headers = MessageDigest.getInstance("SHA-256")
            headers.update(HEADERS_PREFIX)
            feed(raf, 0, pe.sizeOfHeaders, buffer, headers)
            hex(headers.digest())
        } else {
            ""
        }
        return Identity(hex(code.digest()), headersId, ids)
    }

    /** Id of one section's unit, streamed from the file; null when it claims more raw data than the file holds. */
    internal fun sectionId(raf: RandomAccessFile, section: Section): String? {
        if (section.rawSize > raf.length()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(sectionFields(section))
        feed(raf, section.rawPointer, section.rawSize, ByteArray(HASH_BUFFER_BYTES), digest)
        return hex(digest.digest())
    }

    private fun sectionFields(section: Section): ByteArray = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(section.virtualAddress.toInt()).putInt(section.virtualSize.toInt()).putInt(section.rawSize.toInt())
        .array()

    /** Feeds [size] bytes of the file at [offset] to every digest, zeros past the end of the file. */
    private fun feed(raf: RandomAccessFile, offset: Long, size: Long, buffer: ByteArray, vararg digests: MessageDigest) {
        val length = raf.length()
        var remaining = size
        var position = offset
        while (remaining > 0 && position < length) {
            raf.seek(position)
            val n = raf.read(buffer, 0, minOf(remaining, buffer.size.toLong(), length - position).toInt())
            if (n <= 0) break
            digests.forEach { it.update(buffer, 0, n) }
            remaining -= n
            position += n
        }
        if (remaining > 0) {
            buffer.fill(0)
            while (remaining > 0) {
                val n = minOf(remaining, buffer.size.toLong()).toInt()
                digests.forEach { it.update(buffer, 0, n) }
                remaining -= n
            }
        }
    }

    /** Writes the gzip blob of [unit]'s [pages] (ascending) to [target]; returns the SHA-256 hex of the gzip bytes. */
    internal fun writeBlob(raf: RandomAccessFile, unit: CodeUnit, pages: IntArray, target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        GZIPOutputStream(DigestOutputStream(BufferedOutputStream(FileOutputStream(target)), digest)).use { gz ->
            val header = ByteBuffer.allocate(12 + pages.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            header.put("GNCP".toByteArray(Charsets.US_ASCII)).putInt(BLOB_VERSION).putInt(pages.size)
            pages.forEach { header.putInt(it) }
            gz.write(header.array())
            pages.forEach { gz.write(unitPageBytes(raf, unit, it)) }
        }
        return hex(digest.digest())
    }

    internal fun bitmapBytes(pageCount: Int): Int = (pageCount + 7) / 8

    internal fun setBit(bits: ByteArray, page: Int) {
        bits[page shr 3] = (bits[page shr 3].toInt() or (1 shl (page and 7))).toByte()
    }

    internal fun isSet(bits: ByteArray, page: Int): Boolean =
        (page shr 3) < bits.size && (bits[page shr 3].toInt() and (1 shl (page and 7))) != 0

    internal fun countBits(bits: ByteArray): Int {
        var count = 0
        for (b in bits) count += Integer.bitCount(b.toInt() and 0xff)
        return count
    }

    /** [a] with the pages of [b] removed, sized like [a]. */
    internal fun andNot(a: ByteArray, b: ByteArray): ByteArray =
        ByteArray(a.size) { i -> (a[i].toInt() and (b.getOrNull(i)?.toInt() ?: 0).inv()).toByte() }

    /** Pages in either, sized like the longer. */
    internal fun or(a: ByteArray, b: ByteArray): ByteArray =
        ByteArray(maxOf(a.size, b.size)) { i -> ((a.getOrNull(i)?.toInt() ?: 0) or (b.getOrNull(i)?.toInt() ?: 0)).toByte() }

    /** Pages in both, sized like [a]. */
    internal fun and(a: ByteArray, b: ByteArray): ByteArray =
        ByteArray(a.size) { i -> (a[i].toInt() and (b.getOrNull(i)?.toInt() ?: 0)).toByte() }

    internal fun pagesOf(bits: ByteArray, pageCount: Int): IntArray {
        val limit = minOf(pageCount, bits.size * 8)
        val pages = IntArray(countBits(bits))
        var n = 0
        for (page in 0 until limit) if (isSet(bits, page)) pages[n++] = page
        return pages.copyOf(n)
    }

    internal fun bitmapOf(pages: IntArray, pageCount: Int): ByteArray =
        ByteArray(bitmapBytes(pageCount)).also { bits -> pages.forEach { if (it in 0 until pageCount) setBit(bits, it) } }

    internal fun encode(bits: ByteArray): String = Base64.getEncoder().encodeToString(bits)

    private fun markRange(bits: ByteArray, pageCount: Int, start: Long, end: Long) {
        if (end <= start || pageCount == 0) return
        val first = start / PAGE_SIZE
        val last = minOf((end - 1) / PAGE_SIZE, pageCount - 1L)
        var page = first
        while (page <= last) {
            setBit(bits, page.toInt())
            page++
        }
    }

    internal fun readState(file: File): State =
        State(runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() })

    private fun writeState(file: File, state: State) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(state.json.toString())
            if (!tmp.renameTo(file)) tmp.delete()
        }.onFailure { Timber.tag(TAG).w(it, "Could not save the code page state") }
    }

    private fun isUnmetered(context: Context): Boolean = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }.getOrDefault(false)

    private fun read(raf: RandomAccessFile, offset: Long, length: Int, fileLength: Long): ByteArray? {
        if (offset < 0 || length < 0 || offset + length > fileLength) return null
        val out = ByteArray(length)
        raf.seek(offset)
        raf.readFully(out)
        return out
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)

    private fun u32(bytes: ByteArray, at: Int): Long =
        ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and U32

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun sha256Hex(text: String): String = hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))
}
