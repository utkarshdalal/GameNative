package app.gamenative.utils

import com.winlator.core.DefaultVersion
import com.winlator.core.KeyValueSet

/**
 * The "DXVK + VKD3D" wrapper: containers that store "dxvk" or "vkd3d" load DXVK for D3D9-11 and, when that DXVK can
 * carry it, vkd3d-proton for D3D12. Other stored values (wined3d, cnc-ddraw, versioned strings) are not this type.
 */
object DxWrapperSelection {
    const val DXVK = "dxvk"
    const val VKD3D = "vkd3d"
    const val COMBINED_ENTRY = "dxvk-vkd3d"
    private const val OLD_VULKAN_DXVK = "1.10.3"
    private val VORTEK_LIKE_DRIVERS = setOf("vortek", "adreno", "sd-8-elite")

    /** [vkd3d] is null when D3D12 stays Wine's builtin. */
    data class Layers(val dxvk: String, val vkd3d: String?)

    fun isCombined(dxWrapper: String?): Boolean = dxWrapper == DXVK || dxWrapper == VKD3D

    /** The wrapper list entry id for a stored value. */
    fun entryOf(dxWrapper: String): String = if (isCombined(dxWrapper)) COMBINED_ENTRY else dxWrapper

    /** The value to store when the list entry [entryId] is picked, keeping a stored "dxvk" or "vkd3d" as it is. */
    fun storedValueOf(entryId: String, current: String?): String = when {
        entryId != COMBINED_ENTRY -> entryId
        isCombined(current) -> current!!
        else -> DXVK
    }

    fun dxvkCarriesVkd3d(dxvkVersion: String): Boolean = ManifestComponentHelper.isAtLeastVersion(dxvkVersion, 2, 1, 0)

    /**
     * The layers a launch loads for [dxWrapper], or null when it is not the combined type. A stored "vkd3d" always
     * loads vkd3d-proton and swaps an older DXVK for one that can carry it, as it did before the two were merged.
     */
    fun layers(
        dxWrapper: String?,
        config: KeyValueSet,
        graphicsDriver: String,
        oldVulkan: () -> Boolean,
        defaultVkd3d: String = DefaultVersion.VKD3D,
        defaultDxvk: String = DefaultVersion.DXVK,
    ): Layers? {
        if (!isCombined(dxWrapper)) return null
        val oldVortek = graphicsDriver in VORTEK_LIKE_DRIVERS && oldVulkan()
        val version = config.get("version")
        val vkd3d = config.get("vkd3dVersion").ifEmpty { defaultVkd3d }
        if (dxWrapper == VKD3D) {
            val dxvk = when {
                oldVortek -> OLD_VULKAN_DXVK
                else -> ManifestComponentHelper.dxvkForVkd3d(version, defaultDxvk)
            }
            return Layers(dxvk, vkd3d)
        }
        return Layers(version, vkd3d.takeIf { !oldVortek && dxvkCarriesVkd3d(version) })
    }
}
