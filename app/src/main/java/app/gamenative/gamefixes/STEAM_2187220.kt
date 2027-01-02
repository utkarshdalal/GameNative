package app.gamenative.gamefixes

import app.gamenative.data.GameSource

/**
 * Apollo Justice: Ace Attorney Trilogy (Steam)
 *
 * The game's CrashHandler.dll installs an exception handler when CrashReport.exe is next to the
 * game. On the first exception with a code of 0x80000000 or higher, also one the game would handle
 * itself, the handler starts CrashReport.exe and waits for it without a time limit, and the game
 * stays without a window. The patch changes the file name the DLL looks for, so the handler is
 * never installed and exceptions take their normal path.
 */
val STEAM_Fix_2187220: KeyedGameFix = KeyedCompositeGameFix(
    gameSource = GameSource.STEAM,
    gameId = "2187220",
    fixes = listOf(
        BinaryPatchFix(
            targetRelativePath = "CrashHandler.dll",
            expectedFileLength = 11_776L,
            patches = listOf(
                BinaryPatch(
                    offset = 0x181cL,
                    original = byteArrayOf(0x65, 0x00, 0x78, 0x00, 0x65, 0x00),
                    replacement = byteArrayOf(0x67, 0x00, 0x6E, 0x00, 0x78, 0x00),
                ),
            ),
        ),
    ),
)
