package app.gamenative.gamefixes

import android.content.Context
import app.gamenative.data.GameSource
import app.gamenative.utils.DotNetFrameworkStep
import com.winlator.container.Container
import timber.log.Timber

/** Opts the container into [DotNetFrameworkStep]: .NET Framework from the game's own installer. */
class DotNetFrameworkFix : GameFix {
    override fun apply(
        context: Context,
        gameId: String,
        installPath: String,
        installPathWindows: String,
        container: Container,
    ): Boolean {
        if (!container.getExtra(DotNetFrameworkStep.ENABLED_EXTRA).toBoolean()) {
            container.putExtra(DotNetFrameworkStep.ENABLED_EXTRA, true)
            container.saveData()
            Timber.tag("GameFixes").i("Enabled the .NET Framework install step for game $gameId")
        }
        DotNetFrameworkStep.onLaunch(container)
        return true
    }
}

class KeyedDotNetFrameworkFix(
    override val gameSource: GameSource,
    override val gameId: String,
) : KeyedGameFix, GameFix by DotNetFrameworkFix()
