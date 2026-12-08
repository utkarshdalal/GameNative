package app.gamenative.ui.screen.auth

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.lifecycleScope
import app.gamenative.R
import app.gamenative.service.epic.EpicAuthClient
import app.gamenative.service.epic.EpicConstants
import app.gamenative.service.epic.EpicRedirectPage
import app.gamenative.theme.ThemeManager
import app.gamenative.ui.component.RingButton
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.dialog.AuthWebViewDialog
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedAlertDialog
import app.gamenative.utils.redactUrlForLogging
import kotlinx.coroutines.launch
import org.json.JSONTokener
import timber.log.Timber

/**
 * Epic OAuth Activity that hosts a WebView and automatically captures
 * the authorization code. Epic returns the code in the redirect page body as JSON
 * ({"authorizationCode":"...", ...}), not in the URL – so we read the body via JS.
 * Uses a per-session state parameter for CSRF protection.
 *
 * When the account has terms to accept first, the redirect page carries that step instead of
 * a code; the user is asked here and the sign-in then continues.
 */
class EpicOAuthActivity : ComponentActivity() {

    companion object {
        const val EXTRA_AUTH_CODE = "auth_code"
        const val EXTRA_ERROR = "error"
        const val EXTRA_GAME_AUTH_URL = "game_auth_url"
        const val EPIC_AUTH_URL_PREFIX = "https://epicgames.com"
        private const val SAVED_OAUTH_STATE = "oauth_state"
        private const val SAVED_AUTH_URL = "auth_url"
    }

    private var oauthState: String? = null
    private var initialAuthUrl: String? = null

    private data class TermsPrompt(val page: EpicRedirectPage, val canAccept: Boolean)

