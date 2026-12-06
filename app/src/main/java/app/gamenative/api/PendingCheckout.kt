package app.gamenative.api

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.billing.Membership
import app.gamenative.ui.util.SnackbarManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Sign-in codes of checkouts started while signed out. Each one is polled until the buyer signs
 * in on the checkout page or the code expires, also after the plans dialog is closed or the app
 * restarts, so a payment is never left on a code the app no longer watches.
 */
object PendingCheckout {
    private const val TAG = "PendingCheckout"
    private const val MAX_CODES = 3
    private const val MAX_FAILURE_INTERVAL_MS = 60_000L

    data class Entry(val start: AccountApi.DeviceStart, val deadline: Long)

    /** Codes still waiting, oldest first. */
    val pending = mutableStateOf<List<Entry>>(emptyList())

    /** False until the stored codes have been read at app start. */
    val loaded = mutableStateOf(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = mutableMapOf<String, Job>()
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                val saved = withContext(Dispatchers.IO) { load() }
                if (saved.isEmpty()) return@launch
                val stored = saved.filter { it.deadline > now }
                if (stored.isEmpty() || AccountApi.loadSignedInState()) {
                    replace(pending.value)
                } else {
                    val started = pending.value
                    val restored = stored.filterNot { old -> started.any { it.start.deviceCode == old.start.deviceCode } }
                    replace((restored + started).takeLast(MAX_CODES))
                    pending.value.filter { it in restored }.forEach(::watch)
                }
            } finally {
                loaded.value = true
            }
        }
    }

    /** The newest waiting code: the one a sign-in started now must use. */
    fun latest(): AccountApi.DeviceStart? = pending.value.lastOrNull()?.start

    fun isPending(deviceCode: String): Boolean = pending.value.any { it.start.deviceCode == deviceCode }

    fun begin(start: AccountApi.DeviceStart) {
        val entry = Entry(start, System.currentTimeMillis() + start.expiresIn.coerceAtLeast(1) * 1000L)
        val kept = pending.value.takeLast(MAX_CODES - 1)
        pending.value.dropLast(kept.size).forEach { jobs.remove(it.start.deviceCode)?.cancel() }
        scope.launch { replace(kept + entry) }
        watch(entry)
    }

    private fun watch(entry: Entry) {
        val deviceCode = entry.start.deviceCode
        jobs.remove(deviceCode)?.cancel()
        jobs[deviceCode] = scope.launch {
            var intervalMs = entry.start.interval.coerceAtLeast(1) * 1000L
            while (System.currentTimeMillis() < entry.deadline) {
                delay(intervalMs)
                if (PrefManager.gameNativeSignedIn.value) break
                when (val poll = AccountApi.pollDeviceSignIn(deviceCode)) {
                    is AccountApi.PollResult.SignedIn -> {
                        jobs.remove(deviceCode)
                        jobs.values.forEach { it.cancel() }
                        jobs.clear()
                        replace(emptyList())
                        val account = poll.account ?: (AccountApi.fetchAccount() as? ApiResult.Success)?.data
                        val message = if (Membership.isPaidTier(account?.tier)) {
                            R.string.support_plan_active
                        } else {
                            R.string.gamenative_sign_in_success
                        }
                        SnackbarManager.show(appContext.getString(message))
                        return@launch
                    }
                    AccountApi.PollResult.Pending -> Unit
                    is AccountApi.PollResult.SlowDown -> {
                        intervalMs = poll.retryAfterSeconds?.coerceIn(1L, 60L)?.let { maxOf(intervalMs, it * 1000L) }
                            ?: (intervalMs + 2000L)
                    }
                    AccountApi.PollResult.Expired -> break
                    is AccountApi.PollResult.Failure -> {
                        if (poll.code != null && poll.code in 400..499) break
                        intervalMs = (intervalMs * 2).coerceAtMost(MAX_FAILURE_INTERVAL_MS)
                    }
                }
            }
            jobs.remove(deviceCode)
            replace(pending.value.filterNot { it.start.deviceCode == deviceCode })
        }
    }

    private suspend fun replace(entries: List<Entry>) {
        pending.value = entries
        try {
            val json = JSONArray()
            entries.forEach {
                json.put(
                    JSONObject()
                        .put("device_code", it.start.deviceCode)
                        .put("user_code", it.start.userCode)
                        .put("verification_url", it.start.verificationUrl)
                        .put("expires_in", it.start.expiresIn)
                        .put("interval", it.start.interval)
                        .put("deadline", it.deadline),
                )
            }
            PrefManager.savePendingCheckouts(if (entries.isEmpty()) "" else json.toString())
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Could not store the waiting checkout codes")
        }
    }

    private fun load(): List<Entry> = try {
        val raw = PrefManager.pendingCheckouts
        if (raw.isEmpty()) {
            emptyList()
        } else {
            val json = JSONArray(raw)
            (0 until json.length()).map { index ->
                val item = json.getJSONObject(index)
                Entry(
                    start = AccountApi.DeviceStart(
                        deviceCode = item.getString("device_code"),
                        userCode = item.getString("user_code"),
                        verificationUrl = item.getString("verification_url"),
                        expiresIn = item.getInt("expires_in"),
                        interval = item.getInt("interval"),
                    ),
                    deadline = item.getLong("deadline"),
                )
            }
        }
    } catch (e: Exception) {
        Timber.tag(TAG).w(e, "Could not read the waiting checkout codes")
        emptyList()
    }
}
