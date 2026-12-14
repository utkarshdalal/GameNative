package app.gamenative.service

import java.io.ByteArrayOutputStream

/** What the game running under the headless Steam host currently wants typed. */
sealed interface SteamHostKeyboardRequest {
    val seq: Long

    /** Nothing open: the game closed its request, or the app already answered it. */
    data class Idle(override val seq: Long) : SteamHostKeyboardRequest

    /** The game wants the on-screen keyboard; key presses go straight to the game. */
    data class Floating(
        override val seq: Long,
        val mode: Int,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
    ) : SteamHostKeyboardRequest

    /** The game asked for a text prompt and waits for the whole text. */
    data class Modal(
        override val seq: Long,
        val inputMode: Int,
        val lineMode: Int,
        /** 0 means no limit. */
        val maxChars: Int,
        val description: String,
        val existingText: String,
    ) : SteamHostKeyboardRequest {
        val isPassword: Boolean get() = inputMode == 1
        val isMultiLine: Boolean get() = lineMode == 1
    }
}

/** Outcome of one keyboard poll. */
sealed interface SteamHostKeyboardPoll {
    data class State(val request: SteamHostKeyboardRequest) : SteamHostKeyboardPoll

    /** The host predates keyboard requests. */
    data object Unsupported : SteamHostKeyboardPoll

    /** No usable reply: host not up yet, game suspended, or a garbled line. */
    data object NoAnswer : SteamHostKeyboardPoll
}

object SteamHostKeyboardProtocol {

    private const val EMPTY_TOKEN = "~"
    const val MAX_TEXT_BYTES = 4096
    private val HEX = "0123456789ABCDEF".toCharArray()

    fun parsePollReply(line: String?): SteamHostKeyboardPoll {
        if (line == null) return SteamHostKeyboardPoll.NoAnswer
        if (line.trim().startsWith("ERR unknown")) return SteamHostKeyboardPoll.Unsupported
        val request = parseRequest(line) ?: return SteamHostKeyboardPoll.NoAnswer
        return SteamHostKeyboardPoll.State(request)
    }

    fun parseRequest(line: String): SteamHostKeyboardRequest? {
        val parts = line.trim().split(' ')
        if (parts.size < 3 || parts[0] != "K") return null
        val seq = parts[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        return when (parts[2]) {
            "N" -> if (parts.size == 3) SteamHostKeyboardRequest.Idle(seq) else null
            "F" -> {
                if (parts.size != 8) return null
                val n = parts.subList(3, 8).map { it.toIntOrNull() ?: return null }
                SteamHostKeyboardRequest.Floating(seq, n[0], n[1], n[2], n[3], n[4])
            }
            "M" -> {
                if (parts.size != 8) return null
                val inputMode = parts[3].toIntOrNull() ?: return null
                val lineMode = parts[4].toIntOrNull() ?: return null
                // the host prints an unsigned 32-bit value
                val maxChars = parts[5].toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
                    ?: return null
                val description = decode(parts[6]) ?: return null
                val existing = decode(parts[7]) ?: return null
                SteamHostKeyboardRequest.Modal(seq, inputMode, lineMode, maxChars, description, existing)
            }
            else -> null
        }
    }

    /** True when the host took the answer, or had already moved past that request. */
    fun isSettled(reply: String?): Boolean = reply == "OK" || reply?.trim() == "ERR stale"

    fun encode(text: String): String {
        if (text.isEmpty()) return EMPTY_TOKEN
        val out = StringBuilder(text.length)
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val b = byte.toInt() and 0xFF
            if (b < 0x80 && isUnreserved(b.toChar())) {
                out.append(b.toChar())
            } else {
                out.append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
            }
        }
        return out.toString()
    }

    /** Null when [token] is not a valid encoding. */
    fun decode(token: String): String? {
        if (token == EMPTY_TOKEN) return ""
        if (token.isEmpty()) return null
        val bytes = ByteArrayOutputStream(token.length)
        var i = 0
        while (i < token.length) {
            val c = token[i]
            when {
                c == '%' -> {
                    if (i + 2 >= token.length) return null
                    val hi = Character.digit(token[i + 1], 16)
                    val lo = Character.digit(token[i + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    bytes.write(hi * 16 + lo)
                    i += 3
                }
                isUnreserved(c) -> {
                    bytes.write(c.code)
                    i++
                }
                else -> return null
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /**
     * Cuts [text] to [maxChars] characters (0 = no limit) and to [MAX_TEXT_BYTES] of UTF-8, the most
     * the host takes, without splitting a surrogate pair.
     */
    fun limitLength(text: String, maxChars: Int): String {
        var end = text.length
        if (maxChars > 0 && text.codePointCount(0, end) > maxChars) end = text.offsetByCodePoints(0, maxChars)
        var bytes = 0
        var i = 0
        while (i < end) {
            val codePoint = text.codePointAt(i)
            bytes += when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes > MAX_TEXT_BYTES) return text.substring(0, i)
            i += Character.charCount(codePoint)
        }
        return text.substring(0, end)
    }

    fun length(text: String): Int = text.codePointCount(0, text.length)

    private fun isUnreserved(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-'
}
