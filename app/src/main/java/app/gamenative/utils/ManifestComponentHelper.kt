package app.gamenative.utils

import android.content.Context
import app.gamenative.BuildConfig
import com.winlator.contents.AdrenotoolsManager
import com.winlator.contents.ContentProfile
import com.winlator.contents.ContentsManager
import com.winlator.container.Container
import com.winlator.core.DefaultVersion
import com.winlator.core.GPUHelper
import com.winlator.core.KeyValueSet
import com.winlator.core.StringUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

object ManifestComponentHelper {
    const val VKD3D_MIN_DXVK = "2.6.1-gplasync"
    private const val OLD_VULKAN_BUNDLED_DXVK = "async-1.10.3"
    private const val GPU_ADRENO = "adreno"
    private val GAMENATIVE_BUILD = Regex("-gn\\d+(-|$)")

    fun parseSemVerTriplet(value: String): Triple<Int, Int, Int>? {
        val match = Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?").find(value) ?: return null
        val major = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
        val minor = match.groupValues.getOrNull(2)?.toIntOrNull() ?: return null
        val patch = match.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
        return Triple(major, minor, patch)
    }

    fun isAtLeastVersion(value: String, minMajor: Int, minMinor: Int, minPatch: Int): Boolean {
        val (major, minor, patch) = parseSemVerTriplet(value) ?: return false
        return when {
            major != minMajor -> major > minMajor
            minor != minMinor -> minor > minMinor
            else -> patch >= minPatch
        }
    }

    data class InstalledContentLists(
        val dxvk: List<String>,
        val vkd3d: List<String>,
        val box64: List<String>,
        val wowBox64: List<String>,
        val fexcore: List<String>,
        val wine: List<String>,
        val proton: List<String>,
        val wrapper: List<String> = emptyList(),
    )

    data class InstalledContentListsAndDrivers(
        val installed: InstalledContentLists,
        val installedDrivers: List<String>,
    )

    data class ComponentAvailability(
        val manifest: ManifestData,
        val installed: InstalledContentLists,
        val installedDrivers: List<String>,
    )

    data class VersionOption(
        val label: String,
        val id: String,
        val isManifest: Boolean,
        val isInstalled: Boolean,
    )

    data class VersionOptionList(
        val labels: List<String>,
        val ids: List<String>,
        val muted: List<Boolean>,
    )

    fun filterManifestByVariant(entries: List<ManifestEntry>, variant: String?): List<ManifestEntry> {
        return entries.filter { entry -> entry.variant?.lowercase(Locale.ENGLISH) == variant?.lowercase(Locale.ENGLISH) }
    }

