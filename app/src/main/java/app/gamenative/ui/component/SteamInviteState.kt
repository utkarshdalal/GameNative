package app.gamenative.ui.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.gamenative.PluviaApp
import app.gamenative.R
import app.gamenative.SteamBootstrap
import app.gamenative.service.SteamOverlayClient
import com.winlator.container.Container
import timber.log.Timber

/**
 * Backing state for the QuickMenu invite tab.
 *
 * Deliberately constructed inside QuickMenu (see the BfgMenuState precedent) rather than plumbed
 * in from XServerScreen, which sits at the dex verifier's register limit.
 *
 * The host process already knows which app it is serving, so nothing here needs an app id.
 */
class SteamInviteState private constructor(private val isHeadless: Boolean) {

    var friends by mutableStateOf<List<SteamOverlayClient.Friend>>(emptyList())
        private set

    var isLoading by mutableStateOf(false)
        private set

    /** String resource for whatever last went wrong, or null. Invite and join fail differently. */
    var lastError by mutableStateOf<Int?>(null)
        private set

    var hostUnavailable by mutableStateOf(false)
        private set

    private var keepRunningUntilClosed = false

    /**
     * Friends we've sent an invite to. This only records that the invite went out -- Steam tells
     * the inviter nothing about it being accepted or declined, so a row stops saying "sent" only
     * when the friend actually shows up in our lobby (or the menu is reopened).
     */
    var inviteSent by mutableStateOf(emptySet<Long>())
        private set

    suspend fun refresh() {
        isLoading = true
        val loaded = SteamOverlayClient.listFriends()
        // Friends you can act on first: joinable, then already-in-your-game, then online.
        friends = loaded.sortedWith(
            compareByDescending<SteamOverlayClient.Friend> { it.isJoinable }
                .thenByDescending { it.inOurLobby }
                .thenByDescending { it.isOnline }
                .thenBy { it.name.lowercase() },
        )
        hostUnavailable = loaded.isEmpty() && !SteamOverlayClient.isAvailable()
        isLoading = false
    }

    suspend fun invite(steamId: Long) {
        val ok = SteamOverlayClient.invite(steamId)
        lastError = if (ok) null else R.string.steam_invite_failed
        if (ok) {
            inviteSent = inviteSent + steamId
            keepRunningUntilClosed = true
        }
    }

    /**
     * Joins a friend already playing this game. Goes through the same call as accepting an
     * invite -- the running game just gets told to join their lobby.
     */
    suspend fun join(friend: SteamOverlayClient.Friend) {
        val ok = SteamOverlayClient.acceptInvite(friend.lobbyId, friend.steamId)
        Timber.i("SteamInviteState: join ${friend.name} lobby=${friend.lobbyId} -> $ok")
        lastError = if (ok) null else R.string.steam_join_failed
        if (ok) keepRunningUntilClosed = true
    }

    /** Refreshes without the loading flicker, for the poll that runs while the tab is open. */
    suspend fun refreshQuietly() {
        val loaded = SteamOverlayClient.listFriends()
        if (loaded.isEmpty()) return

        // Keep the existing order rather than re-sorting: rows moving under a controller
        // cursor mid-navigation is worse than a joined friend staying where they were.
        val byId = loaded.associateBy { it.steamId }
        friends = friends.mapNotNull { byId[it.steamId] }

        // Once they're actually in, the "sent" note has served its purpose.
        inviteSent = inviteSent - loaded.filter { it.inOurLobby }.map { it.steamId }.toSet()
    }

    /**
     * True when the game has asked for its invite dialog -- i.e. the player pressed the game's
     * own "Invite friends" button. Consumes the request and pre-loads the friend list so the tab
     * is populated by the time it opens.
     */
    suspend fun consumeGameInviteRequest(): Boolean {
        if (!isHeadless && SteamBootstrap.getProcessStatus() !is SteamBootstrap.ProcessStatus.Ready) return false

        val request = SteamOverlayClient.pollOverlayRequest() ?: return false
        if (!request.isInviteRequest) {
            Timber.d("SteamInviteState: ignoring overlay request '${request.dialog}'")
            return false
        }

        Timber.i("SteamInviteState: game requested ${request.dialog} lobby=${request.lobbyId}")
        keepRunningUntilClosed = true
        lastError = null
        inviteSent = emptySet()
        refresh()
        return true
    }

    /**
     * Headless Steam is a Wine process in the game's container, so suspending the game stops it
     * too: the friends list and the invite would time out. Keeps both running while the invite
     * tab is shown, and resumes them if the menu was opened on another tab first.
     */
    fun keepGameRunningWhileShown() {
        if (!isHeadless) return
        openedForGameRequest = true
        if (PluviaApp.isOverlayPaused) {
            PluviaApp.xEnvironment?.onResume()
            PluviaApp.isOverlayPaused = false
            PluviaApp.inputControlsView?.setGyroGameplayActive(true)
        }
    }

    /**
     * Suspends the game again when the player moves from the invite tab to another tab. After a
     * game-requested open, a sent invite or a join, the game keeps running on every tab: it has
     * to receive the peer.
     */
    fun suspendAfterLeavingTab() {
        if (!isHeadless || keepRunningUntilClosed || !openedForGameRequest) return
        openedForGameRequest = false
        if (PluviaApp.isNeverSuspendMode() || PluviaApp.isOverlayPaused) return
        runCatching { PluviaApp.xServerView?.getxServer()?.inputDeviceManager?.onGuestSuspended() }
        PluviaApp.xEnvironment?.onPause()
        PluviaApp.isOverlayPaused = true
        PluviaApp.inputControlsView?.setGyroGameplayActive(false)
    }

    /**
     * True when the next manual open must not start on the invite tab: under headless Steam that
     * tab keeps the game running, so a remembered tab would stop the menu from suspending the game.
     */
    fun onMenuClosed(): Boolean {
        keepRunningUntilClosed = false
        return isHeadless
    }

    companion object {
        /**
         * Set while the menu is open because the game asked for it, or on the invite tab under
         * headless Steam, so the host screen can skip suspending the game. An invite dialog must
         * not pause: the game has to keep running to receive the peer that's joining.
         */
        @Volatile
        var openedForGameRequest: Boolean = false
        fun createIfAvailable(container: Container?): SteamInviteState? =
            when {
                container == null -> null
                container.isLaunchBionicSteam -> SteamInviteState(isHeadless = false)
                container.isLaunchHeadlessSteam -> SteamInviteState(isHeadless = true)
                else -> null
            }
    }
}
