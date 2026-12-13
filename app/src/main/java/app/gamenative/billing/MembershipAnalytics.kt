package app.gamenative.billing

import app.gamenative.PrefManager
import app.gamenative.api.AccountApi
import app.gamenative.utils.ConversionTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

object MembershipAnalytics {

    private val mutex = Mutex()

    internal suspend fun onAccount(account: AccountApi.Account?) {
        if (account == null || !PrefManager.usageAnalyticsEnabled) return
        try {
            mutex.withLock {
                val previous = PrefManager.analyticsLastPlan
                val current = account.tier + "|" + account.tierSource.orEmpty()
                if (current == previous) return
                PrefManager.saveAnalyticsLastPlan(current)
                ConversionTracker.track(
                    "\$set",
                    mapOf("\$set" to mapOf("plan" to account.tier, "plan_source" to account.tierSource).filterValues { it != null }),
                )
                if (!Membership.isPaidTier(previous.substringBefore('|')) && Membership.isPaidTier(account.tier)) {
                    ConversionTracker.track(
                        "membership_plan_active",
                        mapOf("tier" to account.tier, "source" to account.tierSource, "first_seen" to previous.isEmpty()),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Membership analytics update failed")
        }
    }
}
