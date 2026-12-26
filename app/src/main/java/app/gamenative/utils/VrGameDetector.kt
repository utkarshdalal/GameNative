package app.gamenative.utils

import java.io.File
import java.nio.file.Files

/**
 * Recognises PC VR games from their installed files, for stores that carry no VR category.
 *
 * Unreal Engine ships its OpenVR and OpenXR libraries under `Engine/` in flat games too, so those
 * copies prove nothing and are ignored. A VR game built with Unreal is therefore not recognised
 * and has to be switched to VR mode by hand.
 */
object VrGameDetector {
    private val VR_LIBRARIES = setOf("openvr_api.dll", "openxr_loader.dll")
    private const val UNREAL_ENGINE_DIRECTORY = "Engine"
    private const val MAX_DEPTH = 10
    private const val MAX_ENTRIES = 50_000

    fun isVrGame(gameDirectory: File): Boolean {
        if (!gameDirectory.isDirectory) return false
        return gameDirectory.walkTopDown()
            .maxDepth(MAX_DEPTH)
            .onEnter { directory ->
                directory == gameDirectory ||
                    (
                        !directory.name.equals(UNREAL_ENGINE_DIRECTORY, ignoreCase = true) &&
                            !Files.isSymbolicLink(directory.toPath())
                        )
            }
            .take(MAX_ENTRIES)
            .any { it.name.lowercase() in VR_LIBRARIES && it.isFile }
    }
}
