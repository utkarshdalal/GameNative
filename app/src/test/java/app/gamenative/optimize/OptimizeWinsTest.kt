package app.gamenative.optimize

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OptimizeWinsTest {

    private fun kept(id: String, beforeFps: Double?, afterFps: Double?, applied: Boolean = true) = KeptRung(
        rungId = id,
        version = "1",
        order = 0,
        leverClasses = emptyList(),
        appliedAt = 10L,
        levers = emptyList(),
        baseline = afterFps?.let { Metrics(gameplaySec = 600, steadyFps = it) },
        applied = applied,
        before = beforeFps?.let { Metrics(gameplaySec = 600, steadyFps = it) },
    )

    private fun state(kept: List<KeptRung>, tried: List<TriedRung>) = OptimizeLocalState(
        activeProfile = OptimizeProfile.BALANCED,
        profiles = mapOf(OptimizeProfile.BALANCED to ProfileLadder(kept = kept, tried = tried)),
    )

    @Test
    fun aHelpedStepGivesItsGain() {
        val win = OptimizeWins.best(state(listOf(kept("a", 40.0, 50.0)), listOf(TriedRung("a", "1", OptimizeJudge.HELPED))))
        assertEquals(25, win?.fpsGainPct)
    }

    @Test
    fun aStepKeptWithoutAComparisonIsNotAWin() {
        assertNull(OptimizeWins.best(state(listOf(kept("a", 40.0, 50.0)), listOf(TriedRung("a", "1", OptimizeJudge.NOT_COMPARABLE)))))
    }

    @Test
    fun aStepThatIsOffTheGameIsNotAWin() {
        assertNull(OptimizeWins.best(state(listOf(kept("a", 40.0, 50.0, applied = false)), listOf(TriedRung("a", "1", OptimizeJudge.HELPED)))))
    }

    @Test
    fun aHelpedStepWithNoNamedResultIsNotAWin() {
        assertNull(OptimizeWins.best(state(listOf(kept("a", 40.0, 41.0)), listOf(TriedRung("a", "1", OptimizeJudge.HELPED)))))
        assertNull(OptimizeWins.best(state(listOf(kept("a", null, 50.0)), listOf(TriedRung("a", "1", OptimizeJudge.HELPED)))))
    }
}
