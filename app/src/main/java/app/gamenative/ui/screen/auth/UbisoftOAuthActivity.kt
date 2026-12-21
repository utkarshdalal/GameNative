package app.gamenative.ui.screen.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.gamenative.service.ubisoft.UbisoftHelperConfig
import app.gamenative.service.ubisoft.UbisoftLoginGate
import app.gamenative.service.ubisoft.UbisoftWebLogin
import app.gamenative.theme.ThemeManager
import app.gamenative.ui.component.dialog.AuthWebViewDialog
import app.gamenative.ui.theme.PluviaTheme
import java.util.Locale
import org.json.JSONTokener
import timber.log.Timber

/**
 * Ubisoft account sign-in. Ubisoft's own page does everything, including two-factor and bot checks;
 * nothing is typed or posted for the user. Once the page lands on the configured landing URL its
 * storage holds the signed-in session, which is read with evaluateJavascript and handed to the gate.
 */
class UbisoftOAuthActivity : ComponentActivity() {
    private var finished = false
    private var landingUrl = ""
    private var webView: WebView? = null
    private var attempts = 0
    private var forgetScript: ScriptHandler? = null
    private val poller = Handler(Looper.getMainLooper())

    /* The page can write its storage after the landing page has loaded, so read it a few times. */
    private val readStorage = object : Runnable {
        override fun run() {
            val view = webView ?: return
            if (finished) return
            attempts++
            view.evaluateJavascript(STORAGE_SCRIPT) { raw ->
                if (finished) return@evaluateJavascript
                val storage = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                val login = storage?.let(UbisoftWebLogin::fromStorage)
                if (login != null) {
                    Timber.i("Ubisoft sign-in: session found in page storage (attempt %d)", attempts)
                    done(login)
                } else if (attempts < MAX_ATTEMPTS) {
                    poller.postDelayed(this, 1000)
                } else {
                    Timber.w("Ubisoft sign-in: landing page reached but no session in its storage")
                    done(null, "no session found after sign-in")
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && !finished) {
            finished = true
            UbisoftLoginGate.deliver(null)
        }
    }

    private fun done(login: UbisoftWebLogin?, error: String? = null) {
        if (finished) return
        finished = true
        poller.removeCallbacksAndMessages(null)
        setResult(if (login != null) Activity.RESULT_OK else Activity.RESULT_CANCELED)
        UbisoftLoginGate.deliver(login, error)
        finish()
    }

    private fun isLanding(url: String): Boolean {
        if (landingUrl.isEmpty()) return false
        return url.substringBefore('?').substringBefore('#').trimEnd('/') ==
            landingUrl.substringBefore('?').substringBefore('#').trimEnd('/')
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val loginUrl = runCatching {
            landingUrl = UbisoftHelperConfig.value(this, UbisoftHelperConfig.WEB_NEXT_URL)
            UbisoftHelperConfig.loginUrl(this, Locale.getDefault().toLanguageTag())
        }.onFailure { Timber.e(it, "Ubisoft sign-in: helper configuration unavailable") }.getOrNull()
        if (loginUrl == null) {
            done(null)
            return
        }
        setContent {
            PluviaTheme(spec = ThemeManager.activeSpec.collectAsState().value) {
                AuthWebViewDialog(
                    isVisible = true,
                    url = loginUrl,
                    onDismissRequest = { done(null) },
                    onWebViewCreated = { view -> if (savedInstanceState == null) forgetStoredSession(view, loginUrl) },
                    onPageFinished = { url, view ->
                        webView = view
                        // The page empties sessionStorage before it moves to the landing page, so the
                        // clearing script would run again there and erase the session it just wrote.
                        forgetScript?.remove()
                        forgetScript = null
                        if (isLanding(url)) {
                            // Back on the landing page closes the window instead of reopening the form.
                            view.clearHistory()
                            if (attempts == 0) poller.post(readStorage)
                        }
                    },
                )
            }
        }
    }

    /**
     * The page keeps the last account in its storage and signs it back in without asking. Empty that
     * storage before the page's own scripts run, on the first page only, so the login form shows.
     */
    private fun forgetStoredSession(view: WebView, loginUrl: String) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                Timber.w("Ubisoft sign-in: this WebView cannot clear the stored session")
                return
            }
            val uri = Uri.parse(loginUrl)
            forgetScript = WebViewCompat.addDocumentStartJavaScript(view, FORGET_SCRIPT, setOf("${uri.scheme}://${uri.host}"))
        }.onFailure { Timber.w(it, "Ubisoft sign-in: stored session not cleared") }
    }

    companion object {
        private const val MAX_ATTEMPTS = 15

        /** sessionStorage lasts for this sign-in window only, so the new session written later is kept. */
        private const val FORGET_SCRIPT = "(function(){try{if(sessionStorage.getItem('gnFresh'))return;" +
            "sessionStorage.setItem('gnFresh','1');localStorage.clear();}catch(e){}})()"

        /** Every storage value that is a JSON object, as one JSON array. */
        private const val STORAGE_SCRIPT = "(function(){var out=[];try{for(var i=0;i<localStorage.length;i++){" +
            "try{var v=JSON.parse(localStorage.getItem(localStorage.key(i)));if(v&&typeof v==='object'&&!Array.isArray(v))out.push(v);}catch(e){}}" +
            "}catch(e){}return JSON.stringify(out);})()"
    }
}
