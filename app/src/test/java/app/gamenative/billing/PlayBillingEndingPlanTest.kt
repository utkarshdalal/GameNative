package app.gamenative.billing

import app.gamenative.billing.PlayBilling.EndingPlan
import app.gamenative.billing.PlayBilling.PlaySubscription
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayBillingEndingPlanTest {
    private val end = Date(1_800_000_000_000L)

    private fun sub(
        productId: String = "gn_basic_monthly",
        active: Boolean = true,
        willRenew: Boolean = false,
        renewalTurnedOff: Boolean = true,
        expires: Date? = end,
    ) = PlaySubscription(productId, active, willRenew, renewalTurnedOff, expires)

    @Test
    fun renewalTurnedOffOnAnActivePlanIsOffered() {
        assertEquals(EndingPlan("basic", "gn_basic_monthly", end), PlayBilling.endingPlan(listOf(sub())))
        assertEquals(EndingPlan("pro", "gn_pro_monthly", end), PlayBilling.endingPlan(listOf(sub(productId = "gn_pro_monthly:monthly"))))
    }

    @Test
    fun aRenewingPlanIsNeverOffered() {
        assertNull(PlayBilling.endingPlan(listOf(sub(willRenew = true, renewalTurnedOff = false))))
        assertNull(PlayBilling.endingPlan(listOf(sub(), sub(productId = "gn_pro_monthly", willRenew = true, renewalTurnedOff = false))))
    }

    @Test
    fun expiredUnknownAndPaymentProblemPlansAreNotOffered() {
        assertNull(PlayBilling.endingPlan(emptyList()))
        assertNull(PlayBilling.endingPlan(listOf(sub(active = false))))
        assertNull(PlayBilling.endingPlan(listOf(sub(productId = "other_product"))))
        assertNull(PlayBilling.endingPlan(listOf(sub(renewalTurnedOff = false))))
    }
}
