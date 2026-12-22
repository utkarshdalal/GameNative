package app.gamenative.utils

import android.content.Context
import app.gamenative.BuildConfig
import app.gamenative.NetworkMonitor
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import com.winlator.container.Container
import com.winlator.core.GPUInformation
import com.winlator.xenvironment.components.BionicProgramLauncherComponent
import com.winlator.xenvironment.components.GuestProgramLauncherComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import timber.log.Timber

/** The newest builds the server recommends for this app version; null = no recommendation. */
@Serializable
data class LatestComponents(
    val schema: Int? = null,
    val proton: LatestProton? = null,
    val fexcore: String? = null,
    val box64: String? = null,
    val turnip: String? = null,
    val dxvk: String? = null,
    val vkd3d: String? = null,
)

@Serializable
data class LatestProton(
    val arm64ec: String? = null,
    @SerialName("x86_64") val x86: String? = null,
)

object ComponentUpdates {
    /** What the update rules read from a container. */
    data class ContainerState(
        val variant: String,
        val wineVersion: String,
        val launchRealSteam: Boolean,
        val fexcoreVersion: String,
        val box64Version: String,
        /** Launch re-patches the prefix for a new Proton (false: a booted container without the applied-version markers). */
        val protonSwitchSafe: Boolean = true,
    ) {
        companion object {
            fun of(container: Container) = ContainerState(
                variant = container.getContainerVariant().orEmpty(),
                wineVersion = container.getWineVersion().orEmpty(),
                launchRealSteam = container.isLaunchRealSteam(),
                fexcoreVersion = container.getFEXCoreVersion().orEmpty(),
                box64Version = container.getBox64Version().orEmpty(),
                protonSwitchSafe = container.getExtra("appVersion").isEmpty() ||
                    (container.getExtra("appliedWineVersion").isNotEmpty() && container.getExtra("appliedContainerVariant").isNotEmpty()),
            )
        }
    }

    /** A component the app can move to the newest build; one entry per container key. */
    enum class Component(
        val id: String,
        internal val manifestType: String,
        internal val baseArray: Int,
    ) {
        PROTON("proton", ManifestContentTypes.PROTON, R.array.bionic_wine_entries) {
            override fun target(state: ContainerState, latest: LatestComponents) = ComponentUpdates.protonTarget(state, latest)
            override fun read(container: Container): String = container.getWineVersion().orEmpty()
            override fun write(container: Container, value: String) = container.setWineVersion(value)
            override fun installed(lists: ManifestComponentHelper.InstalledContentListsAndDrivers) = lists.installed.proton + lists.installed.wine
        },
        FEXCORE("fexcore", ManifestContentTypes.FEXCORE, R.array.fexcore_version_entries) {
            override fun target(state: ContainerState, latest: LatestComponents) = ComponentUpdates.fexTarget(state, latest)
            override fun read(container: Container): String = container.getFEXCoreVersion().orEmpty()
            override fun write(container: Container, value: String) = container.setFEXCoreVersion(value)
            override fun installed(lists: ManifestComponentHelper.InstalledContentListsAndDrivers) = lists.installed.fexcore
        },
        BOX64("box64", ManifestContentTypes.BOX64, R.array.box64_bionic_version_entries) {
            override fun target(state: ContainerState, latest: LatestComponents) = ComponentUpdates.box64Target(state, latest)
            override fun read(container: Container): String = container.getBox64Version().orEmpty()
            override fun write(container: Container, value: String) = container.setBox64Version(value)
            override fun installed(lists: ManifestComponentHelper.InstalledContentListsAndDrivers) = lists.installed.box64
        },
        ;

        /** The build this container should move to, or null when it stays as it is. */
        abstract fun target(state: ContainerState, latest: LatestComponents): String?
        abstract fun read(container: Container): String
        abstract fun write(container: Container, value: String)
        internal abstract fun installed(lists: ManifestComponentHelper.InstalledContentListsAndDrivers): List<String>
    }

    data class PendingUpdate(val component: Component, val from: String, val to: String)

    const val EXTRA_PREFIX = "componentUpdate"
    private const val APPLIED = "${EXTRA_PREFIX}To."
    private const val URL = "https://api.gamenative.app/api/latest-components"
    private const val ONE_DAY_MS = 24 * 60 * 60 * 1000L
    private const val RETRY_MS = 60 * 60 * 1000L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val PROTON_ID = Regex("^proton-(\\d+)\\.(\\d+)(?:-(\\d+))?-(arm64ec|x86_64)(?:-(\\d+))?$", RegexOption.IGNORE_CASE)
    private val FEX_ID = Regex("^(\\d{4})-gn-(\\d+)$", RegexOption.IGNORE_CASE)
    private val BOX64_ID = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(?:-(\\d+))?$")

    @Volatile
    internal var lastAttemptAt = 0L

    fun parse(body: String?): LatestComponents? {
        if (body.isNullOrBlank()) return null
        return try {
            json.decodeFromString<LatestComponents>(body).takeIf { it.schema != null }
        } catch (e: Exception) {
            null
        }
    }

