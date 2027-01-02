package app.gamenative.gamefixes

import android.content.Context
import app.gamenative.data.GameSource
import com.winlator.container.Container

private val restoreWidescreenMode = BinaryPatchFix(
    targetRelativePath = "Savegame/device.cfg",
    expectedFileLength = 172L,
    patches = listOf(
        BinaryPatch(
            // Width and height as little-endian 32-bit integers: 1280x1024 -> 1280x720
            offset = 0x78L,
            original = byteArrayOf(0x00, 0x05, 0x00, 0x00, 0x00, 0x04, 0x00, 0x00),
            replacement = byteArrayOf(0x00, 0x05, 0x00, 0x00, 0xD0.toByte(), 0x02, 0x00, 0x00),
        ),
    ),
)

/**
 * FlatOut 2 (Steam)
 *
 * On a 1280x720 desktop the game saves its display mode as 1280x1024 every time it starts, and the
 * next launch then comes up as a pillarboxed 4:3 picture. Saving 1280x720 from the game's launcher
 * does not correct it. Putting the height back before each launch keeps the picture at 16:9.
 */
val STEAM_Fix_2990: KeyedGameFix = object : KeyedGameFix {
    override val gameSource = GameSource.STEAM
    override val gameId = "2990"

    override fun apply(
        context: Context,
        gameId: String,
        installPath: String,
        installPathWindows: String,
        container: Container,
    ): Boolean {
        // Any other desktop size is left to the game.
        if (container.screenSize != "1280x720") return false
        return restoreWidescreenMode.apply(context, gameId, installPath, installPathWindows, container)
    }
}
