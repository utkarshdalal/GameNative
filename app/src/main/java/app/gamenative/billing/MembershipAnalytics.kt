package app.gamenative.billing

import app.gamenative.PrefManager
import app.gamenative.api.AccountApi
import app.gamenative.utils.ConversionTracker

object MembershipAnalytics {

    internal suspend fun onAccount(account: AccountApi.Account?, profileChanged: Boolean) {
        if (account == null || !PrefManager.usageAnalyticsEnabled) return
        val previous = PrefManager.analyticsLastPlan
        val current = account.tier + "|" + account.tierSource.orEmpty()
        if (current == previous && !profileChanged) return
        ConversionTracker.track(
            "\$set",
            mapOf("\$set" to mapOf("plan" to account.tier, "plan_source" to account.tierSource).filterValues { it != null }),
        )
        if (current == previous) return
        PrefManager.saveAnalyticsLastPlan(current)
        if (!Membership.isPaidTier(previous.substringBefore('|')) && Membership.isPaidTier(account.tier)) {
            ConversionTracker.track(
                "membership_plan_active",
                mapOf("tier" to account.tier, "source" to account.tierSource, "first_seen" to previous.isEmpty()),
            )
        }
    }
}
