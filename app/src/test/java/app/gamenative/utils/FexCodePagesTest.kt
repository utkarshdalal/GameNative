package app.gamenative.utils

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FexCodePagesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Sec(val name: String, val va: Int, val virtualSize: Int, val rawSize: Int, val rawPointer: Int, val characteristics: Int)

    private val code = 0x60000020
    private val readOnly = 0x40000040
    private val data = 0xC0000040.toInt()

    // .text has 0x3000 raw bytes behind a 0x5000-byte virtual size, so RVAs 0x4000-0x5fff have no file data.
    private val standard = listOf(
        Sec(".text", 0x1000, 0x5000, 0x3000, 0x400, code),
        Sec(".pdata", 0x6000, 0x18, 0x200, 0x3400, readOnly),
        Sec(".data", 0x7000, 0x1000, 0x200, 0x3600, data),
    )

    // Two functions: [0x1000, 0x2800) and [0x3000, 0x3100).
    private val functions = listOf(0x1000 to 0x2800, 0x3000 to 0x3100)

    private fun buildPe(
        sections: List<Sec> = standard,
        sizeOfImage: Int = 0x8000,
        exception: Pair<Int, Int>? = 0x6000 to functions.size * 12,
        magic: Int = 0x20b,
        pdataFileOffset: Int? = 0x3400,
        pattern: Int = 0,
    ): ByteArray {
        val optionalSize = if (magic == 0x20b) 240 else 224
        val length = sections.maxOf { it.rawPointer + it.rawSize }
        val bytes = ByteArray(length) { (it * 31 + 7 + pattern).toByte() }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        ByteArray(0x400).copyInto(bytes, 0)
        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        buf.putInt(0x3c, 0x40)
        buf.putInt(0x40, 0x00004550)
        buf.putShort(0x44, 0x8664.toShort())
        buf.putShort(0x46, sections.size.toShort())
        buf.putInt(0x48, 0x5f000000)
        buf.putShort(0x54, optionalSize.toShort())
        val optional = 0x58
        buf.putShort(optional, magic.toShort())
        buf.putInt(optional + 56, sizeOfImage)
        buf.putInt(optional + 60, 0x400)
        if (magic == 0x20b) {
            buf.putInt(optional + 108, 16)
            exception?.let { (rva, size) ->
                buf.putInt(optional + 112 + 3 * 8, rva)
                buf.putInt(optional + 112 + 3 * 8 + 4, size)
            }
        }
        sections.forEachIndexed { i, s ->
            val at = optional + optionalSize + i * 40
            s.name.toByteArray(Charsets.US_ASCII).copyInto(bytes, at)
            buf.putInt(at + 8, s.virtualSize)
            buf.putInt(at + 12, s.va)
            buf.putInt(at + 16, s.rawSize)
            buf.putInt(at + 20, s.rawPointer)
            buf.putInt(at + 36, s.characteristics)
        }
        pdataFileOffset?.let { at ->
            functions.forEachIndexed { i, (begin, end) ->
                buf.putInt(at + i * 12, begin)
                buf.putInt(at + i * 12 + 4, end)
                buf.putInt(at + i * 12 + 8, 0)
            }
        }
        return bytes
    }

    private fun peFile(bytes: ByteArray = buildPe(), name: String = "game.exe"): File = tmp.newFile(name).apply { writeBytes(bytes) }

    private fun pe(file: File) = RandomAccessFile(file, "r").use { FexCodePages.readPe(it)!! }

    private fun offered(file: File, vararg offsets: Int): List<Int> = RandomAccessFile(file, "r").use { raf ->
        val pe = FexCodePages.readPe(raf)!!
        val bits = FexCodePages.offeredPages(pe, FexCodePages.readFunctions(raf, pe), offsets.sortedArray())
        FexCodePages.pagesOf(bits, pe.pageCount).toList()
    }

    @Test
    fun `bitmap bits follow the wire layout`() {
        assertEquals(0, FexCodePages.bitmapBytes(0))
        assertEquals(1, FexCodePages.bitmapBytes(8))
        assertEquals(2, FexCodePages.bitmapBytes(9))
        val bits = FexCodePages.bitmapOf(intArrayOf(0, 9, 15), 16)
        assertArrayEquals(byteArrayOf(0x01, 0x82.toByte()), bits)
        assertEquals("AYI=", FexCodePages.encode(bits))
        assertEquals(3, FexCodePages.countBits(bits))
        assertEquals(listOf(0, 9, 15), FexCodePages.pagesOf(bits, 16).toList())
        assertEquals(listOf(0, 9), FexCodePages.pagesOf(bits, 10).toList())
        val other = FexCodePages.bitmapOf(intArrayOf(9), 16)
        assertEquals(listOf(0, 15), FexCodePages.pagesOf(FexCodePages.andNot(bits, other), 16).toList())
        assertEquals(listOf(9), FexCodePages.pagesOf(FexCodePages.and(bits, other), 16).toList())
        // A shorter second operand counts as zeros.
        assertArrayEquals(bits, FexCodePages.andNot(bits, ByteArray(0)))
        assertArrayEquals(ByteArray(2), FexCodePages.and(bits, ByteArray(0)))
    }

    @Test
    fun `reads the headers, sections and exception directory of a 64-bit image`() {
        val pe = pe(peFile())
        assertEquals(8, pe.pageCount)
        assertEquals(0x5f000000L, pe.timeDateStamp)
        assertEquals(0x8000L, pe.sizeOfImage)
        assertEquals(0x6000L, pe.exceptionRva)
        assertEquals(24L, pe.exceptionSize)
        assertEquals(listOf(".text", ".pdata", ".data"), pe.sections.map { it.name })
        assertEquals(4, pe.raw.size)
        assertEquals(1, pe.executableRaw.size)
        assertEquals(0x3000L, pe.executableRaw[0].length)
    }

    @Test
    fun `a 32-bit image is skipped`() {
        val file = peFile(buildPe(magic = 0x10b, exception = null))
        RandomAccessFile(file, "r").use { assertNull(FexCodePages.readPe(it)) }
        assertNull(FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), FexCodePages.State(JSONObject())))
    }

    @Test
    fun `page bytes come from the raw data and are zero where the file has none`() {
        val bytes = buildPe()
        val file = peFile(bytes)
        RandomAccessFile(file, "r").use { raf ->
            val pe = FexCodePages.readPe(raf)!!
            val headers = FexCodePages.pageBytes(raf, pe, 0)
            assertArrayEquals(bytes.copyOfRange(0, 0x400), headers.copyOfRange(0, 0x400))
            assertArrayEquals(ByteArray(0x1000 - 0x400), headers.copyOfRange(0x400, 0x1000))
            assertArrayEquals(bytes.copyOfRange(0x400, 0x1400), FexCodePages.pageBytes(raf, pe, 1))
            assertArrayEquals(bytes.copyOfRange(0x2400, 0x3400), FexCodePages.pageBytes(raf, pe, 3))
            // Inside .text's virtual size but past its raw size.
            assertArrayEquals(ByteArray(4096), FexCodePages.pageBytes(raf, pe, 4))
            val pdata = FexCodePages.pageBytes(raf, pe, 6)
            assertArrayEquals(bytes.copyOfRange(0x3400, 0x3600), pdata.copyOfRange(0, 0x200))
            assertArrayEquals(ByteArray(4096 - 0x200), pdata.copyOfRange(0x200, 4096))
        }
    }

    @Test
    fun `a section cut short by the end of the file reads as zeros`() {
        val bytes = buildPe().copyOf(0x1000)
        RandomAccessFile(peFile(bytes), "r").use { raf ->
            val pe = FexCodePages.readPe(raf)!!
            val page = FexCodePages.pageBytes(raf, pe, 1)
            assertArrayEquals(bytes.copyOfRange(0x400, 0x1000), page.copyOfRange(0, 0xc00))
            assertArrayEquals(ByteArray(0x400), page.copyOfRange(0xc00, 0x1000))
        }
    }

    @Test
    fun `a block in a function offers the function's pages, plus headers and exception directory`() {
        val file = peFile()
        assertEquals(listOf(0, 1, 2, 6), offered(file, 0x1100))
        assertEquals(listOf(0, 3, 6), offered(file, 0x3050))
        assertEquals(listOf(0, 1, 2, 3, 6), offered(file, 0x1100, 0x1200, 0x3050))
    }

    @Test
    fun `a block outside every function offers its page and the next`() {
        val file = peFile()
        assertEquals(listOf(0, 2, 3, 6), offered(file, 0x2900))
        // The next page (0x4000) has no file data behind it.
        assertEquals(listOf(0, 3, 6), offered(file, 0x3800))
    }

    @Test
    fun `blocks outside an executable section's raw data are dropped`() {
        val file = peFile()
        // Past .text's raw size, inside .data, and past the image.
        assertEquals(listOf(0, 6), offered(file, 0x4500, 0x7010, 0x9000))
        assertEquals(listOf(0, 6), offered(file))
    }

    @Test
    fun `an image without an exception directory falls back to two pages per block`() {
        val file = peFile(buildPe(exception = null, pdataFileOffset = null))
        assertEquals(listOf(0, 1, 2), offered(file, 0x1100))
    }

    @Test
    fun `code identity skips resources and streams every other section`() {
        val withRsrc = standard + Sec(".rsrc", 0x8000, 0x100, 0x200, 0x3800, readOnly)
        fun identity(bytes: ByteArray, name: String): String = RandomAccessFile(peFile(bytes, name), "r").use { raf ->
            FexCodePages.codeSha256(raf, FexCodePages.readPe(raf)!!)!!
        }
        val base = buildPe(withRsrc, sizeOfImage = 0x9000)
        val otherResources = base.copyOf().also { it[0x3900] = (it[0x3900] + 1).toByte() }
        val otherCode = base.copyOf().also { it[0x1000] = (it[0x1000] + 1).toByte() }
        val a = identity(base, "a.exe")
        assertEquals(a, identity(otherResources, "b.exe"))
        assertNotEquals(a, identity(otherCode, "c.exe"))

        // Recomputed by hand for the image without .rsrc: each section's fields, then its raw bytes.
        val bytes = buildPe()
        val digest = MessageDigest.getInstance("SHA-256")
        for (s in standard) {
            digest.update(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(s.va).putInt(s.virtualSize).putInt(s.rawSize).array())
            digest.update(bytes, s.rawPointer, s.rawSize)
        }
        assertEquals(digest.digest().joinToString("") { "%02x".format(it) }, identity(bytes, "d.exe"))
    }

    @Test
    fun `the blob holds the header, ascending indices and page bytes, and its hash is of the gzip`() {
        val file = peFile()
        val gz = tmp.newFile("pages.gz")
        RandomAccessFile(file, "r").use { raf ->
            val pe = FexCodePages.readPe(raf)!!
            val sha256 = FexCodePages.writeBlob(raf, pe, intArrayOf(1, 3), gz)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(gz.readBytes()).joinToString("") { "%02x".format(it) }, sha256)
            val inflated = GZIPInputStream(gz.inputStream()).use { it.readBytes() }
            assertEquals(12 + 2 * 4 + 2 * 4096, inflated.size)
            val buf = ByteBuffer.wrap(inflated).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("GNCP", String(inflated, 0, 4, Charsets.US_ASCII))
            buf.position(4)
            assertEquals(1, buf.int)
            assertEquals(2, buf.int)
            assertEquals(1, buf.int)
            assertEquals(3, buf.int)
            assertArrayEquals(FexCodePages.pageBytes(raf, pe, 1), inflated.copyOfRange(20, 20 + 4096))
            assertArrayEquals(FexCodePages.pageBytes(raf, pe, 3), inflated.copyOfRange(20 + 4096, 20 + 8192))
        }
    }

    private fun lookupAnswer(codeSha256: String, need: ByteArray) = JSONObject().put(
        "images",
        JSONArray().put(JSONObject().put("codeSha256", codeSha256).put("need", FexCodePages.encode(need))),
    )

    @Test
    fun `held pages are subtracted, so a second run offers nothing`() {
        val file = peFile()
        val state = FexCodePages.State(JSONObject())
        val first = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), state)!!
        assertEquals(listOf(0, 1, 2, 6), FexCodePages.pagesOf(first.offer, 8).toList())

        // An unreadable answer changes nothing.
        assertNull(FexCodePages.applyLookup(state, listOf(first), JSONObject()))
        val badNeed = JSONObject().put("images", JSONArray().put(JSONObject().put("codeSha256", first.codeSha256).put("need", "not base64!")))
        assertNull(FexCodePages.applyLookup(state, listOf(first), badNeed))
        assertEquals(0, state.held(first.codeSha256).size)

        // The server needs page 1 only and asks for page 5, which was not offered.
        val answer = lookupAnswer(first.codeSha256, FexCodePages.bitmapOf(intArrayOf(1, 5), 8))
        val needs = FexCodePages.applyLookup(state, listOf(first), answer)!!
        assertEquals(listOf(1), FexCodePages.pagesOf(needs.single().second, 8).toList())
        assertEquals(listOf(0, 2, 6), FexCodePages.pagesOf(state.held(first.codeSha256), 8).toList())

        // The upload of page 1 succeeded; the state survives a save and a load.
        state.addHeld(first.codeSha256, FexCodePages.bitmapOf(intArrayOf(1), 8))
        val reloaded = FexCodePages.State(JSONObject(state.json.toString()))
        assertNotNull(reloaded.hashes.optJSONObject(file.absolutePath))
        val second = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), reloaded)!!
        assertEquals(first.codeSha256, second.codeSha256)
        assertEquals(0, second.offered)

        // A new block in the other function offers only its page.
        val third = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100, 0x3050), reloaded)!!
        assertEquals(listOf(3), FexCodePages.pagesOf(third.offer, 8).toList())
    }

    @Test
    fun `an image left out of the answer needs nothing`() {
        val file = peFile()
        for (answer in listOf(lookupAnswer("0".repeat(64), FexCodePages.bitmapOf(intArrayOf(1), 8)), JSONObject().put("images", JSONArray()))) {
            val state = FexCodePages.State(JSONObject())
            val image = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), state)!!
            val needs = FexCodePages.applyLookup(state, listOf(image), answer)!!
            assertEquals(0, FexCodePages.countBits(needs.single().second))
            assertEquals(listOf(0, 1, 2, 6), FexCodePages.pagesOf(state.held(image.codeSha256), 8).toList())
        }
    }

    @Test
    fun `candidate paths leave out Windows, temp and Steam client files`() {
        assertTrue(FexCodePages.isCandidatePath("\\??\\c:\\program files (x86)\\steam\\steamapps\\common\\game\\game.exe"))
        assertTrue(FexCodePages.isCandidatePath("\\??\\d:\\games\\game\\unityplayer.dll"))
        assertFalse(FexCodePages.isCandidatePath("\\??\\c:\\windows\\system32\\kernel32.dll"))
        assertFalse(FexCodePages.isCandidatePath("\\??\\C:\\Windows\\System32\\ntdll.dll"))
        assertFalse(FexCodePages.isCandidatePath("\\??\\c:\\users\\xuser\\appdata\\local\\temp\\setup.exe"))
        assertFalse(FexCodePages.isCandidatePath("\\??\\c:\\tmp\\unpacked.exe"))
        assertFalse(FexCodePages.isCandidatePath("\\??\\c:\\program files (x86)\\steam\\steamclient_loader_x64.exe"))
        assertFalse(FexCodePages.isCandidatePath("\\??\\c:\\program files (x86)\\steam\\bin\\steamservice.exe"))
    }

    @Test
    fun `the snapshot keeps the game's images from a real map`() {
        val name = "castlevania_demo.exe-dc4dfc928a9853a9.134401664583785092.bin"
        val dir = tmp.newFolder("codemap")
        val bytes = javaClass.classLoader!!.getResourceAsStream("fexcodemaps/$name")!!.use { it.readBytes() }
        File(dir, name).writeBytes(bytes)
        val snapshot = FexCodePages.collect(dir)
        assertTrue(snapshot.paths.values.any { it.endsWith("\\unityplayer.dll") })
        assertTrue(snapshot.paths.values.any { it.endsWith("castlevania belmont's curse demo.exe") })
        assertTrue(snapshot.paths.values.none { it.contains("\\windows\\") })
        assertEquals(snapshot.paths.keys, snapshot.offsets.keys)
    }

    @Test
    fun `sent blocks are added to the snapshot's images only`() {
        val snapshot = FexCodePages.Snapshot(mapOf(7L to "\\??\\c:\\game\\game.exe"), mapOf(7L to intArrayOf(0x1000)))
        val sent = tmp.newFile("sent.bin")
        val buf = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(7L).putInt(0x2000).putLong(8L).putInt(0x3000).putLong(7L).putInt(0x1000)
        sent.writeBytes(buf.array())
        val merged = FexCodePages.withSentBlocks(snapshot, sent)
        assertEquals(setOf(7L), merged.keys)
        assertEquals(listOf(0x1000, 0x2000), merged.getValue(7L).toList())
    }

    @Test
    fun `a recorded path resolves through the prefix's drive link, ignoring case`() {
        val root = tmp.newFolder("container")
        val game = File(root, ".wine/dosdevices/c:/Program Files (x86)/Steam/steamapps/common/Game").apply { mkdirs() }
        val exe = File(game, "Game.exe").apply { writeBytes(ByteArray(4)) }
        val resolved = FexCodePages.hostFile(root, null, "\\??\\c:\\program files (x86)\\steam\\steamapps\\common\\game\\game.exe")
        assertEquals(exe.canonicalPath, resolved?.canonicalPath)
        assertNull(FexCodePages.hostFile(root, null, "\\??\\c:\\program files (x86)\\steam\\steamapps\\common\\game\\missing.exe"))
        assertNull(FexCodePages.hostFile(root, null, "game.exe"))
    }

    @Test
    fun `without a drive link C is the prefix's drive_c`() {
        val root = tmp.newFolder("bare")
        val exe = File(root, ".wine/drive_c/Games/Game.exe").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(4)) }
        assertEquals(exe.canonicalPath, FexCodePages.hostFile(root, null, "\\??\\c:\\games\\game.exe")?.canonicalPath)
    }

    @Test
    fun `an image named only by an earlier session or the cache state is still a candidate`() {
        val state = FexCodePages.State(JSONObject())
        val game = "\\??\\c:\\program files (x86)\\steam\\steamapps\\common\\game\\game.exe"
        val first = FexCodePages.withKnownPaths(FexCodePages.Snapshot(mapOf(1L to game), mapOf(1L to intArrayOf(16))), state, emptyMap())
        assertEquals(game, first.paths[1L])

        val cached = mapOf(2L to game.replace("game.exe", "lib.dll"), 3L to "\\??\\c:\\windows\\system32\\ntdll.dll")
        val later = FexCodePages.withKnownPaths(FexCodePages.Snapshot(emptyMap(), emptyMap()), state, cached)
        assertEquals(setOf(1L, 2L), later.paths.keys)
        assertEquals(setOf(1L, 2L), FexCodePages.State(JSONObject(state.json.toString())).paths().keys)
    }
}
