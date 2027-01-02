package app.gamenative.utils

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.graphics.Color
import app.gamenative.BuildConfig
import app.gamenative.MainActivity
import app.gamenative.PrefManager
import app.gamenative.R
import com.winlator.box86_64.Box86_64PresetManager
import com.winlator.container.Container
import com.winlator.contents.ContentProfile
import com.winlator.core.DefaultVersion
import com.winlator.core.GPUHelper
import com.winlator.core.GPUInformation
import com.winlator.core.KeyValueSet
import com.winlator.core.envvars.EnvVars
import com.winlator.fexcore.FEXCorePresetManager
import com.winlator.winhandler.WinHandler
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import timber.log.Timber

/**
 * Service for fetching best configurations for games from GameNative API.
 */
object BestConfigService {
    private const val API_BASE_URL = "https://api.gamenative.app/api/best-config"
    private val httpClient = Net.http

    // In-memory cache keyed by "${gameName}_${gpuName}"
    private val cache = ConcurrentHashMap<String, BestConfigResponse>()

    /**
     * Data class for API response.
     */
    data class BestConfigResponse(
        val bestConfig: JsonObject,
        val matchType: String, // "exact_gpu_match" | "gpu_family_match" | "fallback_match" | "no_match"
        val matchedGpu: String, // empty when the server sends null (overlay-only answer)
        val matchedDeviceId: Int?,
        val matchedStore: String,
    ) {
        fun toMatch() = BestConfigMatch(matchType, matchedDeviceId?.takeIf { it > 0 }, matchedGpu.takeIf { it.isNotBlank() && it != "null" })
    }

    /** Which server row a known config came from; persisted per container for game_exited. */
    data class BestConfigMatch(val matchType: String, val deviceId: Int? = null, val gpu: String? = null) {
        fun toJson(): String = JSONObject().put("matchType", matchType).put("deviceId", deviceId).put("gpu", gpu).toString()

        companion object {
            /** Reads [toJson] output, or the older plain match-type string. */
            fun parse(text: String): BestConfigMatch? {
                val t = text.trim()
                if (t.isEmpty()) return null
                if (!t.startsWith("{")) return BestConfigMatch(t)
                val o = JSONObject(t)
                val type = o.optString("matchType").ifEmpty { return null }
                return BestConfigMatch(type, o.optInt("deviceId").takeIf { it > 0 }, o.optString("gpu").ifEmpty { null })
            }
        }
    }

    /**
     * Compatibility message with text and color.
     */
    data class CompatibilityMessage(
        val text: String,
        val color: Color,
    )

    data class ManifestInstallRequest(
        val entry: ManifestEntry,
        val contentType: ContentProfile.ContentType? = null,
        val isDriver: Boolean = false,
    )

    data class ParsedConfigResult(
        val config: Map<String, Any?>,
        val missingComponents: List<String> = emptyList(),
    )

    internal fun usesNativeBox64(wineVersion: String): Boolean =
        !wineVersion.contains("arm64ec", ignoreCase = true)

    internal fun usesWowBox64(wineVersion: String, emulator: String): Boolean =
        wineVersion.contains("arm64ec", ignoreCase = true) &&
            !emulator.equals("FEXCore", ignoreCase = true)

