package app.gamenative.utils

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Code map extension record kind 1, version 1: the guest blocks that ran, as block start offsets.
 *
 * Payload: u64 file id, u32 page count (at least 1), then one entry per page in ascending page order
 * (page = offset >> 12): LEB128 page gap (page - previous page - 1, previous page -1 at the start of
 * each record), LEB128 block count - 1 (count 1..4096), u8 K (0..12), then a Rice bit stream: for each
 * block offset in the page, ascending, gap = offset - previous offset - 1 (previous -1) is written as
 * (gap >> K) one bits, a zero bit and the K low bits of gap, least significant first. Bits fill each
 * byte from bit 0 up; the stream ends at the next byte boundary. Zero bytes then pad the payload.
 *
 * A page can be in more than one record: readers OR the sets.
 */
internal object FexExecutedBlocks {

    const val KIND = 1
    const val VERSION = 1
    const val PAGE_BLOCKS = 4096
    private const val PAGE_SHIFT = 12
    private const val MAX_K = 12
    private const val MAX_PAGE = 0xfffff

    // Payload before padding; the next page starts a new record.
    const val MAX_PAYLOAD_BYTES = 4000
    private const val PAYLOAD_HEADER_BYTES = 12

    /** The block offsets (0..4095, sorted, unique) of one page. */
    class Page(val page: Int, val offsets: ShortArray)

    class Record(val fileId: Long, val pages: List<Page>) {
        val blocks: Int get() = pages.sumOf { it.offsets.size }
    }

    /**
     * Decodes the payload at [start] in [bytes] that is [length] bytes long (with its padding).
     * Returns null when the payload breaks a rule: then the record is not used.
     */
    fun decode(bytes: ByteArray, start: Int, length: Int): Record? {
        if (length < PAYLOAD_HEADER_BYTES || start < 0 || start + length > bytes.size) return null
        val end = start + length
        val header = ByteBuffer.wrap(bytes, start, PAYLOAD_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val fileId = header.long
        val pageCount = header.int.toLong() and 0xffffffffL
        if (pageCount < 1) return null
        var pos = start + PAYLOAD_HEADER_BYTES
        var previousPage = -1L
        val pages = ArrayList<Page>()
        for (n in 0L until pageCount) {
            val gap = readLeb(bytes, pos, end) ?: return null
            pos = gap.second
            val page = previousPage + gap.first + 1
            if (gap.first < 0 || page > MAX_PAGE) return null
            val countMinus1 = readLeb(bytes, pos, end) ?: return null
            pos = countMinus1.second
            if (countMinus1.first < 0 || countMinus1.first >= PAGE_BLOCKS) return null
            val count = countMinus1.first.toInt() + 1
            if (pos >= end) return null
            val k = bytes[pos++].toInt() and 0xff
            if (k > MAX_K) return null
            val offsets = ShortArray(count)
            var bit = 0L
            var previous = -1
            for (i in 0 until count) {
                var q = 0
                while (true) {
                    val byte = pos + (bit ushr 3)
                    if (byte >= end) return null
                    val b = (bytes[byte.toInt()].toInt() ushr (bit and 7L).toInt()) and 1
                    bit++
                    if (b == 0) break
                    q++
                    if (q >= PAGE_BLOCKS) return null
                }
                var r = 0
                for (j in 0 until k) {
                    val byte = pos + (bit ushr 3)
                    if (byte >= end) return null
                    r = r or (((bytes[byte.toInt()].toInt() ushr (bit and 7L).toInt()) and 1) shl j)
                    bit++
                }
                val offset = previous + ((q shl k) or r) + 1
                if (offset >= PAGE_BLOCKS) return null
                offsets[i] = offset.toShort()
                previous = offset
            }
            pos += ((bit + 7) ushr 3).toInt()
            pages.add(Page(page.toInt(), offsets))
            previousPage = page
        }
        return Record(fileId, pages)
    }

    /** LEB128 at [pos]: the value and the position after it, or null past [end] or over 32 bits. */
    private fun readLeb(bytes: ByteArray, pos: Int, end: Int): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var i = pos
        while (true) {
            if (i >= end || shift > 28) return null
            val c = bytes[i++].toInt() and 0xff
            value = value or ((c and 0x7f).toLong() shl shift)
            shift += 7
            if (c < 0x80) return if (value > 0xffffffffL) null else value to i
        }
    }