    suspend fun loadInstalledContentLists(
        context: Context,
    ): InstalledContentListsAndDrivers = withContext(Dispatchers.IO) {
        val installedDrivers = AdrenotoolsManager(context).enumarateInstalledDrivers()

        val installedContent = try {
            val mgr = ContentsManager(context)
            mgr.syncContents()

            fun profilesToDisplay(
                list: List<ContentProfile>?,
            ): List<String> {
                if (list == null) return emptyList()
                return list.filter { profile -> profile.remoteUrl == null }.map { profile ->
                    val entry = ContentsManager.getEntryName(profile)
                    val firstDash = entry.indexOf('-')
                    if (firstDash >= 0 && firstDash + 1 < entry.length) entry.substring(firstDash + 1) else entry
                }
            }

            InstalledContentLists(
                dxvk = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_DXVK),
                ),
                vkd3d = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_VKD3D),
                ),
                box64 = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_BOX64),
                ),
                wowBox64 = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_WOWBOX64),
                ),
                fexcore = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_FEXCORE),
                ),
                wine = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_WINE),
                ),
                proton = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_PROTON),
                ),
                wrapper = profilesToDisplay(
                    mgr.getProfiles(ContentProfile.ContentType.CONTENT_TYPE_WRAPPER),
                ),
            )
        } catch (_: Exception) {
            InstalledContentLists(
                dxvk = emptyList(),
                vkd3d = emptyList(),
                box64 = emptyList(),
                wowBox64 = emptyList(),
                fexcore = emptyList(),
                wine = emptyList(),
                proton = emptyList(),
            )
        }

        val mergedContent = installedContent.copy(
            dxvk = (installedContent.dxvk + dxWrapperOnDiskVersions(context, "dxvk")).distinct(),
            vkd3d = (installedContent.vkd3d + dxWrapperOnDiskVersions(context, "vkd3d")).distinct(),
        )

        InstalledContentListsAndDrivers(
            installed = mergedContent,
            installedDrivers = installedDrivers,
        )
    }

    /**
     * dxvk/vkd3d versions present on disk as raw .tzst — either bundled in the APK or downloaded
     * into the dxwrapper cache. These count as "installed" (un-greyed) without a ContentProfile.
     */
    fun dxWrapperOnDiskVersions(context: Context, type: String): List<String> {
        val prefix = "$type-"
        val names = linkedSetOf<String>()
        try {
            context.assets.list("dxwrapper")?.forEach { name ->
                if (name.startsWith(prefix) && name.endsWith(".tzst")) names.add(name)
            }
        } catch (_: Exception) {}
        File(context.filesDir, "assets/dxwrapper").listFiles()?.forEach { f ->
            if (f.name.startsWith(prefix) && f.name.endsWith(".tzst")) names.add(f.name)
        }
        return names.map { it.removePrefix(prefix).removeSuffix(".tzst") }
    }

    /**
     * On modern builds, dxvk/vkd3d are not bundled wholesale; the un-greyed base comes from what is
     * actually on disk (see [dxWrapperOnDiskVersions]) plus the manifest. Legacy keeps the full list.
     */
    fun bundledDxWrapperBase(entries: List<String>): List<String> =
        if (BuildConfig.MODERN_ANDROID) emptyList() else entries

    suspend fun loadComponentAvailability(context: Context): ComponentAvailability = withContext(Dispatchers.IO) {
        val installed = loadInstalledContentLists(context)
        val manifest = ManifestRepository.loadManifest(context)
        ComponentAvailability(
            manifest = manifest,
            installed = installed.installed,
            installedDrivers = installed.installedDrivers,
        )
    }

    fun bundledGraphicsDriverBase(resourceEntries: List<String>): List<String> {
        return if (BuildConfig.MODERN_ANDROID) {
            resourceEntries.filter { it.equals("System", ignoreCase = true) }
        } else {
            resourceEntries
        }
    }

    /** Null when the renderer is unknown: the driver list is then not filtered. */
    fun gpuFamily(renderer: String?): String? {
        val r = renderer.orEmpty().lowercase(Locale.ENGLISH)
        return when {
            r.isBlank() -> null
            "adreno" in r -> GPU_ADRENO
            "xclipse" in r -> "xclipse"
            "mali" in r || "immortalis" in r -> "mali"
            "powervr" in r -> "powervr"
            else -> "other"
        }
    }

    /**
     * The bundled and manifest drivers offered on this GPU. "System" and the container's
     * [selected] version always stay, so a saved choice never drops out of the list.
     */
    fun graphicsDriversForGpu(
        base: List<String>,
        manifest: List<ManifestEntry>,
        gpuFamily: String?,
        selected: String,
    ): Pair<List<String>, List<ManifestEntry>> {
        if (gpuFamily == null) return base to manifest
        fun keep(id: String, gpu: String?) =
            (gpu ?: GPU_ADRENO).equals(gpuFamily, ignoreCase = true) || id.equals(selected, ignoreCase = true)
        return base.filter { it.equals("System", ignoreCase = true) || keep(it, null) } to
            manifest.filter { keep(it.id, it.gpu) }
    }

    fun buildAvailableVersions(base: List<String>, installed: List<String>, manifest: List<ManifestEntry>, ): List<String> {
        return (base + installed + manifest.map { it.id }).distinct()
    }

    fun buildVersionOptionList(
        base: List<String>,
        installed: List<String>,
        manifest: List<ManifestEntry>,
        wineVersion: String = "",
    ): VersionOptionList {
        val options = LinkedHashMap<String, VersionOption>()
        val arm64ecBuilds = manifest.mapNotNull { it.arm64ec?.id }.toSet()

        (base + installed.filterNot { it in arm64ecBuilds }).forEach { label ->
            options[label] = VersionOption(label, label, false, true)
        }

        val availableIds = options.keys.toSet()
        manifest.forEach { entry ->
            val pkg = packageForProton(entry, wineVersion)
            if (pkg !== entry) {
                options[entry.id] = VersionOption(entry.id, entry.id, isManifest = true, isInstalled = pkg.id in installed)
            } else if (!options.containsKey(entry.id)) {
                options[entry.id] = VersionOption(entry.id, entry.id, isManifest = true, isInstalled = availableIds.contains(entry.id))
            }
        }

        val values = options.values.toList()
        return VersionOptionList(
            labels = values.map { it.label },
            ids = values.map { it.id },
            muted = values.map { it.isManifest && !it.isInstalled },
        )
    }

    data class DxvkContext(
        val isVortekLike: Boolean,
        val labels: List<String>,
        val ids: List<String>,
        val muted: List<Boolean>,
    )

    /**
     * Builds a [DxvkContext] describing the effective DXVK options for the current
     * container / driver / wrapper configuration.
     *
     * This centralizes the logic for:
     * - Detecting \"Vortek-like\" drivers
     * - Applying Vulkan-version constraints on older devices
     * - Selecting between constrained, bionic, and base DXVK lists
     */
    fun buildDxvkContext(
        containerVariant: String,
        graphicsDrivers: List<String>,
        graphicsDriverIndex: Int,
        inspectionMode: Boolean,
        isBionicVariant: Boolean,
        dxvkVersionsBase: List<String>,
        dxvkOptions: VersionOptionList,
    ): DxvkContext {
        val driverType = StringUtils.parseIdentifier(
            graphicsDrivers.getOrNull(graphicsDriverIndex).orEmpty(),
        )
        val isVortekLike = containerVariant.equals("glibc", ignoreCase = true) &&
            driverType in listOf("vortek", "adreno", "sd-8-elite")

        val constrainedLabels = listOf("1.10.3", "1.10.9-sarek", "1.9.2", "async-1.10.3")
        val constrainedIds = constrainedLabels.map { StringUtils.parseIdentifier(it) }
        val useConstrained =
            !inspectionMode && isVortekLike &&
                GPUHelper.vkGetApiVersionSafe() < GPUHelper.vkMakeVersion(1, 3, 0)

        val labels =
            if (useConstrained) constrainedLabels
            else if (isBionicVariant) dxvkOptions.labels
            else dxvkVersionsBase
        val ids =
            if (useConstrained) constrainedIds
            else if (isBionicVariant) dxvkOptions.ids
            else dxvkVersionsBase.map { StringUtils.parseIdentifier(it) }
        val muted =
            if (useConstrained) List(labels.size) { false }
            else if (isBionicVariant) dxvkOptions.muted
            else emptyList()

        return DxvkContext(isVortekLike, labels, ids, muted)
    }

    fun versionExists(version: String, available: List<String>): Boolean {
        if (version.isEmpty()) return false
        val trimmed = version.trim()
        return available.any { it.equals(trimmed, ignoreCase = true) || StringUtils.parseIdentifier(it).equals(trimmed) }
    }

    fun findManifestEntryForVersion(
        version: String,
        entries: List<ManifestEntry>,
    ): ManifestEntry? {
        val normalized = version.trim()
        if (normalized.isEmpty()) return null
        return entries.firstOrNull { entry ->
            normalized.equals(entry.id, ignoreCase = true) || normalized.equals(entry.name, ignoreCase = true)
        }
    }

    /**
     * The package of [entry] a container on [wineVersion] uses: the entry's ARM64EC build on an ARM64EC Proton, else the entry.
     * The ARM64EC builds need the LSE atomics, so a CPU without them ([cpuHasLse] false) keeps the entry.
     */
    fun packageForProton(entry: ManifestEntry, wineVersion: String, cpuHasLse: Boolean = CpuFeatures.hasLseAtomics): ManifestEntry {
        val arm64ec = entry.arm64ec?.takeIf { it.id.isNotBlank() && it.url.isNotBlank() } ?: return entry
        if (!cpuHasLse || !wineVersion.contains("arm64ec", ignoreCase = true)) return entry
        return entry.copy(id = arm64ec.id, url = arm64ec.url, arm64ec = null)
    }

    /** The content id a container on [wineVersion] uses for the selected [version] (see [packageForProton]). */
    fun versionForProton(
        version: String,
        wineVersion: String,
        entries: List<ManifestEntry>,
        cpuHasLse: Boolean = CpuFeatures.hasLseAtomics,
    ): String {
        val entry = findManifestEntryForVersion(version, entries) ?: return version
        val pkg = packageForProton(entry, wineVersion, cpuHasLse)
        return if (pkg === entry) version else pkg.id
    }

    fun supportsAsync(dxvkVersion: String): Boolean =
        dxvkVersion.contains("async", ignoreCase = true) || GAMENATIVE_BUILD.containsMatchIn(dxvkVersion)

    fun supportsGplAsyncCache(dxvkVersion: String): Boolean =
        dxvkVersion.contains("gplasync", ignoreCase = true) || GAMENATIVE_BUILD.containsMatchIn(dxvkVersion)

    /** Sets the async flags of [config] to what [dxvkVersion] supports. */
    fun putAsyncFlags(config: KeyValueSet, dxvkVersion: String) {
        config.put("async", if (supportsAsync(dxvkVersion)) "1" else "0")
        config.put("asyncCache", if (supportsGplAsyncCache(dxvkVersion)) "1" else "0")
    }

    fun defaultVkd3dVersion(containerVariant: String?): String =
        if (Container.BIONIC.equals(containerVariant, ignoreCase = true)) DefaultVersion.VKD3D else DefaultVersion.VKD3D_BUNDLED

    fun defaultDxvkVersion(containerVariant: String?): String =
        if (Container.BIONIC.equals(containerVariant, ignoreCase = true)) DefaultVersion.DXVK else DefaultVersion.DXVK_BUNDLED

    /** The DXVK a vkd3d container loads for D3D9-11: [configured] when it can carry vkd3d-proton, else [default], else 2.6.1-gplasync when [default] cannot either. */
    fun dxvkForVkd3d(configured: String, default: String): String = when {
        isAtLeastVersion(configured, 2, 1, 0) -> configured
        isAtLeastVersion(default, 2, 1, 0) -> default
        else -> VKD3D_MIN_DXVK
    }

    /**
     * The bundled DXVK that stands in for [requested] when it cannot be loaded: one as old as [requested] when that is
     * older than 2.1.0 (old Vulkan), else one that can carry vkd3d-proton when [vkd3dActive].
     */
    fun bundledDxvkFallback(requested: String, vkd3dActive: Boolean, bundled: String): String {
        val bundledCarries = isAtLeastVersion(bundled, 2, 1, 0)
        return if (isAtLeastVersion(requested, 2, 1, 0)) {
            bundled.takeIf { bundledCarries || !vkd3dActive } ?: VKD3D_MIN_DXVK
        } else {
            bundled.takeUnless { bundledCarries } ?: OLD_VULKAN_BUNDLED_DXVK
        }
    }
}
