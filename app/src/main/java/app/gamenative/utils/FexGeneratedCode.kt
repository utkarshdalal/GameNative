package app.gamenative.utils

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Code map extension record kind 9, version 1: a region of code the game generated at run time
 * (memory it allocated as executable, in no file). Payload, 40 bytes: u64 region id, u64 main file
 * id, u64 size, u32 ordinal, u32 flags, u32 code pages, u32 written pages. The region's blocks are
 * ordinary entries with the region id as their file id. FEX writes the record again when its
 * counters change; the last one counts.
 *
 * Which regions are uploaded. A region is worth sending when the game made its code once and then
 * ran it (HashLink): a later launch then has the same code at the same offsets, so what was
 * recorded can be prepared ahead. An engine that compiles while the game runs (Mono, .NET, Java,
 * JavaScript) puts the same code elsewhere on every launch: its blocks never match again, and since
 * every session has new ones, a map of them would go up after every session without end. The map
 * of one session shows which it is: code that was all there before it ran is run in no order of
 * address, while code compiled as it is needed is first run at ever higher addresses. So of a
 * region's blocks, in the order FEX wrote them, those above every block before them are counted
 * (rising): the game code of Dead Cells has 0.5% of them, the code chunks of Unity games 11 to 56%.
 * The server applies the same rule to what it is sent.
 */
internal object FexGeneratedCode {

    const val KIND = 9
    const val VERSION = 1
    const val PAYLOAD_BYTES = 40

    /** The kind's bit in FEX's CodeMapExtensions mask. */
    const val BIT = 1 shl (KIND - 1)

    /**
     * The version of the rule below, sent with every upload as "generatedCodeRule". The server lists
     * the kind in its replies only to an app that sends it, so an app without the rule never has FEX
     * record regions at all.
     */
    const val RULE = 1

    /** A region is sent from a session that recorded at least this many of its blocks ... */
    const val MIN_BLOCKS = 1000

    /** ... of which fewer than one in this many are rising, ... */
    const val RISING_PARTS = 20

    /** ... with no more blocks than one in this many bytes (a page rewritten in place gives more) ... */
    const val BLOCK_BYTES = 32

    /** ... and at most one in this many of its code pages written after code ran there. */
    const val WRITTEN_PARTS = 4

    private const val RECORD_BYTES = FexCodeMaps.ENTRY_BYTES + FexCodeMaps.EXTENSION_HEADER_BYTES + PAYLOAD_BYTES

    class Region(val id: Long, val size: Long, val codePages: Int, val writtenPages: Int, val record: ByteArray)

    /** The region of [raw], a whole extension record as FexCodeMaps.forEachRecord hands it over; null for any other record. */
    fun parse(raw: ByteArray): Region? {
        if (raw.size != RECORD_BYTES) return null
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.getLong(0) != FexCodeMaps.RESERVED_FILE_ID || buf.getInt(8) != FexCodeMaps.EXTENSION) return null
        if ((raw[12].toInt() and 0xff) != KIND || (raw[13].toInt() and 0xff) != VERSION) return null
        if (buf.getInt(16) != PAYLOAD_BYTES) return null
        val payload = FexCodeMaps.ENTRY_BYTES + FexCodeMaps.EXTENSION_HEADER_BYTES
        return Region(buf.getLong(payload), buf.getLong(payload + 16), buf.getInt(payload + 32), buf.getInt(payload + 36), raw)
    }

    /** Whether a session that recorded [blocks] blocks of [region], [rising] of them rising, sends the region. */
    fun isSent(region: Region, blocks: Int, rising: Int): Boolean {
        val written = region.writtenPages.toLong() and 0xffffffffL
        val code = region.codePages.toLong() and 0xffffffffL
        if (written * WRITTEN_PARTS > code) return false
        if (blocks < MIN_BLOCKS) return false
        if (java.lang.Long.compareUnsigned(blocks.toLong() * BLOCK_BYTES, region.size) > 0) return false
        return rising.toLong() * RISING_PARTS < blocks
    }

    /** The regions of one map: those that are [sent], and the ids of those that are [left] out with all that points into them. */
    class Regions(val sent: Map<Long, Region>, val left: Set<Long>)

    /** Reads a map's regions: [record] for each extension record, [entry] for each block, in the map's order. */
    class Scan {
        private val regions = LinkedHashMap<Long, Region>()
        private val counts = HashMap<Long, IntArray>() // per file id: blocks, rising
        private val tops = HashMap<Long, Long>()

        fun record(raw: ByteArray) {
            val region = parse(raw) ?: return
            regions[region.id] = region
        }

        fun entry(fileId: Long, blockOffset: Int) {
            val offset = blockOffset.toLong() and 0xffffffffL
            val count = counts.getOrPut(fileId) { IntArray(2) }
            count[0]++
            if (offset > (tops[fileId] ?: -1L)) {
                tops[fileId] = offset
                count[1]++
            }
        }

        /** [allowed]: whether the server takes the kind at all; when not, every region is left out. */
        fun regions(allowed: Boolean): Regions {
            val sent = LinkedHashMap<Long, Region>()
            val left = HashSet<Long>()
            for ((id, region) in regions) {
                val count = counts[id]
                if (allowed && count != null && isSent(region, count[0], count[1])) sent[id] = region else left.add(id)
            }
            return Regions(sent, left)
        }
    }
}
