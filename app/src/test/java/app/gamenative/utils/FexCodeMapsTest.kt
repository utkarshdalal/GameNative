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
    fun `an unknown kind is skipped by its length and stripped when not listed`() {
        val unknown = extension(9, 1, ByteArray(10) { 0x55 })
        val map = tmp.newFile("game.exe-0000000000000007.12.bin").apply { writeBytes(mapWith(unknown, codeWrite(0x2000, 1))) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries) // the block after the record is still read
        assertEquals(1, info.codeWrites)
        assertEquals(1, info.otherExtensions)

        val delta = tmp.newFile("unknown.delta")
        assertEquals(2, FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds))
        assertEquals(listOf(3), extensionsIn(delta).map { it.kind })
        assertEquals(0, FexCodeMaps.readInfo(delta)!!.otherExtensions)
    }

    @Test
    fun `an unknown kind the server listed is uploaded unchanged`() {
        val unknown = extension(9, 1, ByteArray(10) { 0x55 })
        val map = tmp.newFile("game.exe-0000000000000007.40.bin").apply { writeBytes(mapWith(unknown, codeWrite(0x2000, 1))) }

        val delta = tmp.newFile("listed.delta")
        assertEquals(2, FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds or FexCodeMaps.extensionBit(9)))
        // In place, byte for byte; the merged kind 3 record goes at the end.
        assertTrue((mapWith(unknown) + codeWrite(0x2000, 1)).contentEquals(delta.readBytes()))
        val info = FexCodeMaps.readInfo(delta)!!
        assertEquals(1, info.otherExtensions)
        assertEquals(2, info.extensions)

        // A delta holding only opaque records is still worth sending.
        val sentBlocks = FexCodeMaps.blockKeysOf(map)
        val only = tmp.newFile("listed-only.delta")
        assertEquals(0, FexCodeMaps.writeDelta(map, only, sentBlocks, emptySet(), false, FexCodeMaps.extensionBit(9)))
        assertEquals(1, FexCodeMaps.readInfo(only)!!.extensions)
    }

    @Test
    fun `a newer version of a known kind is uploaded unchanged only when its kind is listed`() {
        val newer = extension(2, 2, ByteArray(24))
        val map = tmp.newFile("game.exe-0000000000000007.13.bin").apply { writeBytes(mapWith(newer)) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries)
        assertEquals(0, info.entryFlags)
        assertEquals(1, info.otherExtensions)

        val stripped = tmp.newFile("newer-off.delta")
        FexCodeMaps.writeDelta(map, stripped, emptySet(), emptySet(), false, FexCodeMaps.extensionBit(3))
        assertTrue(extensionsIn(stripped).isEmpty())

        val delta = tmp.newFile("newer.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds)
        assertTrue(mapWith(newer).contentEquals(delta.readBytes()))
    }

    @Test
    fun `a malformed record of a kind and version the app reads is not passed through`() {
        val map = tmp.newFile("game.exe-0000000000000007.41.bin").apply { writeBytes(mapWith(extension(2, 1, ByteArray(4)))) }
        val delta = tmp.newFile("malformed.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, -1)
        assertTrue(extensionsIn(delta).isEmpty())
    }

    @Test
    fun `the FEX mask is exactly the listed kinds`() {
        assertTrue(FexCodeMaps.isOpaque(FexCodeMaps.parseExtension(extension(9, 1, ByteArray(4)))!!))
        assertTrue(FexCodeMaps.isOpaque(FexCodeMaps.parseExtension(extension(3, 2, ByteArray(16)))!!))
        assertFalse(FexCodeMaps.isOpaque(FexCodeMaps.parseExtension(codeWrite(0x1000, 1))!!))
        assertEquals(0, FexCodeMaps.extensionBit(32))
    }

    @Test
    fun `capture options keep only short printable FEX_CODEMAP options`() {
        val options = linkedMapOf(
            "FEX_CODEMAPSAMPLE" to "1",
            "FEX_CODEMAP_X2" to "a b-c.d",
            "FEX_CODEMAP" to "1", // the prefix alone
            "FEX_TSOENABLED" to "0", // not a code map option
            "fex_codemapsample" to "1", // lower case
            "FEX_CODEMAPEXTENSIONS" to "255", // set by the app
            "FEX_CODEMAPINDIRECTBRANCHES" to "1", // set by the app
            "FEX_CODEMAPLONG" to "x".repeat(65),
            "FEX_CODEMAPEMPTY" to "",
            "FEX_CODEMAPCTRL" to "1\n2",
            "FEX_CODEMAPUNICODE" to "\u00e9",
        )
        assertEquals(mapOf("FEX_CODEMAPSAMPLE" to "1", "FEX_CODEMAP_X2" to "a b-c.d"), FexCodeMaps.filterCaptureOptions(options))
        assertEquals(mapOf("FEX_CODEMAPSAMPLE" to "1"), FexCodeMaps.parseCaptureOptions(JSONObject(mapOf("FEX_CODEMAPSAMPLE" to "1", "OTHER" to "1")).toString()))
        assertEquals(emptyMap<String, String>(), FexCodeMaps.parseCaptureOptions(""))
        assertEquals(emptyMap<String, String>(), FexCodeMaps.parseCaptureOptions("not json"))
        val many = (0 until 40).associate { "FEX_CODEMAPN$it" to "1" }
        assertEquals(16, FexCodeMaps.filterCaptureOptions(many).size)
    }

    @Test
    fun `file hashes are cached by path, size and modification time`() {
        val cache = File(tmp.root, "hashes/cache.json")
        val lib = tmp.newFile("game.dll").apply { writeBytes("abc".toByteArray()) }
        val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

        val first = FexFileHashes(cache)
        assertEquals(abc, first.sha256(lib))
        assertEquals(abc, first.sha256(lib))
        assertEquals(1, first.hashed)
        first.save()
        assertTrue(cache.isFile)

        // A later pass reads the cache and does not read the file again.
        val second = FexFileHashes(cache)
        assertEquals(abc, second.sha256(lib))
        assertEquals(0, second.hashed)

        // Changed content with a new size and time is hashed again.
        lib.writeBytes("abcd".toByteArray())
        lib.setLastModified(lib.lastModified() + 5_000)
        assertEquals("88d4266fd4e6338d13b845fcf289579d209c897823b9217da3e161936f031589", second.sha256(lib))
        assertEquals(1, second.hashed)
        assertNull(second.sha256(File(tmp.root, "missing.dll")))
    }

    @Test
    fun `library hashes name each library of a map once`() {
        val lib = tmp.newFile("game.exe").apply { writeBytes("abc".toByteArray()) }
        val map = hex(mapHeadHex) + hex(mapHeadHex).copyOfRange(20, 60) // the library record twice
        val hashes = FexFileHashes(File(tmp.root, "lib-hashes.json"))
        val paths = ArrayList<String>()
        val out = FexCodeMaps.libraryHashes(map, { paths.add(it); lib }, hashes)
        assertEquals(listOf("C:\\game\\game.exe"), paths)
        assertEquals(1, out.length())
        val entry = out.getJSONObject(0)
        assertEquals("1122334455667788", entry.getString("fileId"))
        assertEquals(3L, entry.getLong("size"))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", entry.getString("sha256"))
        assertEquals(0, FexCodeMaps.libraryHashes(map, { null }, hashes).length())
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

    // A kind 9 record as FEX writes it: region id, main file id, size, ordinal, flags, code pages, written pages.
    private fun region(id: Long, size: Long, codePages: Int = 16, writtenPages: Int = 0) = extension(
        9,
        1,
        ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(id).putLong(7L).putLong(size).putInt(0).putInt(0).putInt(codePages).putInt(writtenPages).array(),
    )

    private fun block(fileId: Long, offset: Int) = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(fileId).putInt(offset).array()

    private fun blocks(fileId: Long, offsets: List<Int>) = offsets.map { block(fileId, it) }.toTypedArray()

    // Code that was all there before it ran: blocks in no order of address (here: falling).
    private fun falling(n: Int, from: Int = 0x90000) = List(n) { from - 8 * it }

    // Code compiled as it is needed: each new piece above the last.
    private fun climbing(n: Int, from: Int = 0) = List(n) { from + 0x40 * it }

    private val heap = 0x1111111111111111L
    private val chunk = 0x2222222222222222L
    private val generatedCode = FexCodeMaps.extensionBit(9)

    private fun blocksOf(map: File, fileId: Long): List<Int> {
        val found = ArrayList<Int>()
        FexCodeMaps.forEachRecord(map.readBytes()) { id, blockOffset, _ -> if (id == fileId) found.add(blockOffset) }
        return found
    }

    private fun regionsIn(map: File): List<FexGeneratedCode.Region> {
        val found = ArrayList<FexGeneratedCode.Region>()
        FexCodeMaps.forEachRecord(map.readBytes()) { _, _, raw -> FexGeneratedCode.parse(raw)?.let { found.add(it) } }
        return found
    }

    @Test
    fun `a region of generated code is judged by its blocks in the order they came`() {
        val big = FexGeneratedCode.parse(region(heap, 0x2c65000L))!!
        assertEquals(heap, big.id)
        assertEquals(0x2c65000L, big.size)
        assertFalse(FexGeneratedCode.isSent(big, 999, 1))
        assertTrue(FexGeneratedCode.isSent(big, 1000, 49))
        assertFalse(FexGeneratedCode.isSent(big, 1000, 50))
        assertTrue(FexGeneratedCode.isSent(big, 6890, 32))
        assertFalse(FexGeneratedCode.isSent(FexGeneratedCode.parse(region(chunk, 0x10000L))!!, 1391, 152))
        // Written over after it ran.
        assertFalse(FexGeneratedCode.isSent(FexGeneratedCode.parse(region(heap, 0x2c65000L, 16, 5))!!, 5000, 1))
        assertTrue(FexGeneratedCode.isSent(FexGeneratedCode.parse(region(heap, 0x2c65000L, 16, 4))!!, 5000, 1))
        // More blocks than the bytes hold as code that stays: a page rewritten in place.
        assertFalse(FexGeneratedCode.isSent(FexGeneratedCode.parse(region(chunk, 0x1000L))!!, 1596, 8))
        // Not a region record: another length, another kind.
        assertNull(FexGeneratedCode.parse(extension(9, 1, ByteArray(10) { 0x55 })))
        assertNull(FexGeneratedCode.parse(codeWrite(0x2000, 1)))
    }

    @Test
    fun `code generated once is uploaded, code compiled while the game runs is not`() {
        val chunkWrite = extension(3, 1, ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(chunk).putInt(0x3000).put(1).array())
        val chunkPair = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(-1L).putInt(-35).putLong(7L).putInt(0x1010).putLong(chunk).putInt(0x40).array()
        val map = tmp.newFile("game.exe-0000000000000007.60.bin").apply {
            writeBytes(
                mapWith(
                    region(heap, 0x2c65000L, 4, 0),
                    region(chunk, 0x10000L),
                    *blocks(heap, falling(1200)),
                    *blocks(chunk, climbing(1000)),
                    chunkWrite,
                    chunkPair,
                    region(heap, 0x2c65000L, 40, 0),
                ),
            )
        }
        val mask = bothKinds or generatedCode

        val first = tmp.newFile("first.delta")
        assertEquals(2 + 1200, FexCodeMaps.writeDelta(map, first, emptySet(), emptySet(), true, mask))
        assertEquals(falling(1200), blocksOf(first, heap))
        assertTrue(blocksOf(first, chunk).isEmpty())
        // The region that is sent: its last record, once; nothing of the other one.
        assertEquals(listOf(heap), regionsIn(first).map { it.id })
        assertEquals(40, regionsIn(first).single().codePages)
        assertTrue(extensionsIn(first).none { it.kind == 3 })
        assertEquals(0, FexCodeMaps.readInfo(first)!!.indirectBranches)

        // The same session again: nothing new, so nothing to upload (the region's counters alone are not news).
        val again = tmp.newFile("again.delta")
        assertEquals(0, FexCodeMaps.writeDelta(map, again, FexCodeMaps.blockKeysOf(first), emptySet(), true, mask))
        val info = FexCodeMaps.readInfo(again)!!
        assertEquals(0, info.extensions)
        assertEquals(0, info.indirectBranches)

        // A later session found three more blocks of the region: they go up with its record.
        val later = tmp.newFile("game.exe-0000000000000007.61.bin").apply {
            writeBytes(mapWith(region(heap, 0x2c65000L, 41, 0), *blocks(heap, falling(1200) + listOf(0x10, 0x30, 0x20))))
        }
        val next = tmp.newFile("next.delta")
        assertEquals(3, FexCodeMaps.writeDelta(later, next, FexCodeMaps.blockKeysOf(first), emptySet(), true, mask))
        assertEquals(listOf(0x10, 0x30, 0x20), blocksOf(next, heap))
        assertEquals(41, regionsIn(next).single().codePages)
    }

    @Test
    fun `a game that compiles as it runs has nothing new to send after its first session`() {
        val mask = bothKinds or generatedCode
        val session = { n: Int, from: Int ->
            tmp.newFile("game.exe-0000000000000007.7$n.bin").apply {
                writeBytes(mapWith(region(chunk, 0x10000L), *blocks(chunk, climbing(1000, from)), region(chunk, 0x10000L, 20, 0)))
            }
        }
        val first = tmp.newFile("jit-first.delta")
        assertEquals(2, FexCodeMaps.writeDelta(session(1, 0), first, emptySet(), emptySet(), true, mask))
        assertTrue(regionsIn(first).isEmpty())
        // The next launch has the same code at other offsets: still nothing of it, and so no upload.
        val second = tmp.newFile("jit-second.delta")
        assertEquals(0, FexCodeMaps.writeDelta(session(2, 0x20), second, FexCodeMaps.blockKeysOf(first), emptySet(), true, mask))
        assertEquals(0, FexCodeMaps.readInfo(second)!!.extensions)
    }

    @Test
    fun `no region is uploaded while the server does not take the kind, or from a session too short to judge`() {
        val map = tmp.newFile("game.exe-0000000000000007.80.bin").apply {
            writeBytes(mapWith(region(heap, 0x2c65000L), *blocks(heap, falling(1200))))
        }
        val off = tmp.newFile("off.delta")
        assertEquals(2, FexCodeMaps.writeDelta(map, off, emptySet(), emptySet(), true, bothKinds))
        assertTrue(blocksOf(off, heap).isEmpty())
        assertTrue(regionsIn(off).isEmpty())

        val short = tmp.newFile("game.exe-0000000000000007.81.bin").apply {
            writeBytes(mapWith(region(heap, 0x2c65000L), *blocks(heap, falling(999))))
        }
        val few = tmp.newFile("few.delta")
        assertEquals(2, FexCodeMaps.writeDelta(short, few, emptySet(), emptySet(), true, bothKinds or generatedCode))
        assertTrue(blocksOf(few, heap).isEmpty())
        assertTrue(regionsIn(few).isEmpty())
    }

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

    // Kind 1 (blocks that ran) shared test vector: file id 0x1122334455667788, blocks 0x1000, 0x1005,
    // 0x1040, 0x1ffe and 0x3010; payload 25 bytes and 3 bytes of padding.
    private val kind1Hex = "ffffffffffffffffdcffffff010100001c000000887766554433221102000000010309002040c75f6f01000303000000"

    // A second record for the same file: 0x1005 (already in kind1Hex), 0x1100 and 0x2000.
    private val kind1LaterHex = "ffffffffffffffffdcffffff010100001c0000008877665544332211020000000101068ad30100000000000000000000"

    // Both records OR-ed: 0x1000, 0x1005, 0x1040, 0x1100, 0x1ffe, 0x2000, 0x3010.
    private val kind1MergedHex = "ffffffffffffffffdcffffff0101000028000000887766554433221103000000010409002040875f7ffd000000000000000303000000000000000000"

    // Only the blocks of kind1LaterHex that kind1Hex does not have: 0x1100 and 0x2000.
    private val kind1NewHex = "ffffffffffffffffdcffffff010100001c00000088776655443322110200000001000703000000000000000000000000"

    private val vectorFileId = 0x1122334455667788L

    // More shared vectors for the same file id: 0x0000, 0x1005 and 0x1100 (page 0 with K 0, page 1 with K 6),
    // then three records that do not decode: K 13, a page count of 3 (the third entry runs past the payload)
    // and version 2.
    private val kind1SharedSecondHex = "ffffffffffffffffdcffffff010100001c000000887766554433221102000000000000000001068ad301000000000000"
    private val kind1K13Hex = "ffffffffffffffffdcffffff010100001c00000088776655443322110200000001030d002040c75f6f01000303000000"
    private val kind1Pages3Hex = "ffffffffffffffffdcffffff010100001c000000887766554433221103000000010309002040c75f6f01000303000000"
    private val kind1V2Hex = "ffffffffffffffffdcffffff010200001c000000887766554433221102000000010309002040c75f6f01000303000000"

    private fun executedIn(map: File): List<Int> =
        FexCodeMaps.executedBlocksOf(map.readBytes()).offsetsOf(vectorFileId)

    private fun blockSet(vararg offsets: Int) = FexExecutedBlocks.BlockSet().apply {
        for (offset in offsets) add(vectorFileId, offset ushr 12, shortArrayOf((offset and 0xfff).toShort()))
    }

    @Test
    fun `decodes the executed block test vector`() {
        val bytes = hex(kind1Hex)
        assertEquals(48, bytes.size)
        val record = FexExecutedBlocks.decode(bytes, 20, 0x1c)!!
        assertEquals(vectorFileId, record.fileId)
        assertEquals(listOf(1, 3), record.pages.map { it.page })
        assertEquals(5, record.blocks)

        val map = tmp.newFile("game.exe-1122334455667788.30.bin").apply { writeBytes(hex(mapHeadHex + kind1Hex)) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.entries)
        assertEquals(1, info.executedBlockRecords)
        assertEquals(5, info.executedBlocks)
        assertEquals(0, info.otherExtensions)
        assertEquals(1, info.extensions)
        assertEquals(listOf(0x1000, 0x1005, 0x1040, 0x1ffe, 0x3010), executedIn(map))
        assertEquals(1, extensionsIn(map).single().kind)
    }

    @Test
    fun `the encoder writes the test vectors byte for byte`() {
        assertEquals(kind1Hex, hexOf(blockSet(0x1000, 0x1005, 0x1040, 0x1ffe, 0x3010).encode()))
        assertEquals(kind1LaterHex, hexOf(blockSet(0x1005, 0x1100, 0x2000).encode()))
        // The Rice parameter with the fewest bits, the smallest one on a tie (9 and 10 both take 47 bits).
        assertEquals(9, FexExecutedBlocks.bestK(shortArrayOf(0x000, 0x005, 0x040, 0xffe)))
        assertEquals(3, FexExecutedBlocks.bestK(shortArrayOf(0x010)))
    }

    @Test
    fun `reads the other shared vectors`() {
        val map = tmp.newFile("game.exe-1122334455667788.38.bin").apply {
            writeBytes(hex(mapHeadHex + kind1Hex + kind1SharedSecondHex + kind1K13Hex + kind1Pages3Hex + kind1V2Hex))
        }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals(2, info.executedBlockRecords)
        assertEquals(8, info.executedBlocks)
        assertEquals(3, info.otherExtensions)
        assertEquals(listOf(0x0000, 0x1000, 0x1005, 0x1040, 0x1100, 0x1ffe, 0x3010), executedIn(map))
        // Same Rice parameter rule, so the same bytes.
        assertEquals(kind1SharedSecondHex, hexOf(blockSet(0x0000, 0x1005, 0x1100).encode()))
    }

    @Test
    fun `payload limits`() {
        // File id 0, one page, the entry bytes, then 4 zero bytes.
        fun decodes(vararg entry: Int): Boolean {
            val payload = ByteBuffer.allocate(12 + entry.size + 4).order(ByteOrder.LITTLE_ENDIAN).putLong(0L).putInt(1)
                .put(ByteArray(entry.size) { entry[it].toByte() }).array()
            return FexExecutedBlocks.decode(payload, 0, payload.size) != null
        }
        assertTrue(decodes(0, 0, 0)) // offset 0
        assertFalse(decodes(0, 0x80, 0x20, 0)) // 4097 blocks
        assertTrue(decodes(0, 0xff, 0x1f, 0, *IntArray(512))) // 4096 blocks
        assertFalse(decodes(0, 0, 12, 0x01, 0x00)) // offset 4096
        assertTrue(decodes(0, 0, 12, 0xfe, 0x1f)) // offset 4095
        assertFalse(decodes(0x80, 0x80, 0x40, 0, 0)) // page 0x100000
        assertTrue(decodes(0xff, 0xff, 0x3f, 0, 0)) // page 0xfffff
        assertFalse(decodes(0x80, 0x80, 0x80, 0x80, 0x80, 0x00, 0, 0)) // a 6-byte LEB128
        assertFalse(decodes(0x80, 0x80, 0x80, 0x80, 0x10, 0, 0)) // a LEB128 over 32 bits
    }

    private fun hexOf(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `encoded records decode to the same blocks`() {
        val random = java.util.Random(7)
        for (round in 0 until 20) {
            val truth = java.util.TreeSet<Int>()
            val span = if (round % 2 == 0) 1 shl 16 else 1 shl 26
            repeat(random.nextInt(30_000) + 1) { truth.add(random.nextInt(span)) }
            truth.add(0)
            if (round == 0) for (offset in 0x7000 until 0x8000) truth.add(offset) // one page with every offset
            val set = FexExecutedBlocks.BlockSet()
            for ((page, offsets) in truth.groupBy { it ushr 12 }) {
                set.add(vectorFileId, page, offsets.map { (it and 0xfff).toShort() }.toShortArray())
            }
            assertEquals(truth.size, set.size)
            val bytes = set.encode()
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 0
            while (pos < bytes.size) {
                assertEquals(-36, buf.getInt(pos + 8))
                assertEquals(1, bytes[pos + 12].toInt())
                val payloadBytes = buf.getInt(pos + 16)
                assertEquals(0, (20 + payloadBytes) % 12)
                assertTrue(payloadBytes <= FexExecutedBlocks.MAX_PAYLOAD_BYTES + 11)
                pos += 20 + payloadBytes
            }
            assertEquals(bytes.size, pos)
            assertEquals(truth.toList(), FexCodeMaps.executedBlocksOf(bytes).offsetsOf(vectorFileId))
        }
    }

    @Test
    fun `records of one file are OR-ed in the delta`() {
        val map = tmp.newFile("game.exe-1122334455667788.31.bin").apply { writeBytes(hex(mapHeadHex + kind1Hex + kind1LaterHex)) }
        assertEquals(2, FexCodeMaps.readInfo(map)!!.executedBlockRecords)
        assertEquals(8, FexCodeMaps.readInfo(map)!!.executedBlocks)
        val delta = tmp.newFile("kind1-or.delta")
        assertEquals(2, FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds))
        assertTrue(hex(mapHeadHex + kind1MergedHex).contentEquals(delta.readBytes()))
        assertEquals(7, FexCodeMaps.readInfo(delta)!!.executedBlocks)
    }

    @Test
    fun `only executed blocks not sent before are uploaded`() {
        val first = tmp.newFile("game.exe-1122334455667788.32.bin").apply { writeBytes(hex(mapHeadHex + kind1Hex)) }
        val firstDelta = tmp.newFile("kind1-first.delta")
        FexCodeMaps.writeDelta(first, firstDelta, emptySet(), emptySet(), false, bothKinds)
        // What a successful upload adds to the ledger.
        val sentBlocks = FexCodeMaps.blockKeysOf(firstDelta)
        val sent = FexCodeMaps.executedBlocksOf(firstDelta.readBytes())
        assertEquals(5, sent.size)

        // The same blocks again: nothing new, so the delta is not worth sending.
        val again = tmp.newFile("kind1-again.delta")
        assertEquals(0, FexCodeMaps.writeDelta(first, again, sentBlocks, emptySet(), false, bothKinds, emptyMap(), sent))
        assertNull(FexCodeMaps.readInfo(again))

        // A later session: only 0x1100 and 0x2000 go up, as one record.
        val next = tmp.newFile("game.exe-1122334455667788.33.bin").apply { writeBytes(hex(mapHeadHex + kind1LaterHex)) }
        val nextDelta = tmp.newFile("kind1-next.delta")
        assertEquals(0, FexCodeMaps.writeDelta(next, nextDelta, sentBlocks, emptySet(), false, bothKinds, emptyMap(), sent))
        val head = hex(mapHeadHex).copyOf(60) // the main executable and library records; the two blocks were sent
        assertTrue((head + hex(kind1NewHex)).contentEquals(nextDelta.readBytes()))
        assertEquals(2, FexCodeMaps.readInfo(nextDelta)!!.executedBlocks)

        // The ledger takes the new blocks; then the same map has nothing new.
        sent.add(FexCodeMaps.executedBlocksOf(nextDelta.readBytes()).let { FexExecutedBlocks.Record(vectorFileId, it.pagesOf(vectorFileId)) })
        assertEquals(7, sent.size)
        val last = tmp.newFile("kind1-last.delta")
        FexCodeMaps.writeDelta(next, last, sentBlocks, emptySet(), false, bothKinds, emptyMap(), sent)
        assertNull(FexCodeMaps.readInfo(last))
    }

    @Test
    fun `the sent ledger does not grow past its limit`() {
        val map = tmp.newFile("game.exe-1122334455667788.34.bin").apply { writeBytes(hex(mapHeadHex + kind1Hex)) }
        val sent = blockSet(0x9000)
        val delta = tmp.newFile("kind1-cap.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds, emptyMap(), sent, maxSentExecuted = 3)
        assertEquals(listOf(0x1000, 0x1005), executedIn(delta))

        val full = tmp.newFile("kind1-full.delta")
        FexCodeMaps.writeDelta(map, full, emptySet(), emptySet(), false, bothKinds, emptyMap(), sent, maxSentExecuted = 1)
        assertEquals(0, FexCodeMaps.readInfo(full)!!.executedBlockRecords)
        assertEquals(2, FexCodeMaps.readInfo(full)!!.entries)
    }

    @Test
    fun `a malformed executed block record is skipped and the map is kept`() {
        fun payload(vararg body: Int) =
            ByteBuffer.allocate(12 + body.size).order(ByteOrder.LITTLE_ENDIAN).putLong(vectorFileId).putInt(1)
                .put(ByteArray(body.size) { body[it].toByte() }).array()
        val bad = listOf(
            hex(kind1Hex).also { it[34] = 13 }, // K over 12
            hex(kind1Hex).also { it[28] = 3 }, // a third page runs past the payload
            extension(1, 1, payload(0, 0, 12, 0x01, 0x00)), // offset 4096
            extension(1, 1, payload(0, 0x80, 0x20, 0, 0)), // 4097 blocks in a page
            extension(1, 1, ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(vectorFileId).putInt(0).array()), // no pages
            // Shorter than the payload header: a payload length of 8, not padded.
            ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).putLong(-1L).putInt(-36).put(1.toByte()).put(1.toByte()).putShort(0).putInt(8).array(),
        )
        for ((i, record) in bad.withIndex()) {
            val map = tmp.newFile("game.exe-1122334455667788.bad$i.bin").apply { writeBytes(hex(mapHeadHex) + record + hex(kind2Hex)) }
            val info = FexCodeMaps.readInfo(map)!!
            assertEquals("record $i", 2, info.entries)
            assertEquals("record $i", 0, info.executedBlockRecords)
            assertEquals("record $i", 1, info.otherExtensions)
            assertEquals("record $i", 1, info.entryFlags) // the record after it is still read
            val delta = tmp.newFile("bad$i.delta")
            FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds)
            assertTrue("record $i", hex(mapHeadHex + kind2Hex).contentEquals(delta.readBytes()))
        }

        // A newer version of kind 1 is not decoded; with kind 1 listed it goes up unchanged.
        val newer = extension(1, 2, hex(kind1Hex).copyOfRange(20, 48))
        val map = tmp.newFile("game.exe-1122334455667788.newer.bin").apply { writeBytes(hex(mapHeadHex) + newer + hex(kind2Hex)) }
        assertEquals(1, FexCodeMaps.readInfo(map)!!.otherExtensions)
        val delta = tmp.newFile("newer-kind1.delta")
        FexCodeMaps.writeDelta(map, delta, emptySet(), emptySet(), false, bothKinds)
        assertTrue((hex(mapHeadHex) + newer + hex(kind2Hex)).contentEquals(delta.readBytes()))
        val stripped = tmp.newFile("newer-kind1-off.delta")
        FexCodeMaps.writeDelta(map, stripped, emptySet(), emptySet(), false, 6)
        assertTrue(hex(mapHeadHex + kind2Hex).contentEquals(stripped.readBytes()))
    }

    @Test
    fun `executed blocks are kept only when kind 1 is accepted`() {
        assertEquals(7, FexCodeMaps.KNOWN_EXTENSIONS)
        assertEquals(1, FexCodeMaps.EXECUTED_BLOCKS_BIT)
        assertEquals(FexCodeMaps.EXECUTED_BLOCKS_BIT, FexCodeMaps.extensionBit(1))
        val map = tmp.newFile("game.exe-1122334455667788.35.bin").apply { writeBytes(hex(mapHeadHex + kind1Hex + kind2Hex)) }

        val without = tmp.newFile("kind1-off.delta")
        FexCodeMaps.writeDelta(map, without, emptySet(), emptySet(), false, 6)
        assertTrue(hex(mapHeadHex + kind2Hex).contentEquals(without.readBytes()))

        val only = tmp.newFile("kind1-only.delta")
        FexCodeMaps.writeDelta(map, only, emptySet(), emptySet(), false, 1)
        assertTrue(hex(mapHeadHex + kind1Hex).contentEquals(only.readBytes()))

        // The ledger of kinds 2 and 3 does not take kind 1 records.
        assertEquals(20, FexCodeMaps.sentExtensionRecordsOf(hex(mapHeadHex + kind1Hex + kind2Hex)).size)
    }

    @Test
    fun `executed block records do not count toward the map size limit`() {
        val head = hex(mapHeadHex)
        val records = hex(kind1Hex)
        val blocks = ((FexCodeMaps.MAX_MAP_BYTES - head.size) / 12).toInt() // the largest map that is read today
        fun write(name: String, blockCount: Int, executedRecords: Int) = tmp.newFile(name).apply {
            outputStream().buffered().use { out ->
                out.write(head)
                val block = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(vectorFileId).putInt(0x1000).array()
                repeat(blockCount) { out.write(block) }
                repeat(executedRecords) { out.write(records) }
            }
        }
        val near = write("near.exe-1122334455667788.36.bin", blocks, 1000)
        assertTrue(near.length() > FexCodeMaps.MAX_MAP_BYTES)
        val info = FexCodeMaps.readInfo(near)!!
        assertEquals(1000, info.executedBlockRecords)
        assertEquals(blocks + 2, info.entries)

        // Over the limit without its kind 1 records: unreadable, as before.
        assertNull(FexCodeMaps.readInfo(write("over.exe-1122334455667788.37.bin", blocks + 1, 1)))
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
        for (i in 0..32) FexCodeMaps.writeSessionOptions(sessions, t0 + i * 60_000L, "P$i", mapOf("TSOEnabled" to "1"))
        assertEquals(32, sessions.listFiles()!!.size)
        assertNull(FexCodeMaps.sessionOptionsFor(sessions, map))
        assertEquals("P32", FexCodeMaps.sessionOptionsFor(sessions, mapStartedAt(t0 + 33 * 60_000L))!!.getString("preset"))
    }

    @Test
    fun `only the first launch with run counts is marked`() {
        val marker = File(tmp.root, ".gamenative/fex-codemap-run-counts-launch")
        assertTrue(FexCodeMaps.markFirstRunCountLaunch(marker))
        assertTrue(marker.isFile)
        assertFalse(FexCodeMaps.markFirstRunCountLaunch(marker))
    }

    @Test
    fun `a cleared mark lets the next launch with run counts be marked again`() {
        val marker = File(tmp.root, ".gamenative/fex-codemap-run-counts-launch")
        assertFalse(FexCodeMaps.clearFirstRunCountLaunch(marker))
        assertTrue(FexCodeMaps.markFirstRunCountLaunch(marker))
        assertTrue(FexCodeMaps.clearFirstRunCountLaunch(marker))
        assertFalse(marker.exists())
        assertTrue(FexCodeMaps.markFirstRunCountLaunch(marker))
    }

    // Main executable, one library load, one kind 8 record (token 0x06000001, count 3).
    private val managedMapHex =
        "ffffffffffffffffefffffff" + "efcdab8967452301" +
            "ffffffffffffffffffffffff" + "8877665544332211" + "433a5c475c412e646c6c0000" +
            "ffffffffffffffffdcffffff" + "0801000010000000" + "8877665544332211" + "01000006" + "03000000"

    private fun managedCount(count: Int) = FexCodeMaps.extensionRecord(8, 0x1122334455667788L, 0x06000001, count)

    @Test
    fun `kind 8 records are read and sent again only at ten times the sent count`() {
        val kinds = FexCodeMaps.extensionBit(FexCodeMaps.EXTENSION_MANAGED_METHODS)
        assertTrue(hex(managedMapHex.substring(104)).contentEquals(managedCount(3)))
        val map = tmp.newFile("Game.exe-0123456789abcdef.134085312000000000.bin").apply { writeBytes(hex(managedMapHex)) }
        val info = FexCodeMaps.readInfo(map)!!
        assertEquals("Game.exe", info.mainExe)
        assertEquals("0123456789abcdef", info.mainFileId)
        assertEquals(1, info.libraries)
        assertEquals(1, info.managedMethods)

        val first = tmp.newFile("managed-first.delta")
        FexCodeMaps.writeDelta(map, first, emptySet(), emptySet(), false, kinds)
        assertEquals(1, FexCodeMaps.readInfo(first)!!.managedMethods)
        assertNull(FexCodeMaps.readInfo(tmp.newFile("managed-off.delta").also { FexCodeMaps.writeDelta(map, it, emptySet(), emptySet(), false, 0) }))

        val sent = HashMap<Long, Int>()
        FexCodeMaps.addSentExtensions(sent, FexCodeMaps.sentExtensionRecordsOf(first.readBytes()))
        val again = tmp.newFile("managed-again.delta")
        FexCodeMaps.writeDelta(map, again, emptySet(), emptySet(), false, kinds, sent)
        assertNull("an identical session has none new", FexCodeMaps.readInfo(again))

        val grown = tmp.newFile("Game.exe-0123456789abcdef.134085312000000001.bin")
            .apply { writeBytes(hex(managedMapHex.substring(0, 104)) + managedCount(29) + managedCount(12)) }
        FexCodeMaps.writeDelta(grown, again, emptySet(), emptySet(), false, kinds, sent)
        assertNull(FexCodeMaps.readInfo(again))
        grown.writeBytes(hex(managedMapHex.substring(0, 104)) + managedCount(30))
        FexCodeMaps.writeDelta(grown, again, emptySet(), emptySet(), false, kinds, sent)
        assertEquals(30, extensionsIn(again).single().bits)
    }

    @Test
    fun `a recorder file is attached to its executable's map and sent once`() {
        val kinds = FexCodeMaps.extensionBit(FexCodeMaps.EXTENSION_MANAGED_METHODS)
        val dir = tmp.newFolder("codemap")
        val mapBytes = hex(managedMapHex.substring(0, 40) + "0700000000000000" + "00500000")
        val recorderBytes = hex(managedMapHex.substring(40))
        fun session(time: Long): File {
            val map = File(dir, "Game.exe-0123456789abcdef.$time.bin").apply { writeBytes(mapBytes) }
            File(dir, "Game.exe.$time.gnm").writeBytes(recorderBytes)
            File(dir, "Other.exe.$time.gnm").writeBytes(recorderBytes)
            FexCodeMaps.attachRecorderFiles(dir, listOf(map))
            // One map to upload; the recorder's records wait in its sidecar.
            assertEquals(listOf(map.name), dir.listFiles { f -> f.name.endsWith(".bin") }!!.map { it.name })
            assertEquals(listOf("${map.name}.gnm"), dir.listFiles { f -> f.name.endsWith(".gnm") }!!.map { it.name })
            return map
        }

        val first = session(134085312000000000)
        val delta = tmp.newFile("first.delta")
        FexCodeMaps.writeDelta(FexCodeMaps.withRecorderRecords(first, tmp.newFile("first.merged")), delta, emptySet(), emptySet(), false, kinds)
        val info = FexCodeMaps.readInfo(delta)!!
        assertEquals(1, info.entries)
        assertEquals(1, info.libraries)
        assertEquals(1, info.managedMethods)
        val sentBlocks = FexCodeMaps.blockKeysOf(delta)
        val sentExtensions = HashMap<Long, Int>().also { FexCodeMaps.addSentExtensions(it, FexCodeMaps.sentExtensionRecordsOf(delta.readBytes())) }
        first.delete()

        val second = session(134085312000000001)
        val again = tmp.newFile("second.delta")
        FexCodeMaps.writeDelta(
            FexCodeMaps.withRecorderRecords(second, tmp.newFile("second.merged")), again, sentBlocks, emptySet(), false, kinds, sentExtensions,
        )
        assertNull("a repeat session sends nothing", FexCodeMaps.readInfo(again))
    }
}
