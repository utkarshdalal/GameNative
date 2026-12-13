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
                val current = listOf(account.id, account.tier, account.tierSource.orEmpty()).joinToString("|")
                if (current == previous) return
                PrefManager.saveAnalyticsLastPlan(current)
                ConversionTracker.track(
                    "\$set",
                    mapOf("\$set" to mapOf("plan" to account.tier, "plan_source" to account.tierSource).filterValues { it != null }),
                )
                val parts = previous.split('|')
                if (previous.isNotEmpty() && parts[0] != account.id) return
                val previousTier = parts.getOrNull(1)
                val wasPaid = Membership.isPaidTier(previousTier)
                val isPaid = Membership.isPaidTier(account.tier)
                if (!wasPaid && isPaid) {
                    ConversionTracker.track(
                        "membership_plan_active",
                        mapOf("tier" to account.tier, "source" to account.tierSource, "first_seen" to previous.isEmpty()),
                    )
                } else if (wasPaid && !isPaid) {
                    ConversionTracker.track(
                        "membership_plan_ended",
                        mapOf("tier" to previousTier, "source" to parts.getOrNull(2)?.ifEmpty { null }),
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
