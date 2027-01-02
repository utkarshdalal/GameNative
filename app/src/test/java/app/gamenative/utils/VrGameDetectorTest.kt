package app.gamenative.utils

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VrGameDetectorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun gameWith(vararg paths: String): File {
        val root = temporaryFolder.newFolder()
        paths.forEach { path ->
            File(root, path).apply {
                parentFile?.mkdirs()
                writeText("x")
            }
        }
        return root
    }

    @Test
    fun recognisesOpenVrInAUnityPluginFolder() {
        assertTrue(VrGameDetector.isVrGame(gameWith("Game.exe", "Game_Data/Plugins/x86_64/openvr_api.dll")))
    }

    @Test
    fun recognisesOpenXrLoaderWhateverItsCase() {
        assertTrue(VrGameDetector.isVrGame(gameWith("Game.exe", "bin/OpenXR_Loader.DLL")))
    }

    @Test
    fun ignoresTheLibrariesUnrealShipsWithFlatGames() {
        val game = gameWith(
            "Game/Binaries/Win64/Game-Win64-Shipping.exe",
            "Engine/Binaries/ThirdParty/OpenVR/OpenVRv1_5_17/Win64/openvr_api.dll",
            "Engine/Binaries/ThirdParty/OpenXR/win64/openxr_loader.dll",
        )
        assertFalse(VrGameDetector.isVrGame(game))
    }

    @Test
    fun rejectsFlatAndMissingGames() {
        assertFalse(VrGameDetector.isVrGame(gameWith("Game.exe", "Game_Data/globalgamemanagers")))
        assertFalse(VrGameDetector.isVrGame(File(temporaryFolder.root, "missing")))
    }

    @Test
    fun doesNotFollowSymbolicLinksOutOfTheGame() {
        val other = gameWith("openvr_api.dll")
        val game = gameWith("Game.exe")
        Files.createSymbolicLink(File(game, "link").toPath(), other.toPath())
        assertFalse(VrGameDetector.isVrGame(game))
    }
}
