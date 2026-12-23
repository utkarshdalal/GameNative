package app.gamenative.service.amazon

import android.content.Context
import android.net.Uri
import app.gamenative.PrefManager
import app.gamenative.data.AmazonGame
import app.gamenative.data.DownloadInfo
import app.gamenative.utils.InstallTarget
import app.gamenative.utils.InstallVolumes
import app.gamenative.utils.StorageUtils
import java.io.File
import java.nio.file.Paths
import timber.log.Timber

/** Constants for Amazon Games integration. */
object AmazonConstants {

    // ── Device registration identifiers (from nile) ─────────────────────────
    const val DEVICE_TYPE = "A2UMVHOX7UP4V7"
    const val MARKETPLACE_ID = "ATVPDKIKX0DER"
    const val APP_NAME = "AGSLauncher for Windows"
    const val APP_VERSION = "1.0.0"

    // ── Amazon API endpoints ────────────────────────────────────────────────
    const val AMAZON_API_BASE = "https://api.amazon.com"
    const val AUTH_REGISTER_URL = "$AMAZON_API_BASE/auth/register"
    const val AUTH_TOKEN_URL = "$AMAZON_API_BASE/auth/token"
    const val AUTH_DEREGISTER_URL = "$AMAZON_API_BASE/auth/deregister"

    // ── Amazon Gaming API ───────────────────────────────────────────────────
    const val GAMING_API_BASE = "https://gaming.amazon.com/api"
    const val ENTITLEMENTS_URL = "$GAMING_API_BASE/distribution/entitlements"

    // ── OpenID Connect / OAuth parameters ───────────────────────────────────
    const val OPENID_NS = "http://specs.openid.net/auth/2.0"
    const val OPENID_NS_PAPE = "http://specs.openid.net/extensions/pape/1.0"
    const val OPENID_NS_OA2 = "http://www.amazon.com/ap/ext/oauth/2"
    const val OPENID_ASSOC_HANDLE = "amzn_sonic_games_launcher"
    const val OPENID_CLAIMED_ID = "http://specs.openid.net/auth/2.0/identifier_select"
    const val OPENID_IDENTITY = "http://specs.openid.net/auth/2.0/identifier_select"
    const val OPENID_MODE = "checkid_setup"
    const val OPENID_RETURN_TO = "https://www.amazon.com"

    /** OAuth scope required for device authentication. */
    const val OA2_SCOPE = "device_auth_access"

    const val OA2_RESPONSE_TYPE = "code"

    // ── User-Agent ──────────────────────────────────────────────────────────
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    // ── Amazon Gaming API identifiers ───────────────────────────────────────
    const val GAMING_USER_AGENT = "com.amazon.agslauncher.win/3.0.9202.1"
    const val GAMING_KEY_ID = "d5dc8b8b-86c8-4fc4-ae93-18c0def5314d"

    // ── SDK / Launcher channel ──────────────────────────────────────────────
    const val LAUNCHER_CHANNEL_ID = "87d38116-4cbf-4af0-a371-a5b498975346"

    fun internalAmazonGamesPath(context: Context): String {
        val path = Paths.get(context.dataDir.path, "Amazon").toString()
        File(path).mkdirs()
        return path
    }

    fun externalAmazonGamesPath(): String {
        val path = Paths.get(PrefManager.externalStoragePath, "Amazon", "games").toString()
        File(path).mkdirs()
        return path
    }

    fun defaultAmazonGamesPath(context: Context): String {
        val defaultRoot = InstallVolumes.defaultVolumeMounted(context)
        return if (defaultRoot != null) {
            val path = Paths.get(defaultRoot, "Amazon", "games").toString()
            Timber.i("Amazon using external storage: $path")
            path
        } else {
            val path = internalAmazonGamesPath(context)
            Timber.i("Amazon using internal storage: $path")
            path
        }
    }

    /** Return the install directory for a specific Amazon game title. */
    fun getGameInstallPath(context: Context, gameTitle: String): String {
        return getGameInstallPath(context, InstallTarget.Default, gameTitle)
    }

    /**
     * Return the install directory for a specific Amazon game title.
     * @param target where to install; [InstallTarget.Default] = the configured default volume
     */
    fun getGameInstallPath(context: Context, target: InstallTarget, gameTitle: String): String {
        return Paths.get(resolveAmazonGamesRoot(context, target), gameDirName(gameTitle)).toString()
    }

    /** The directory name a game title installs into (must stay in sync with the downloader). */
    private fun gameDirName(gameTitle: String): String {
        val sanitized = gameTitle.replace(Regex("[^a-zA-Z0-9 \\-_]"), "").trim()
        return sanitized.ifEmpty { "game_${gameTitle.hashCode().toUInt()}" }
    }

