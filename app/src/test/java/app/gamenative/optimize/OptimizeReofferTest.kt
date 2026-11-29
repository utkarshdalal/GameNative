package app.gamenative.optimize

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizeReofferTest {

    private val now = 1_800_000_000_000L

    private fun rung(id: String = "cfg.game.performance.all.s2", expires: String = "2030-01-01T00:00:00Z", rules: String = "r1"): Rung = Rung.parse(
        JSONObject(
            """{"rung_id":"$id","version":"v-$id","step":${settingsStep(id, null) ?: "null"},"relative":true,"rules_version":"$rules",
              "expires_at":"$expires","levers":[{"lever_type":"engine_file","payload":{"path":"{documentsPath}/Game/settings.ini",
              "format":"ini","ops":[{"op":"set","section":"Video","key":"Shadows","value":"1","ladder":["0","1","2"],"lower_is":"less"}]}}]}""",
        ),
    )!!

    @Test
    fun anEndedLadderWithAFileMissingStepAsksAgainOnceAfterAPlayedSession() {
        val ended = ProfileLadder(
            state = LadderState.EXHAUSTED,
            tried = listOf(TriedRung("cfg.game.performance.all.s2", "v", OptimizeJudge.FILE_MISSING)),
        )
        val state = OptimizeLocalState(
            activeProfile = OptimizeProfile.PERFORMANCE,
            profiles = mapOf(OptimizeProfile.PERFORMANCE to ended),
            noRule = NoRuleHold(now + 1_000, "r1", NextRungResponse.STATUS_EXHAUSTED),
        )
        assertNull(OptimizeLadders.recheckMissingFiles(state, OptimizeProfile.PERFORMANCE, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC - 1))
        val again = OptimizeLadders.recheckMissingFiles(state, OptimizeProfile.PERFORMANCE, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC)!!
        val ladder = again.ladder(OptimizeProfile.PERFORMANCE)
        assertEquals(LadderState.TRYING, ladder.state)
        assertTrue(ladder.quietEnd)
        assertNull(again.noRule)
        val endedAgain = again.withLadder(OptimizeProfile.PERFORMANCE, ladder.copy(state = LadderState.EXHAUSTED, quietEnd = false))
        assertNull(OptimizeLadders.recheckMissingFiles(endedAgain, OptimizeProfile.PERFORMANCE, 10_000))
        val back = ProfileLadder.fromJson(JSONObject(ladder.toJson().toString()))
        assertTrue(back.quietEnd)
        assertTrue(back.filesRechecked)
        assertNull(OptimizeLadders.recheckMissingFiles(state.withLadder(OptimizeProfile.PERFORMANCE, ended.copy(tried = emptyList())), OptimizeProfile.PERFORMANCE, 10_000))
    }

    @Test
    fun aRetryOfAStepReportedFileMissingIsNotARepeat() {
        val first = rung()
        val retry = Rung.parse(JSONObject(first.raw.toString()).put("rung_id", "${first.rungId}.retry1").put("version", "v-retry").put("step", JSONObject.NULL))!!
        assertNull(settingsStep(retry.rungId, retry.raw))
        val ladder = ProfileLadder(state = LadderState.TRYING, tried = listOf(TriedRung(first.rungId, first.version, OptimizeJudge.FILE_MISSING)))
        assertNull(ladder.repeatReason(retry))
    }

    @Test
    fun startingOverForgetsTheRecheck() {
        val ladder = ProfileLadder(state = LadderState.TRYING, quietEnd = true, filesRechecked = true)
        val state = OptimizeLocalState(activeProfile = OptimizeProfile.PERFORMANCE, profiles = mapOf(OptimizeProfile.PERFORMANCE to ladder))
        val restarted = OptimizeLadders.restarted(state, OptimizeProfile.PERFORMANCE, LadderState.TRYING, null).ladder(OptimizeProfile.PERFORMANCE)
        assertFalse(restarted.quietEnd)
        assertFalse(restarted.filesRechecked)
    }

    @Test
    fun aStepReportedFileMissingCanBeOfferedAgain() {
        val offered = rung()
        val missing = ProfileLadder(state = LadderState.TRYING, tried = listOf(TriedRung(offered.rungId, offered.version, OptimizeJudge.FILE_MISSING)))
        assertNull(missing.repeatReason(offered))
        val noOp = missing.copy(tried = listOf(TriedRung(offered.rungId, offered.version, OptimizeJudge.NO_OP)))
        assertEquals("version ${offered.version} already kept/tried", noOp.repeatReason(offered))

        val key = PrefetchKey("game.exe", "dxvk", 60)
        val prefetched = PrefetchedRung(offered, now, OptimizeProfile.PERFORMANCE, key, emptyList(), "r1")
        assertTrue(prefetched.isUsable(now, OptimizeProfile.PERFORMANCE, key, missing, "r1"))
        assertFalse(prefetched.isUsable(now, OptimizeProfile.PERFORMANCE, key, noOp, "r1"))
    }

    @Test
    fun theApplyDetailIsKeptWithTheStepOnTrial() {
        val detail = JSONObject().put("skipped_reasons", JSONObject().put(OptimizeApplier.SKIP_NOT_LOWER, 3))
        val pending = PendingRung(rung(), now, null, 0, emptyList(), appliedOps = 2, skippedOps = 3, applyDetail = detail)
        val back = PendingRung.fromJson(JSONObject(pending.toJson().toString()))!!
        assertEquals(3, back.applyDetail!!.getJSONObject("skipped_reasons").getInt(OptimizeApplier.SKIP_NOT_LOWER))
        assertNull(PendingRung.fromJson(PendingRung(rung(), now, null, 0, emptyList()).toJson())!!.applyDetail)
    }
}
