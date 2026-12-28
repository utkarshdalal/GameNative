package app.gamenative.utils

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The file id FEX gives a PE image (ComputeCodeMapId): XXH3 of its lowercase name, SizeOfImage and TimeDateStamp. */
internal object FexImageId {

    private const val PRIME64_1 = -0x61c8864e7a143579L
    private const val PRIME_MX1 = 0x165667919E3779F9L
    private const val PRIME_MX2 = -0x604de39ae16720dbL

    // The first 128 bytes of XXH3's default secret.
    private val SECRET = longs(
        "b8fe6c3923a44bbe7c01812cf721ad1cded46de9839097db7240a4a4b7b3671fcb79e64eccc0e578825ad07dccff7221b8084674f743248ee03590e6813a264c" +
            "3c2852bb91c300cb88d0658b1b532ea371644897a20df94e3819ef46a9deacd8a8fa763fe39c343ff9dcbbc7c70b4f1d8a51e04bcdb45931c89f7ec9d9787364",
    )

    /** The id of [file] when loaded under [name]; null when it is not a PE image or the name is not 4 to 128 bytes long. */
    fun of(file: File, name: String): Long? {
        val nameHash = xxh3(name.map { if (it in 'A'..'Z') it + 32 else it }.joinToString("").toByteArray(Charsets.UTF_8)) ?: return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val dos = read(raf, 0, 0x40)
                if (dos.getShort(0).toInt() != 0x5a4d) return null
                val nt = read(raf, dos.getInt(0x3c).toLong(), 24 + 60)
                if (nt.getInt(0) != 0x4550) return null
                nameHash xor (nt.getInt(24 + 56).toLong() shl 32) xor (nt.getInt(8).toLong() and 0xffffffffL)
            }
        }.getOrNull()
    }

    private fun read(raf: RandomAccessFile, offset: Long, length: Int): ByteBuffer {
        val bytes = ByteArray(length)
        raf.seek(offset)
        raf.readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    internal fun xxh3(bytes: ByteArray): Long? {
        val n = bytes.size
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (n in 4..8) {
            val value = (data.getInt(n - 4).toLong() and 0xffffffffL) + (data.getInt(0).toLong() shl 32)
            var h = value xor SECRET[1] xor SECRET[2]
            h = (h xor h.rotateLeft(49) xor h.rotateLeft(24)) * PRIME_MX2
            h = (h xor ((h ushr 35) + n)) * PRIME_MX2
            return h xor (h ushr 28)
        }
        if (n in 9..16) {
            val low = data.getLong(0) xor SECRET[3] xor SECRET[4]
            val high = data.getLong(n - 8) xor SECRET[5] xor SECRET[6]
            return avalanche(n + java.lang.Long.reverseBytes(low) + high + foldedProduct(low, high))
        }
        if (n !in 17..128) return null
        var h = n * PRIME64_1
        for (i in 0..(n - 1) / 32) {
            for ((at, secret) in listOf(16 * i to 4 * i, n - 16 * (i + 1) to 4 * i + 2)) {
                h += foldedProduct(data.getLong(at) xor SECRET[secret], data.getLong(at + 8) xor SECRET[secret + 1])
            }
        }
        return avalanche(h)
    }

    private fun avalanche(value: Long): Long {
        val h = (value xor (value ushr 37)) * PRIME_MX1
        return h xor (h ushr 32)
    }

    private fun foldedProduct(a: Long, b: Long): Long {
        val mask = 0xffffffffL
        val low = (a and mask) * (b and mask)
        val mid = (a ushr 32) * (b and mask) + (low ushr 32)
        val mid2 = (a and mask) * (b ushr 32) + (mid and mask)
        val high = (a ushr 32) * (b ushr 32) + (mid ushr 32) + (mid2 ushr 32)
        return (a * b) xor high
    }

    private fun longs(hex: String): LongArray {
        val buf = ByteBuffer.wrap(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }).order(ByteOrder.LITTLE_ENDIAN)
        return LongArray(hex.length / 16) { buf.getLong(it * 8) }
    }
}
