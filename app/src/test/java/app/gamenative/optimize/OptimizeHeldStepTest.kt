package app.gamenative.optimize

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OptimizeHeldStepTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L

    private fun rung(id: String = "cfg.game.performance.all.s2", expires: String = "2030-01-01T00:00:00Z", rules: String = "r1"): Rung = Rung.parse(
        JSONObject(
            """{"rung_id":"$id","version":"v-$id","step":${settingsStep(id, null) ?: "null"},"relative":true,"rules_version":"$rules",
              "expires_at":"$expires","levers":[{"lever_type":"engine_file","payload":{"path":"{documentsPath}/Game/settings.ini",
              "format":"ini","ops":[{"op":"set","section":"Video","key":"Shadows","value":"1","ladder":["0","1","2"],"lower_is":"less"}]}}]}""",
        ),
    )!!

    @Test
    fun aStepWaitsForItsFilesForOnePlayedSessionThenIsReported() {
        val fresh = ProfileLadder(state = LadderState.TRYING)
        assertTrue(OptimizeLadders.holdsForFiles(null, fresh, rung()))
        var ladder = fresh.copy(held = HeldRung(rung(), now))
        assertTrue(OptimizeLadders.holdsForFiles(ladder.held, ladder, rung()))
        assertNull(OptimizeLadders.playedWhileHeld(ladder, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC - 1))
        ladder = OptimizeLadders.playedWhileHeld(ladder, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC)!!
        assertEquals(1, ladder.held!!.sessions)
        assertFalse(OptimizeLadders.holdsForFiles(ladder.held, ladder, rung()))
        assertFalse(OptimizeLadders.holdsForFiles(ladder.held!!.copy(sessions = 0, reported = true), ladder, rung()))
        assertNull(OptimizeLadders.playedWhileHeld(ladder.copy(held = ladder.held!!.copy(reported = true)), 10_000))
    }

    @Test
    fun aStepIsOnlyHeldWhileNoSessionWasJudgedForTheGoal() {
        val unplayed = ProfileLadder(state = LadderState.TRYING, tried = listOf(TriedRung("cfg.game.performance.all.s1", "v", OptimizeJudge.NO_OP)))
        assertTrue(OptimizeLadders.holdsForFiles(null, unplayed, rung()))
        val judged = unplayed.copy(tried = unplayed.tried + TriedRung("stack.x", "v", OptimizeJudge.NO_CHANGE))
        assertFalse(OptimizeLadders.holdsForFiles(null, judged, rung()))
        assertFalse(OptimizeLadders.holdsForFiles(null, unplayed.copy(pending = PendingRung(rung(), now, null, 0, emptyList())), rung()))
    }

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
    fun aRetryOfAStepReportedFileMissingIsTakenAndNotHeldAgain() {
        val first = rung()
        val retry = Rung.parse(JSONObject(first.raw.toString()).put("rung_id", "${first.rungId}.retry1").put("version", "v-retry").put("step", JSONObject.NULL))!!
        assertNull(settingsStep(retry.rungId, retry.raw))
        val ladder = ProfileLadder(state = LadderState.TRYING, tried = listOf(TriedRung(first.rungId, first.version, OptimizeJudge.FILE_MISSING)))
        assertNull(ladder.repeatReason(retry))
        assertFalse(OptimizeLadders.holdsForFiles(null, ladder, retry))
        assertTrue(HeldRung(first, now, reported = true).sameStep(retry))
        assertFalse(OptimizeLadders.holdsForFiles(HeldRung(first, now, reported = true), ladder, retry))
    }

    @Test
    fun startingOverForgetsTheHold() {
        val ladder = ProfileLadder(state = LadderState.TRYING, held = HeldRung(rung(), now, reported = true), quietEnd = true, filesRechecked = true)
        val state = OptimizeLocalState(activeProfile = OptimizeProfile.PERFORMANCE, profiles = mapOf(OptimizeProfile.PERFORMANCE to ladder))
        val restarted = OptimizeLadders.restarted(state, OptimizeProfile.PERFORMANCE, LadderState.TRYING, null).ladder(OptimizeProfile.PERFORMANCE)
        assertNull(restarted.held)
        assertFalse(restarted.quietEnd)
        assertFalse(restarted.filesRechecked)
    }

    @Test
    fun aHeldStepIsRetriedOnlyWhileItHoldsAndFromTheCurrentRules() {
        val held = HeldRung(rung(), now)
        assertTrue(OptimizeLadders.retriesHeld(held, now, "r1"))
        assertTrue(OptimizeLadders.retriesHeld(held, now, null))
        assertFalse(OptimizeLadders.retriesHeld(held, now, "r2"))
        assertFalse(OptimizeLadders.retriesHeld(held.copy(reported = true), now, "r1"))
        assertFalse(OptimizeLadders.retriesHeld(HeldRung(rung(expires = "2020-01-01T00:00:00Z"), now), now, "r1"))
    }

    @Test
    fun theHoldSurvivesARestart() {
        val held = HeldRung(rung(), now, sessions = 1)
        val state = OptimizeLocalState(
            activeProfile = OptimizeProfile.PERFORMANCE,
            profiles = mapOf(OptimizeProfile.PERFORMANCE to ProfileLadder(state = LadderState.TRYING, held = held)),
        )
        val back = OptimizeLocalState.fromJson(JSONObject(state.toJson().toString())).ladder(OptimizeProfile.PERFORMANCE).held!!
        assertEquals(held.rung.rungId, back.rung.rungId)
        assertEquals(1, back.sessions)
        assertEquals(now, back.heldAt)
        assertFalse(back.reported)
        assertTrue(back.sameStep(rung("cfg.game.performance.object_count.s2")))
        assertFalse(back.sameStep(rung("cfg.game.performance.all.s3")))
        assertNull(ProfileLadder.fromJson(ProfileLadder().toJson()).held)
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
    fun filesFoundLooksForAnyOfTheStepsFiles() {
        val home = tmp.newFolder()
        val roots = PathRoots(null, null, home)
        assertFalse(OptimizeApplier.filesFound(roots, rung()))
        File(home, "Documents/Game/settings.ini").apply { parentFile!!.mkdirs() }.writeText("[Video]\nShadows=2\n")
        assertTrue(OptimizeApplier.filesFound(roots, rung()))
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
