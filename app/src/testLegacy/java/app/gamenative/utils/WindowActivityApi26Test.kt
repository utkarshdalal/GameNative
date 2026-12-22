package app.gamenative.utils

import android.app.Application
import android.util.Log
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import timber.log.Timber

/**
 * Regression: PowerManager.OnThermalStatusChangedListener is API 29+, so merely constructing
 * [WindowActivity] must not load it on Android 8.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [26])
class WindowActivityApi26Test {

    @Test
    fun constructingWindowActivityDoesNotNeedApi29ThermalListener() {
        assertNotNull(WindowActivity())
    }

    @Test
    fun startAndStopOnApi26DoNotNeedApi29ThermalListener() {
        val warnings = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (priority >= Log.WARN) warnings += "$tag: $message"
            }
        }
        Timber.plant(tree)
        try {
            val activity = WindowActivity()
            activity.start(RuntimeEnvironment.getApplication())
            activity.stop()
            assertTrue(
                "WindowActivity reported a failure: $warnings",
                warnings.none { it.contains("WindowActivity") },
            )
        } finally {
            Timber.uproot(tree)
        }
    }
}