    /**
     * Fetches best configuration for a game.
     * Returns cached response if available, otherwise makes API call.
     */
    suspend fun fetchBestConfig(
        context: Context,
        gameName: String,
        gpuName: String,
        gameStore: String,
    ): BestConfigResponse? = withContext(Dispatchers.IO) {
        val cacheKey = "${gameName}_${gpuName}_${gameStore}"

        // Check cache first
        cache[cacheKey]?.let {
            Timber.tag("BestConfigService").d("Using cached config for $cacheKey")
            return@withContext it
        }

        try {
            val requestBody = JSONObject().apply {
                put("gameName", gameName)
                put("gpuName", gpuName)
                put("game_store", gameStore)
                // Modern build can't run glibc containers — server should pick a config that
                // doesn't require glibc when this is true.
                put("modernBuild", BuildConfig.MODERN_ANDROID)
                HardwareUtils.getSOCName()?.let { put("socModel", it) }
                put("manufacturer", Build.MANUFACTURER)
                put("model", Build.MODEL)
                put("androidSdk", Build.VERSION.SDK_INT)
                put("androidVersion", Build.VERSION.RELEASE)
                put("appVersionCode", BuildConfig.VERSION_CODE)
                put("appVersionName", BuildConfig.VERSION_NAME)
                val memInfo = ActivityManager.MemoryInfo()
                (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(memInfo)
                if (memInfo.totalMem > 0) put("ramTotalMb", memInfo.totalMem / (1024L * 1024L))
                GPUInformation.getVersion(context)?.takeIf { it.isNotBlank() }?.let { put("gpuDriverVersion", it) }
            }

            PlayIntegrity.signingCertSha256?.let { requestBody.put("signingCertSha256", it) }

            val attestation = KeyAttestationHelper.getAttestationFields("https://api.gamenative.app")
            if (attestation != null) {
                requestBody.put("nonce", attestation.first)
                requestBody.put("attestationChain", org.json.JSONArray(attestation.second))
            }

            val mediaType = "application/json".toMediaType()
            val bodyString = requestBody.toString()
            val body = bodyString.toRequestBody(mediaType)

            val integrityToken = PlayIntegrity.requestToken(bodyString.toByteArray())

            val requestBuilder = Request.Builder()
                .url(API_BASE_URL)
                .post(body)
                .header("Content-Type", "application/json")
            if (integrityToken != null) {
                requestBuilder.header("X-Integrity-Token", integrityToken)
            }
            val request = requestBuilder.build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Timber.tag("BestConfigService")
                        .w("API request failed - HTTP ${response.code}")
                    return@withContext null
                }

                val responseBody = response.body?.string() ?: return@withContext null
                val jsonResponse = JSONObject(responseBody)

                val bestConfigResponse = parseBestConfigResponse(jsonResponse, gameStore)

                cache[cacheKey] = bestConfigResponse

                Timber.tag("BestConfigService")
                    .d("Fetched best config for $gameName on $gpuName (matchType: ${bestConfigResponse.matchType})")

                bestConfigResponse
            }
        } catch (e: Exception) {
            Timber.tag("BestConfigService")
                .e(e, "Error fetching best config: ${e.message}")
            null
        }
    }

    /**
     * Gets user-friendly compatibility message based on match type.
     */
    /**
     * Parses the best-config API body. matchedGpu and matchedDeviceId are JSON null when the
     * answer comes from a config overlay alone (no learned row behind it); getString/getInt
     * would throw on null and the whole config would be dropped.
     */
    internal fun parseBestConfigResponse(jsonResponse: JSONObject, gameStore: String): BestConfigResponse {
        val bestConfigJson = jsonResponse.getJSONObject("bestConfig")
        return BestConfigResponse(
            bestConfig = Json.parseToJsonElement(bestConfigJson.toString()).jsonObject,
            matchType = jsonResponse.getString("matchType"),
            matchedGpu = jsonResponse.optString("matchedGpu").takeIf { it != "null" }.orEmpty(),
            matchedDeviceId = jsonResponse.optInt("matchedDeviceId", -1).takeIf { it > 0 },
            matchedStore = jsonResponse.optString("matchedStore").takeIf { it.isNotEmpty() && it != "null" } ?: gameStore,
        )
    }

    fun getCompatibilityMessage(context: Context, matchType: String?): CompatibilityMessage {
        return when (matchType) {
            "exact_gpu_match" -> CompatibilityMessage(
                text = context.getString(R.string.best_config_exact_gpu_match),
                color = Color.Green
            )
            "gpu_family_match" -> CompatibilityMessage(
                text = context.getString(R.string.best_config_gpu_family_match),
                color = Color.Green
            )
            "fallback_match" -> CompatibilityMessage(
                text = context.getString(R.string.best_config_fallback_match),
                color = Color.Yellow
            )
            else -> CompatibilityMessage(
                text = context.getString(R.string.best_config_compatibility_unknown),
                color = Color.Gray
            )
        }
    }

    /**
     * Filters config JSON based on match type.
     * For fallback_match, excludes GPU-specific driver and wrapper settings. The container variant
     * remains because it determines which runtime and dependency variants the config requires.
     */
    fun filterConfigByMatchType(config: JsonObject, matchType: String, storeMatch: Boolean = true): JsonObject {
        val filtered = config.toMutableMap()

        if (!storeMatch) {
            filtered.remove("executablePath")
        }

        if (matchType == "exact_gpu_match" || matchType == "gpu_family_match") {
            // Apply all fields
            return JsonObject(filtered)
        }

        if (matchType == "fallback_match") {
            // Exclude GPU-specific driver and wrapper settings.
            filtered.remove("graphicsDriver")
            filtered.remove("graphicsDriverVersion")
            filtered.remove("graphicsDriverConfig")
            filtered.remove("dxwrapper")
            filtered.remove("dxwrapperConfig")
            return JsonObject(filtered)
        }

        // For no_match or unknown, return empty config
        return JsonObject(emptyMap())
    }

    /**
     * Applies hard GPU-family constraints that override server-provided versions
     * when the matched GPU is from a different family than the user's actual GPU.
     *
     * - Adreno 6xx requires DXVK 1.11.1-sarek (newer DXVK 2.x is incompatible).
     * - Adreno 85x (8 Elite Gen 6) requires the Rutabaga Turnip driver.
     * - Adreno 84x (8 Elite Gen 5) requires the MrPurple T26 driver.
     * - Adreno A12 requires the A12-fix Turnip driver.
     *
     * The override is skipped when the matched GPU is the same family (e.g. an
     * exact A12 match), so a server-provided exact-GPU config is left untouched.
     */
    private fun applyGpuFamilyOverrides(
        context: Context,
        filteredJson: JSONObject,
        matchedGpu: String,
    ): JSONObject {
        if (matchedGpu.isEmpty()) return filteredJson
        val matched = matchedGpu.lowercase(Locale.ENGLISH)

        if (GPUInformation.isAdreno85x(context) && !matched.matches(Regex(".*adreno.*\\b85[0-9]\\b.*"))) {
            val kvs = KeyValueSet(filteredJson.optString("graphicsDriverConfig", ""))
            kvs.put("version", ContainerUtils.WRAPPER_ADRENO_85X)
            filteredJson.put("graphicsDriverConfig", kvs.toString())
            filteredJson.put("graphicsDriverVersion", ContainerUtils.WRAPPER_ADRENO_85X)
        }

        if (GPUInformation.isAdreno8EliteGen5(context) &&
            !GPUInformation.isAdreno85x(context) &&
            !matched.matches(Regex(".*adreno.*\\b84[0-9]\\b.*"))
        ) {
            val kvs = KeyValueSet(filteredJson.optString("graphicsDriverConfig", ""))
            kvs.put("version", ContainerUtils.WRAPPER_ADRENO_8ELITE_GEN5)
            filteredJson.put("graphicsDriverConfig", kvs.toString())
            filteredJson.put("graphicsDriverVersion", ContainerUtils.WRAPPER_ADRENO_8ELITE_GEN5)
        }

        if (GPUInformation.isAdreno8Elite(context) &&
            !GPUInformation.isAdreno8EliteGen5(context) &&
            !matched.matches(Regex(".*adreno.*\\b83[0-9]\\b.*"))
        ) {
            val kvs = KeyValueSet(filteredJson.optString("graphicsDriverConfig", ""))
            kvs.put("version", ContainerUtils.WRAPPER_ADRENO_8ELITE)
            filteredJson.put("graphicsDriverConfig", kvs.toString())
            filteredJson.put("graphicsDriverVersion", ContainerUtils.WRAPPER_ADRENO_8ELITE)
        }

        if (GPUInformation.isAdrenoA12(context) && !matched.matches(Regex(".*adreno.*\\ba12\\b.*"))) {
            val kvs = KeyValueSet(filteredJson.optString("graphicsDriverConfig", ""))
            kvs.put("version", ContainerUtils.WRAPPER_ADRENO_A12)
            filteredJson.put("graphicsDriverConfig", kvs.toString())
            filteredJson.put("graphicsDriverVersion", ContainerUtils.WRAPPER_ADRENO_A12)
        }

        if (BuildConfig.XR_BUILD && MainActivity.isMetaQuest()) {
            val kvs = KeyValueSet(filteredJson.optString("graphicsDriverConfig", ""))
            val isTurnip = filteredJson.optString("graphicsDriverVersion", "").contains("turnip", ignoreCase = true) ||
                kvs.get("version").contains("turnip", ignoreCase = true)
            if (isTurnip) {
                kvs.put("adrenotoolsTurnip", "0")
                filteredJson.put("graphicsDriverConfig", kvs.toString())
            }
        }

        if (BuildConfig.XR_BUILD) {
            filteredJson.put("launchRealSteam", true)
            filteredJson.put("launchBionicSteam", false)
            filteredJson.put("steamType", Container.STEAM_TYPE_HEADLESS)
        }

        return filteredJson
    }

    private fun prepareConfigForApplication(
        context: Context,
        configJson: JsonObject,
        matchType: String,
        storeMatch: Boolean = true,
        matchedGpu: String = "",
        preserveConfigValues: Boolean = false,
    ): JSONObject {
        val effectiveMatchType = if (preserveConfigValues) "exact_gpu_match" else matchType
        val filteredConfig = filterConfigByMatchType(configJson, effectiveMatchType, storeMatch)
        val filteredJson = JSONObject(filteredConfig.toString())
        if (filteredJson.has("wineVersion") && !filteredJson.isNull("wineVersion")) {
            filteredJson.put("wineVersion", Container.correctedWineVersion(filteredJson.getString("wineVersion")))
        }
        return if (preserveConfigValues) {
            filteredJson
        } else {
            applyGpuFamilyOverrides(context, filteredJson, matchedGpu)
        }
    }

    /**
     * Validates component versions in the filtered JSON.
     * Returns list of human-readable descriptions of missing/unavailable components.
     */
    private fun validateComponentVersions(
        context: Context,
        filteredJson: JSONObject,
        installed: ManifestComponentHelper.InstalledContentListsAndDrivers,
        manifest: ManifestData,
    ): List<String> {
        val missing = mutableListOf<String>()
        // Get resource arrays (same as ContainerConfigDialog)
        val dxvkVersions = context.resources.getStringArray(R.array.dxvk_version_entries).toList()
        val vkd3dVersions = context.resources.getStringArray(R.array.vkd3d_version_entries).toList()
        val box64Versions = context.resources.getStringArray(R.array.box64_version_entries).toList()
        val box64BionicVersions = context.resources.getStringArray(R.array.box64_bionic_version_entries).toList()
        val wowBox64Versions = context.resources.getStringArray(R.array.wowbox64_version_entries).toList()
        val fexcoreVersions = context.resources.getStringArray(R.array.fexcore_version_entries).toList()
        val bionicWineEntries = context.resources.getStringArray(R.array.bionic_wine_entries).toList()
        val glibcWineEntries = context.resources.getStringArray(R.array.glibc_wine_entries).toList()

        // Get values from JSON (only if present)
        val dxwrapper = filteredJson.optString("dxwrapper", "")
        val dxwrapperConfig = filteredJson.optString("dxwrapperConfig", "")
        val containerVariant = filteredJson.optString("containerVariant", "")
        val box64Version = filteredJson.optString("box64Version", "")
        val wineVersion = filteredJson.optString("wineVersion", "")
        val emulator = filteredJson.optString("emulator", "")
        val fexcoreVersion = filteredJson.optString("fexcoreVersion", "")
        val graphicsDriver = filteredJson.optString("graphicsDriver", "")
        val graphicsDriverConfig = filteredJson.optString("graphicsDriverConfig", "")
        val box64Preset = filteredJson.optString("box64Preset", "")
        val manifestDxvk = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.DXVK].orEmpty(),
            containerVariant,
        )
        val manifestVkd3d = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.VKD3D].orEmpty(),
            containerVariant,
        )
        val manifestBox64 = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.BOX64].orEmpty(),
            containerVariant,
        )
        val manifestWowBox64 = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.WOWBOX64].orEmpty(),
            containerVariant,
        )
        val manifestFexcore = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.FEXCORE].orEmpty(),
            containerVariant,
        )
        val manifestDrivers = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.DRIVER].orEmpty(),
            containerVariant,
        )
        val manifestWine = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.WINE].orEmpty(),
            containerVariant,
        )
        val manifestProton = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.PROTON].orEmpty(),
            containerVariant,
        )

        // Build available versions upfront (base + installed + manifest)
        val installedContent = installed.installed
        val availableDxvk = ManifestComponentHelper.buildAvailableVersions(
            dxvkVersions,
            installedContent.dxvk,
            manifestDxvk,
        )
        val availableVkd3d = ManifestComponentHelper.buildAvailableVersions(
            vkd3dVersions,
            installedContent.vkd3d,
            manifestVkd3d,
        )
        val availableBox64Bionic = ManifestComponentHelper.buildAvailableVersions(
            box64BionicVersions,
            installedContent.box64,
            manifestBox64,
        )
        val availableBox64Glibc = ManifestComponentHelper.buildAvailableVersions(
            box64Versions,
            installedContent.box64,
            manifestBox64,
        )
        val availableWowBox64 = ManifestComponentHelper.buildAvailableVersions(
            wowBox64Versions,
            installedContent.wowBox64,
            manifestWowBox64,
        )
        val availableFexcore = ManifestComponentHelper.buildAvailableVersions(
            fexcoreVersions,
            installedContent.fexcore,
            manifestFexcore,
        )
        val availableWineBionic = ManifestComponentHelper.buildAvailableVersions(
            bionicWineEntries,
            installedContent.wine + installedContent.proton,
            manifestWine + manifestProton,
        )
        val availableWineGlibc = ManifestComponentHelper.buildAvailableVersions(
            glibcWineEntries,
            installedContent.wine + installedContent.proton,
            manifestWine + manifestProton,
        )
        val availableDrivers = ManifestComponentHelper.buildAvailableVersions(
            ManifestComponentHelper.bundledGraphicsDriverBase(
                context.resources.getStringArray(R.array.wrapper_graphics_driver_version_entries).toList(),
            ),
            installed.installedDrivers,
            manifestDrivers,
        )

        // Validate DXVK version
        if (DxWrapperSelection.isCombined(dxwrapper) && dxwrapperConfig.isNotEmpty()) {
            val kvs = KeyValueSet(dxwrapperConfig)
            val version = kvs.get("version")
            val replacedAtLaunch = dxwrapper == DxWrapperSelection.VKD3D && !DxWrapperSelection.dxvkCarriesVkd3d(version)
            if (version.isNotEmpty() && !replacedAtLaunch && !ManifestComponentHelper.versionExists(version, availableDxvk)) {
                Timber.tag("BestConfigService").w("DXVK version $version not found")
                missing.add("DXVK $version")
            }
        }

        // Validate VKD3D version
        if (DxWrapperSelection.isCombined(dxwrapper) && dxwrapperConfig.isNotEmpty() &&
            (dxwrapper == DxWrapperSelection.VKD3D || DxWrapperSelection.dxvkCarriesVkd3d(KeyValueSet(dxwrapperConfig).get("version")))
        ) {
            val kvs = KeyValueSet(dxwrapperConfig)
            val version = kvs.get("vkd3dVersion")
            if (version.isNotEmpty() && !ManifestComponentHelper.versionExists(version, availableVkd3d)) {
                Timber.tag("BestConfigService").w("VKD3D version $version not found")
                missing.add("VKD3D $version")
            }
        }

        // Validate Box64 version (check separately based on container variant)
        if (usesNativeBox64(wineVersion) && box64Version.isNotEmpty() && containerVariant.isNotEmpty()) {
            val box64VersionsToCheck = when {
                containerVariant.equals(Container.BIONIC, ignoreCase = true) -> availableBox64Bionic
                containerVariant.equals(Container.GLIBC, ignoreCase = true) -> availableBox64Glibc
                else -> {
                    Timber.tag("BestConfigService").w("Unknown container variant '$containerVariant', defaulting to glibc Box64 versions")
                    availableBox64Glibc
                }
            }
            if (!ManifestComponentHelper.versionExists(box64Version, box64VersionsToCheck)) {
                Timber.tag("BestConfigService").w("Box64 version $box64Version not found in $containerVariant variant")
                missing.add("Box64 $box64Version")
            }
        }

        // Validate WoWBox64 version (if wineVersion contains arm64ec)
        if (usesWowBox64(wineVersion, emulator)) {
            if (box64Version.isNotEmpty() && !ManifestComponentHelper.versionExists(box64Version, availableWowBox64)) {
                Timber.tag("BestConfigService").w("WoWBox64 version $box64Version not found")
                missing.add("WoWBox64 $box64Version")
            }
        }

        // Validate FEXCore version
        if (fexcoreVersion.isNotEmpty() && !ManifestComponentHelper.versionExists(fexcoreVersion, availableFexcore)) {
            Timber.tag("BestConfigService").w("FEXCore version $fexcoreVersion not found")
            missing.add("FEXCore $fexcoreVersion")
        }

        // Validate Wine/Proton version (check separately based on container variant)
        if (wineVersion.isNotEmpty() && containerVariant.isNotEmpty()) {
            val wineVersionsToCheck = when {
                containerVariant.equals(Container.BIONIC, ignoreCase = true) -> availableWineBionic
                containerVariant.equals(Container.GLIBC, ignoreCase = true) -> availableWineGlibc
                else -> {
                    Timber.tag("BestConfigService").w("Unknown container variant '$containerVariant', checking against all wine versions")
                    (availableWineBionic + availableWineGlibc).distinct()
                }
            }
            if (!ManifestComponentHelper.versionExists(wineVersion, wineVersionsToCheck)) {
                Timber.tag("BestConfigService").w("Wine version $wineVersion not found in $containerVariant variant")
                missing.add("Wine $wineVersion")
            }
        }

        // Validate graphics driver version (from graphicsDriverConfig). When the value references a
        // manifest entry by its `name`, rewrite it to the canonical `id` (== meta.json name ==
        // installed folder) so the runtime resolver finds it.
        if (containerVariant.equals(Container.BIONIC, ignoreCase = true) && graphicsDriverConfig.isNotEmpty()) {
            val sep = if (graphicsDriverConfig.contains(";")) ";" else ","
            val parts = graphicsDriverConfig.split(sep).toMutableList()
            val versionIdx = parts.indexOfFirst { it.substringBefore("=", "") == "version" }
            val driverVersion = if (versionIdx >= 0) parts[versionIdx].substringAfter("=", "") else ""
            if (driverVersion.isNotEmpty()) {
                val entry = ManifestComponentHelper.findManifestEntryForVersion(driverVersion, manifestDrivers)
                if (entry == null && !ManifestComponentHelper.versionExists(driverVersion, availableDrivers)) {
                    Timber.tag("BestConfigService")
                        .w("Graphics driver version $driverVersion not found for $containerVariant variant")
                    missing.add("Graphics driver $driverVersion")
                } else if (entry != null && entry.id != driverVersion) {
                    parts[versionIdx] = "version=${entry.id}"
                    filteredJson.put("graphicsDriverConfig", parts.joinToString(sep))
                }
            }
        }

        // Validate Box64 preset
        if (box64Preset.isNotEmpty()) {
            val preset = Box86_64PresetManager.getPreset("box64", context, box64Preset)
            if (preset == null) {
                Timber.tag("BestConfigService").w("Box64 preset $box64Preset not found")
                missing.add("Box64 preset $box64Preset")
            }
        }

        // Validate FEXCore preset
        val fexcorePreset = filteredJson.optString("fexcorePreset", "")
        if (fexcorePreset.isNotEmpty()) {
            val preset = FEXCorePresetManager.getPreset(context, fexcorePreset)
            if (preset == null) {
                Timber.tag("BestConfigService").w("FEXCore preset $fexcorePreset not found")
                missing.add("FEXCore preset $fexcorePreset")
            }
        }

        return missing
    }

    /** The manifest, fetched again when a build [filteredJson] names is neither installed nor listed in the kept copy. */
    private suspend fun manifestListing(
        context: Context,
        filteredJson: JSONObject,
        installed: ManifestComponentHelper.InstalledContentListsAndDrivers,
    ): ManifestData = ManifestRepository.loadManifestListing(context) { manifest ->
        validateComponentVersions(context, JSONObject(filteredJson.toString()), installed, manifest).all { " preset " in it }
    }

    suspend fun resolveMissingManifestInstallRequests(
        context: Context,
        configJson: JsonObject,
        matchType: String,
        matchedGpu: String = "",
        preserveConfigValues: Boolean = false,
    ): List<ManifestInstallRequest> {
        val updatedConfigJson = Json.parseToJsonElement(configJson.toString()).jsonObject
        val filteredJson = prepareConfigForApplication(
            context = context,
            configJson = updatedConfigJson,
            matchType = matchType,
            matchedGpu = matchedGpu,
            preserveConfigValues = preserveConfigValues,
        )
        val installed = ManifestComponentHelper.loadInstalledContentLists(context)
        val manifest = manifestListing(context, filteredJson, installed)
        val installedContent = installed.installed

        val containerVariant = filteredJson.optString("containerVariant", "")
        val dxwrapper = filteredJson.optString("dxwrapper", "")
        val dxwrapperConfig = filteredJson.optString("dxwrapperConfig", "")
        val box64Version = filteredJson.optString("box64Version", "")
        val wineVersion = filteredJson.optString("wineVersion", "")
        val emulator = filteredJson.optString("emulator", "")
        val fexcoreVersion = filteredJson.optString("fexcoreVersion", "")
        val graphicsDriverConfig = filteredJson.optString("graphicsDriverConfig", "")

        val manifestDxvk = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.DXVK].orEmpty(),
            containerVariant,
        )
        val manifestVkd3d = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.VKD3D].orEmpty(),
            containerVariant,
        )
        val manifestBox64 = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.BOX64].orEmpty(),
            containerVariant,
        )
        val manifestWowBox64 = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.WOWBOX64].orEmpty(),
            containerVariant,
        )
        val manifestFexcore = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.FEXCORE].orEmpty(),
            containerVariant,
        )
        val manifestDrivers = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.DRIVER].orEmpty(),
            containerVariant,
        )
        val manifestWine = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.WINE].orEmpty(),
            containerVariant,
        )
        val manifestProton = ManifestComponentHelper.filterManifestByVariant(
            manifest.items[ManifestContentTypes.PROTON].orEmpty(),
            containerVariant,
        )

        // Build locally available versions upfront (base + installed, NO manifest)
        val baseDxvk = context.resources.getStringArray(R.array.dxvk_version_entries).toList()
        val baseVkd3d = context.resources.getStringArray(R.array.vkd3d_version_entries).toList()
        val baseBox64Bionic = context.resources.getStringArray(R.array.box64_bionic_version_entries).toList()
        val baseBox64Glibc = context.resources.getStringArray(R.array.box64_version_entries).toList()
        val baseWowBox64 = context.resources.getStringArray(R.array.wowbox64_version_entries).toList()
        val baseFexcore = context.resources.getStringArray(R.array.fexcore_version_entries).toList()
        val baseWineBionic = context.resources.getStringArray(R.array.bionic_wine_entries).toList()
        val baseWineGlibc = context.resources.getStringArray(R.array.glibc_wine_entries).toList()
        val baseDrivers = ManifestComponentHelper.bundledGraphicsDriverBase(
            context.resources.getStringArray(R.array.wrapper_graphics_driver_version_entries).toList(),
        )

        val locallyAvailableDxvk = ManifestComponentHelper.buildAvailableVersions(
            base = baseDxvk,
            installed = installedContent.dxvk,
            manifest = emptyList(),
        )
        val locallyAvailableVkd3d = ManifestComponentHelper.buildAvailableVersions(
            base = baseVkd3d,
            installed = installedContent.vkd3d,
            manifest = emptyList(),
        )
        val locallyAvailableBox64Bionic = ManifestComponentHelper.buildAvailableVersions(
            base = baseBox64Bionic,
            installed = installedContent.box64,
            manifest = emptyList(),
        )
        val locallyAvailableBox64Glibc = ManifestComponentHelper.buildAvailableVersions(
            base = baseBox64Glibc,
            installed = installedContent.box64,
            manifest = emptyList(),
        )
        val locallyAvailableWowBox64 = ManifestComponentHelper.buildAvailableVersions(
            base = baseWowBox64,
            installed = installedContent.wowBox64,
            manifest = emptyList(),
        )
        val locallyAvailableFexcore = ManifestComponentHelper.buildAvailableVersions(
            base = baseFexcore,
            installed = installedContent.fexcore,
            manifest = emptyList(),
        )
        val locallyAvailableWineBionic = ManifestComponentHelper.buildAvailableVersions(
            base = baseWineBionic,
            installed = installedContent.wine + installedContent.proton,
            manifest = emptyList(),
        )
        val locallyAvailableWineGlibc = ManifestComponentHelper.buildAvailableVersions(
            base = baseWineGlibc,
            installed = installedContent.wine + installedContent.proton,
            manifest = emptyList(),
        )
        val locallyAvailableDrivers = ManifestComponentHelper.buildAvailableVersions(
            base = baseDrivers,
            installed = installed.installedDrivers,
            manifest = emptyList(),
        )

        val requests = LinkedHashMap<String, ManifestInstallRequest>()
        fun addRequest(entry: ManifestEntry, contentType: ContentProfile.ContentType? = null, isDriver: Boolean = false) {
            val key = entry.id.lowercase(Locale.ENGLISH)
            if (!requests.containsKey(key)) {
                requests[key] = ManifestInstallRequest(entry = entry, contentType = contentType, isDriver = isDriver)
            }
        }

        // A dxwrapper version that is not locally available is enqueued for download when the manifest has it,
        // as the build the container's Proton uses
        fun addDxWrapperRequest(version: String, manifest: List<ManifestEntry>, available: List<String>, type: ContentProfile.ContentType) {
            if (version.isEmpty()) return
            val needed = ManifestComponentHelper.versionForProton(version, wineVersion, manifest)
            if (ManifestComponentHelper.versionExists(needed, available)) return
            val entry = ManifestComponentHelper.findManifestEntryForVersion(version, manifest) ?: return
            addRequest(ManifestComponentHelper.packageForProton(entry, wineVersion), type)
        }

        val layers = if (dxwrapperConfig.isEmpty()) null else DxWrapperSelection.layers(
            dxwrapper,
            KeyValueSet(dxwrapperConfig),
            filteredJson.optString("graphicsDriver", ""),
            { GPUHelper.vkGetApiVersionSafe() < GPUHelper.vkMakeVersion(1, 3, 0) },
            ManifestComponentHelper.defaultVkd3dVersion(containerVariant),
            ManifestComponentHelper.defaultDxvkVersion(containerVariant),
        )
        if (layers != null) {
            addDxWrapperRequest(layers.dxvk, manifestDxvk, locallyAvailableDxvk, ContentProfile.ContentType.CONTENT_TYPE_DXVK)
            layers.vkd3d?.let {
                addDxWrapperRequest(it, manifestVkd3d, locallyAvailableVkd3d, ContentProfile.ContentType.CONTENT_TYPE_VKD3D)
            }
        }

        if (usesNativeBox64(wineVersion) && box64Version.isNotEmpty() && containerVariant.isNotEmpty()) {
            val locallyAvailableBox64 = when {
                containerVariant.equals(Container.BIONIC, ignoreCase = true) -> locallyAvailableBox64Bionic
                containerVariant.equals(Container.GLIBC, ignoreCase = true) -> locallyAvailableBox64Glibc
                else -> locallyAvailableBox64Glibc
            }
            if (!ManifestComponentHelper.versionExists(box64Version, locallyAvailableBox64)) {
                val entry = ManifestComponentHelper.findManifestEntryForVersion(box64Version, manifestBox64)
                if (entry != null) {
                    addRequest(entry, ContentProfile.ContentType.CONTENT_TYPE_BOX64)
                }
            }
        }

        if (usesWowBox64(wineVersion, emulator)) {
            if (box64Version.isNotEmpty() && !ManifestComponentHelper.versionExists(box64Version, locallyAvailableWowBox64)) {
                val entry = ManifestComponentHelper.findManifestEntryForVersion(box64Version, manifestWowBox64)
                if (entry != null) {
                    addRequest(entry, ContentProfile.ContentType.CONTENT_TYPE_WOWBOX64)
                }
            }
        }

        if (fexcoreVersion.isNotEmpty()) {
            if (!ManifestComponentHelper.versionExists(fexcoreVersion, locallyAvailableFexcore)) {
                val entry = ManifestComponentHelper.findManifestEntryForVersion(fexcoreVersion, manifestFexcore)
                if (entry != null) {
                    addRequest(entry, ContentProfile.ContentType.CONTENT_TYPE_FEXCORE)
                }
            }
        }

        if (wineVersion.isNotEmpty() && containerVariant.isNotEmpty()) {
            val locallyAvailableWine = when {
                containerVariant.equals(Container.BIONIC, ignoreCase = true) -> locallyAvailableWineBionic
                containerVariant.equals(Container.GLIBC, ignoreCase = true) -> locallyAvailableWineGlibc
                else -> (locallyAvailableWineBionic + locallyAvailableWineGlibc).distinct()
            }
            if (!ManifestComponentHelper.versionExists(wineVersion, locallyAvailableWine)) {
                val wineEntry = ManifestComponentHelper.findManifestEntryForVersion(wineVersion, manifestWine)
                val protonEntry = if (wineEntry == null) {
                    ManifestComponentHelper.findManifestEntryForVersion(wineVersion, manifestProton)
                } else null
                when {
                    wineEntry != null -> addRequest(wineEntry, ContentProfile.ContentType.CONTENT_TYPE_WINE)
                    protonEntry != null -> addRequest(protonEntry, ContentProfile.ContentType.CONTENT_TYPE_PROTON)
                }
            }
        }

        if (containerVariant.equals(Container.BIONIC, ignoreCase = true) && graphicsDriverConfig.isNotEmpty()) {
            val sep = if (graphicsDriverConfig.contains(";")) ";" else ","
            val driverVersion = graphicsDriverConfig.split(sep)
                .firstOrNull { it.substringBefore("=", "") == "version" }
                ?.substringAfter("=", "")
                .orEmpty()
            if (driverVersion.isNotEmpty()) {
                val entry = ManifestComponentHelper.findManifestEntryForVersion(driverVersion, manifestDrivers)
                if (entry != null &&
                    !ManifestComponentHelper.versionExists(driverVersion, locallyAvailableDrivers) &&
                    !ManifestComponentHelper.versionExists(entry.id, locallyAvailableDrivers)
                ) {
                    addRequest(entry, isDriver = true)
                }
            }
        }

        return requests.values.toList()
    }

    /**
     * Replace missing component versions in filteredJson with defaults so config can still be applied.
     */
    private fun replaceWithDefaults(filteredJson: JSONObject, missing: List<String>) {
        for (entry in missing) {
            when {
                entry.startsWith("DXVK ") -> {
                    val kvs = KeyValueSet(filteredJson.optString("dxwrapperConfig", ""))
                    kvs.put("version", DefaultVersion.DXVK)
                    filteredJson.put("dxwrapperConfig", kvs.toString())
                }
                entry.startsWith("VKD3D ") -> {
                    val kvs = KeyValueSet(filteredJson.optString("dxwrapperConfig", ""))
                    kvs.put("vkd3dVersion", DefaultVersion.VKD3D)
                    filteredJson.put("dxwrapperConfig", kvs.toString())
                }
                entry.startsWith("Box64 preset ") -> {
                    filteredJson.put("box64Preset", PrefManager.box64Preset)
                }
                entry.startsWith("FEXCore preset ") -> {
                    filteredJson.put("fexcorePreset", PrefManager.fexcorePreset)
                }
                entry.startsWith("Box64 ") || entry.startsWith("WoWBox64 ") -> {
                    filteredJson.put("box64Version", DefaultVersion.BOX64)
                }
                entry.startsWith("FEXCore ") -> {
                    filteredJson.put("fexcoreVersion", DefaultVersion.FEXCORE)
                }
                entry.startsWith("Wine ") -> {
                    filteredJson.put("wineVersion", DefaultVersion.WINE_VERSION)
                }
                entry.startsWith("Graphics driver ") -> {
                    filteredJson.put("graphicsDriverConfig", PrefManager.graphicsDriverConfig)
                    filteredJson.put("graphicsDriverVersion", PrefManager.graphicsDriverVersion)
                }
            }
        }
    }

    /**
     * Parses bestConfig JSON into a map of fields to update.
     * First parses values (using PrefManager defaults for validation), then validates component versions.
     * Returns map with only fields present in config (no defaults), or empty map if validation fails.
     * When forceApply is true, missing components are replaced with defaults instead of rejecting.
     * When preserveConfigValues is true, match filtering and device-specific substitutions are skipped.
     * Unless keepRedistOff is true (the user's own exported config), wincomponents drop the redist
     * components the config turns off so launch-time detection decides them.
     */
    suspend fun parseConfigToContainerData(
        context: Context,
        configJson: JsonObject,
        matchType: String,
        applyKnownConfig: Boolean,
        storeMatch: Boolean = true,
        forceApply: Boolean = false,
        matchedGpu: String = "",
        preserveConfigValues: Boolean = false,
        keepRedistOff: Boolean = false,
    ): Map<String, Any?>? = parseConfigResult(
        context = context,
        configJson = configJson,
        matchType = matchType,
        applyKnownConfig = applyKnownConfig,
        storeMatch = storeMatch,
        forceApply = forceApply,
        matchedGpu = matchedGpu,
        preserveConfigValues = preserveConfigValues,
        keepRedistOff = keepRedistOff,
    ).config

    /**
     * [parseConfigToContainerData] plus the components the config needs that aren't available.
     * Env vars lose backend frame-rate caps and, unless preserveConfigValues, the Samsung-only UBWC flag hint on other devices.
     */
    suspend fun parseConfigResult(
        context: Context,
        configJson: JsonObject,
        matchType: String,
        applyKnownConfig: Boolean,
        storeMatch: Boolean = true,
        forceApply: Boolean = false,
        matchedGpu: String = "",
        preserveConfigValues: Boolean = false,
        keepRedistOff: Boolean = false,
    ): ParsedConfigResult {
        try {
            val originalJson = JSONObject(configJson.toString())

            if (!applyKnownConfig){
                val resultMap = mutableMapOf<String, Any?>()
                if (originalJson.has("executablePath") && !originalJson.isNull("executablePath")) {
                    resultMap["executablePath"] = originalJson.optString("executablePath", "")
                }
                if (originalJson.has("useLegacyDRM") && !originalJson.isNull("useLegacyDRM")) {
                    resultMap["useLegacyDRM"] = originalJson.optBoolean("useLegacyDRM", PrefManager.useLegacyDRM)
                }
                return ParsedConfigResult(resultMap)
            }

            else {
                if (!originalJson.has("containerVariant") || originalJson.isNull("containerVariant")) {
                    Timber.tag("BestConfigService").w("containerVariant is missing or null in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }

                val containerVariant = originalJson.optString("containerVariant", "")
                // html5 containers may legitimately lack wineVersion / dxwrapper, so skip the wine gates.
                val isHtml5 = containerVariant.equals(Container.CONTAINER_VARIANT_HTML5, ignoreCase = true)

                // glibc is not supported on the modern flavor — reject the entire config so neither
                // server best-config responses nor JSON imports can switch a container to glibc.
                if (BuildConfig.MODERN_ANDROID && containerVariant.equals(Container.GLIBC, ignoreCase = true)) {
                    Timber.tag("BestConfigService").w("Rejecting glibc containerVariant on modern flavor")
                    return ParsedConfigResult(emptyMap())
                }

                if (!isHtml5 && (!originalJson.has("wineVersion") || originalJson.isNull("wineVersion"))) {
                    if (containerVariant.equals(Container.GLIBC, ignoreCase = true)) {
                        originalJson.put("wineVersion", "wine-9.2-x86_64")
                    }
                    else {
                        Timber.tag("BestConfigService").w("wineVersion is missing or null in original config, returning empty map")
                        return ParsedConfigResult(emptyMap())
                    }
                }
                if (!isHtml5 && (!originalJson.has("dxwrapper") || originalJson.isNull("dxwrapper"))) {
                    Timber.tag("BestConfigService").w("dxwrapper is missing or null in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }
                if (!isHtml5 && (!originalJson.has("dxwrapperConfig") || originalJson.isNull("dxwrapperConfig"))) {
                    Timber.tag("BestConfigService").w("dxwrapperConfig is missing or null in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }

                // Also check they're not empty strings
                val wineVersion = originalJson.optString("wineVersion", "")
                val dxwrapper = originalJson.optString("dxwrapper", "")
                val dxwrapperConfig = originalJson.optString("dxwrapperConfig", "")

                if (containerVariant.isEmpty()) {
                    Timber.tag("BestConfigService").w("containerVariant is empty in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }
                if (!isHtml5 && wineVersion.isEmpty()) {
                    Timber.tag("BestConfigService").w("wineVersion is empty in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }
                if (!isHtml5 && dxwrapper.isEmpty()) {
                    Timber.tag("BestConfigService").w("dxwrapper is empty in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }
                if (!isHtml5 && dxwrapperConfig.isEmpty()) {
                    Timber.tag("BestConfigService").w("dxwrapperConfig is empty in original config, returning empty map")
                    return ParsedConfigResult(emptyMap())
                }

                // Step 1: Prepare the config using either device-adapted or value-preserving behavior
                val updatedConfigJson = Json.parseToJsonElement(originalJson.toString()).jsonObject
                val filteredJson = prepareConfigForApplication(
                    context = context,
                    configJson = updatedConfigJson,
                    matchType = matchType,
                    storeMatch = storeMatch,
                    matchedGpu = matchedGpu,
                    preserveConfigValues = preserveConfigValues,
                )

                // Step 2: check for unavailable component versions
                val installed = ManifestComponentHelper.loadInstalledContentLists(context)
                val manifest = manifestListing(context, filteredJson, installed)
                val missingComponents = validateComponentVersions(context, filteredJson, installed, manifest)
                if (missingComponents.isNotEmpty()) {
                    if (!forceApply) {
                        Timber.tag("BestConfigService").w("Config rejected: missing components: ${missingComponents.joinToString(", ")}")
                        return ParsedConfigResult(emptyMap(), missingComponents)
                    }
                    Timber.tag("BestConfigService").w("Force-applying config, replacing missing components with defaults: ${missingComponents.joinToString(", ")}")
                    replaceWithDefaults(filteredJson, missingComponents)
                }

                // Step 3: Build map with only fields present in filteredJson (not defaults)
                val resultMap = mutableMapOf<String, Any?>()
                if (filteredJson.has("executablePath") && !filteredJson.isNull("executablePath")) {
                    resultMap["executablePath"] = filteredJson.optString("executablePath", "")
                }
                if (filteredJson.has("graphicsDriver") && !filteredJson.isNull("graphicsDriver")) {
                    resultMap["graphicsDriver"] = filteredJson.optString("graphicsDriver", "")
                }
                if (filteredJson.has("graphicsDriverVersion") && !filteredJson.isNull("graphicsDriverVersion")) {
                    resultMap["graphicsDriverVersion"] = filteredJson.optString("graphicsDriverVersion", "")
                }
                if (filteredJson.has("graphicsDriverConfig") && !filteredJson.isNull("graphicsDriverConfig")) {
                    resultMap["graphicsDriverConfig"] = filteredJson.optString("graphicsDriverConfig", "")
                }
                if (filteredJson.has("dxwrapper") && !filteredJson.isNull("dxwrapper")) {
                    resultMap["dxwrapper"] = filteredJson.optString("dxwrapper", "")
                }
                if (filteredJson.has("dxwrapperConfig") && !filteredJson.isNull("dxwrapperConfig")) {
                    resultMap["dxwrapperConfig"] = filteredJson.optString("dxwrapperConfig", "")
                }
                if (filteredJson.has("execArgs") && !filteredJson.isNull("execArgs")) {
                    resultMap["execArgs"] = filteredJson.optString("execArgs", "")
                }
                if (filteredJson.has("startupSelection") && !filteredJson.isNull("startupSelection")) {
                    val startupSelection = filteredJson.optInt("startupSelection", PrefManager.startupSelection)
                    resultMap["startupSelection"] = if (preserveConfigValues) {
                        startupSelection
                    } else {
                        startupSelection.toByte()
                    }
                }
                if (filteredJson.has("box64Version") && !filteredJson.isNull("box64Version")) {
                    resultMap["box64Version"] = filteredJson.optString("box64Version", "")
                }
                if (filteredJson.has("box64Preset") && !filteredJson.isNull("box64Preset")) {
                    resultMap["box64Preset"] = filteredJson.optString("box64Preset", "")
                }
                if (filteredJson.has("containerVariant") && !filteredJson.isNull("containerVariant")) {
                    resultMap["containerVariant"] = filteredJson.optString("containerVariant", "")
                }
                if (filteredJson.has("wineVersion") && !filteredJson.isNull("wineVersion")) {
                    resultMap["wineVersion"] = filteredJson.optString("wineVersion", "")
                }
                if (filteredJson.has("emulator") && !filteredJson.isNull("emulator")) {
                    resultMap["emulator"] = filteredJson.optString("emulator", "")
                }
                if (filteredJson.has("fexcoreVersion") && !filteredJson.isNull("fexcoreVersion")) {
                    resultMap["fexcoreVersion"] = filteredJson.optString("fexcoreVersion", "")
                }
                if (filteredJson.has("fexcoreTSOMode") && !filteredJson.isNull("fexcoreTSOMode")) {
                    resultMap["fexcoreTSOMode"] = filteredJson.optString("fexcoreTSOMode", "")
                }
                if (filteredJson.has("fexcoreX87Mode") && !filteredJson.isNull("fexcoreX87Mode")) {
                    resultMap["fexcoreX87Mode"] = filteredJson.optString("fexcoreX87Mode", "")
                }
                if (filteredJson.has("fexcoreMultiBlock") && !filteredJson.isNull("fexcoreMultiBlock")) {
                    resultMap["fexcoreMultiBlock"] = filteredJson.optString("fexcoreMultiBlock", "")
                }
                if (filteredJson.has("fexcorePreset") && !filteredJson.isNull("fexcorePreset")) {
                    resultMap["fexcorePreset"] = filteredJson.optString("fexcorePreset", "")
                }
                if (filteredJson.has("useLegacyDRM") && !filteredJson.isNull("useLegacyDRM")) {
                    resultMap["useLegacyDRM"] = filteredJson.optBoolean("useLegacyDRM", PrefManager.useLegacyDRM)
                }
                if (filteredJson.has("launchBionicSteam") && !filteredJson.isNull("launchBionicSteam")) {
                    resultMap["launchBionicSteam"] = filteredJson.optBoolean("launchBionicSteam", false)
                }
                if (filteredJson.has("enableAnticheat") && !filteredJson.isNull("enableAnticheat")) {
                    resultMap["enableAnticheat"] = filteredJson.optBoolean("enableAnticheat", false)
                }
                if (filteredJson.has("launchRealSteam") && !filteredJson.isNull("launchRealSteam")) {
                    resultMap["launchRealSteam"] = filteredJson.optBoolean("launchRealSteam", false)
                }
                if (filteredJson.has("steamOfflineMode") && !filteredJson.isNull("steamOfflineMode")) {
                    resultMap["steamOfflineMode"] = filteredJson.optBoolean("steamOfflineMode", PrefManager.steamOfflineMode)
                }
                if (filteredJson.has("loadMods") && !filteredJson.isNull("loadMods")) {
                    resultMap["loadMods"] = filteredJson.optBoolean("loadMods", PrefManager.loadMods)
                }
                if (filteredJson.has("epicOfflineMode") && !filteredJson.isNull("epicOfflineMode")) {
                    resultMap["epicOfflineMode"] = filteredJson.optBoolean("epicOfflineMode", false)
                }
                if (filteredJson.has("unpackFiles") && !filteredJson.isNull("unpackFiles")) {
                    resultMap["unpackFiles"] = filteredJson.optBoolean("unpackFiles", false)
                }
                if (filteredJson.has("suspendPolicy") && !filteredJson.isNull("suspendPolicy")) {
                    resultMap["suspendPolicy"] = filteredJson.optString("suspendPolicy", "")
                }
                if (filteredJson.has("envVars") && !filteredJson.isNull("envVars")) {
                    var envVars = filteredJson.optString("envVars", PrefManager.envVars)
                    // Strip DXVK/VKD3D frame rate caps from backend config - client-side limiter handles this
                    envVars = envVars.replace(Regex("""\s*DXVK_FRAME_RATE=\d+"""), "")
                    envVars = envVars.replace(Regex("""\s*VKD3D_FRAME_RATE=\d+"""), "")
                    // The UBWC flag hint is a Samsung-only flicker fix (ContainerUtils re-adds it there); configs shared by
                    // GPU carry it to other Adreno 740 devices, where it flashes tile garbage (Octopath Traveler 0, Odin 2).
                    if (!preserveConfigValues && !Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                        val parsed = EnvVars(envVars)
                        if (parsed.get("FD_DEV_FEATURES") == "enable_tp_ubwc_flag_hint=1") {
                            parsed.remove("FD_DEV_FEATURES")
                            envVars = parsed.toString()
                        }
                    }
                    resultMap["envVars"] = envVars.trim()
                }
                if (filteredJson.has("cpuList") && !filteredJson.isNull("cpuList")) {
                    resultMap["cpuList"] = filteredJson.optString("cpuList", PrefManager.cpuList)
                }
                if (filteredJson.has("cpuListWoW64") && !filteredJson.isNull("cpuListWoW64")) {
                    resultMap["cpuListWoW64"] = filteredJson.optString("cpuListWoW64", PrefManager.cpuListWoW64)
                }
                if (filteredJson.has("audioDriver") && !filteredJson.isNull("audioDriver")) {
                    resultMap["audioDriver"] = filteredJson.optString("audioDriver", PrefManager.audioDriver)
                }
                if (filteredJson.has("inputType") && !filteredJson.isNull("inputType")) {
                    resultMap["inputType"] = filteredJson.optInt("inputType", WinHandler.PreferredInputApi.BOTH.ordinal)
                }
                if (filteredJson.has("wincomponents") && !filteredJson.isNull("wincomponents")) {
                    val wincomponents = filteredJson.optString("wincomponents", PrefManager.winComponents)
                        .let { if (keepRedistOff) it else RedistComponents.withoutExternalRedistOff(it) }
                    // Only redist "=0" entries: nothing left to apply, the container keeps its own value
                    if (wincomponents.isNotBlank()) resultMap["wincomponents"] = wincomponents
                }
                if (filteredJson.has("videoMemorySize") && !filteredJson.isNull("videoMemorySize")) {
                    resultMap["videoMemorySize"] = filteredJson.optString("videoMemorySize", PrefManager.videoMemorySize)
                }

                return ParsedConfigResult(resultMap, missingComponents)
            }
        } catch (e: Exception) {
            Timber.tag("BestConfigService").e(e, "Failed to parse config to ContainerData: ${e.message}")
            return ParsedConfigResult(emptyMap())
        }
    }
}
