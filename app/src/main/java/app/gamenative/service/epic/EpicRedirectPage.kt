package app.gamenative.service.epic

import org.json.JSONObject

/**
 * What Epic's redirect endpoint returned: an authorization code, or a step the account must
 * complete first (new terms, for example) with the continuation token that identifies it.
 */
data class EpicRedirectPage(
    val authorizationCode: String? = null,
    val correctiveAction: String? = null,
    val continuation: String? = null,
) {
    /** Account service endpoint that accepts this step, or null when it needs Epic's website. */
    val acceptEndpoint: String?
        get() = when (correctiveAction) {
            ACTION_EULA -> "acceptEula"
            ACTION_PRIVACY_POLICY -> "acceptPrivacyPolicy"
            else -> null
        }.takeIf { !continuation.isNullOrEmpty() }

    companion object {
        const val ACTION_EULA = "EULA_ACCEPTANCE"
        const val ACTION_PRIVACY_POLICY = "PRIVACY_POLICY_ACCEPTANCE"
        private const val CORRECTIVE_ACTION_ERROR = "errors.com.epicgames.oauth.corrective_action_required"

        /** [pageText] is the page's visible text; anything around the JSON object is ignored. */
        fun parse(pageText: String?): EpicRedirectPage? {
            val text = pageText ?: return null
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val json = runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() ?: return null

            val code = json.optString("authorizationCode").takeIf { it.isNotEmpty() && it != "null" }
            if (code != null) return EpicRedirectPage(authorizationCode = code)

            if (json.optString("errorCode") != CORRECTIVE_ACTION_ERROR) return null
            val details = json.optJSONObject("metadata") ?: json
            val action = details.optString("correctiveAction").takeIf { it.isNotEmpty() } ?: return null
            return EpicRedirectPage(
                correctiveAction = action,
                continuation = details.optString("continuation").takeIf { it.isNotEmpty() },
            )
        }
    }
}
