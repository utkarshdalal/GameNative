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
    fun aStepWaitsForItsFilesForTwoPlayedSessionsThenIsReported() {
        assertTrue(OptimizeLadders.holdsForFiles(null))
        var ladder = ProfileLadder(state = LadderState.TRYING, held = HeldRung(rung(), now))
        assertTrue(OptimizeLadders.holdsForFiles(ladder.held))
        assertNull(OptimizeLadders.playedWhileHeld(ladder, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC - 1))
        ladder = OptimizeLadders.playedWhileHeld(ladder, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC)!!
        assertTrue(OptimizeLadders.holdsForFiles(ladder.held))
        ladder = OptimizeLadders.playedWhileHeld(ladder, OptimizeJudge.COMPARABLE_GAMEPLAY_SEC)!!
        assertEquals(2, ladder.held!!.sessions)
        assertFalse(OptimizeLadders.holdsForFiles(ladder.held))
        assertFalse(OptimizeLadders.holdsForFiles(ladder.held!!.copy(sessions = 0, reported = true)))
        assertNull(OptimizeLadders.playedWhileHeld(ladder.copy(held = ladder.held!!.copy(reported = true)), 10_000))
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
