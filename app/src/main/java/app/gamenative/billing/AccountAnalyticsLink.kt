package app.gamenative.billing

import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.api.AccountApi
import app.gamenative.api.ApiResult
import com.posthog.PostHog

object AccountAnalyticsLink {

    internal suspend fun sync(account: AccountApi.Account?): Boolean {
        if (!PluviaApp.analyticsReady) return false
        val linkedId = account?.takeIf { it.analyticsLink == true }?.id.orEmpty()
        val identifiedId = PrefManager.analyticsLinkedAccount
        if (identifiedId == linkedId) return false
        if (identifiedId.isNotEmpty()) {
            PostHog.reset()
            PluviaApp.registerAnalyticsSuperProperties()
            PrefManager.saveAnalyticsLinkedAccount("")
        }
        if (linkedId.isNotEmpty()) {
            PrefManager.saveAnalyticsLinkedAccount(linkedId)
            PostHog.identify(linkedId)
        }
        return true
    }

    suspend fun setEnabled(enabled: Boolean): ApiResult<AccountApi.Account> = AccountApi.setAnalyticsLink(enabled)

    fun needsPrompt(): Boolean {
        val account = AccountApi.account.value ?: return false
        return PrefManager.gameNativeSignedIn.value && account.analyticsLink == null
    }
}
