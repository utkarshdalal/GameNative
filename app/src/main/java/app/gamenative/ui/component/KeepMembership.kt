package app.gamenative.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.gamenative.billing.PlayBilling
import app.gamenative.ui.component.dialog.openAccountUrl
import java.text.DateFormat
import kotlinx.coroutines.launch

/** A Play plan with renewal turned off: the day it ends, and the action that opens its Play page to resubscribe. */
class KeepMembership(val endsOn: String, val keep: () -> Unit)

/** Null unless the member has a Play plan that is paid for now and will not renew. */
@Composable
fun rememberKeepMembership(): KeepMembership? {
    val ending by PlayBilling.endingPlan
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var opened by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (opened) {
            opened = false
            lifecycleOwner.lifecycleScope.launch { PlayBilling.refresh(fresh = true) }
        }
    }
    val plan = ending ?: return null
    val endsOn = remember(plan.endsAt) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(plan.endsAt) }
    return KeepMembership(endsOn) {
        opened = openAccountUrl(
            context,
            "https://play.google.com/store/account/subscriptions?sku=${plan.productId}&package=${context.packageName}",
        )
    }
}
