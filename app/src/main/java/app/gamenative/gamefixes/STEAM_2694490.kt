package app.gamenative.gamefixes

import app.gamenative.data.GameSource
import com.winlator.xenvironment.ImageFs

/**
 * Path of Exile 2 (Steam)
 *
 * The game starts on its Vulkan renderer and crashes. Its DirectX 12 renderer runs.
 */
val STEAM_Fix_2694490: KeyedGameFix = KeyedPrefixIniKeyFix(
    gameSource = GameSource.STEAM,
    gameId = "2694490",
    driveCRelativePath = "users/${ImageFs.USER}/Documents/My Games/Path of Exile 2/poe2_production_Config.ini",
    section = "DISPLAY",
    values = mapOf("renderer_type" to "DirectX12"),
)
