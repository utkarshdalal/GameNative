package app.gamenative.billing

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.mutableStateOf
import app.gamenative.BuildConfig
import app.gamenative.api.AccountApi
import com.revenuecat.purchases.CacheFetchPolicy
import com.revenuecat.purchases.CustomerInfo
import com.revenuecat.purchases.LogLevel
import com.revenuecat.purchases.Package
import com.revenuecat.purchases.PurchaseParams
import com.revenuecat.purchases.Purchases
import com.revenuecat.purchases.PurchasesConfiguration
import com.revenuecat.purchases.PurchasesTransactionException
import com.revenuecat.purchases.Store
import com.revenuecat.purchases.awaitCustomerInfo
import com.revenuecat.purchases.awaitLogIn
import com.revenuecat.purchases.awaitLogOut
import com.revenuecat.purchases.awaitOfferings
import com.revenuecat.purchases.awaitPurchase
import com.revenuecat.purchases.awaitSyncPurchases
import com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener
import java.util.Date
import kotlinx.coroutines.CancellationException
import timber.log.Timber

object PlayBilling {
    private const val TAG = "PlayBilling"
    private const val PLAY_STORE_PACKAGE = "com.android.vending"
    private val PRODUCT_TIERS = mapOf(
        "gn_basic_monthly" to "basic",
        "gn_pro_monthly" to "pro",
    )

    data class Plan(val tier: String, val price: String, val pkg: Package)

    sealed class PurchaseOutcome {
        data object Success : PurchaseOutcome()
        data object Cancelled : PurchaseOutcome()
        data class Failed(val message: String) : PurchaseOutcome()
    }

    /** A Play plan that is paid until [endsAt] and has renewal turned off. */
    data class EndingPlan(val tier: String, val productId: String, val endsAt: Date)

    internal data class PlaySubscription(
        val productId: String,
        val active: Boolean,
        val willRenew: Boolean,
        val renewalTurnedOff: Boolean,
        val expires: Date?,
    )

    val hasActivePlan = mutableStateOf(false)
    val endingPlan = mutableStateOf<EndingPlan?>(null)
    val cachedPlans = mutableStateOf<List<Plan>>(emptyList())

    private var playInstall: Boolean? = null

    @Volatile
    private var configured = false

    fun isPlayInstall(context: Context): Boolean {
        playInstall?.let { return it }
        val installer = try {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(context.packageName)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Could not read the installer package")
            null
        }
        return (installer == PLAY_STORE_PACKAGE).also { playInstall = it }
    }

    /** The cached answer of [isPlayInstall]; false until it has been read once. */
    fun isPlayInstall(): Boolean = playInstall == true

    fun enabled(context: Context): Boolean =
        !BuildConfig.XR_BUILD && BuildConfig.REVENUECAT_API_KEY.isNotEmpty() && isPlayInstall(context)

    fun init(app: Application) {
        isPlayInstall(app)
        if (!enabled(app)) return
        try {
            Purchases.logLevel = if (BuildConfig.DEBUG) LogLevel.DEBUG else LogLevel.WARN
            Purchases.configure(PurchasesConfiguration.Builder(app, BuildConfig.REVENUECAT_API_KEY).build())
            Purchases.sharedInstance.updatedCustomerInfoListener = UpdatedCustomerInfoListener { onCustomerInfo(it) }
            configured = true
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "RevenueCat setup failed")
        }
    }

    private fun onCustomerInfo(info: CustomerInfo) {
        hasActivePlan.value = info.activeSubscriptions.isNotEmpty()
        endingPlan.value = endingPlan(
            info.subscriptionsByProductIdentifier.values
                .filter { it.store == Store.PLAY_STORE }
                .map {
                    PlaySubscription(
                        productId = it.productIdentifier,
                        active = it.isActive,
                        willRenew = it.willRenew,
                        renewalTurnedOff = it.unsubscribeDetectedAt != null,
                        expires = it.expiresDate,
                    )
                },
        )
    }

    /** The plan to offer "keep membership" for: none while any plan still renews, or when a payment problem stopped it. */
    internal fun endingPlan(subscriptions: List<PlaySubscription>): EndingPlan? {
        val active = subscriptions.filter { it.active && tierOf(it.productId) != null }
        if (active.any { it.willRenew }) return null
        return active
            .filter { it.renewalTurnedOff && it.expires != null }
            .maxByOrNull { it.expires!! }
            ?.let { EndingPlan(tier = tierOf(it.productId)!!, productId = it.productId.substringBefore(':'), endsAt = it.expires!!) }
    }

    private fun tierOf(productId: String): String? = PRODUCT_TIERS[productId.substringBefore(':')]

    /** [fresh] asks the server, for a change made in the Play Store a moment ago. */
    suspend fun refresh(fresh: Boolean = false) {
        if (!configured) return
        try {
            val policy = if (fresh) CacheFetchPolicy.FETCH_CURRENT else CacheFetchPolicy.default()
            onCustomerInfo(Purchases.sharedInstance.awaitCustomerInfo(policy))
            plans()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Customer info refresh failed")
        }
    }

    suspend fun plans(): List<Plan> {
        if (!configured) return emptyList()
        val offerings = Purchases.sharedInstance.awaitOfferings()
        return offerings.all.values
            .flatMap { it.availablePackages }
            .mapNotNull { pkg ->
                val tier = tierOf(pkg.product.id) ?: return@mapNotNull null
                Plan(tier = tier, price = pkg.product.price.formatted, pkg = pkg)
            }
            .distinctBy { it.tier }
            .also { cachedPlans.value = it }
    }

    suspend fun purchase(activity: Activity, plan: Plan): PurchaseOutcome {
        if (!configured) return PurchaseOutcome.Failed("Play billing is not available")
        return try {
            val result = Purchases.sharedInstance.awaitPurchase(PurchaseParams.Builder(activity, plan.pkg).build())
            onCustomerInfo(result.customerInfo)
            PurchaseOutcome.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: PurchasesTransactionException) {
            if (e.userCancelled) {
                PurchaseOutcome.Cancelled
            } else {
                Timber.tag(TAG).w(e, "Purchase failed")
                PurchaseOutcome.Failed(e.message ?: "Purchase failed")
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Purchase failed")
            PurchaseOutcome.Failed(e.message ?: "Purchase failed")
        }
    }

    suspend fun linkAccount(accountId: String) {
        if (!configured || accountId.isEmpty()) return
        try {
            onCustomerInfo(Purchases.sharedInstance.awaitLogIn(accountId).customerInfo)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "RevenueCat login failed")
            return
        }
        if (!hasActivePlan.value) claimDevicePurchases()
        if (hasActivePlan.value) AccountApi.syncPlay()
    }

    // A purchase made while signed out belongs to an anonymous customer, and logging in to an
    // account that already exists does not move it over.
    private suspend fun claimDevicePurchases() {
        try {
            onCustomerInfo(Purchases.sharedInstance.awaitSyncPurchases())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Purchase sync failed")
        }
    }

    suspend fun unlinkAccount() {
        if (!configured) return
        try {
            onCustomerInfo(Purchases.sharedInstance.awaitLogOut())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "RevenueCat logout failed")
        }
    }
}
