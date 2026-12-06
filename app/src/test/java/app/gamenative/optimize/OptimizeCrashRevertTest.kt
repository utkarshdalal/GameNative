package app.gamenative.optimize

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizeCrashRevertTest {

    private fun session(
        gameplay: Int,
        reason: String = "processes_exited",
        window: Boolean = true,
        kind: String? = null,
        code: String? = null,
        hash: String? = null,
    ) = Metrics(gameplaySec = gameplay, steadyFps = 40.0, exitReason = reason, windowSeen = window, crashKind = kind, crashCode = code, crashHash = hash)

    private val baseline = Metrics(gameplaySec = 1200, steadyFps = 40.0, exitReason = "quick_menu")

    @Test
    fun aFatalFingerprintBeforeTheSessionCanBeJudgedIsACrash() {
        val died = session(gameplay = 200, kind = "exception", code = "c0000005", hash = "h1")
        assertTrue(OptimizeJudge.isCrash(died))
        assertEquals(OptimizeJudge.Decision.Crash, OptimizeJudge.judge(died, baseline, isFpsCap = false, shortSessions = 0))
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 400, reason = "guest_terminated", kind = "device_lost")))
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 400, kind = "unimplemented", code = "0f 0b")))
    }

    @Test
    fun aSessionEndingOnItsOwnWithoutAFatalSignIsShortNotACrash() {
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 200)))
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 200, kind = "unimplemented", code = "syscall_435")))
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 200, kind = "other", code = "wineserver_lost")))
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 200, kind = "load_failure")))
        val short = session(gameplay = OptimizeJudge.COMPARABLE_GAMEPLAY_SEC - 1)
        assertEquals(OptimizeJudge.Decision.TooShort, OptimizeJudge.judge(short, baseline, isFpsCap = false, shortSessions = 0))
    }

    @Test
    fun theUserLeavingOrALongSessionIsNotAFingerprintCrash() {
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 200, reason = "quick_menu", kind = "exception")))
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 900, kind = "exception")))
    }

    @Test
    fun aGuestCrashInTheFirstTwoMinutesStaysACrash() {
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 60, reason = "guest_terminated")))
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 0, reason = "guest_terminated", window = false)))
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 60, reason = "quick_menu")))
    }

    @Test
    fun aSessionWithNoGameplayThatTheAppOrThePlayerEndedIsNotACrash() {
        for (reason in listOf("app_killed", "no_exit", "quick_menu", "activity_destroyed", "playing_blocked", "steamhost_failed")) {
            assertFalse(reason, OptimizeJudge.isCrash(session(gameplay = 0, reason = reason, window = false)))
            assertFalse(reason, OptimizeJudge.isCrash(session(gameplay = 0, reason = reason)))
        }
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 60, reason = "quick_menu", window = false)))
    }

    @Test
    fun aSelfExitOnAFatalFingerprintRightAfterTheStartIsACrash() {
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 5, reason = "processes_exited", kind = "exception", code = "c0000005")))
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 0, reason = "processes_exited", window = false, kind = "device_lost")))
    }

    @Test
    fun theRunRecordCarriesTheCrashFingerprint() {
        val run = JSONObject()
            .put("session_length", 150)
            .put("exit_reason", "processes_exited")
            .put("main_window_class", "UnityWndClass")
            .put("crash_fingerprint", JSONObject().put("kind", "exception").put("code", "c0000005").put("hash", "abc"))
            .put("crash_fingerprint_hash", "abc")
        val m = Metrics.fromRun(run)
        assertEquals("exception", m.crashKind)
        assertEquals("c0000005", m.crashCode)
        assertEquals("abc", m.crashHash)
        assertTrue(OptimizeJudge.isCrash(m))
        val back = Metrics.fromJson(m.toJson())!!
        assertEquals(m.crashKind, back.crashKind)
        assertEquals(m.crashHash, back.crashHash)
    }

    @Test
    fun aLostTrialSessionThatCrashedIsACrash() {
        val crashed = session(gameplay = 30, reason = "guest_terminated")
        val lost = OptimizeJudge.lostSession(0, crashed)
        assertTrue(lost is OptimizeJudge.Lost.Crash)
        assertEquals("guest_terminated", (lost as OptimizeJudge.Lost.Crash).after.exitReason)
    }

    @Test
    fun aLostTrialSessionThatRanFineStaysOnTrial() {
        assertEquals(OptimizeJudge.Lost.Again(0), OptimizeJudge.lostSession(1, session(gameplay = 900)))
    }

    @Test
    fun oneAppKillWithoutGameplayIsForgivenTwoInARowTakeTheStepOff() {
        val killed = session(gameplay = 0, reason = "app_killed", window = false)
        assertEquals(OptimizeJudge.Lost.Again(1), OptimizeJudge.lostSession(0, killed))
        val second = OptimizeJudge.lostSession(1, killed)
        assertEquals(OptimizeJudge.Lost.Crash(killed, OptimizeJudge.REASON_NO_WINDOW), second)
    }

    @Test
    fun aLostSessionTwiceTakesTheStepOff() {
        assertEquals(OptimizeJudge.Lost.Again(1), OptimizeJudge.lostSession(0, null, "CRASH_NATIVE"))
        val hard = OptimizeJudge.lostSession(1, null, "CRASH_NATIVE") as OptimizeJudge.Lost.Crash
        assertEquals(OptimizeJudge.EXIT_APP_KILLED, hard.after.exitReason)
        assertEquals(OptimizeJudge.REASON_NO_WINDOW, hard.reason)
        val unjudged = OptimizeJudge.lostSession(1, null) as OptimizeJudge.Lost.Crash
        assertEquals(OptimizeJudge.EXIT_NO_EXIT, unjudged.after.exitReason)
    }

    @Test
    fun aSessionWithGameplayStartsTheCountAgain() {
        assertEquals(OptimizeJudge.Lost.Again(1), OptimizeJudge.lostSession(0, null))
        assertEquals(OptimizeJudge.Lost.Again(0), OptimizeJudge.lostSession(1, session(gameplay = 40, reason = "quick_menu")))
        assertEquals(OptimizeJudge.Lost.Again(1), OptimizeJudge.lostSession(0, null))
        val played = session(gameplay = 1200, reason = "quick_menu")
        assertEquals(OptimizeJudge.Decision.Short(1), OptimizeJudge.judge(played, null, isFpsCap = false, shortSessions = 0, noWindowStarts = 1))
        val short = session(gameplay = 30, reason = "quick_menu")
        assertEquals(OptimizeJudge.Decision.TooShort, OptimizeJudge.judge(short, baseline, isFpsCap = false, shortSessions = 0, noWindowStarts = 1))
    }

    @Test
    fun aBlackWindowWithoutGameplayTwiceTakesTheStepOff() {
        val black = session(gameplay = 0, reason = "quick_menu", window = true)
        assertEquals(OptimizeJudge.Decision.NoWindow(1), OptimizeJudge.judge(black, baseline, isFpsCap = false, shortSessions = 0))
        assertEquals(
            OptimizeJudge.Decision.Final(OptimizeJudge.CRASH, OptimizeJudge.REASON_NO_WINDOW),
            OptimizeJudge.judge(black, baseline, isFpsCap = false, shortSessions = 0, noWindowStarts = 1),
        )
        assertEquals(OptimizeJudge.Lost.Again(1), OptimizeJudge.lostSession(0, black))
        assertTrue(OptimizeJudge.lostSession(1, black) is OptimizeJudge.Lost.Crash)
    }

    @Test
    fun aForceCloseIsACrashOnlyBeforeGameplay() {
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 0, reason = "force_close", window = false)))
        assertTrue(OptimizeJudge.isCrash(session(gameplay = 0, reason = "force_close")))
        assertTrue(OptimizeJudge.lostSession(0, session(gameplay = 0, reason = "force_close", window = false)) is OptimizeJudge.Lost.Crash)
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 60, reason = "force_close")))
        assertFalse(OptimizeJudge.isCrash(session(gameplay = 900, reason = "force_close")))
    }

    @Test
    fun theTrialMarkSurvivesTheStateFile() {
        val rung = Rung.parse(JSONObject().put("rung_id", "stack.fex.preset_step.performance"))!!
        val pending = PendingRung(rung, 1L, null, 0, emptyList(), trialStartedAt = 1234L, unjudged = 1)
        val back = PendingRung.fromJson(pending.toJson())!!
        assertEquals(1234L, back.trialStartedAt)
        assertEquals(1, back.unjudged)
        val plain = PendingRung.fromJson(PendingRung(rung, 1L, null, 0, emptyList()).toJson())!!
        assertNull(plain.trialStartedAt)
        assertEquals(0, plain.unjudged)
    }

    private fun frozenSession(
        gameplay: Int = 90,
        stopped: Int? = 45,
        reason: String = "quick_menu",
        mapped: Boolean? = true,
        window: Boolean = true,
    ) = Metrics(gameplaySec = gameplay, steadyFps = 40.0, exitReason = reason, windowSeen = window, framesStoppedSec = stopped, mainWindowMapped = mapped)

    @Test
    fun framesStoppingUntilTheUserLeavesIsAFreeze() {
        assertTrue(OptimizeJudge.frozen(frozenSession()))
        assertTrue(OptimizeJudge.frozen(frozenSession(stopped = OptimizeJudge.FROZEN_TAIL_SEC)))
        assertTrue(OptimizeJudge.frozen(frozenSession(mapped = null)))
        assertTrue(OptimizeJudge.frozen(frozenSession(gameplay = 1200, reason = "activity_destroyed")))
        assertTrue(OptimizeJudge.isCrash(frozenSession()))
    }

    @Test
    fun aShortStopAnUnmeasuredTailOrNoGameplayIsNotAFreeze() {
        assertFalse(OptimizeJudge.frozen(frozenSession(stopped = OptimizeJudge.FROZEN_TAIL_SEC - 1)))
        assertFalse(OptimizeJudge.frozen(frozenSession(stopped = 0)))
        assertFalse(OptimizeJudge.frozen(frozenSession(stopped = null)))
        assertFalse(OptimizeJudge.frozen(frozenSession(gameplay = 0)))
        assertFalse(OptimizeJudge.isCrash(frozenSession(stopped = 10)))
    }

    @Test
    fun aClosedWindowOrTheGameExitingOnItsOwnIsNotAFreeze() {
        assertFalse(OptimizeJudge.frozen(frozenSession(mapped = false)))
        assertFalse(OptimizeJudge.frozen(frozenSession(window = false)))
        assertFalse(OptimizeJudge.frozen(frozenSession(reason = "processes_exited")))
        assertFalse(OptimizeJudge.frozen(frozenSession(reason = "guest_terminated")))
    }

    @Test
    fun theRunRecordCarriesTheStoppedFrames() {
        val run = JSONObject()
            .put("session_length", 300)
            .put("exit_reason", "quick_menu")
            .put("main_window_class", "UnityWndClass")
            .put("main_window_mapped", true)
            .put("frames_stopped_s", 210)
            .put("perf_verdict", JSONObject().put("gameplay_s", 90))
        val m = Metrics.fromRun(run)
        assertEquals(210, m.framesStoppedSec)
        assertEquals(true, m.mainWindowMapped)
        assertTrue(OptimizeJudge.frozen(m))
        val back = Metrics.fromJson(m.toJson())!!
        assertEquals(210, back.framesStoppedSec)
        assertEquals(true, back.mainWindowMapped)
        assertNull(Metrics.fromRun(JSONObject().put("exit_reason", "quick_menu")).framesStoppedSec)
    }

    @Test
    fun aFrozenTrialSessionIsJudgedACrashUnlessTheBaselineFrozeTheSameWay() {
        val frozen = frozenSession()
        assertEquals(OptimizeJudge.Decision.Crash, OptimizeJudge.judge(frozen, baseline, isFpsCap = false, shortSessions = 0))
        assertEquals(OptimizeJudge.Decision.Crash, OptimizeJudge.judge(frozen, null, isFpsCap = false, shortSessions = 2))
        val short = OptimizeJudge.COMPARABLE_GAMEPLAY_SEC - 1
        assertEquals(
            OptimizeJudge.Decision.TooShort,
            OptimizeJudge.judge(frozenSession(gameplay = short), frozenSession(gameplay = 1200), isFpsCap = false, shortSessions = 0),
        )
        assertEquals(
            OptimizeJudge.Decision.TooShort,
            OptimizeJudge.judge(frozenSession(gameplay = short, stopped = 5), baseline, isFpsCap = false, shortSessions = 0),
        )
        val lost = OptimizeJudge.lostSession(0, frozen)
        assertTrue(lost is OptimizeJudge.Lost.Crash)
    }

    @Test
    fun aFrozenTrialStepComesOff() {
        val rung = Rung.parse(JSONObject().put("rung_id", "a"))!!
        val pending = PendingRung(rung, 1L, baseline, 1, emptyList())
        val ladder = ProfileLadder(state = LadderState.TRYING, pending = pending)
        val frozen = frozenSession()
        val settled = OptimizeTarget.settle(OptimizeProfile.BALANCED, OptimizeJudge.CRASH, null, frozen, 60.0, 60)
        assertEquals(OptimizeJudge.CRASH, settled.result)
        assertFalse(settled.done)
        val next = OptimizeLadders.afterJudged(ladder, pending, settled.result, settled.reason, frozen)
        assertEquals(OptimizeJudge.CRASH, next.pending?.revert)
        assertTrue(next.kept.isEmpty())
        assertEquals(OptimizeJudge.CRASH, next.tried.last().result)
    }

    @Test
    fun undoOnTheTooShortCardTakesTheStepOnTrialOff() {
        val rung = Rung.parse(JSONObject().put("rung_id", "a").put("version", "v1"))!!
        val ladder = ProfileLadder(state = LadderState.PAUSED, pending = PendingRung(rung, 1L, baseline, 0, emptyList()), noChangeStreak = 1)
        val undone = OptimizeLadders.undoneOnTrial(ladder, "a")!!
        assertNull(undone.pending)
        assertEquals(TriedRung("a", "v1", OptimizeJudge.UNDO), undone.tried.single())
        assertEquals(LadderState.TRYING, undone.state)
        assertEquals(0, undone.noChangeStreak)
        assertEquals(baseline, undone.baselineOverride)
        assertNull(OptimizeLadders.undoneOnTrial(ladder, "other"))
        assertNull(OptimizeLadders.undoneOnTrial(ladder.copy(pending = ladder.pending!!.copy(revert = OptimizeJudge.WORSE)), "a"))
    }

    @Test
    fun aCrashCardSaysTheChangeWasUndone() {
        val card = OptimizeCard(OptimizeCard.WORSE, 1L, "Game", OptimizeProfile.BALANCED, rungId = "a", outcome = OptimizeCard.OUTCOME_CRASH)
        assertEquals(OptimizeCard.OUTCOME_CRASH, OptimizeCard.fromJson(card.toJson())!!.outcome)
    }
}
