package app.gamenative.launch

import app.gamenative.data.SteamApp
import app.gamenative.enums.AppType
import app.gamenative.service.SteamService.Companion.INVALID_APP_ID

/**
 * Steam add-ons that run on another game's files declare that game as `extended.mustownapptopurchase`.
 * Only the declared app itself counts: no chains through the base's own base.
 */
object BaseAppResolver {

    private val ADD_ON_TYPES = setOf(AppType.game, AppType.tool, AppType.application)

    /** The base app [app] runs on, whether or not it is installed; null when [app] declares none. */
    fun declaredBaseAppId(app: SteamApp, getAppInfoOf: (Int) -> SteamApp?): Int? {
        if (app.type !in ADD_ON_TYPES) return null
        val baseId = app.mustOwnAppToPurchase
        if (baseId <= 0 || baseId == INVALID_APP_ID || baseId == app.id) return null
        val base = getAppInfoOf(baseId)
        if (base != null && base.type != AppType.game) return null
        return baseId
    }

    /** The base app to add to [app]'s Steam library: declared, known and installed. */
    fun baseAppToLink(
        app: SteamApp,
        getAppInfoOf: (Int) -> SteamApp?,
        isAppInstalled: (Int) -> Boolean,
    ): Int? = declaredBaseAppId(app, getAppInfoOf)
        ?.takeIf { getAppInfoOf(it) != null && isAppInstalled(it) }

    /** True when [candidate] is an add-on that runs on [base]. */
    fun runsOn(candidate: SteamApp, base: SteamApp): Boolean =
        declaredBaseAppId(candidate) { if (it == base.id) base else null } == base.id
}