    /**
     * Resolve where a download/update of [game] should land.
     *
     * An explicit [target] always wins. Without one, a paused download is located
     * by its progress snapshot first — the snapshot pins the real (possibly
     * secondary-drive) location and beats a stale persisted installPath. Only when
     * there is no partial does the persisted installPath decide (so an update to a
     * completed game lands back on its original volume even if the default volume
     * has since changed), and otherwise the configured default volume decides.
     */
    fun resolveEffectiveInstallPath(context: Context, target: InstallTarget?, game: AmazonGame): String {
        target?.let { return getGameInstallPath(context, it, game.title) }
        // A paused download's real location is pinned by its progress snapshot, which
        // wins over a stale installPath recorded before the game was started or moved
        // onto a secondary drive (5634). A completed install has no snapshot, so this
        // falls through to installPath exactly as before.
        findPartialDownloadPath(context, game.title)?.let { return it }
        game.installPath.takeIf { it.isNotEmpty() }?.let { return it }
        return getGameInstallPath(context, InstallTarget.Default, game.title)
    }

    /**
     * Locate a partial Amazon download of [gameTitle] by its progress snapshot
     * ([DownloadInfo.PERSISTENCE_DIR]/[DownloadInfo.PERSISTENCE_FILE]) under each
     * writable install root. Returns the install dir that holds the partial, or
     * null when no partial exists on any mounted root.
     */
    fun findPartialDownloadPath(context: Context, gameTitle: String): String? {
        val dirName = gameDirName(gameTitle)
        // Internal root is dataDir/Amazon/<dirName>; external roots are {root}/Amazon/games/<dirName>
        // (the internal option has a null volume path, so it can't be derived from the root list).
        val candidates = buildList {
            add(File(Paths.get(context.dataDir.path, "Amazon").toString(), dirName))
            (listOfNotNull(InstallVolumes.defaultVolumeMounted(context)) +
                InstallVolumes.options(context).mapNotNull { it.path }).distinct().forEach { root ->
                add(File(Paths.get(root, "Amazon", "games").toString(), dirName))
            }
        }
        for (installDir in candidates) {
            val marker = File(installDir, "${DownloadInfo.PERSISTENCE_DIR}/${DownloadInfo.PERSISTENCE_FILE}")
            if (marker.isFile) {
                Timber.i("Amazon resume: partial download found at ${installDir.path}")
                return installDir.path
            }
        }
        return null
    }

    /**
     * The Amazon games root ({root}/Amazon/games) for [target] — where NEW Amazon games install.
     *
     * [InstallTarget.External] falls back to the default volume when the volume is not
     * currently mounted, so this never returns a root that doesn't exist on disk.
     */
    fun resolveAmazonGamesRoot(context: Context, target: InstallTarget): String = when (target) {
        InstallTarget.Default -> defaultAmazonGamesPath(context)
        InstallTarget.Internal -> internalAmazonGamesPath(context)
        is InstallTarget.External ->
            if (StorageUtils.isMountedExternalRoot(context, target.root))
                Paths.get(target.root, "Amazon", "games").toString()
            else resolveAmazonGamesRoot(context, InstallTarget.Default)
    }

    /** Build the Amazon OAuth login URL for a PKCE challenge and dynamic clientId. */
    fun buildAuthUrl(clientId: String, codeChallenge: String): String {
        return Uri.Builder()
            .scheme("https")
            .authority("www.amazon.com")
            .path("/ap/signin")
            .appendQueryParameter("openid.ns", OPENID_NS)
            .appendQueryParameter("openid.claimed_id", OPENID_CLAIMED_ID)
            .appendQueryParameter("openid.identity", OPENID_IDENTITY)
            .appendQueryParameter("openid.mode", OPENID_MODE)
            .appendQueryParameter("openid.oa2.scope", OA2_SCOPE)
            .appendQueryParameter("openid.ns.oa2", OPENID_NS_OA2)
            .appendQueryParameter("openid.oa2.response_type", OA2_RESPONSE_TYPE)
            .appendQueryParameter("openid.oa2.code_challenge_method", "S256")
            .appendQueryParameter("openid.oa2.client_id", "device:$clientId")
            .appendQueryParameter("language", "en_US")
            .appendQueryParameter("marketPlaceId", MARKETPLACE_ID)
            .appendQueryParameter("openid.return_to", OPENID_RETURN_TO)
            .appendQueryParameter("openid.pape.max_auth_age", "0")
            .appendQueryParameter("openid.ns.pape", OPENID_NS_PAPE)
            .appendQueryParameter("openid.assoc_handle", OPENID_ASSOC_HANDLE)
            .appendQueryParameter("pageId", OPENID_ASSOC_HANDLE)
            .appendQueryParameter("openid.oa2.code_challenge", codeChallenge)
            .build()
            .toString()
    }
}
