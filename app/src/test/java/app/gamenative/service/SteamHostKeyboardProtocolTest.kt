package app.gamenative.service

import app.gamenative.service.SteamHostKeyboardProtocol.decode
import app.gamenative.service.SteamHostKeyboardProtocol.encode
import app.gamenative.service.SteamHostKeyboardProtocol.parsePollReply
import app.gamenative.service.SteamHostKeyboardProtocol.parseRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamHostKeyboardProtocolTest {

    @Test
    fun `nothing open`() {
        assertEquals(SteamHostKeyboardRequest.Idle(7), parseRequest("K 7 N"))
    }

    @Test
    fun `floating keyboard with its text area`() {
        assertEquals(
            SteamHostKeyboardRequest.Floating(seq = 3, mode = 1, x = 10, y = 20, width = 300, height = 40),
            parseRequest("K 3 F 1 10 20 300 40"),
        )
    }

    @Test
    fun `text prompt with description and existing text`() {
        val request = parseRequest("K 12 M 1 0 32 Character%20name Ren%C3%A9") as SteamHostKeyboardRequest.Modal
        assertEquals(12L, request.seq)
        assertTrue(request.isPassword)
        assertFalse(request.isMultiLine)
        assertEquals(32, request.maxChars)
        assertEquals("Character name", request.description)
        assertEquals("René", request.existingText)
    }

    @Test
    fun `text prompt with empty strings and no limit`() {
        val request = parseRequest("K 1 M 0 1 0 ~ ~") as SteamHostKeyboardRequest.Modal
        assertFalse(request.isPassword)
        assertTrue(request.isMultiLine)
        assertEquals(0, request.maxChars)
        val unsigned = parseRequest("K 1 M 0 0 4294967295 ~ ~") as SteamHostKeyboardRequest.Modal
        assertEquals(Int.MAX_VALUE, unsigned.maxChars)
        assertEquals("", request.description)
        assertEquals("", request.existingText)
    }

    @Test
    fun `malformed lines are rejected`() {
        listOf(
            "",
            "K",
            "K 1",
            "X 1 N",
            "K x N",
            "K -1 N",
            "K 1 N extra",
            "K 1 Q",
            "K 1 F 1 10 20 300",
            "K 1 F 1 10 20 300 40 50",
            "K 1 F a 10 20 300 40",
            "K 1 M 0 0 -1 ~ ~",
            "K 1 M 0 0 10 ~",
            "K 1 M 0 0 10 abc%2 ~",
            "K 1 M 0 0 10 abc%ZZ ~",
            "K 1 M 0 0 10 a~b ~",
            "K 1 M 0 0 10 a+b ~",
        ).forEach { assertNull(it, parseRequest(it)) }
    }

    @Test
    fun `poll replies`() {
        assertEquals(SteamHostKeyboardPoll.State(SteamHostKeyboardRequest.Idle(2)), parsePollReply("K 2 N"))
        assertEquals(SteamHostKeyboardPoll.Unsupported, parsePollReply("ERR unknown"))
        assertEquals(SteamHostKeyboardPoll.NoAnswer, parsePollReply(null))
        assertEquals(SteamHostKeyboardPoll.NoAnswer, parsePollReply("ERR busy"))
        assertEquals(SteamHostKeyboardPoll.NoAnswer, parsePollReply("K 2"))
    }

    @Test
    fun `answer replies`() {
        assertTrue(SteamHostKeyboardProtocol.isSettled("OK"))
        assertTrue(SteamHostKeyboardProtocol.isSettled("ERR stale"))
        assertFalse(SteamHostKeyboardProtocol.isSettled("ERR badarg"))
        assertFalse(SteamHostKeyboardProtocol.isSettled(null))
    }

    @Test
    fun `codec keeps only the unreserved bytes plain`() {
        assertEquals("~", encode(""))
        assertEquals("Ab9._-", encode("Ab9._-"))
        assertEquals("a%20b%7E%25%2B", encode("a b~%+"))
        assertEquals("Ren%C3%A9", encode("René"))
        assertEquals("%E6%97%A5%F0%9F%98%80", encode("日😀"))
        assertEquals("line%0Atwo", encode("line\ntwo"))
    }

    @Test
    fun `codec round trips any text`() {
        listOf("", "plain", "with space", "~", "%", "Привет мир", "日本語", "emoji 😀👍", "tab\tand\nnewline").forEach {
            assertEquals(it, decode(encode(it)))
        }
        assertEquals("é", decode("%c3%a9"))
    }

    @Test
    fun `length limit counts characters, not halves of a pair`() {
        assertEquals("abc", SteamHostKeyboardProtocol.limitLength("abcdef", 3))
        assertEquals("a😀", SteamHostKeyboardProtocol.limitLength("a😀b", 2))
        assertEquals("abcdef", SteamHostKeyboardProtocol.limitLength("abcdef", 0))
        val max = SteamHostKeyboardProtocol.MAX_TEXT_BYTES
        assertEquals(max, SteamHostKeyboardProtocol.limitLength("a".repeat(max + 10), 0).length)
        // three bytes each: only whole characters are kept
        assertEquals(max / 3, SteamHostKeyboardProtocol.limitLength("あ".repeat(max), 0).length)
        assertEquals(2, SteamHostKeyboardProtocol.length("a😀"))
    }
}
