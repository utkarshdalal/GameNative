package app.gamenative.utils

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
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
    fun `an image has a headers unit and one unit per section with raw data`() {
        val pe = pe(peFile(buildPe(standard + Sec(".bss", 0x8000, 0x1000, 0, 0, data), sizeOfImage = 0x9000)))
        val units = FexCodePages.units(pe)
        assertEquals(listOf(FexCodePages.HEADERS, 0, 1, 2), units.map { it.section })
        assertEquals(listOf(0L, 0x1000L, 0x6000L, 0x7000L), units.map { it.rva })
        assertEquals(listOf(0x400L, 0x3000L, 0x200L, 0x200L), units.map { it.rawSize })
        assertEquals(listOf(1, 3, 1, 1), units.map { it.pageCount })
    }

    @Test
    fun `unit page bytes come from the unit's raw data and are zero past it`() {
        val bytes = buildPe()
        RandomAccessFile(peFile(bytes), "r").use { raf ->
            val units = FexCodePages.units(FexCodePages.readPe(raf)!!)
            val headers = FexCodePages.unitPageBytes(raf, units[0], 0)
            assertArrayEquals(bytes.copyOfRange(0, 0x400), headers.copyOfRange(0, 0x400))
            assertArrayEquals(ByteArray(0x1000 - 0x400), headers.copyOfRange(0x400, 0x1000))
            assertArrayEquals(bytes.copyOfRange(0x400, 0x1400), FexCodePages.unitPageBytes(raf, units[1], 0))
            assertArrayEquals(bytes.copyOfRange(0x2400, 0x3400), FexCodePages.unitPageBytes(raf, units[1], 2))
            // Only 0x200 raw bytes; the rest of the page is zeros, not the next section's bytes.
            val pdata = FexCodePages.unitPageBytes(raf, units[2], 0)
            assertArrayEquals(bytes.copyOfRange(0x3400, 0x3600), pdata.copyOfRange(0, 0x200))
            assertArrayEquals(ByteArray(4096 - 0x200), pdata.copyOfRange(0x200, 4096))
        }
    }

    @Test
    fun `a unit cut short by the end of the file reads as zeros`() {
        val bytes = buildPe().copyOf(0x1000)
        RandomAccessFile(peFile(bytes), "r").use { raf ->
            val text = FexCodePages.units(FexCodePages.readPe(raf)!!)[1]
            val page = FexCodePages.unitPageBytes(raf, text, 0)
            assertArrayEquals(bytes.copyOfRange(0x400, 0x1000), page.copyOfRange(0, 0xc00))
            assertArrayEquals(ByteArray(0x400), page.copyOfRange(0xc00, 0x1000))
            assertArrayEquals(ByteArray(4096), FexCodePages.unitPageBytes(raf, text, 1))
        }
    }

    @Test
    fun `image pages map to unit pages and a page past a unit's raw size is dropped`() {
        val pe = pe(peFile())
        // Image pages 4 and 5 are inside .text's virtual size but past its raw size.
        val mapped = FexCodePages.unitPages(pe, FexCodePages.bitmapOf(intArrayOf(0, 1, 3, 4, 5, 6), 8))
        assertEquals(listOf(FexCodePages.HEADERS, 0, 1), mapped.map { it.first.section })
        assertEquals(
            listOf(listOf(0), listOf(0, 2), listOf(0)),
            mapped.map { (unit, bits) -> FexCodePages.pagesOf(bits, unit.pageCount).toList() },
        )
        mapped.forEach { (unit, bits) -> assertEquals(FexCodePages.bitmapBytes(unit.pageCount), bits.size) }
        assertTrue(FexCodePages.unitPages(pe, FexCodePages.bitmapOf(intArrayOf(4, 5), 8)).isEmpty())
    }

    @Test
    fun `an image with a section off a page boundary is skipped`() {
        val shifted = listOf(Sec(".text", 0x1200, 0x4e00, 0x3000, 0x400, code)) + standard.drop(1)
        val state = FexCodePages.State(JSONObject())
        assertNull(FexCodePages.plan(peFile(buildPe(shifted)), "game.exe", intArrayOf(0x1300), state))
        assertEquals(0, state.hashes.length())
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

    private fun sha256Hex(vararg parts: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update(it) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fields(s: Sec): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putInt(s.va).putInt(s.virtualSize).putInt(s.rawSize).array()

    @Test
    fun `code identity skips resources and streams every other section`() {
        val withRsrc = standard + Sec(".rsrc", 0x8000, 0x100, 0x200, 0x3800, readOnly)
        fun identity(bytes: ByteArray, name: String): String = RandomAccessFile(peFile(bytes, name), "r").use { raf ->
            FexCodePages.identity(raf, FexCodePages.readPe(raf)!!)!!.codeSha256
        }
        val base = buildPe(withRsrc, sizeOfImage = 0x9000)
        val otherResources = base.copyOf().also { it[0x3900] = (it[0x3900] + 1).toByte() }
        val otherCode = base.copyOf().also { it[0x1000] = (it[0x1000] + 1).toByte() }
        val a = identity(base, "a.exe")
        assertEquals(a, identity(otherResources, "b.exe"))
        assertNotEquals(a, identity(otherCode, "c.exe"))

        // Recomputed by hand for the image without .rsrc: each section's fields, then its raw bytes.
        val bytes = buildPe()
        val parts = standard.flatMap { listOf(fields(it), bytes.copyOfRange(it.rawPointer, it.rawPointer + it.rawSize)) }
        assertEquals(sha256Hex(*parts.toTypedArray()), identity(bytes, "d.exe"))
    }

    @Test
    fun `a section unit id is exactly its share of the code identity`() {
        val withRsrc = standard + Sec(".rsrc", 0x8000, 0x100, 0x200, 0x3800, readOnly)
        val bytes = buildPe(withRsrc, sizeOfImage = 0x9000)
        RandomAccessFile(peFile(bytes), "r").use { raf ->
            val pe = FexCodePages.readPe(raf)!!
            val identity = FexCodePages.identity(raf, pe)!!
            withRsrc.forEachIndexed { i, s ->
                val manual = sha256Hex(fields(s), bytes.copyOfRange(s.rawPointer, s.rawPointer + s.rawSize))
                assertEquals(manual, FexCodePages.sectionId(raf, pe.sections[i]))
                // .rsrc is not part of the code identity, so the single pass leaves it for later.
                assertEquals(if (s.name == ".rsrc") "" else manual, identity.sectionIds[i])
            }
        }
    }

    @Test
    fun `the headers unit id is a prefix and the first SizeOfHeaders bytes`() {
        val bytes = buildPe()
        RandomAccessFile(peFile(bytes), "r").use { raf ->
            val identity = FexCodePages.identity(raf, FexCodePages.readPe(raf)!!)!!
            assertEquals(sha256Hex("GNHDR".toByteArray(Charsets.US_ASCII), bytes.copyOfRange(0, 0x400)), identity.headersId)
        }
    }

    @Test
    fun `the blob holds the header, ascending unit page indices and page bytes, and its hash is of the gzip`() {
        val file = peFile()
        val gz = tmp.newFile("pages.gz")
        RandomAccessFile(file, "r").use { raf ->
            val text = FexCodePages.units(FexCodePages.readPe(raf)!!)[1]
            val sha256 = FexCodePages.writeBlob(raf, text, intArrayOf(0, 2), gz)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(gz.readBytes()).joinToString("") { "%02x".format(it) }, sha256)
            val inflated = GZIPInputStream(gz.inputStream()).use { it.readBytes() }
            assertEquals(12 + 2 * 4 + 2 * 4096, inflated.size)
            val buf = ByteBuffer.wrap(inflated).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("GNCP", String(inflated, 0, 4, Charsets.US_ASCII))
            buf.position(4)
            assertEquals(1, buf.int)
            assertEquals(2, buf.int)
            assertEquals(0, buf.int)
            assertEquals(2, buf.int)
            assertArrayEquals(FexCodePages.unitPageBytes(raf, text, 0), inflated.copyOfRange(20, 20 + 4096))
            assertArrayEquals(FexCodePages.unitPageBytes(raf, text, 2), inflated.copyOfRange(20 + 4096, 20 + 8192))
        }
    }

    private fun keys(json: JSONObject): Set<String> = json.keys().asSequence().toSet()

    @Test
    fun `the lookup lists each image's units with their offered unit pages`() {
        val image = FexCodePages.plan(peFile(), "game.exe", intArrayOf(0x1100), FexCodePages.State(JSONObject()))!!
        val json = FexCodePages.lookupImage(image)
        assertEquals(setOf("codeSha256", "name", "timeDateStamp", "sizeOfImage", "units"), keys(json))
        assertEquals(image.codeSha256, json.getString("codeSha256"))
        assertEquals("game.exe", json.getString("name"))
        assertEquals(0x5f000000L, json.getLong("timeDateStamp"))
        assertEquals(0x8000L, json.getLong("sizeOfImage"))
        val units = json.getJSONArray("units")
        // Headers page 0, .text unit pages 0 and 1 (image pages 1 and 2), .pdata page 0.
        val expected = listOf(Triple(0L, 0x400L, "AQ=="), Triple(0x1000L, 0x3000L, "Aw=="), Triple(0x6000L, 0x200L, "AQ=="))
        assertEquals(expected.size, units.length())
        expected.forEachIndexed { i, (rva, rawSize, pages) ->
            val unit = units.getJSONObject(i)
            assertEquals(setOf("id", "rva", "rawSize", "pages"), keys(unit))
            assertEquals(image.units[i].id, unit.getString("id"))
            assertTrue(unit.getString("id").matches(Regex("[0-9a-f]{64}")))
            assertEquals(rva, unit.getLong("rva"))
            assertEquals(rawSize, unit.getLong("rawSize"))
            assertEquals(pages, unit.getString("pages"))
        }
    }

    private fun lookupAnswer(unitId: String, need: ByteArray) = JSONObject().put(
        "units",
        JSONArray().put(JSONObject().put("id", unitId).put("need", FexCodePages.encode(need))),
    )

    @Test
    fun `held unit pages are subtracted, so a second run offers nothing`() {
        val file = peFile()
        val state = FexCodePages.State(JSONObject())
        val first = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), state)!!
        val text = first.units[1]
        assertEquals(listOf(0, 1), FexCodePages.pagesOf(text.offer, 3).toList())

        // An unreadable answer changes nothing.
        assertNull(FexCodePages.applyLookup(state, listOf(first), JSONObject()))
        val badNeed = JSONObject().put("units", JSONArray().put(JSONObject().put("id", text.id).put("need", "not base64!")))
        assertNull(FexCodePages.applyLookup(state, listOf(first), badNeed))
        first.units.forEach { assertEquals(0, state.held(it.id).size) }

        // The server needs .text page 1 only and asks for page 2, which was not offered.
        val needs = FexCodePages.applyLookup(state, listOf(first), lookupAnswer(text.id, FexCodePages.bitmapOf(intArrayOf(1, 2), 3)))!!
        assertEquals(first.units.map { it.id }.toSet(), needs.keys)
        assertEquals(listOf(1), FexCodePages.pagesOf(needs.getValue(text.id), 3).toList())
        assertEquals(listOf(0), FexCodePages.pagesOf(state.held(text.id), 3).toList())
        assertEquals(listOf(0), FexCodePages.pagesOf(state.held(first.units[0].id), 1).toList())
        assertEquals(0, FexCodePages.countBits(needs.getValue(first.units[2].id)))

        // The upload of page 1 succeeded; the state survives a save and a load.
        state.addHeld(text.id, FexCodePages.bitmapOf(intArrayOf(1), 3))
        val reloaded = FexCodePages.State(JSONObject(state.json.toString()))
        assertNotNull(reloaded.hashes.optJSONObject(file.absolutePath))
        val second = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), reloaded)!!
        assertEquals(first.codeSha256, second.codeSha256)
        assertEquals(0, second.offered)
        assertTrue(second.units.isEmpty())

        // A new block in the other function offers only its .text page.
        val third = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100, 0x3050), reloaded)!!
        assertEquals(listOf(text.id), third.units.map { it.id })
        assertEquals(listOf(2), FexCodePages.pagesOf(third.units.single().offer, 3).toList())
    }

    @Test
    fun `a unit left out of the answer needs nothing`() {
        val file = peFile()
        for (answer in listOf(lookupAnswer("0".repeat(64), FexCodePages.bitmapOf(intArrayOf(0), 3)), JSONObject().put("units", JSONArray()))) {
            val state = FexCodePages.State(JSONObject())
            val image = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), state)!!
            val needs = FexCodePages.applyLookup(state, listOf(image), answer)!!
            assertTrue(needs.values.all { FexCodePages.countBits(it) == 0 })
            image.units.forEach { assertArrayEquals(it.offer, state.held(it.id)) }
        }
    }

    private fun otherImage(a: ByteArray): ByteArray = a.copyOf().also {
        // Same sections, other headers (time stamp) and other .data bytes.
        it[0x48] = (it[0x48] + 1).toByte()
        it[0x3600] = (it[0x3600] + 1).toByte()
    }

    @Test
    fun `a section shared by two images offers its pages once, under the first, and both images name it`() {
        val a = buildPe()
        val state = FexCodePages.State(JSONObject())
        val first = FexCodePages.plan(peFile(a, "a.exe"), "a.exe", intArrayOf(0x1100), state)!!
        val second = FexCodePages.plan(peFile(otherImage(a), "b.exe"), "b.exe", intArrayOf(0x3050), state)!!
        assertNotEquals(first.codeSha256, second.codeSha256)
        assertEquals(first.units[1].id, second.units[1].id)
        assertNotEquals(first.units[0].id, second.units[0].id)

        val offering = FexCodePages.dedupe(listOf(first, second))
        assertEquals(2, offering.size)
        assertEquals(first.units.map { it.id }, offering[0].units.map { it.id })
        assertEquals(second.units.map { it.id }, offering[1].units.map { it.id })
        assertEquals(listOf(0, 1, 2), FexCodePages.pagesOf(offering[0].units[1].offer, 3).toList())
        // Under the second image the shared units carry an empty bitmap of the right length.
        assertEquals(1, offering[1].units[0].offered)
        assertArrayEquals(ByteArray(1), offering[1].units[1].offer)
        assertArrayEquals(ByteArray(1), offering[1].units[2].offer)
        assertEquals("AA==", FexCodePages.lookupImage(offering[1]).getJSONArray("units").getJSONObject(1).getString("pages"))

        // One answer for both images: the shared unit's need is that of its first listing.
        val answer = lookupAnswer(first.units[1].id, FexCodePages.bitmapOf(intArrayOf(2), 3))
        val needs = FexCodePages.applyLookup(state, offering, answer)!!
        assertEquals(listOf(2), FexCodePages.pagesOf(needs.getValue(first.units[1].id), 3).toList())
        assertEquals(first.units.map { it.id }.toSet(), state.reported(first.codeSha256))
        assertEquals(second.units.map { it.id }.toSet(), state.reported(second.codeSha256))
    }

    @Test
    fun `a held unit is named once by a new image, then neither image makes a request`() {
        val a = buildPe()
        val fileA = peFile(a, "a.exe")
        val fileB = peFile(otherImage(a), "b.exe")
        val state = FexCodePages.State(JSONObject())
        val first = FexCodePages.plan(fileA, "a.exe", intArrayOf(0x1100), state)!!
        FexCodePages.applyLookup(state, listOf(first), JSONObject().put("units", JSONArray()))!!

        // .text and .pdata are held, but this image has not named them yet.
        val second = FexCodePages.plan(fileB, "b.exe", intArrayOf(0x1100), state)!!
        assertEquals(first.units.drop(1).map { it.id }, second.units.drop(1).map { it.id })
        assertEquals(listOf(1, 0, 0), second.units.map { it.offered })
        assertArrayEquals(ByteArray(1), second.units[1].offer)
        val offering = FexCodePages.dedupe(listOf(second))
        assertEquals(3, offering.single().units.size)
        FexCodePages.applyLookup(state, offering, JSONObject().put("units", JSONArray()))!!

        // Nothing to offer and nothing unnamed: no image is left to send.
        val again = listOf(
            FexCodePages.plan(fileA, "a.exe", intArrayOf(0x1100), state)!!,
            FexCodePages.plan(fileB, "b.exe", intArrayOf(0x1100), state)!!,
        )
        assertTrue(again.all { it.units.isEmpty() })
        assertTrue(FexCodePages.dedupe(again).isEmpty())
    }

    @Test
    fun `state from the image-keyed format keeps its install id and paths but not its held pages`() {
        val file = peFile()
        val v1 = JSONObject()
            .put("installId", "11111111-2222-3333-4444-555555555555")
            .put("paths", JSONObject().put("0000000000000001", "\\??\\c:\\game\\game.exe"))
            .put("hashes", JSONObject().put(file.absolutePath, JSONObject().put("size", file.length()).put("modified", file.lastModified()).put("codeSha256", "a".repeat(64))))
            .put("held", JSONObject().put("a".repeat(64), "/w=="))
        val state = FexCodePages.State(JSONObject(v1.toString()))
        assertFalse(state.json.has("held"))
        assertEquals("11111111-2222-3333-4444-555555555555", state.installId)
        assertEquals(mapOf(1L to "\\??\\c:\\game\\game.exe"), state.paths())

        val image = FexCodePages.plan(file, "game.exe", intArrayOf(0x1100), state)!!
        assertNotEquals("a".repeat(64), image.codeSha256)
        assertEquals(4, image.offered)
        val entry = state.hashes.getJSONObject(file.absolutePath)
        assertEquals(image.codeSha256, entry.getString("codeSha256"))
        assertEquals(3, entry.getJSONArray("sections").length())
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
    fun `configured game drive resolves without a Steam common path link`() {
        val root = tmp.newFolder("mapped-container")
        val installDir = tmp.newFolder("custom-library-game")
        val executable = File(installDir, "game.exe").apply { writeBytes(ByteArray(4)) }
        val conflictingPrefixDrive = File(root, ".wine/dosdevices/e:/other-library").apply { mkdirs() }
        File(conflictingPrefixDrive, "game.exe").writeBytes(ByteArray(4))

        val resolved = FexCodePages.hostPath(root, "E:${installDir.absolutePath}", "E:\\game.exe")

        assertEquals(executable.canonicalPath, resolved?.canonicalPath)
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

    private fun programPe(magic: Int = 0x20b, imageBase: Long = 5368709120L): ByteArray {
        val bytes = ByteArray(1024)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        buf.putInt(0x3c, 0x80)
        buf.putInt(0x80, 0x00004550)
        buf.putShort(0x84, 34404.toShort())
        buf.putInt(0x88, 1700000000)
        buf.putShort(0x96, 34.toShort())
        val optional = 0x98
        buf.putShort(optional, magic.toShort())
        if (magic == 0x20b) buf.putLong(optional + 24, imageBase) else buf.putInt(optional + 28, imageBase.toInt())
        buf.putInt(optional + 56, 8192)
        buf.putShort(optional + 70, 33120.toShort())
        return bytes
    }

    private fun write(root: File, path: String, bytes: ByteArray): File =
        File(root, path).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    @Test
    fun `the walk lists exe and dll files in any case, without following symbolic links`() {
        val root = tmp.newFolder("install")
        write(root, "Game.EXE", programPe())
        write(root, "bin/Lib.Dll", buildPe())
        write(root, "bin/deep/readme.dll", "not a program".toByteArray())
        write(root, "bin/notes.txt", ByteArray(4))
        write(root, "bin/tab\there.dll", ByteArray(4))
        write(root, "bin/back\\slash.dll", ByteArray(4))
        val outside = tmp.newFolder("outside")
        write(outside, "other.exe", programPe())
        Files.createSymbolicLink(File(root, "linked").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "alias.exe").toPath(), File(root, "Game.EXE").toPath())

        val files = FexCodePages.programFiles(root)
        assertEquals(listOf("Game.EXE", "bin/Lib.Dll", "bin/deep/readme.dll"), files.map { it.path })
        assertEquals(listOf(1024L, buildPe().size.toLong(), 13L), files.map { it.size })

        val list = FexCodePages.programList(root, "bin\\lib.dll", FexCodePages.State(JSONObject()))!!
        assertEquals("bin/Lib.Dll", list.mainExe)
        val game = list.files[0].header!!
        assertEquals(1700000000L, game.timeDateStamp)
        assertEquals(8192L, game.sizeOfImage)
        assertEquals(34404, game.machine)
        assertEquals("5368709120", game.imageBase)
        assertEquals(34, game.characteristics)
        assertEquals(33120, game.dllCharacteristics)
        assertEquals(0x5f000000L, list.files[1].header!!.timeDateStamp)
        assertEquals("0", list.files[1].header!!.imageBase)
        assertNull(list.files[2].header)
    }

    @Test
    fun `header fields come from the first 4096 bytes of a 32- or 64-bit image`() {
        val pe32 = FexCodePages.programHeader(programPe(magic = 0x10b, imageBase = 0x400000), 1024)!!
        assertEquals("4194304", pe32.imageBase)
        assertEquals(8192L, pe32.sizeOfImage)
        assertEquals("18446744071562067968", FexCodePages.programHeader(programPe(imageBase = -0x80000000L), 1024)!!.imageBase)
        val badSignature = programPe().also { it[0x80] = 0 }
        assertNull(FexCodePages.programHeader(badSignature, 1024))
        val headersPastTheRead = ByteArray(4096).also { programPe().copyInto(it); ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(0x3c, 4000) }
        assertNull(FexCodePages.programHeader(headersPastTheRead, 4096))
        assertNull(FexCodePages.programHeader(programPe(), 0xd0))
    }

    @Test
    fun `paths sort by their UTF-8 bytes`() {
        val paths = listOf("b.dll", "\uD83D\uDE00.dll", "a/b.dll", "\uFF21.dll", "B.dll", "a.dll", "Z.dll")
        val expected = listOf("B.dll", "Z.dll", "a.dll", "a/b.dll", "b.dll", "\uFF21.dll", "\uD83D\uDE00.dll")
        assertEquals(expected, paths.sortedWith(FexCodePages.UTF8_ORDER))
        // UTF-16 order puts the surrogate pair before U+FF21.
        assertNotEquals(expected, paths.sorted())
    }

    private fun exampleList(mainExe: String? = null) = FexCodePages.ProgramList(
        "f".repeat(64),
        mainExe,
        listOf(
            FexCodePages.ProgramEntry("Game.exe", 1000, FexCodePages.ProgramHeader(1700000000, 8192, 34404, "5368709120", 34, 33120)),
            FexCodePages.ProgramEntry("data/readme.dll", 12, null),
        ),
    )

    @Test
    fun `the canonical text and build id follow the wire format`() {
        val canonical = "Game.exe\t1000\t1700000000\t8192\t34404\t5368709120\t34\t33120\ndata/readme.dll\t12\t\t\t\t\t\t\n"
        val list = exampleList()
        assertEquals(canonical, FexCodePages.canonicalText(list.files))
        assertEquals(sha256Hex(canonical.toByteArray(Charsets.UTF_8)), list.buildId)
        assertEquals("db28903b0e291d401ded9783108a130e8a30a4865b397585ab694cebc06a81f9", list.buildId)
    }

    @Test
    fun `an unchanged fingerprint sends nothing and a changed file lists the build again`() {
        val root = tmp.newFolder("same")
        val exe = write(root, "Game.exe", programPe())
        val state = FexCodePages.State(JSONObject())
        val first = FexCodePages.programList(root, "", state)!!
        assertNull(first.mainExe)
        state.setProgramList(first.fingerprint, first.buildId)
        assertNull(FexCodePages.programList(root, "", FexCodePages.State(JSONObject(state.json.toString()))))
        assertTrue(exe.setLastModified(exe.lastModified() - 60_000))
        assertNotNull(FexCodePages.programList(root, "", state))
    }

    @Test
    fun `a list with a path over the limit is not sent`() {
        val root = tmp.newFolder("long")
        val dir = List(3) { "d".repeat(200) }.joinToString("/")
        write(root, "$dir/x.dll", ByteArray(4))
        assertTrue(FexCodePages.programFiles(root).single().path.length > FexCodePages.MAX_PROGRAM_PATH_BYTES)
        assertNull(FexCodePages.programList(root, "", FexCodePages.State(JSONObject())))
    }

    @Test
    fun `the lookup carries the build object, with images empty when only the list is new`() {
        val list = exampleList(mainExe = "Game.exe")
        assertEquals(listOf(emptyList<FexCodePages.Candidate>()), FexCodePages.lookupBatches(emptyList(), list))
        assertTrue(FexCodePages.lookupBatches(emptyList(), null).isEmpty())
        val image = FexCodePages.plan(peFile(), "game.exe", intArrayOf(0x1100), FexCodePages.State(JSONObject()))!!
        assertEquals(listOf(40, 1), FexCodePages.lookupBatches(List(41) { image }, list).map { it.size })

        val base = JSONObject().put("store", "STEAM").put("gameId", "1").put("installId", "i")
        val body = FexCodePages.lookupBody(base, emptyList(), list)
        assertEquals(setOf("store", "gameId", "installId", "images", "build"), keys(body))
        assertEquals(0, body.getJSONArray("images").length())
        val build = body.getJSONObject("build")
        assertEquals(setOf("mainExe", "files"), keys(build))
        assertEquals("Game.exe", build.getString("mainExe"))
        val files = build.getJSONArray("files")
        assertEquals(2, files.length())
        val game = files.getJSONObject(0)
        assertEquals(
            setOf("path", "size", "timeDateStamp", "sizeOfImage", "machine", "imageBase", "characteristics", "dllCharacteristics"),
            keys(game),
        )
        assertEquals(1000L, game.getLong("size"))
        assertEquals("5368709120", game.get("imageBase"))
        assertEquals(34404, game.getInt("machine"))
        assertEquals(setOf("path", "size"), keys(files.getJSONObject(1)))
        assertEquals("data/readme.dll", files.getJSONObject(1).getString("path"))

        val withoutMain = FexCodePages.lookupBody(base, emptyList(), exampleList()).getJSONObject("build")
        assertTrue(withoutMain.has("mainExe"))
        assertTrue(withoutMain.isNull("mainExe"))
        assertTrue(withoutMain.toString().contains("\"mainExe\":null"))
        assertFalse(FexCodePages.lookupBody(base, listOf(image), null).has("build"))
    }

    @Test
    fun `the state records the list only when the answer names the build`() {
        val list = exampleList()
        val state = FexCodePages.State(JSONObject())
        assertFalse(FexCodePages.applyProgramAnswer(state, list, JSONObject().put("units", JSONArray())))
        assertFalse(FexCodePages.applyProgramAnswer(state, list, JSONObject().put("build", JSONObject.NULL)))
        assertFalse(FexCodePages.applyProgramAnswer(state, list, JSONObject().put("build", "")))
        assertEquals("", state.programFingerprint)
        assertFalse(state.json.has("programBuildId"))

        assertTrue(FexCodePages.applyProgramAnswer(state, list, JSONObject().put("build", list.buildId)))
        assertEquals(list.fingerprint, state.programFingerprint)
        assertEquals(list.buildId, state.json.getString("programBuildId"))
    }

    @Test
    fun `the main executable is a listed path inside the install folder`() {
        val files = exampleList().files
        assertEquals("Game.exe", FexCodePages.mainExe("game.exe", files))
        assertEquals("data/readme.dll", FexCodePages.mainExe("A:\\Data\\README.dll", files))
        assertNull(FexCodePages.mainExe("C:\\Windows\\notepad.exe", files))
        assertNull(FexCodePages.mainExe("other.exe", files))
        assertNull(FexCodePages.mainExe("", files))
    }
}
