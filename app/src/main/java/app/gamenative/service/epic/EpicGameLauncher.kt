package app.gamenative.service.epic

import android.content.Context
import app.gamenative.data.EpicGame
import app.gamenative.data.EpicGameToken
import app.gamenative.utils.sanitizeForFilename
import com.winlator.container.Container
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Helper functionality for launching Epic Games with correct execution params for online verification
 *
 * Handles:
 * - Getting authentication tokens before launch
 * - Building Epic Games Services command-line parameters
 * - Managing ownership token files for DRM-protected games
 */
object EpicGameLauncher {

    /**
     * Build launch parameters for an Epic game
     *
     * Returns a list of command-line arguments to pass to the game executable
     * for Epic Games Services authentication
     *
    */
    suspend fun buildLaunchParameters(
        context: Context,
        container: Container,
        game: EpicGame,
        offline: Boolean = false,
        languageCode: String = "en-US"
    ): Result<List<String>> {
        return try {
            val params = mutableListOf<String>()

            // Offline (either via the container settings or the device) sends the same parameters without tokens
            val gameToken: EpicGameToken? = if (offline) {
                Timber.tag("EPIC").i("Launching ${game.appName} in offline mode (no authentication)")
                null
            } else {
                Timber.tag("EPIC").d("Launching ${game.appName} online, getting game launch token...")

                val tokenResult = EpicAuthManager.getGameLaunchToken(
                    context = context,
                    namespace = game.namespace,
                    catalogItemId = game.catalogId,
                    requiresOwnershipToken = game.requiresOT
                )

                if (tokenResult.isFailure) {
                    return Result.failure(tokenResult.exceptionOrNull() ?: Exception("Failed to get launch token"))
                }

                val token = tokenResult.getOrNull()

                if (token == null) {
                    Timber.tag("EPIC").w("Game Token is null for ${game.appName}")
                    return Result.failure(Exception("Game token is null for ${game.appName}"))
                }

                Timber.tag("EPIC").i("Game launch token obtained for ${game.appName}")
                token
            }
            val storedCredentials = if (offline) EpicAuthManager.loadCredentials(context) else null

            // Save ownership token to temp file if present
            val ownershipTokenPath = gameToken?.ownershipToken?.let {
                saveOwnershipTokenToFile(container, game.namespace, game.catalogId, it)
            }

            // Authentication parameters
            params.add("-AUTH_LOGIN=unused")
            params.add("-AUTH_PASSWORD=${gameToken?.authCode ?: ""}")
            params.add("-AUTH_TYPE=exchangecode")
            params.add("-epicapp=${game.appName}")
            params.add("-epicenv=Prod")

            // Epic Portal flag
            params.add("-EpicPortal")

            // User information parameters
            val displayName = (gameToken?.displayName ?: storedCredentials?.displayName)?.takeIf { it.isNotBlank() } ?: "EpicUser"
            val accountId = gameToken?.accountId ?: storedCredentials?.accountId ?: "0"

            params.add("-epicusername=$displayName")
            params.add("-epicuserid=$accountId")
            params.add("-epiclocale=$languageCode")
            params.add("-epicsandboxid=${game.namespace}")

            // EOS deployment id (from the manifest API sidecar config).
            // Required by modern EOS-integrated titles – without it they fail with
            // "Failed to connect to the Epic Launcher, ensure it is running..."
            // Null/empty for games that do not ship a sidecar, which is normal.
            val deploymentId = EpicService.getInstance()?.epicManager?.fetchDeploymentId(
                context = context,
                namespace = game.namespace,
                catalogItemId = game.catalogId,
                appName = game.appName,
            )
            if (!deploymentId.isNullOrEmpty()) {
                params.add("-epicdeploymentid=$deploymentId")
                Timber.tag("EPIC").d("Added deployment id for ${game.appName}")
            }

            // Ownership token for DRM-protected games
            if (ownershipTokenPath != null) {
                params.add("-epicovt=$ownershipTokenPath")
                Timber.tag("EPIC").d("Added ownership token path: $ownershipTokenPath")
            }

            val manifestArgs = EpicInstallState.read(game.installPath)?.launchCommand.orEmpty()
            if (manifestArgs.isNotBlank()) {
                params.addAll(tokenizeArgs(manifestArgs))
            }

            val additionalCommandLine = EpicService.getInstance()?.epicManager?.fetchAdditionalCommandLine(
                context = context,
                namespace = game.namespace,
                catalogItemId = game.catalogId,
                appName = game.appName,
            )
            if (!additionalCommandLine.isNullOrBlank()) {
                val extraArgs = tokenizeArgs(additionalCommandLine)
                params.addAll(extraArgs)
                Timber.tag("EPIC").d("Added ${extraArgs.size} additional command-line args for ${game.appName}")
            }

            Timber.tag("EPIC").d("Built ${params.size} launch parameters for ${game.appName}")
            Result.success(params)
        } catch (e: Exception) {
            Timber.e(e, "Failed to build launch parameters")
            Result.failure(e)
        }
    }

