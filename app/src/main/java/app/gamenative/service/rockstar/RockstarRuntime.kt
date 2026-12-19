package app.gamenative.service.rockstar

import android.content.Context
import java.io.File
import timber.log.Timber

/**
 * The Social Club runtime the game's own library needs. Rockstar ships its installer with every
 * title as a 7z self-extractor under Redistributables; the x64 payload is unpacked into the prefix
 * by the bundled decoder, so nothing runs under Wine and nothing is downloaded.
 */
object RockstarRuntime {
    const val SOCIAL_CLUB_DIR = "Program Files/Rockstar Games/Social Club"
    const val SOCIAL_CLUB_X86_DIR = "Program Files (x86)/Rockstar Games/Social Club"
    private val installers = listOf("Redistributables/Social-Club-Setup.exe", "Installers/Social-Club-Setup.exe")
    private val signature = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)

    fun interface Extractor {
        /** Unpacks the payload at one archive offset into [stage]; false when no archive is there. */
        fun extract(installer: File, offset: Long, stage: File, onProgress: (Float) -> Unit): Boolean
    }

    fun socialClubDir(prefixDriveC: File) = File(prefixDriveC, SOCIAL_CLUB_DIR)

    fun socialClubX86Dir(prefixDriveC: File) = File(prefixDriveC, SOCIAL_CLUB_X86_DIR)

    fun isInstalled(prefixDriveC: File) = File(socialClubDir(prefixDriveC), "socialclub.dll").isFile

    fun installer(installDir: File): File? =
        listOf(installDir, RockstarHelperArchive.titleDir(installDir)).distinct()
            .flatMap { dir -> installers.map { File(dir, it) } }
            .firstOrNull { it.isFile }

    /**
     * [verified] is the newest Social Club build the helper has signed in with. When the game ships a
     * later one and another game on this device already runs a verified build, the new prefix gets
     * that build, so a launcher update on Rockstar's side does not stop a game that was just installed.
     */
    fun install(context: Context, installer: File, prefixDriveC: File, verified: String? = null, onProgress: (Float) -> Unit = {}) =
        install(installer, prefixDriveC, nativeExtractor(context, "x64/"), verified, onProgress)

    fun ensureX86(context: Context, installer: File?, prefixDriveC: File, verified: String? = null, onProgress: (Float) -> Unit = {}) {
        if (installer == null || File(socialClubX86Dir(prefixDriveC), "socialclub.dll").isFile) return
        runCatching { unpack(installer, prefixDriveC, SOCIAL_CLUB_X86_DIR, nativeExtractor(context, "x86/"), verified, onProgress) }
            .onFailure { Timber.w(it, "Rockstar: x86 Social Club runtime not installed") }
    }

    internal fun install(
        installer: File,
        prefixDriveC: File,
        extractor: Extractor,
        verified: String? = null,
        onProgress: (Float) -> Unit = {},
    ) = unpack(installer, prefixDriveC, SOCIAL_CLUB_DIR, extractor, verified, onProgress)

    private fun unpack(
        installer: File,
        prefixDriveC: File,
        relative: String,
        extractor: Extractor,
        verified: String?,
        onProgress: (Float) -> Unit,
    ) {
        val target = File(prefixDriveC, relative)
        val offsets = signatureOffsets(installer)
        check(offsets.isNotEmpty()) { "${installer.name} is not a 7z self-extractor" }
        val stage = File(target.parentFile, "Social Club.installing")
        stage.deleteRecursively()
        check(stage.mkdirs()) { "Cannot create the Social Club directory" }
        val extracted = offsets.any { offset ->
            stage.listFiles()?.forEach { it.deleteRecursively() }
            extractor.extract(installer, offset, stage, onProgress)
        }
        check(extracted) { "No readable archive inside ${installer.name}" }
        check(File(stage, "socialclub.dll").isFile) { "The Social Club installer has no x64 runtime" }
        val source = verifiedCopy(stage, prefixDriveC, relative, verified) ?: stage
        check(target.isDirectory || target.mkdirs()) { "Cannot create the Social Club directory" }
        source.walkTopDown().filter { it.isFile }.forEach { file ->
            val dest = File(target, file.relativeTo(source).path)
            dest.parentFile!!.mkdirs()
            file.copyTo(dest, overwrite = true)
        }
        stage.deleteRecursively()
        if (source == stage) {
            Timber.i("Rockstar: Social Club runtime installed from ${installer.name}")
        } else {
            Timber.i("Rockstar: ${installer.name} is newer than $verified, Social Club runtime copied from $source")
        }
    }

    /** Another prefix's runtime at or below [verified], only when the unpacked one in [stage] is above it. */
    private fun verifiedCopy(stage: File, prefixDriveC: File, relative: String, verified: String?): File? {
        val limit = verified?.split('.')?.map { it.toIntOrNull() ?: return null } ?: return null
        val shipped = libraryVersion(File(stage, "socialclub.dll")) ?: return null
        if (compare(shipped, limit) <= 0) return null
        /* <home>/xuser-<game>/.wine/drive_c */
        val own = prefixDriveC.parentFile?.parentFile ?: return null
        return own.parentFile?.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("xuser-") && it.canonicalFile != own.canonicalFile }
            .map { File(it, ".wine/drive_c/$relative") }
            .mapNotNull { dir -> libraryVersion(File(dir, "socialclub.dll"))?.takeIf { compare(it, limit) <= 0 }?.let { dir to it } }
            .maxWithOrNull { a, b -> compare(a.second, b.second) }
            ?.first
    }

    private fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = (a.getOrNull(i) ?: 0).compareTo(b.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    /** The file version in the library's version resource. */
    internal fun libraryVersion(library: File): List<Int>? {
        if (!library.isFile || library.length() > 64L * 1024 * 1024) return null
        val bytes = runCatching { library.readBytes() }.getOrNull() ?: return null
        /* VS_FIXEDFILEINFO: signature FEEF04BD, structure version 1.0, then the file version words. */
        val at = indexOf(bytes, byteArrayOf(0xBD.toByte(), 0x04, 0xEF.toByte(), 0xFE.toByte(), 0, 0, 1, 0), 0)
        if (at < 0 || at + 16 > bytes.size) return null
        fun word(offset: Int) = (bytes[at + offset].toInt() and 0xFF) or ((bytes[at + offset + 1].toInt() and 0xFF) shl 8)
        return listOf(word(10), word(8), word(14), word(12))
    }

    private fun nativeExtractor(context: Context, payload: String) = Extractor { installer, offset, stage, onProgress ->
        val tool = File(context.applicationInfo.nativeLibraryDir, "lib7zx.so")
        check(tool.isFile) { "The archive decoder is missing from this build" }
        val process = ProcessBuilder(tool.path, installer.path, offset.toString(), stage.path, payload)
            .redirectErrorStream(true).start()
        val output = StringBuilder()
        process.inputStream.bufferedReader().forEachLine { line ->
            if (line.startsWith("P ")) {
                val (done, total) = line.substring(2).split(' ').map { it.toLongOrNull() ?: 0L }
                if (total > 0) onProgress(done.toFloat() / total)
            } else if (output.length < 4000) output.appendLine(line)
        }
        when (val code = process.waitFor()) {
            0 -> true
            4 -> false
            else -> error("Decoder failed ($code): ${output.toString().trim()}")
        }
    }

    internal fun signatureOffsets(file: File): List<Long> {
        val found = ArrayList<Long>()
        file.inputStream().buffered(1 shl 20).use { input ->
            val chunk = ByteArray(1 shl 20)
            var carry = ByteArray(0)
            var base = 0L
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                val buf = carry + chunk.copyOf(n)
                var i = indexOf(buf, signature, 0)
                while (i >= 0) {
                    found.add(base - carry.size + i)
                    i = indexOf(buf, signature, i + 1)
                }
                val keep = minOf(signature.size - 1, buf.size)
                carry = buf.copyOfRange(buf.size - keep, buf.size)
                base += n
            }
        }
        return found
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        var i = from
        while (i + needle.size <= haystack.size) {
            var k = 0
            while (k < needle.size && haystack[i + k] == needle[k]) k++
            if (k == needle.size) return i
            i++
        }
        return -1
    }
}