    /** The cached answer, without a request. */
    fun cached(): LatestComponents? = parse(PrefManager.latestComponentsJson)

    /** The cached answer, refreshed from the server at most once a day. */
    suspend fun latest(context: Context): LatestComponents? = loadLatest(
        cachedJson = PrefManager.latestComponentsJson,
        fetchedAt = PrefManager.latestComponentsFetchedAt,
        now = System.currentTimeMillis(),
        online = NetworkMonitor.hasInternet.value,
        fetch = { fetchJson(context) },
        store = { body, at ->
            PrefManager.latestComponentsJson = body
            PrefManager.latestComponentsFetchedAt = at
        },
    )

    internal suspend fun loadLatest(
        cachedJson: String,
        fetchedAt: Long,
        now: Long,
        online: Boolean,
        fetch: suspend () -> String?,
        store: (String, Long) -> Unit,
    ): LatestComponents? {
        val cached = parse(cachedJson)
        if (cached != null && now - fetchedAt in 0 until ONE_DAY_MS) return cached
        if (!online || (lastAttemptAt != 0L && now - lastAttemptAt in 0 until RETRY_MS)) return cached
        lastAttemptAt = now
        val body = fetch() ?: return cached
        val parsed = parse(body) ?: return cached
        store(body, now)
        return parsed
    }

