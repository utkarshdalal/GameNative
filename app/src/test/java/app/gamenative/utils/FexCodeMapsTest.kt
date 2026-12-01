package app.gamenative.utils

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FexCodeMapsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // Written by FEX 2611-gn-6 on a Retroid Pocket 6 for Steam's loader: 318 blocks, 4 libraries.
    private val fixtureName = "steamclient_loader_x64.exe-74ec33596a84c560.134384505043741006.bin"

    private fun fixture(): File {
        val bytes = javaClass.classLoader!!.getResourceAsStream("fexcodemaps/$fixtureName")!!.use { it.readBytes() }
        return tmp.newFile(fixtureName).apply { writeBytes(bytes) }
    }

    @Test
    fun `a pack supports caches when it ships the offline compiler`() {
        val pack = tmp.newFolder("2611-gn-6")
        assertFalse(FexCodeMaps.packSupportsCodeCaches(pack))
        assertFalse(FexCodeMaps.packSupportsCodeCaches(null))
        File(pack, "system32").mkdirs()
        File(pack, "system32/FEXOfflineCompiler64.exe").writeBytes(ByteArray(16))
        assertTrue(FexCodeMaps.packSupportsCodeCaches(pack))
    }

    @Test
    fun `reads a real map written by FEX`() {
        val info = FexCodeMaps.readInfo(fixture())!!
        assertEquals("steamclient_loader_x64.exe", info.mainExe)
        assertEquals("74ec33596a84c560", info.mainFileId)
        assertEquals(64, info.bitness)
        assertEquals(318, info.entries)
        assertEquals(4, info.libraries)
    }

    @Test
    fun `rejects an empty or truncated map`() {
        assertNull(FexCodeMaps.readInfo(tmp.newFile("winhandler.exe-48ac2ba1b68866ae.1.bin")))
        val full = fixture()
        val truncated = tmp.newFile("truncated.exe-74ec33596a84c560.2.bin")
        truncated.writeBytes(full.readBytes().copyOf(full.length().toInt() - 5))
        assertNull(FexCodeMaps.readInfo(truncated))
    }

    @Test
    fun `rejects a map without a main executable record`() {
        val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(1L).putInt(0x1000).putLong(1L).putInt(0x2000)
        val file = tmp.newFile("blocks.exe-0000000000000001.3.bin").apply { writeBytes(buf.array()) }
        assertNull(FexCodeMaps.readInfo(file))
    }

    @Test
    fun `a delta keeps the records and only the unsent blocks`() {
        val full = fixture()
        val first = tmp.newFile("first.exe-74ec33596a84c560.4.bin")
        assertEquals(318, FexCodeMaps.writeDelta(full, first, emptySet()))
        assertEquals(full.length(), first.length())

        // Pretend every block of the first map was sent: the next delta has the records but no blocks.
        val sent = HashSet<Long>()
        val buf = java.nio.ByteBuffer.wrap(full.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= 12) {
            val fileId = buf.long
            val off = buf.int
            if (fileId == -1L) {
                buf.long
                if (off == -1) {
                    var end = buf.position()
                    while (buf.get(end) != 0.toByte()) end++
                    buf.position((end + 1 + 3) and 3.inv())
                }
            } else {
                sent.add(fileId * 31 + off.toLong().and(0xffffffffL))
            }
        }
        val second = tmp.newFile("second.exe-74ec33596a84c560.5.bin")
        assertEquals(0, FexCodeMaps.writeDelta(full, second, sent))
        assertEquals(full.length() - 318L * 12, second.length()) // records kept, every block gone
        assertNull(FexCodeMaps.readInfo(second)) // no blocks: not worth sending
    }

    @Test
    fun `blocks sent by one map are not sent again by an overlapping map in the same pass`() {
        val first = fixture()
        val sent = HashSet<Long>()
        val firstDelta = tmp.newFile("first.exe-74ec33596a84c560.6.bin")
        assertEquals(318, FexCodeMaps.writeDelta(first, firstDelta, sent))
        sent.addAll(FexCodeMaps.blockKeysOf(firstDelta)) // what a successful upload records

        // A second map from another process of the same session covering the same blocks.
        val overlapping = tmp.newFile("second.exe-74ec33596a84c560.7.bin").apply { writeBytes(first.readBytes()) }
        val secondDelta = tmp.newFile("second.delta")
        assertEquals(0, FexCodeMaps.writeDelta(overlapping, secondDelta, sent))
    }

    private fun mapWithPairs(vararg pairs: Pair<Int, Int>): ByteArray {
        val path = "C:\\game\\game.exe".toByteArray()
        val libraryBytes = (12 + 8 + path.size + 1 + 3) and 3.inv()
        val buf = ByteBuffer.allocate(20 + libraryBytes + 12 + pairs.size * 36).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(-1L).putInt(-17).putLong(7L)
        val start = buf.position()
        buf.putLong(-1L).putInt(-1).putLong(7L).put(path).put(0)
        buf.position(start + libraryBytes)
        buf.putLong(7L).putInt(0x1000)
        for ((site, target) in pairs) buf.putLong(-1L).putInt(-35).putLong(7L).putInt(site).putLong(7L).putInt(target)
        return buf.array()
    }

    @Test
    fun `reads indirect branch records`() {
        val file = tmp.newFile("game.exe-0000000000000007.8.bin").apply { writeBytes(mapWithPairs(0x1010 to 0x2000, 0x1010 to 0x3000)) }
        val info = FexCodeMaps.readInfo(file)!!
        assertEquals(1, info.entries)
        assertEquals(1, info.libraries)
        assertEquals(2, info.indirectBranches)
        assertEquals(2, FexCodeMaps.pairKeysOf(file).size)
    }

    @Test
    fun `a delta keeps only unsent pairs, and none while the server does not take them`() {
        val full = tmp.newFile("game.exe-0000000000000007.9.bin").apply { writeBytes(mapWithPairs(0x1010 to 0x2000, 0x1010 to 0x3000)) }

        val withoutPairs = tmp.newFile("without.delta")
        assertEquals(1, FexCodeMaps.writeDelta(full, withoutPairs, emptySet(), emptySet(), keepPairs = false))
        assertEquals(0, FexCodeMaps.readInfo(withoutPairs)!!.indirectBranches)

        val first = tmp.newFile("first.delta")
        FexCodeMaps.writeDelta(full, first, emptySet(), emptySet(), keepPairs = true)
        val sentPairs = FexCodeMaps.pairKeysOf(first)
        val sentBlocks = FexCodeMaps.blockKeysOf(first)

        val next = tmp.newFile("game.exe-0000000000000007.10.bin").apply { writeBytes(mapWithPairs(0x1010 to 0x2000, 0x1020 to 0x2000)) }
        val second = tmp.newFile("second.delta")
        assertEquals(0, FexCodeMaps.writeDelta(next, second, sentBlocks, sentPairs, keepPairs = true))
        assertEquals(1, FexCodeMaps.readInfo(second)!!.indirectBranches)

        val again = tmp.newFile("third.delta")
        FexCodeMaps.writeDelta(next, again, sentBlocks, sentPairs + FexCodeMaps.pairKeysOf(second), keepPairs = true)
        assertNull(FexCodeMaps.readInfo(again))
    }

    // Written by FEX 2611.1-gn9 on an AYN Odin 3 for the Castlevania Belmont's Curse demo with indirect branch
    // recording on, cut to its first 300 blocks and 700 indirect branch records (all 33 library records kept).
    private val indirectFixtureName = "castlevania_demo.exe-dc4dfc928a9853a9.134401664583785092.bin"

    private fun indirectFixture(): File {
        val bytes = javaClass.classLoader!!.getResourceAsStream("fexcodemaps/$indirectFixtureName")!!.use { it.readBytes() }
        return tmp.newFile(indirectFixtureName).apply { writeBytes(bytes) }
    }

    @Test
    fun `reads a real map with indirect branch records`() {
        val map = indirectFixture()
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals("castlevania_demo.exe", info.mainExe)
        assertEquals("dc4dfc928a9853a9", info.mainFileId)
        assertEquals(64, info.bitness)
        assertEquals(300, info.entries)
        assertEquals(33, info.libraries)
        assertEquals(700, info.indirectBranches)
        assertEquals(700, FexCodeMaps.pairKeysOf(map).size)
    }

    @Test
    fun `a real map's pairs go up once`() {
        val map = indirectFixture()
        val first = tmp.newFile("first-real.delta")
        assertEquals(300, FexCodeMaps.writeDelta(map, first, emptySet(), emptySet(), keepPairs = true))
        assertEquals(map.length(), first.length())

        val second = tmp.newFile("second-real.delta")
        assertEquals(0, FexCodeMaps.writeDelta(map, second, FexCodeMaps.blockKeysOf(first), FexCodeMaps.pairKeysOf(first), keepPairs = true))
        assertNull(FexCodeMaps.readInfo(second))

        val withoutPairs = tmp.newFile("without-real.delta")
        assertEquals(300, FexCodeMaps.writeDelta(map, withoutPairs, emptySet(), emptySet(), keepPairs = false))
        assertEquals(map.length() - 700L * 36, withoutPairs.length())
    }

    @Test
    fun `a map without indirect branch records is unchanged by the pair handling`() {
        val full = fixture()
        val delta = tmp.newFile("old-format.delta")
        assertEquals(318, FexCodeMaps.writeDelta(full, delta, emptySet(), emptySet(), keepPairs = true))
        assertTrue(full.readBytes().contentEquals(delta.readBytes()))
        assertEquals(0, FexCodeMaps.readInfo(full)!!.indirectBranches)
    }

    // Extension records as FEX writes them: {all ones, 0xffffffdc}, u8 kind, u8 version, u16 0, u32 payload
    // length, payload; zero-padded to a multiple of 12 bytes, and the length includes the padding.
    private fun extension(kind: Int, version: Int, payload: ByteArray): ByteArray {
        val padded = (20 + payload.size + 11) / 12 * 12 - 20
        val buf = ByteBuffer.allocate(20 + padded).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(-1L).putInt(-36).put(kind.toByte()).put(version.toByte()).putShort(0).putInt(padded).put(payload)
        return buf.array()
    }

    private fun entryFlags(offset: Int, flags: Int) =
        extension(2, 1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(7L).putInt(offset).putInt(flags).array())

    private fun codeWrite(page: Int, reasons: Int) =
        extension(3, 1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(7L).putInt(page).put(reasons.toByte()).array())

    private val bothKinds = FexCodeMaps.KNOWN_EXTENSIONS

    /** The pair-free map of [mapWithPairs], then [records], then one more block at 0x5000. */
    private fun mapWith(vararg records: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(mapWithPairs())
        records.forEach { out.write(it) }
        out.write(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(7L).putInt(0x5000).array())
        return out.toByteArray()
    }

    private fun extensionsIn(map: File): List<FexCodeMaps.Extension> {
        val found = ArrayList<FexCodeMaps.Extension>()
        FexCodeMaps.forEachRecord(map.readBytes()) { fileId, blockOffset, raw ->
            if (fileId == -1L && blockOffset == -36) found.add(FexCodeMaps.parseExtension(raw)!!)
        }
        return found
    }

    @Test
    fun `an old map has no extension records and its delta is unchanged with every kind accepted`() {
        val full = fixture()
        val info = FexCodeMaps.readInfo(full)!!
        assertEquals(0, info.entryFlags)
        assertEquals(0, info.codeWrites)
        assertEquals(0, info.otherExtensions)
        val delta = tmp.newFile("old-ext.delta")
        assertEquals(318, FexCodeMaps.writeDelta(full, delta, emptySet(), emptySet(), true, bothKinds))
        assertTrue(full.readBytes().contentEquals(delta.readBytes()))
    }

    @Test
    fun `reads entry flag and code write records and the blocks after them`() {
        val map = tmp.newFile("game.exe-0000000000000007.11.bin").apply { writeBytes(mapWith(entryFlags(0x1000, 1), codeWrite(0x2000, 0x10))) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries)
        assertEquals(1, info.libraries)
        assertEquals(1, info.entryFlags)
        assertEquals(1, info.codeWrites)
        assertEquals(0, info.otherExtensions)
        assertEquals(2, FexCodeMaps.blockKeysOf(map).size)
        val records = extensionsIn(map)
        assertEquals(listOf(2, 3), records.map { it.kind })
        assertEquals(0x1000, records[0].offset)
        assertEquals(1, records[0].bits)
        assertEquals(0x2000, records[1].offset)
        assertEquals(0x10, records[1].bits)
    }

    @Test
    fun `an unknown kind is skipped by its length and never uploaded`() {
        val unknown = extension(9, 1, ByteArray(10) { 0x55 })
        val map = tmp.newFile("game.exe-0000000000000007.12.bin").apply { writeBytes(mapWith(unknown, codeWrite(0x2000, 1))) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries) // the block after the record is still read
        assertEquals(1, info.codeWrites)
        assertEquals(1, info.otherExtensions)

        val delta = tmp.newFile("unknown.delta")
        assertEquals(2, FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, -1))
        assertEquals(listOf(3), extensionsIn(delta).map { it.kind })
        assertEquals(0, FexCodeMaps.readInfo(delta)!!.otherExtensions)
    }

    @Test
    fun `a newer version of a known kind is skipped and never uploaded`() {
        val newer = extension(2, 2, ByteArray(24))
        val map = tmp.newFile("game.exe-0000000000000007.13.bin").apply { writeBytes(mapWith(newer)) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries)
        assertEquals(0, info.entryFlags)
        assertEquals(1, info.otherExtensions)

        val delta = tmp.newFile("newer.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds)
        assertTrue(extensionsIn(delta).isEmpty())
    }

    @Test
    fun `a cut-off extension record ends the map`() {
        val whole = mapWith(entryFlags(0x1000, 1))
        for (cut in listOf(4, 12 + 4, 12 + 8 + 6)) { // in the entry's offset, in the header, in the payload
            val record = codeWrite(0x3000, 1)
            val map = tmp.newFile("game.exe-0000000000000007.cut$cut.bin").apply { writeBytes(whole + record.copyOf(cut)) }
            val info = FexCodeMaps.readInfo(map)
            if (cut < 12) {
                assertNull(info) // not a record yet: bytes left over, as before
                continue
            }
            info!!
            assertEquals(2, info.entries)
            assertEquals(1, info.entryFlags)
            assertEquals(0, info.codeWrites)

            val delta = tmp.newFile("cut$cut.delta")
            assertEquals(2, FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds))
            assertEquals(whole.size.toLong(), delta.length()) // the cut-off bytes are not sent
            val deltaInfo = FexCodeMaps.readInfo(delta)!!
            assertEquals(2, deltaInfo.entries)
            assertEquals(1, deltaInfo.entryFlags)
        }
    }

    @Test
    fun `only accepted kinds are kept in a delta`() {
        val map = tmp.newFile("game.exe-0000000000000007.14.bin").apply { writeBytes(mapWith(entryFlags(0x1000, 1), codeWrite(0x2000, 1))) }

        val none = tmp.newFile("none.delta")
        FexCodeMaps.writeDelta(map, none, emptySet(), emptySet(), false, 0)
        assertTrue(extensionsIn(none).isEmpty())
        assertEquals(mapWith().size.toLong(), none.length())

        val codeWritesOnly = tmp.newFile("kind3.delta")
        FexCodeMaps.writeDelta(map, codeWritesOnly, emptySet(), emptySet(), false, FexCodeMaps.extensionBit(3))
        assertEquals(listOf(3), extensionsIn(codeWritesOnly).map { it.kind })

        val both = tmp.newFile("both.delta")
        FexCodeMaps.writeDelta(map, both, emptySet(), emptySet(), false, bothKinds)
        assertEquals(setOf(2, 3), extensionsIn(both).map { it.kind }.toSet())

        // Kind 1 is not read by the app: a server that lists it does not make the app keep it.
        assertEquals(0, FexCodeMaps.KNOWN_EXTENSIONS and FexCodeMaps.extensionBit(1))
    }

    @Test
    fun `a delta has one record per entry and per page with the bits OR-ed`() {
        val map = tmp.newFile("game.exe-0000000000000007.15.bin").apply {
            writeBytes(mapWith(entryFlags(0x1000, 1), codeWrite(0x2000, 0x1), entryFlags(0x1000, 2), codeWrite(0x2000, 0x10), codeWrite(0x3000, 0x1)))
        }
        assertEquals(2, FexCodeMaps.readInfo(map)!!.entryFlags)
        assertEquals(3, FexCodeMaps.readInfo(map)!!.codeWrites)

        val delta = tmp.newFile("merged.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds)
        val records = extensionsIn(delta)
        assertEquals(3, records.size)
        assertEquals(3, records.single { it.kind == 2 && it.offset == 0x1000 }.bits)
        assertEquals(0x11, records.single { it.kind == 3 && it.offset == 0x2000 }.bits)
        assertEquals(0x1, records.single { it.kind == 3 && it.offset == 0x3000 }.bits)
        assertEquals(1, FexCodeMaps.readInfo(delta)!!.entryFlags)
        assertEquals(2, FexCodeMaps.readInfo(delta)!!.codeWrites)
    }

    @Test
    fun `sent extension records go up again only with new bits`() {
        val first = tmp.newFile("game.exe-0000000000000007.16.bin").apply { writeBytes(mapWith(entryFlags(0x1000, 1), codeWrite(0x2000, 1))) }
        val firstDelta = tmp.newFile("first-ext.delta")
        FexCodeMaps.writeDelta(first, firstDelta, emptySet(), emptySet(), false, bothKinds)
        val sentBlocks = FexCodeMaps.blockKeysOf(firstDelta)
        val sent = HashMap<Long, Int>()
        FexCodeMaps.addSentExtensions(sent, FexCodeMaps.sentExtensionRecordsOf(firstDelta.readBytes()))
        assertEquals(2, sent.size)

        // Same records again: nothing new, so the delta is not worth sending.
        val again = tmp.newFile("again-ext.delta")
        assertEquals(0, FexCodeMaps.writeDelta(first, again, sentBlocks, emptySet(), false, bothKinds, sent))
        assertNull(FexCodeMaps.readInfo(again))

        // A new flag on the same entry and a new page go up, with no new blocks.
        val next = tmp.newFile("game.exe-0000000000000007.17.bin").apply {
            writeBytes(mapWith(entryFlags(0x1000, 2), codeWrite(0x2000, 1), codeWrite(0x4000, 1)))
        }
        val nextDelta = tmp.newFile("next-ext.delta")
        assertEquals(0, FexCodeMaps.writeDelta(next, nextDelta, sentBlocks, emptySet(), false, bothKinds, sent))
        val info = FexCodeMaps.readInfo(nextDelta)!!
        assertEquals(0, info.entries)
        assertEquals(1, info.entryFlags)
        assertEquals(1, info.codeWrites)
        assertEquals(0x4000, extensionsIn(nextDelta).single { it.kind == 3 }.offset)
    }

    @Test
    fun `a known kind with another payload length is skipped as unknown`() {
        val map = tmp.newFile("game.exe-0000000000000007.18.bin").apply {
            writeBytes(mapWith(extension(2, 1, ByteArray(4)), extension(3, 1, ByteArray(20))))
        }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries)
        assertEquals(0, info.entryFlags)
        assertEquals(0, info.codeWrites)
        assertEquals(2, info.otherExtensions)
    }

    @Test
    fun `the payload length is skipped exactly, with no padding of the reader's own`() {
        // A 6-byte payload with length 6: the next block starts right after it.
        val record = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN).putLong(-1L).putInt(-36).put(9.toByte()).put(1.toByte()).putShort(0).putInt(6).array()
        val map = tmp.newFile("game.exe-0000000000000007.19.bin").apply { writeBytes(mapWith(record)) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries)
        assertEquals(1, info.otherExtensions)
    }

    // Shared test vectors: the FEX writer test (GameNative/FEX, unittests/APITests/CodeMap.cpp) writes these
    // bytes, and the code map server tests read them. File id 0x1122334455667788.
    private val kind2Hex = "ffffffffffffffffdcffffff02010000100000008877665544332211bc1a000001000000"
    private val kind3Hex = "ffffffffffffffffdcffffff030100001000000088776655443322110030000008000000"
    private val kind9Hex = "ffffffffffffffffdcffffff090100001c0000000102030405060708090a0b0c0d0e0f10111213140000000000000000"
    private val mapHeadHex = "ffffffffffffffffefffffff8877665544332211" +
        "ffffffffffffffffffffffff8877665544332211433a5c67616d655c67616d652e65786500000000" +
        "8877665544332211001000008877665544332211bc1a0000"
    private val mapHex = mapHeadHex + kind2Hex + kind3Hex + kind9Hex

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun `reads the shared test vectors`() {
        assertEquals(204, hex(mapHex).size)
        val map = tmp.newFile("game.exe-1122334455667788.20.bin").apply { writeBytes(hex(mapHex)) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals("game.exe", info.mainExe)
        assertEquals("1122334455667788", info.mainFileId)
        assertEquals(64, info.bitness)
        assertEquals(2, info.entries)
        assertEquals(1, info.libraries)
        assertEquals(1, info.entryFlags)
        assertEquals(1, info.codeWrites)
        assertEquals(1, info.otherExtensions)

        val records = extensionsIn(map)
        assertEquals(listOf(2, 3, 9), records.map { it.kind })
        assertEquals(0x1abc, records[0].offset)
        assertEquals(1, records[0].bits)
        assertEquals(0x3000, records[1].offset)
        assertEquals(0x08, records[1].bits)
        assertEquals(0x1122334455667788L, records[1].fileId)

        // The app writes kinds 2 and 3 with the same bytes.
        assertTrue(hex(kind2Hex).contentEquals(FexCodeMaps.extensionRecord(2, 0x1122334455667788L, 0x1abc, 1)))
        assertTrue(hex(kind3Hex).contentEquals(FexCodeMaps.extensionRecord(3, 0x1122334455667788L, 0x3000, 0x08)))

        // The delta keeps kinds 2 and 3 byte for byte and drops kind 9.
        val delta = tmp.newFile("vectors.delta")
        assertEquals(2, FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds))
        assertTrue(hex(mapHeadHex + kind2Hex + kind3Hex).contentEquals(delta.readBytes()))
    }

    @Test
    fun `the reasons of one page are OR-ed in the delta`() {
        val writeFault = hex(kind3Hex).also { it[32] = 1.toByte() }
        val map = tmp.newFile("game.exe-1122334455667788.21.bin").apply { writeBytes(hex(mapHeadHex + kind3Hex) + writeFault) }
        assertEquals(2, FexCodeMaps.readInfo(map)!!.codeWrites)
        val delta = tmp.newFile("or.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds)
        val merged = hex(kind3Hex).also { it[32] = 9.toByte() }
        assertTrue((hex(mapHeadHex) + merged).contentEquals(delta.readBytes()))
    }

    private fun mapStartedAt(ms: Long) = tmp.newFile("game.exe-0000000000000007.${ms * 10_000 + 116444736000000000L}.bin")

    @Test
    fun `a queued map keeps its own launch's options when a later launch has others`() {
        val sessions = tmp.newFolder("sessions")
        val tA = 1_795_692_858_000L
        val tB = tA + 3_600_000L
        val intermediate = mapOf("TSOEnabled" to "1", "VectorTSOEnabled" to "0", "MemcpySetTSOEnabled" to "0", "HalfBarrierTSOEnabled" to "1", "Multiblock" to "1")
        val performance = mapOf("TSOEnabled" to "0", "VectorTSOEnabled" to "0", "MemcpySetTSOEnabled" to "0", "HalfBarrierTSOEnabled" to "0", "Multiblock" to "1")

        // Launch A writes a map whose upload fails, so it is still queued when launch B starts with other options.
        FexCodeMaps.writeSessionOptions(sessions, tA, "INTERMEDIATE", intermediate)
        val mapA = mapStartedAt(tA + 5_000)
        FexCodeMaps.writeSessionOptions(sessions, tB, "PERFORMANCE", performance)
        val mapB = mapStartedAt(tB + 5_000)
        val older = mapStartedAt(tA - 60_000)

        val metaA = JSONObject().also { FexCodeMaps.putSessionOptions(it, FexCodeMaps.sessionOptionsFor(sessions, mapA)) }
        assertEquals("INTERMEDIATE", metaA.getString("fexPreset"))
        assertEquals(true, metaA.get("fexTsoEnabled"))
        assertEquals(false, metaA.get("fexVectorTsoEnabled"))
        assertEquals(true, metaA.get("fexHalfBarrierTsoEnabled"))

        val metaB = JSONObject().also { FexCodeMaps.putSessionOptions(it, FexCodeMaps.sessionOptionsFor(sessions, mapB)) }
        assertEquals("PERFORMANCE", metaB.getString("fexPreset"))
        assertEquals(false, metaB.get("fexTsoEnabled"))
        assertEquals(false, metaB.get("fexHalfBarrierTsoEnabled"))
        assertEquals(true, metaB.get("fexMultiblock"))

        val metaOlder = JSONObject().also { FexCodeMaps.putSessionOptions(it, FexCodeMaps.sessionOptionsFor(sessions, older)) }
        assertTrue(metaOlder.isNull("fexPreset"))
        assertTrue(metaOlder.isNull("fexTsoEnabled"))
    }

    @Test
    fun `a map whose launch was pruned gets no options rather than a newer launch's`() {
        val sessions = tmp.newFolder("pruned")
        val t0 = 1_795_692_858_000L
        val map = mapStartedAt(t0 + 1_000)
        for (i in 0..10) FexCodeMaps.writeSessionOptions(sessions, t0 + i * 60_000L, "P$i", mapOf("TSOEnabled" to "1"))
        assertEquals(10, sessions.listFiles()!!.size)
        assertNull(FexCodeMaps.sessionOptionsFor(sessions, map))
        assertEquals("P10", FexCodeMaps.sessionOptionsFor(sessions, mapStartedAt(t0 + 11 * 60_000L))!!.getString("preset"))
    }
}