    private fun writeLeb(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (v >= 0x80) {
            out.write((v and 0x7f) or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }

    private fun streamBits(offsets: ShortArray, k: Int): Long {
        var bits = 0L
        var previous = -1
        for (o in offsets) {
            val gap = o - previous - 1
            bits += (gap ushr k) + 1 + k
            previous = o.toInt()
        }
        return bits
    }

    /** The Rice parameter with the fewest bits; the smallest one on a tie. */
    internal fun bestK(offsets: ShortArray): Int {
        var best = 0
        var bestBits = Long.MAX_VALUE
        for (k in 0..MAX_K) {
            val bits = streamBits(offsets, k)
            if (bits < bestBits) {
                best = k
                bestBits = bits
            }
        }
        return best
    }

    /** One page entry with [gap] as its page gap. */
    private fun entry(gap: Int, offsets: ShortArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeLeb(out, gap)
        writeLeb(out, offsets.size - 1)
        val k = bestK(offsets)
        out.write(k)
        val stream = ByteArray(((streamBits(offsets, k) + 7) ushr 3).toInt())
        var bit = 0L
        var previous = -1
        for (o in offsets) {
            val gapValue = o - previous - 1
            repeat(gapValue ushr k) {
                stream[(bit ushr 3).toInt()] = (stream[(bit ushr 3).toInt()].toInt() or (1 shl (bit and 7L).toInt())).toByte()
                bit++
            }
            bit++ // the zero bit
            for (j in 0 until k) {
                if ((gapValue ushr j) and 1 != 0) {
                    stream[(bit ushr 3).toInt()] = (stream[(bit ushr 3).toInt()].toInt() or (1 shl (bit and 7L).toInt())).toByte()
                }
                bit++
            }
            previous = o.toInt()
        }
        out.write(stream)
        return out.toByteArray()
    }

    /**
     * Whole records (12-byte entry, header, padded payload) for the [pages] of one file, which must
     * be in ascending page order with sorted, unique offsets in each.
     */
    fun encode(fileId: Long, pages: List<Page>): List<ByteArray> {
        val records = ArrayList<ByteArray>()
        val body = ByteArrayOutputStream()
        var count = 0
        var previousPage = -1
        fun flush() {
            if (count == 0) return
            records.add(record(fileId, count, body.toByteArray()))
            body.reset()
            count = 0
            previousPage = -1
        }
        for (page in pages) {
            if (page.offsets.isEmpty()) continue
            var bytes = entry(page.page - previousPage - 1, page.offsets)
            if (count > 0 && PAYLOAD_HEADER_BYTES + body.size() + bytes.size > MAX_PAYLOAD_BYTES) {
                flush()
                bytes = entry(page.page, page.offsets)
            }
            body.write(bytes)
            count++
            previousPage = page.page
        }
        flush()
        return records
    }

    private fun record(fileId: Long, pageCount: Int, body: ByteArray): ByteArray {
        val payload = PAYLOAD_HEADER_BYTES + body.size
        // The record (12-byte entry, 8-byte header, payload) is padded to a multiple of 12 bytes.
        val padded = (FexCodeMaps.ENTRY_BYTES + FexCodeMaps.EXTENSION_HEADER_BYTES + payload + 11) / 12 * 12 -
            FexCodeMaps.ENTRY_BYTES - FexCodeMaps.EXTENSION_HEADER_BYTES
        val buf = ByteBuffer.allocate(FexCodeMaps.ENTRY_BYTES + FexCodeMaps.EXTENSION_HEADER_BYTES + padded).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(FexCodeMaps.RESERVED_FILE_ID).putInt(FexCodeMaps.EXTENSION)
        buf.put(KIND.toByte()).put(VERSION.toByte()).putShort(0).putInt(padded)
        buf.putLong(fileId).putInt(pageCount).put(body)
        return buf.array()
    }

    fun pageOf(offset: Int): Int = offset ushr PAGE_SHIFT

    /**
     * A set of executed blocks, by file id and page. Each page holds a sorted [ShortArray], so the
     * set takes about 2 bytes per block plus about 100 bytes per page.
     */
    class BlockSet {
        private val files = LinkedHashMap<Long, HashMap<Int, ShortArray>>()

        var size = 0
            private set

        val fileIds: Set<Long> get() = files.keys

        /** ORs [offsets] (sorted, unique, 0..4095) into [page] of [fileId]; returns how many were new. */
        fun add(fileId: Long, page: Int, offsets: ShortArray): Int {
            if (offsets.isEmpty()) return 0
            val pages = files.getOrPut(fileId) { HashMap() }
            val old = pages[page]
            val merged = if (old == null) offsets.copyOf() else union(old, offsets)
            val added = merged.size - (old?.size ?: 0)
            pages[page] = merged
            size += added
            return added
        }

        fun add(record: Record): Int = record.pages.sumOf { add(record.fileId, it.page, it.offsets) }

        fun contains(fileId: Long, offset: Int): Boolean {
            val offsets = files[fileId]?.get(FexExecutedBlocks.pageOf(offset)) ?: return false
            return java.util.Arrays.binarySearch(offsets, (offset and (PAGE_BLOCKS - 1)).toShort()) >= 0
        }

        /** Block offsets of [fileId] in ascending order. */
        fun offsetsOf(fileId: Long): List<Int> =
            pagesOf(fileId).flatMap { p -> p.offsets.map { (p.page shl PAGE_SHIFT) or it.toInt() } }

        fun pagesOf(fileId: Long): List<Page> =
            files[fileId].orEmpty().entries.sortedBy { it.key }.map { Page(it.key, it.value) }

        /**
         * The blocks of [found] that are not in this set, at most [limit] of them (taken in file and
         * page order).
         */
        fun missingFrom(found: BlockSet, limit: Int): BlockSet {
            val out = BlockSet()
            var budget = limit
            for (fileId in found.fileIds) {
                for (page in found.pagesOf(fileId)) {
                    if (budget <= 0) return out
                    val sent = files[fileId]?.get(page.page)
                    var missing = if (sent == null) page.offsets else difference(page.offsets, sent)
                    if (missing.size > budget) missing = missing.copyOf(budget)
                    budget -= out.add(fileId, page.page, missing)
                }
            }
            return out
        }

        /** The set as kind 1 records, one run of records per file. */
        fun encode(): ByteArray {
            val out = ByteArrayOutputStream()
            for (fileId in files.keys) FexExecutedBlocks.encode(fileId, pagesOf(fileId)).forEach { out.write(it) }
            return out.toByteArray()
        }

        private fun union(a: ShortArray, b: ShortArray): ShortArray {
            val out = ShortArray(a.size + b.size)
            var i = 0
            var j = 0
            var n = 0
            while (i < a.size || j < b.size) {
                val v = when {
                    j >= b.size -> a[i++]
                    i >= a.size -> b[j++]
                    a[i] < b[j] -> a[i++]
                    a[i] > b[j] -> b[j++]
                    else -> { j++; a[i++] }
                }
                out[n++] = v
            }
            return out.copyOf(n)
        }

        private fun difference(a: ShortArray, b: ShortArray): ShortArray {
            val out = ShortArray(a.size)
            var j = 0
            var n = 0
            for (v in a) {
                while (j < b.size && b[j] < v) j++
                if (j < b.size && b[j] == v) continue
                out[n++] = v
            }
            return out.copyOf(n)
        }
    }
}