    private suspend fun fetchJson(context: Context): String? = withContext(Dispatchers.IO) {
        try {
            val url = URL.toHttpUrl().newBuilder()
                .addQueryParameter("versionCode", BuildConfig.VERSION_CODE.toString())
                .addQueryParameter("versionName", BuildConfig.VERSION_NAME)
                .addQueryParameter("gpu", GPUInformation.getRenderer(context).orEmpty())
                .build()
            Net.http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                response.takeIf { it.code == 200 }?.body?.string()
            }
        } catch (e: Exception) {
            Timber.w(e, "ComponentUpdates: fetch failed")
            null
        }
    }

    private data class ProtonId(val arch: String, val order: List<Int>)

    private fun parseProton(id: String): ProtonId? {
        val m = PROTON_ID.matchEntire(id.trim()) ?: return null
        val g = m.groupValues
        val order = listOf(g[1], g[2], g[3], g[5]).map { it.ifEmpty { "0" }.toIntOrNull() ?: return null }
        return ProtonId(g[4].lowercase(), order)
    }

    private fun parseFex(id: String): List<Int>? {
        val m = FEX_ID.matchEntire(id.trim()) ?: return null
        return m.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    }

    private fun parseBox64(id: String): List<Int>? {
        val m = BOX64_ID.matchEntire(id.trim()) ?: return null
        return m.groupValues.drop(1).map { it.ifEmpty { "0" }.toIntOrNull() ?: return null }
    }

    internal fun isOlder(current: List<Int>, target: List<Int>): Boolean {
        for (i in current.indices) {
            val t = target.getOrNull(i) ?: return false
            if (current[i] != t) return current[i] < t
        }
        return false
    }

    private fun clean(value: String?) = value?.trim()?.takeIf { it.isNotEmpty() }

    private fun isBionic(state: ContainerState) = state.variant.equals(Container.BIONIC, ignoreCase = true)

    /** The server's Proton for the container's architecture, when it is newer than the container's. */
    internal fun protonTarget(state: ContainerState, latest: LatestComponents): String? {
        if (!isBionic(state) || !state.protonSwitchSafe) return null
        val current = parseProton(state.wineVersion) ?: return null
        if (current.arch == "x86_64" && state.launchRealSteam) return null
        val target = clean(if (current.arch == "arm64ec") latest.proton?.arm64ec else latest.proton?.x86) ?: return null
        val parsed = parseProton(target)?.takeIf { it.arch == current.arch } ?: return null
        return target.takeIf { isOlder(current.order, parsed.order) }
    }

    internal fun fexTarget(state: ContainerState, latest: LatestComponents): String? {
        if (!isBionic(state) || !state.wineVersion.contains("arm64ec", ignoreCase = true)) return null
        val current = parseFex(state.fexcoreVersion) ?: return null
        val target = clean(latest.fexcore) ?: return null
        val parsed = parseFex(target) ?: return null
        return target.takeIf { isOlder(current, parsed) }
    }

    internal fun box64Target(state: ContainerState, latest: LatestComponents): String? {
        if (!isBionic(state) || state.launchRealSteam) return null
        if (parseProton(state.wineVersion)?.arch != "x86_64") return null
        val current = parseBox64(state.box64Version) ?: return null
        val target = clean(latest.box64) ?: return null
        val parsed = parseBox64(target) ?: return null
        return target.takeIf { isOlder(current, parsed) }
    }

    /** What the rules alone offer [container]; see [pendingFor] for what is shown. */
    internal fun byRules(container: Container, latest: LatestComponents): List<PendingUpdate> {
        val state = ContainerState.of(container)
        return Component.entries.mapNotNull { c -> c.target(state, latest)?.let { PendingUpdate(c, c.read(container), it) } }
    }

    /**
     * The updates offered for [container]: only builds that are installed or listed in the manifest, which is fetched
     * again when a target is missing from the kept copy, since launch downloads only listed builds.
     */
    suspend fun pendingFor(context: Context, container: Container): List<PendingUpdate> = withContext(Dispatchers.IO) {
        val latest = latest(context) ?: return@withContext emptyList()
        val updates = byRules(container, latest)
        if (updates.isEmpty()) return@withContext emptyList()
        val installed = installedBuilds(context)
        fun listedIn(manifest: ManifestData) = { c: Component, v: String ->
            val entries = ManifestComponentHelper.filterManifestByVariant(manifest.items[c.manifestType].orEmpty(), Container.BIONIC)
            ManifestComponentHelper.findManifestEntryForVersion(v, entries) != null
        }
        val manifest = ManifestRepository.loadManifestListing(context) { reachable(updates, installed, listedIn(it)).size == updates.size }
        reachable(updates, installed, listedIn(manifest))
    }

    /** The builds of each component on the device: bundled plus installed. */
    private suspend fun installedBuilds(context: Context): (Component) -> List<String> {
        val lists = ManifestComponentHelper.loadInstalledContentLists(context)
        return { c -> context.resources.getStringArray(c.baseArray).toList() + c.installed(lists) }
    }

    internal fun reachable(
        updates: List<PendingUpdate>,
        installed: (Component) -> List<String>,
        listed: (Component, String) -> Boolean,
    ): List<PendingUpdate> = updates.filter {
        ManifestComponentHelper.versionExists(it.to, installed(it.component)) || listed(it.component, it.to)
    }

    /** No offer while the device is offline: the builds could not be fetched. */
    internal fun shown(online: Boolean, updates: List<PendingUpdate>): List<PendingUpdate> = if (online) updates else emptyList()

    /**
     * Installs the builds the offered updates name, then writes them into [container]; writes nothing when the install
     * fails or a game runs in the container. [install] gets the config to fetch builds for. Returns what was written.
     */
    suspend fun update(
        context: Context,
        container: Container,
        install: suspend (JsonObject) -> Boolean,
    ): List<PendingUpdate> {
        val updates = pendingFor(context, container)
        return installThenWrite(
            container,
            updates,
            running = { isRunning(container) },
            present = { onDevice(updates, installedBuilds(context)) },
        ) {
            install(installConfig(ContainerState.of(container), container.getEmulator().orEmpty(), updates))
        }
    }

    internal fun onDevice(updates: List<PendingUpdate>, installed: (Component) -> List<String>): Boolean =
        updates.all { ManifestComponentHelper.versionExists(it.to, installed(it.component)) }

    internal suspend fun installThenWrite(
        container: Container,
        updates: List<PendingUpdate>,
        running: () -> Boolean,
        present: suspend () -> Boolean,
        install: suspend () -> Boolean,
    ): List<PendingUpdate> {
        if (updates.isEmpty() || running() || !busy.add(container.id)) return emptyList()
        try {
            // The install reports success when it finds nothing to fetch, so the builds are looked for on the device too
            if (!install() || !present()) return emptyList()
            return withContext(NonCancellable) { write(container, updates, running()) }
        } finally {
            busy.remove(container.id)
        }
    }

    private val busy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** The container's build keys with [updates] applied: only what the install step needs to resolve those builds. */
    internal fun installConfig(state: ContainerState, emulator: String, updates: List<PendingUpdate>): JsonObject {
        val to = updates.associate { it.component to it.to }
        val keys = linkedMapOf(
            "containerVariant" to state.variant,
            "wineVersion" to (to[Component.PROTON] ?: state.wineVersion),
            "emulator" to emulator,
        )
        to[Component.FEXCORE]?.let { keys["fexcoreVersion"] = it }
        to[Component.BOX64]?.let { keys["box64Version"] = it }
        return JsonObject(keys.mapValues { JsonPrimitive(it.value) })
    }

    internal fun write(container: Container, updates: List<PendingUpdate>, running: Boolean): List<PendingUpdate> {
        if (running || updates.isEmpty()) return emptyList()
        for (u in updates) {
            u.component.write(container, u.to)
            container.putExtra(APPLIED + u.component.id, u.to)
        }
        container.saveData()
        return updates
    }

    /** Components updated this way on [container] that still hold the build they were moved to. */
    fun appliedOn(container: Container): List<Component> = Component.entries.filter { c ->
        val applied = container.getExtra(APPLIED + c.id)
        applied.isNotEmpty() && c.read(container) == applied
    }

    /** Whether a game runs in [container]; true too when a game runs and its container cannot be told. */
    private fun isRunning(container: Container): Boolean {
        val env = PluviaApp.xEnvironment ?: return false
        val running = env.getComponent(BionicProgramLauncherComponent::class.java)?.getContainer()
            ?: env.getComponent(GuestProgramLauncherComponent::class.java)?.getContainer()
        return running == null || running.id == container.id
    }
}
