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
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPOutputStream

/**
 * Pages of game code that ran are uploaded once. A page is 4 KiB of a 64-bit PE image at RVA
 * `[p * 4096, p * 4096 + 4096)`, built from the file without relocations: the headers at file
 * offset = RVA, each section's `SizeOfRawData` bytes at `PointerToRawData`, zeros elsewhere and past
 * the end of the file. An image named in the session's code maps (not a Windows, temp or Steam
 * client file) offers the pages of its headers and exception directory and, for each recorded block
 * inside an executable section's raw data, the pages of the exception-table function holding it or,
 * without one, the block's page and the next. Only pages with file data behind them are offered.
 *
 * Offers go to a lookup as bitmaps (bit `p` = byte `p >> 3`, mask `1 << (p & 7)`, base64); the pages
 * it answers as needed go up as gzip blobs of at most [MAX_PAGES_PER_UPLOAD] pages: "GNCP", u32
 * version 1, u32 count, count u32 ascending page indices, count x 4096 page bytes, little endian.
 * Pages known to be held are kept per code identity (`codeSha256`: SHA-256 over every section but
 * .rsrc and .reloc as u32 VirtualAddress, VirtualSize, SizeOfRawData and its raw bytes) in a state
 * file next to the sent-block file and are never offered again. Runs where code maps are uploaded,
 * for store games, on an unmetered network only; an HTTP error ends the pass with no state change.
 */
object FexCodePages {

    private const val TAG = "FexCodePages"
    internal const val PAGE_SIZE = 4096
    internal const val MAX_PAGES_PER_UPLOAD = 2048
    private const val MAX_LOOKUP_IMAGES = 200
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
    private val SKIPPED_IN_IDENTITY = setOf(".rsrc", ".reloc")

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

    internal class Candidate(val file: File, val name: String, val pe: PeImage, val codeSha256: String, val offer: ByteArray) {
        val offered: Int get() = countBits(offer)
    }

    /** Per container: an install id, cached code identities by host path, and the pages held per code identity. */
    internal class State(val json: JSONObject) {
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

        fun held(codeSha256: String): ByteArray =
            section("held").optString(codeSha256).takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                ?: ByteArray(0)

        fun addHeld(codeSha256: String, pages: ByteArray) {
            if (countBits(pages) == 0) return
            val held = held(codeSha256)
            val merged = ByteArray(maxOf(held.size, pages.size)) { i ->
                ((held.getOrNull(i)?.toInt() ?: 0) or (pages.getOrNull(i)?.toInt() ?: 0)).toByte()
            }
            section("held").put(codeSha256, encode(merged))
        }
    }

    private class Totals(val considered: Int) {
        var offered = 0
        var needed = 0
        var uploaded = 0
        var bytes = 0L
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
            if (map.length() > FexCodeMaps.MAX_MAP_BYTES) continue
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

    /** The host file of a Windows path as FEX records it (`\??\c:\...`), through the prefix's drive links, matching case. */
    internal fun hostFile(containerRoot: File, drives: String?, path: String): File? {
        val p = path.replace('/', '\\').removePrefix("\\??\\").removePrefix("\\\\?\\")
        if (p.length < 4 || !p[0].isLetter() || p[1] != ':' || p[2] != '\\') return null
        val letter = p[0].lowercaseChar()
        val drive = File(containerRoot, ".wine/dosdevices/$letter:").takeIf { it.exists() }
            ?: File(containerRoot, ".wine/drive_c").takeIf { letter == 'c' && it.isDirectory }
            ?: drives?.let { all ->
                Container.drivesIterator(all).firstOrNull { it[0].equals(letter.toString(), ignoreCase = true) }?.let { File(it[1]) }
            }
            ?: return null
        return FileUtils.resolveCaseInsensitive(drive, p.substring(3)).takeIf { it.isFile }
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

        val offering = candidates.values.filter { it.offered > 0 }
        if (offering.isEmpty()) {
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
            send(context, base, state, stateFile, offering, totals)
        } finally {
            writeState(stateFile, state)
            Timber.tag(TAG).i(
                "Code pages for ${container.id}: ${totals.considered} images considered, ${totals.offered} pages offered, " +
                    "${totals.needed} needed, ${totals.uploaded} uploaded, ${totals.bytes} B sent",
            )
        }
    }