    private var termsPrompt by mutableStateOf<TermsPrompt?>(null)
    private var acceptingTerms by mutableStateOf(false)
    private var redirectWebView: WebView? = null
    private val acceptedContinuations = mutableSetOf<String>()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        oauthState?.let { outState.putString(SAVED_OAUTH_STATE, it) }
        initialAuthUrl?.let { outState.putString(SAVED_AUTH_URL, it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check if URL was passed from intent (e.g., from WineRequestComponent)
        val gameAuthUrl = intent.getStringExtra(EXTRA_GAME_AUTH_URL)

        val (authUrl, state) = if (savedInstanceState != null) {
            val savedState = savedInstanceState.getString(SAVED_OAUTH_STATE)
            val savedUrl = savedInstanceState.getString(SAVED_AUTH_URL)
            if (savedState != null && savedUrl != null) {
                savedUrl to savedState
            } else {
                EpicConstants.LoginUrlWithState()
            }
        } else if (gameAuthUrl != null) {
            // Use the URL passed from intent (e.g., from WineRequestComponent)
            gameAuthUrl to ""
        } else {
            EpicConstants.LoginUrlWithState()
        }
        oauthState = state
        initialAuthUrl = authUrl

        setContent {
            PluviaTheme(spec = ThemeManager.activeSpec.collectAsState().value) {
                AuthWebViewDialog(
                    isVisible = true,
                    url = authUrl,
                    onDismissRequest = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onUrlChange = { currentUrl: String ->
                        if (isValidRedirectUrl(currentUrl)) {
                            if (extractState(currentUrl) != oauthState) {
                                Timber.w("OAuth callback state mismatch; ignoring (possible CSRF)")
                                return@AuthWebViewDialog
                            }
                            val code = extractAuthCode(currentUrl)
                            if (code != null) finishWithCode(code)
                            // else: URL has no code param; we'll get it from page body in onPageFinished
                        }
                    },
                    onPageFinished = { url, webView ->
                        if (!isValidRedirectUrl(url)) return@AuthWebViewDialog
                        webView.evaluateJavascript(
                            "(function(){ return document.body ? document.body.innerText : ''; })();"
                        ) { result ->
                            val page = EpicRedirectPage.parse(decodeJsString(result)) ?: return@evaluateJavascript
                            val code = page.authorizationCode
                            if (code != null) {
                                if (extractState(url) != oauthState) {
                                    Timber.w("OAuth callback state mismatch; ignoring (possible CSRF)")
                                    return@evaluateJavascript
                                }
                                Timber.d("Automatically extracted Epic auth code from page body")
                                finishWithCode(code)
                            } else {
                                showTermsPrompt(url, webView, page)
                            }
                        }
                    },
                )
                termsPrompt?.let { prompt ->
                    EpicTermsDialog(
                        action = prompt.page.correctiveAction,
                        canAccept = prompt.canAccept,
                        busy = acceptingTerms,
                        onAccept = { acceptTerms(prompt) },
                        onOpenUrl = { openInBrowser(it) },
                        onOpenWebsite = {
                            openInBrowser(EpicConstants.EPIC_ACCOUNT_URL)
                            cancel()
                        },
                        onCancel = { cancel() },
                    )
                }
            }
        }
    }

    private fun showTermsPrompt(url: String, webView: WebView, page: EpicRedirectPage) {
        val action = page.correctiveAction ?: return
        Timber.i("Epic sign-in needs a step first: %s", action)
        // Only the launcher client can record the acceptance, and only once per continuation: if
        // Epic returns the same one again, the rest happens on its website.
        val launcherClient = Uri.parse(url).getQueryParameter("clientId") == EpicConstants.EPIC_CLIENT_ID
        redirectWebView = webView
        termsPrompt = TermsPrompt(
            page,
            canAccept = launcherClient && page.acceptEndpoint != null && page.continuation !in acceptedContinuations,
        )
    }

    private fun acceptTerms(prompt: TermsPrompt) {
        val endpoint = prompt.page.acceptEndpoint ?: return
        val continuation = prompt.page.continuation ?: return
        acceptingTerms = true
        lifecycleScope.launch {
            val accepted = EpicAuthClient.acceptTerms(endpoint, continuation).isSuccess
            acceptingTerms = false
            if (accepted) {
                acceptedContinuations += continuation
                termsPrompt = null
                redirectWebView?.reload()
            } else {
                termsPrompt = prompt.copy(canAccept = false)
            }
        }
    }

    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Timber.w(e, "No browser to open %s", url)
        }
    }

    private fun cancel() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    private fun finishWithCode(code: String) {
        val resultIntent = Intent().apply { putExtra(EXTRA_AUTH_CODE, code) }
        setResult(Activity.RESULT_OK, resultIntent)
        finish()
    }

    private fun isValidRedirectUrl(url: String): Boolean {
        return try {
            val parsed = Uri.parse(url)
            val expected = Uri.parse(EpicConstants.EPIC_REDIRECT_URI)
            parsed.scheme.equals(expected.scheme, ignoreCase = true) &&
                parsed.host?.removePrefix("www.").equals(expected.host?.removePrefix("www."), ignoreCase = true) &&
                parsed.path == expected.path
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse redirect URL: %s", redactUrlForLogging(url))
            false
        }
    }

    private fun extractState(url: String): String? {
        return try {
            Uri.parse(url).getQueryParameter("state")
        } catch (e: Exception) {
            Timber.w(e, "Failed to extract state from URL: %s", redactUrlForLogging(url))
            null
        }
    }

    private fun extractAuthCode(url: String): String? {
        return try {
            Uri.parse(url).getQueryParameter("code")
        } catch (e: Exception) {
            Timber.w(e, "Failed to extract auth code from URL: %s", redactUrlForLogging(url))
            null
        }
    }

    /** evaluateJavascript returns the value JSON-encoded (a quoted string, or null). */
    private fun decodeJsString(jsResult: String?): String? {
        if (jsResult.isNullOrBlank()) return null
        return runCatching { JSONTokener(jsResult).nextValue() as? String }.getOrNull()
    }
}

@Composable
private fun EpicTermsDialog(
    action: String?,
    canAccept: Boolean,
    busy: Boolean,
    onAccept: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenWebsite: () -> Unit,
    onCancel: () -> Unit,
) {
    val privacyPolicy = action == EpicRedirectPage.ACTION_PRIVACY_POLICY
    ThemedAlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = {
            Text(
                stringResource(
                    when {
                        !canAccept -> R.string.epic_terms_website_title
                        privacyPolicy -> R.string.epic_terms_privacy_title
                        else -> R.string.epic_terms_eula_title
                    },
                ),
            )
        },
        text = {
            Column {
                Text(
                    stringResource(
                        when {
                            !canAccept -> R.string.epic_terms_website_message
                            privacyPolicy -> R.string.epic_terms_privacy_message
                            else -> R.string.epic_terms_eula_message
                        },
                    ),
                )
                if (canAccept) {
                    RingTextButton(
                        onClick = {
                            onOpenUrl(if (privacyPolicy) EpicConstants.EPIC_PRIVACY_POLICY_URL else EpicConstants.EPIC_EULA_URL)
                        },
                    ) {
                        Text(stringResource(R.string.epic_terms_read))
                    }
                }
            }
        },
        confirmButton = {
            if (canAccept) {
                RingButton(onClick = onAccept, enabled = !busy) { Text(stringResource(R.string.epic_terms_accept)) }
            } else {
                RingButton(onClick = onOpenWebsite) { Text(stringResource(R.string.epic_terms_open_website)) }
            }
        },
        dismissButton = {
            RingTextButton(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.epic_login_cancel)) }
        },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}
