package app.gamenative.gamefixes

import app.gamenative.data.GameSource

/**
 * Assetto Corsa (Steam)
 *
 * The launcher, `AssettoCorsa.exe`, is a WPF app with an embedded Chromium that does not run on Wine
 * Mono, so without it only the default session starts. The game ships Microsoft's .NET Framework
 * 4.7.2 installer and names it in its Steam install script; this opts the container into running it.
 */
val STEAM_Fix_244210: KeyedGameFix = KeyedDotNetFrameworkFix(
    gameSource = GameSource.STEAM,
    gameId = "244210",
)
