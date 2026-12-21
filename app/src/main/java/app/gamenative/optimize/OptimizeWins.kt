package app.gamenative.optimize

import android.content.Context
import app.gamenative.utils.ContainerUtils
import com.winlator.xenvironment.ImageFs
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What the kept Optimize steps did for one game. */
data class OptimizeWin(
    val appId: String,
    val gameName: String,
    val at: Long,
    val fpsGainPct: Int?,
    val stutterDropPct: Int?,
    val capFps: Int?,
    /** The frame rates of the two sessions behind [fpsGainPct]. */
    val fpsBefore: Double? = null,
    val fpsAfter: Double? = null,
)

/** The games Optimize improved on this device, read from each game's own Optimize state. */
object OptimizeWins {
    private val _wins = MutableStateFlow<List<OptimizeWin>>(emptyList())

    /** Newest first. Empty until [refresh] has run. */
    val wins: StateFlow<List<OptimizeWin>> = _wins.asStateFlow()

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        _wins.value = runCatching {
            val prefix = ImageFs.USER + "-"
            File(ImageFs.find(context).rootDir, "home")
                .listFiles { dir -> dir.isDirectory && dir.name.startsWith(prefix) }
                .orEmpty()
                .mapNotNull { dir ->
                    val best = best(OptimizeStore(dir).read()) ?: return@mapNotNull null
                    val appId = dir.name.removePrefix(prefix)
                    val name = runCatching { ContainerUtils.resolveGameName(appId) }.getOrNull()
                        ?.takeIf { it != "Unknown" } ?: return@mapNotNull null
                    best.copy(appId = appId, gameName = name)
                }
                .sortedByDescending { it.at }
        }.getOrDefault(emptyList())
    }

    /**
     * The best result among the steps that are on the game now and that the judge said helped. A step kept without a
     * comparison, or one with no result large enough to name, is not a win.
     */
    fun best(state: OptimizeLocalState): OptimizeWin? {
        val ladder = state.active ?: return null
        val helped = ladder.tried.filter { it.result == OptimizeJudge.HELPED }.map { it.rungId to it.version }.toSet()
        val steps = ladder.kept.filter { it.applied && (it.rungId to it.version) in helped }
        if (steps.isEmpty()) return null
        val fpsStep = steps.filter { step -> step.baseline?.let { OptimizeCards.fpsGainPct(step.before, it) } != null }
            .maxByOrNull { step -> OptimizeCards.fpsGainPct(step.before, step.baseline!!) ?: 0 }
        val fps = fpsStep?.let { OptimizeCards.fpsGainPct(it.before, it.baseline!!) }
        val stutter = steps.mapNotNull { step -> step.baseline?.let { OptimizeCards.stutterDropPct(step.before, it) } }.maxOrNull()
        val cap = steps.lastOrNull { OptimizeCards.capFps(it.rung) != null }?.let { OptimizeCards.capFps(it.rung) }
        if (fps == null && stutter == null && cap == null) return null
        return OptimizeWin("", "", steps.maxOf { it.appliedAt }, fps, stutter, cap, fpsStep?.before?.steadyFps, fpsStep?.baseline?.steadyFps)
    }
}
