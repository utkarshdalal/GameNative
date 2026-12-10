package app.gamenative.utils

import android.content.Context
import app.gamenative.R
import app.gamenative.data.GameSource
import app.gamenative.utils.launchdependencies.BionicDefaultProtonDependency
import app.gamenative.utils.launchdependencies.DotNetFramework40Dependency
import app.gamenative.utils.launchdependencies.EpicLaunchRecordDependency
import app.gamenative.utils.launchdependencies.EpicOverlayDependency
import app.gamenative.utils.launchdependencies.EpicSdkRestoreDependency
import app.gamenative.utils.launchdependencies.GogScriptInterpreterDependency
import app.gamenative.utils.launchdependencies.HybridAcRuntimesDependency
import app.gamenative.utils.launchdependencies.HybridX64FilesDependency
import app.gamenative.utils.launchdependencies.LaunchDependencyCallbacks
import app.gamenative.utils.launchdependencies.LaunchDependency
import app.gamenative.utils.launchdependencies.BionicSteamAssetsDependency
import app.gamenative.utils.launchdependencies.RockstarHelperDependency
import app.gamenative.utils.launchdependencies.UbisoftHelperDependency
import com.winlator.container.Container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val LOADING_PROGRESS_UNKNOWN: Float = -1f

/**
 * Ensures all dependencies required to launch a container are downloaded and installed.
 * Reports progress via the given callbacks.
 * [gameSource] and [gameId] are extracted once by the caller (e.g. PluviaMain) and passed down.
 */
class LaunchDependencies {
    companion object {
        private val launchDependencies: List<LaunchDependency> = listOf(
            BionicDefaultProtonDependency,
            GogScriptInterpreterDependency,
            EpicOverlayDependency,
            EpicSdkRestoreDependency,
            EpicLaunchRecordDependency,
            BionicSteamAssetsDependency,
            RockstarHelperDependency,
            UbisoftHelperDependency,
            HybridX64FilesDependency,
            HybridAcRuntimesDependency,
            DotNetFramework40Dependency,
        )

        private var dependenciesProvider: () -> List<LaunchDependency> = { launchDependencies }
    }

    fun getLaunchDependencies(container: Container, gameSource: GameSource, gameId: Int): List<LaunchDependency> =
        dependenciesProvider().filter { it.appliesTo(container, gameSource, gameId) }

    suspend fun ensureLaunchDependencies(
        context: Context,
        container: Container,
        gameSource: GameSource,
        gameId: Int,
        setLoadingMessage: (String) -> Unit,
        setLoadingProgress: (Float) -> Unit,
    ) {
        // An on-device code cache compile from the last session must not compete with this launch.
        withContext(Dispatchers.IO) { FexCodeCaches.stopForLaunch("a launch was requested") }
        val callbacks = LaunchDependencyCallbacks(setLoadingMessage, setLoadingProgress)
        try {
            for (dep in getLaunchDependencies(container, gameSource, gameId)) {
                if (!dep.isSatisfied(context, container, gameSource, gameId)) {
                    setLoadingMessage(dep.getLoadingMessage(context, container, gameSource, gameId))
                    dep.install(context, container, callbacks, gameSource, gameId)
                }
            }
        } finally {
            setLoadingMessage(context.getString(R.string.main_loading))
            setLoadingProgress(1f)
        }
    }

    /**
     * Test-only hook to override the launch dependency provider.
     * Not intended for production code paths.
     *
     * @param provider Dependency provider for tests; pass null to restore the default provider.
     */
    internal fun setDependenciesProviderForTests(provider: (() -> List<LaunchDependency>)?) {
        dependenciesProvider = provider ?: { launchDependencies }
    }
}
