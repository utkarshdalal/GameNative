package app.gamenative.utils

import android.content.Context
import app.gamenative.BuildConfig
import app.gamenative.NetworkMonitor
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import com.winlator.container.Container
import com.winlator.container.ContainerManager
import com.winlator.contents.ContentProfile
import com.winlator.core.GPUInformation
import com.winlator.xenvironment.components.BionicProgramLauncherComponent
import com.winlator.xenvironment.components.GuestProgramLauncherComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
        /** Null for a graphics driver. */
        internal val contentType: ContentProfile.ContentType?,
        internal val baseArray: Int,
    ) {
        PROTON("proton", ManifestContentTypes.PROTON, ContentProfile.ContentType.CONTENT_TYPE_PROTON, R.array.bionic_wine_entries) {
            override fun target(state: ContainerState, latest: LatestComponents) = ComponentUpdates.protonTarget(state, latest)
            override fun read(container: Container): String = container.getWineVersion().orEmpty()
            override fun write(container: Container, value: String) = container.setWineVersion(value)
            override fun installed(lists: ManifestComponentHelper.InstalledContentListsAndDrivers) = lists.installed.proton + lists.installed.wine
        },
        FEXCORE("fexcore", ManifestContentTypes.FEXCORE, ContentProfile.ContentType.CONTENT_TYPE_FEXCORE, R.array.fexcore_version_entries) {
            override fun target(state: ContainerState, latest: LatestComponents) = ComponentUpdates.fexTarget(state, latest)
            override fun read(container: Container): String = container.getFEXCoreVersion().orEmpty()
            override fun write(container: Container, value: String) = container.setFEXCoreVersion(value)
            override fun installed(lists: ManifestComponentHelper.InstalledContentListsAndDrivers) = lists.installed.fexcore
        },
        BOX64("box64", ManifestContentTypes.BOX64, ContentProfile.ContentType.CONTENT_TYPE_BOX64, R.array.box64_bionic_version_entries) {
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

    data class ContainerUpdates(val containerId: String, val updates: List<PendingUpdate>)

    enum class SkipReason { OFFLINE, NOT_IN_MANIFEST, INSTALL_FAILED }

    /** A build an update still has to download; [entryName] is null when the cached manifest does not list it. */
    data class Download(val component: Component, val version: String, val entryName: String?)

    data class SkippedBuild(val component: Component, val version: String, val reason: SkipReason)

    data class ApplyResult(
        val updated: List<ContainerUpdates>,
        val skippedBuilds: List<SkippedBuild>,
        /** Containers left alone because a game is running in them. */
        val skippedRunning: List<String>,
    )

    const val EXTRA_PREFIX = "componentUpdate"
    private const val PREV = "${EXTRA_PREFIX}Prev."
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

    /** A newer rebuild of the container's own Proton line (same major, minor and patch) and architecture. */
    internal fun protonTarget(state: ContainerState, latest: LatestComponents): String? {
        if (!isBionic(state) || !state.protonSwitchSafe) return null
        val current = parseProton(state.wineVersion) ?: return null
        if (current.arch == "x86_64" && state.launchRealSteam) return null
        val target = clean(if (current.arch == "arm64ec") latest.proton?.arm64ec else latest.proton?.x86) ?: return null
        val parsed = parseProton(target)?.takeIf { it.arch == current.arch } ?: return null
        if (current.order.take(3) != parsed.order.take(3)) return null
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

    fun pendingFor(container: Container, latest: LatestComponents? = cached()): List<PendingUpdate> {
        latest ?: return emptyList()
        val state = ContainerState.of(container)
        return Component.entries.mapNotNull { c -> c.target(state, latest)?.let { PendingUpdate(c, c.read(container), it) } }
    }

    /** Every container that is behind, from the daily cache. */
    suspend fun pendingUpdates(context: Context): List<ContainerUpdates> = withContext(Dispatchers.IO) {
        val latest = latest(context) ?: return@withContext emptyList()
        ContainerManager(context).getContainers()
            .map { ContainerUpdates(it.id, pendingFor(it, latest)) }
            .filter { it.updates.isNotEmpty() }
    }

    /** Installs every needed build, then moves each container that is behind to it. */
    suspend fun applyAll(context: Context, onProgress: (String, Float) -> Unit = { _, _ -> }): ApplyResult =
        withContext(Dispatchers.IO) { applyTo(context, ContainerManager(context).getContainers(), onProgress) }

    /** Installs the builds [container] needs, then moves only that container to them. */
    suspend fun applyFor(context: Context, container: Container, onProgress: (String, Float) -> Unit = { _, _ -> }): ApplyResult =
        withContext(Dispatchers.IO) { applyTo(context, listOf(container), onProgress) }

    private suspend fun applyTo(context: Context, containers: List<Container>, onProgress: (String, Float) -> Unit): ApplyResult {
        val latest = latest(context) ?: return ApplyResult(emptyList(), emptyList(), emptyList())
        val running = runningContainerIds()
        return applyPlan(containers, latest, { running == null || it.id in running }) { ensureInstalled(context, it, onProgress) }
    }

    internal suspend fun applyPlan(
        containers: List<Container>,
        latest: LatestComponents,
        isRunning: (Container) -> Boolean,
        install: suspend (List<Pair<Component, String>>) -> List<SkippedBuild>,
    ): ApplyResult {
        val plan = containers.associateWith { pendingFor(it, latest) }.filterValues { it.isNotEmpty() }
        val running = plan.keys.filter(isRunning)
        val todo = plan - running.toSet()
        val skipped = install(todo.values.flatten().map { it.component to it.to }.distinct())
        val unavailable = skipped.map { it.component to it.version }.toSet()
        val updated = ArrayList<ContainerUpdates>()
        for ((container, updates) in todo) {
            val doable = updates.filter { (it.component to it.to) !in unavailable }
            if (doable.isEmpty()) continue
            doable.forEach { apply(container, it) }
            container.saveData()
            updated.add(ContainerUpdates(container.id, doable))
        }
        return ApplyResult(updated, skipped, running.map { it.id })
    }

    /** The builds [container]'s update still has to download; empty = no download needed. Never refreshes the manifest. */
    suspend fun downloadsFor(context: Context, container: Container): List<Download> = withContext(Dispatchers.IO) {
        val needed = pendingFor(container).map { it.component to it.to }
        if (needed.isEmpty()) return@withContext emptyList()
        val lists = ManifestComponentHelper.loadInstalledContentLists(context)
        val manifest = ManifestRepository.loadManifest(context)
        downloadsNeeded(needed, { available(context, lists, it) }) { c, v -> entryFor(manifest, c, v)?.name }
    }

    internal fun downloadsNeeded(
        needed: List<Pair<Component, String>>,
        available: (Component) -> List<String>,
        entryName: (Component, String) -> String?,
    ): List<Download> = needed
        .filterNot { (c, v) -> ManifestComponentHelper.versionExists(v, available(c)) }
        .map { (c, v) -> Download(c, v, entryName(c, v)) }

    private fun available(context: Context, lists: ManifestComponentHelper.InstalledContentListsAndDrivers, c: Component) =
        context.resources.getStringArray(c.baseArray).toList() + c.installed(lists)

    private fun entryFor(manifest: ManifestData, c: Component, v: String) = ManifestComponentHelper.findManifestEntryForVersion(
        v,
        ManifestComponentHelper.filterManifestByVariant(manifest.items[c.manifestType].orEmpty(), Container.BIONIC),
    )

    private fun apply(container: Container, update: PendingUpdate) {
        val c = update.component
        val keepOriginal = container.getExtra(PREV + c.id).isNotEmpty() && container.getExtra(APPLIED + c.id) == update.from
        if (!keepOriginal) container.putExtra(PREV + c.id, update.from)
        container.putExtra(APPLIED + c.id, update.to)
        c.write(container, update.to)
    }

    /** Components this way moved on [container] that still hold the build it moved them to. */
    fun appliedOn(container: Container): List<Component> = Component.entries.filter { c ->
        val applied = container.getExtra(APPLIED + c.id)
        applied.isNotEmpty() && c.read(container) == applied
    }

    private fun restorable(container: Container, c: Component): Boolean {
        val applied = container.getExtra(APPLIED + c.id)
        return container.getExtra(PREV + c.id).isNotEmpty() && applied.isNotEmpty() && c.read(container) == applied
    }

    /** Whether [revert] would put back at least one component. */
    fun canRevert(container: Container): Boolean = Component.entries.any { restorable(container, it) }

    /**
     * Puts back what each update replaced. A key changed by hand since is left as it is.
     * Returns the components put back.
     */
    fun revert(container: Container): List<Component> {
        val reverted = ArrayList<Component>()
        var changed = false
        for (c in Component.entries) {
            val prev = container.getExtra(PREV + c.id)
            val applied = container.getExtra(APPLIED + c.id)
            if (prev.isEmpty() && applied.isEmpty()) continue
            if (restorable(container, c)) {
                c.write(container, prev)
                reverted.add(c)
            }
            container.putExtra(PREV + c.id, null)
            container.putExtra(APPLIED + c.id, null)
            changed = true
        }
        if (changed) container.saveData()
        return reverted
    }

    /** Reverts every container not running a game; returns the components put back per container id. */
    suspend fun revertAll(context: Context): Map<String, List<Component>> = withContext(Dispatchers.IO) {
        val running = runningContainerIds()
        ContainerManager(context).getContainers()
            .filterNot { running == null || it.id in running }
            .associate { it.id to revert(it) }
            .filterValues { it.isNotEmpty() }
    }

    /** Ids of containers a game is running in; null when a game runs in a container that cannot be told. */
    private fun runningContainerIds(): Set<String>? {
        val env = PluviaApp.xEnvironment ?: return emptySet()
        val container = env.getComponent(BionicProgramLauncherComponent::class.java)?.getContainer()
            ?: env.getComponent(GuestProgramLauncherComponent::class.java)?.getContainer()
        return container?.let { setOf(it.id) }
    }

    private suspend fun ensureInstalled(
        context: Context,
        needed: List<Pair<Component, String>>,
        onProgress: (String, Float) -> Unit,
    ): List<SkippedBuild> {
        if (needed.isEmpty()) return emptyList()
        val before = ManifestComponentHelper.loadInstalledContentLists(context)
        val missing = downloadsNeeded(needed, { available(context, before, it) }) { _, _ -> null }.map { it.component to it.version }
        if (missing.isEmpty()) return emptyList()

        var manifest = ManifestRepository.loadManifest(context)
        if (missing.any { (c, v) -> entryFor(manifest, c, v) == null }) {
            manifest = ManifestRepository.loadManifest(context, forceRefresh = true)
        }

        val skipped = ArrayList<SkippedBuild>()
        for ((c, v) in missing) {
            val entry = entryFor(manifest, c, v)
            val reason = when {
                entry == null -> SkipReason.NOT_IN_MANIFEST
                !NetworkMonitor.hasInternet.value -> SkipReason.OFFLINE
                else -> {
                    val result = try {
                        ManifestInstaller.installManifestEntry(context, entry, c.contentType == null, c.contentType) { onProgress(entry.name, it) }
                    } catch (e: Exception) {
                        Timber.w(e, "ComponentUpdates: install of ${entry.name} failed")
                        null
                    }
                    if (result?.success == true) null else SkipReason.INSTALL_FAILED
                }
            }
            if (reason != null) skipped.add(SkippedBuild(c, v, reason))
        }

        val after = ManifestComponentHelper.loadInstalledContentLists(context)
        for ((c, v) in missing) {
            if (skipped.none { it.component == c && it.version == v } &&
                !ManifestComponentHelper.versionExists(v, available(context, after, c))
            ) {
                skipped.add(SkippedBuild(c, v, SkipReason.INSTALL_FAILED))
            }
        }
        return skipped
    }
}