    private fun send(context: Context, base: JSONObject, state: State, stateFile: File, offering: List<Candidate>, totals: Totals) {
        totals.offered = offering.sumOf { it.offered }
        val needs = ArrayList<Pair<Candidate, ByteArray>>()
        for (batch in offering.chunked(MAX_LOOKUP_IMAGES)) {
            if (!PrefManager.fexCodeMapUploadEnabled) return
            val images = JSONArray()
            batch.forEach { images.put(imageFields(JSONObject(), it).put("pages", encode(it.offer))) }
            when (val result = CodePageApi.lookup(JSONObject(base.toString()).put("images", images))) {
                is ApiResult.Success -> {
                    val answered = applyLookup(state, batch, result.data)
                    if (answered == null) {
                        Timber.tag(TAG).w("Code page lookup answer unreadable")
                        return
                    }
                    writeState(stateFile, state)
                    answered.filterTo(needs) { countBits(it.second) > 0 }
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
        totals.needed = needs.sumOf { countBits(it.second) }

        for ((candidate, need) in needs) {
            RandomAccessFile(candidate.file, "r").use { raf ->
                for (chunk in pagesOf(need, candidate.pe.pageCount).asList().chunked(MAX_PAGES_PER_UPLOAD)) {
                    if (!PrefManager.fexCodeMapUploadEnabled) return
                    val pages = chunk.toIntArray()
                    val gz = File.createTempFile("codepages-", ".gz", context.cacheDir)
                    try {
                        val sha256 = writeBlob(raf, candidate.pe, pages, gz)
                        val meta = imageFields(JSONObject(base.toString()), candidate)
                            .put("pageCount", pages.size)
                            .put("sha256", sha256)
                        totals.bytes += gz.length()
                        when (val result = CodePageApi.upload(meta, gz)) {
                            is ApiResult.Success -> {
                                state.addHeld(candidate.codeSha256, bitmapOf(pages, candidate.pe.pageCount))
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

    private fun imageFields(json: JSONObject, candidate: Candidate): JSONObject = json
        .put("codeSha256", candidate.codeSha256)
        .put("name", candidate.name)
        .put("timeDateStamp", candidate.pe.timeDateStamp)
        .put("sizeOfImage", candidate.pe.sizeOfImage)

    /**
     * Records the offered pages a lookup did not ask for as held and returns each image's needed
     * pages (an image left out needs none). Null, with nothing changed, for an answer without an
     * image list or with an entry that does not decode.
     */
    internal fun applyLookup(state: State, batch: List<Candidate>, response: JSONObject): List<Pair<Candidate, ByteArray>>? {
        val images = response.optJSONArray("images") ?: return null
        val needBySha = HashMap<String, ByteArray>()
        for (i in 0 until images.length()) {
            val image = images.optJSONObject(i) ?: return null
            val need = runCatching { Base64.getDecoder().decode(image.getString("need")) }.getOrNull() ?: return null
            needBySha[image.optString("codeSha256")] = need
        }
        return batch.map { candidate ->
            val need = and(candidate.offer, needBySha[candidate.codeSha256] ?: ByteArray(0))
            state.addHeld(candidate.codeSha256, andNot(candidate.offer, need))
            candidate to need
        }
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

    /** The image's offer with [state]'s held pages taken out; null when it is not a readable 64-bit PE. */
    internal fun plan(file: File, name: String, offsets: IntArray, state: State): Candidate? {
        RandomAccessFile(file, "r").use { raf ->
            val pe = readPe(raf) ?: return null
            val codeSha256 = cachedCodeSha256(file, raf, pe, state) ?: return null
            val offer = andNot(offeredPages(pe, readFunctions(raf, pe), offsets), state.held(codeSha256))
            return Candidate(file, name, pe, codeSha256, offer)
        }
    }

    private fun cachedCodeSha256(file: File, raf: RandomAccessFile, pe: PeImage, state: State): String? {
        val key = file.absolutePath
        val size = file.length()
        val modified = file.lastModified()
        state.hashes.optJSONObject(key)
            ?.takeIf { it.optLong("size", -1) == size && it.optLong("modified", -1) == modified }
            ?.optString("codeSha256")?.takeIf { it.length == 64 }
            ?.let { return it }
        val codeSha256 = codeSha256(raf, pe) ?: return null
        state.hashes.put(key, JSONObject().put("size", size).put("modified", modified).put("codeSha256", codeSha256))
        return codeSha256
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

    internal fun pageBytes(raf: RandomAccessFile, pe: PeImage, page: Int): ByteArray =
        readRva(raf, pe, page.toLong() * PAGE_SIZE, PAGE_SIZE)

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

    /** codeSha256 of the image, streamed from the file; null when a section claims more raw data than the file holds. */
    internal fun codeSha256(raf: RandomAccessFile, pe: PeImage): String? {
        val length = raf.length()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        val fields = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        for (section in pe.sections) {
            if (section.name in SKIPPED_IN_IDENTITY) continue
            if (section.rawSize > length) return null
            fields.clear()
            fields.putInt(section.virtualAddress.toInt()).putInt(section.virtualSize.toInt()).putInt(section.rawSize.toInt())
            digest.update(fields.array())
            var remaining = section.rawSize
            var position = section.rawPointer
            while (remaining > 0 && position < length) {
                raf.seek(position)
                val n = raf.read(buffer, 0, minOf(remaining, buffer.size.toLong(), length - position).toInt())
                if (n <= 0) break
                digest.update(buffer, 0, n)
                remaining -= n
                position += n
            }
            if (remaining > 0) {
                buffer.fill(0)
                while (remaining > 0) {
                    val n = minOf(remaining, buffer.size.toLong()).toInt()
                    digest.update(buffer, 0, n)
                    remaining -= n
                }
            }
        }
        return hex(digest.digest())
    }

    /** Writes the gzip blob of [pages] (ascending) to [target]; returns the SHA-256 hex of the gzip bytes. */
    internal fun writeBlob(raf: RandomAccessFile, pe: PeImage, pages: IntArray, target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        GZIPOutputStream(DigestOutputStream(BufferedOutputStream(FileOutputStream(target)), digest)).use { gz ->
            val header = ByteBuffer.allocate(12 + pages.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            header.put("GNCP".toByteArray(Charsets.US_ASCII)).putInt(BLOB_VERSION).putInt(pages.size)
            pages.forEach { header.putInt(it) }
            gz.write(header.array())
            pages.forEach { gz.write(pageBytes(raf, pe, it)) }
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
}