    /**
     * Tokenize a Windows-style command-line string, preserving double-quoted
     * segments. Adjacent quoted/unquoted runs collapse into one token (so
     * `-arg="value with spaces"` yields `-arg=value with spaces`). Single quotes
     * are treated as literal characters to match `CommandLineToArgvW` semantics —
     * args like `-name=Don't` must not be split or merged. Unbalanced double
     * quotes consume to end-of-string.
     */
    private fun tokenizeArgs(input: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inDouble = false
        var hasToken = false
        for (c in input) {
            when {
                inDouble -> if (c == '"') inDouble = false else current.append(c)
                c == '"' -> { inDouble = true; hasToken = true }
                c.isWhitespace() -> {
                    if (hasToken) {
                        tokens.add(current.toString())
                        current.setLength(0)
                        hasToken = false
                    }
                }
                else -> { current.append(c); hasToken = true }
            }
        }
        if (hasToken) tokens.add(current.toString())
        return tokens
    }

    /**
     * Save ownership token bytes inside the container's Wine prefix and return the
     * Windows-style path. Must be inside the prefix because Pluvia's dosdevices map
     * doesn't expose the app cache dir on any drive letter.
     */
    private fun saveOwnershipTokenToFile(
        container: Container,
        namespace: String,
        catalogItemId: String,
        ownershipTokenHex: String
    ): String {
        // Validate hex string
        if (ownershipTokenHex.isEmpty()) {
            throw IllegalArgumentException("Ownership token hex string is empty")
        }
        if (ownershipTokenHex.length % 2 != 0) {
            throw IllegalArgumentException("Ownership token hex string has odd length: ${ownershipTokenHex.length}")
        }
        if (!ownershipTokenHex.matches(Regex("^[0-9A-Fa-f]+$"))) {
            throw IllegalArgumentException("Ownership token hex string contains invalid characters")
        }

        // Sanitize namespace and catalogItemId to prevent path traversal
        val fileName = "${namespace.sanitizeForFilename()}${catalogItemId.sanitizeForFilename()}.ovt"

        val tokenDirInPrefix = File(container.rootDir, ".wine/drive_c/users/Public/Documents/EpicTokens")
        if (!tokenDirInPrefix.exists() && !tokenDirInPrefix.mkdirs()) {
            throw IOException("Failed to create OT directory: ${tokenDirInPrefix.absolutePath}")
        }

        val tokenFile = File(tokenDirInPrefix, fileName)

        try {
            // Convert hex string back to bytes
            val tokenBytes = ownershipTokenHex.chunked(2)
                .map { hexByte ->
                    try {
                        hexByte.toInt(16).toByte()
                    } catch (e: NumberFormatException) {
                        throw IllegalArgumentException("Invalid hex byte: $hexByte", e)
                    }
                }
                .toByteArray()

            tokenFile.writeBytes(tokenBytes)
            val winPath = "C:\\users\\Public\\Documents\\EpicTokens\\$fileName"
            Timber.tag("EPIC").d("Ownership token saved to: ${tokenFile.absolutePath} (wine path: $winPath)")
            return winPath
        } catch (e: IllegalArgumentException) {
            Timber.tag("EPIC").e(e, "Failed to parse ownership token hex string")
            throw e
        } catch (e: IOException) {
            Timber.tag("EPIC").e(e, "Failed to write ownership token file: ${tokenFile.absolutePath}")
            throw e
        }
    }

    /**
     * Clean up temporary ownership token files after game exits
     */
    fun cleanupOwnershipTokens(context: Context, container: Container? = null) {
        if (container != null) {
            try {
                val tokenDirInPrefix = File(container.rootDir, ".wine/drive_c/users/Public/Documents/EpicTokens")
                if (tokenDirInPrefix.exists() && tokenDirInPrefix.isDirectory) {
                    tokenDirInPrefix.listFiles()?.forEach { file ->
                        if (file.extension == "ovt") {
                            file.delete()
                            Timber.tag("EPIC").d("Deleted ownership token file: ${file.name}")
                        }
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to cleanup ownership token files")
            }
        }

        try {
            val tempDir = File(context.cacheDir, "epic_tokens")
            if (tempDir.exists() && tempDir.isDirectory) {
                tempDir.listFiles()?.forEach { file ->
                    if (file.extension == "ovt") {
                        file.delete()
                        Timber.tag("EPIC").d("Deleted ownership token file: ${file.name}")
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to cleanup ownership token files")
        }
    }
}
