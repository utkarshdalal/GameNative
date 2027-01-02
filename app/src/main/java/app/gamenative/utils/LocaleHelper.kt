package app.gamenative.utils

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Helper class for managing app locale/language settings.
 */
object LocaleHelper {

    /**
     * Supported languages in the app.
     * Key is the language code, value is the display name.
     * Only includes languages that have actual string resource files.
     */
    val SUPPORTED_LANGUAGES = linkedMapOf(
        "" to "System Default",
        "da" to "Dansk (Danish)",
        "de" to "Deutsch",
        "en" to "English",
        "es" to "Español",
        "fr" to "Français",
        "it" to "Italiano",
        "ja" to "日本語 (Japanese)",
        "ko" to "한국어 (Korean)",
        "pl" to "Polski",
        "pt-BR" to "Português Brasileiro (Brazilian Portuguese)",
        "ro" to "Română (Romanian)",
        "ru" to "Русский",
        "tr" to "Türkçe",
        "uk" to "Українська",
        "zh-CN" to "简体中文",
        "zh-TW" to "正體中文"
    )

    // Match Android's locale to a picker entry without changing the system selection.
    fun systemLanguage(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return null
        }
        val manager = context.getSystemService(LocaleManager::class.java) ?: return null
        val locale = manager.applicationLocales[0] ?: return ""
        val tag = locale.toLanguageTag()
        return when {
            tag in SUPPORTED_LANGUAGES -> tag
            locale.language == "zh" && locale.script == "Hant" -> "zh-TW"
            locale.language == "zh" && locale.script == "Hans" -> "zh-CN"
            locale.language in SUPPORTED_LANGUAGES -> locale.language
            else -> tag
        }
    }

    fun setSystemLanguage(context: Context, code: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false
        }
        val manager = context.getSystemService(LocaleManager::class.java) ?: return false
        manager.applicationLocales = LocaleList.forLanguageTags(code)
        return true
    }

    // Never replace an existing choice from Android Settings during upgrade.
    fun migrateLanguage(context: Context, legacyCode: String): Boolean {
        val current = systemLanguage(context) ?: return false
        return current.isNotEmpty() || setSystemLanguage(context, legacyCode)
    }

    /**
     * Apply the saved language preference to the context.
     * @param context The context to update
     * @param languageCode The language code to apply (empty string for system default)
     * @return Updated context with the new locale
     */
    fun applyLanguage(context: Context, languageCode: String): Context {
        // Android 13+ already supplies localized activity and service contexts.
        if (languageCode.isEmpty() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.getSystemService(LocaleManager::class.java) != null)
        ) {
            return context
        }

        val locale = getLocaleFromCode(languageCode)
        Locale.setDefault(locale)

        // Only override locale/layout direction. Copying the current configuration also
        // pins screen size, orientation, density, etc. to their startup values. After
        // rotation, Compose dialogs then alternate between stale resource dimensions
        // and actual window bounds, clamping scroll positions and losing taps.
        val config = Configuration()
        config.setLocale(locale)

        return context.createConfigurationContext(config)
    }

    /**
     * Convert a language code string to a Locale object.
     * Handles language codes with region (e.g., "pt-BR", "zh-CN").
     */
    private fun getLocaleFromCode(languageCode: String): Locale {
        return when {
            languageCode.contains("-") -> {
                val parts = languageCode.split("-")
                if (parts.size == 2) {
                    Locale(parts[0], parts[1])
                } else {
                    Locale(parts[0])
                }
            }
            else -> Locale(languageCode)
        }
    }

    /**
     * Get the display name for a language code.
     * @param languageCode The language code
     * @return The display name, or the code itself if not found
     */
    fun getLanguageDisplayName(languageCode: String): String {
        return SUPPORTED_LANGUAGES[languageCode] ?: languageCode
    }

    /**
     * Get the list of supported language codes.
     */
    fun getSupportedLanguageCodes(): List<String> {
        return SUPPORTED_LANGUAGES.keys.toList()
    }

    /**
     * Get the list of supported language display names.
     */
    fun getSupportedLanguageNames(): List<String> {
        return SUPPORTED_LANGUAGES.values.toList()
    }
}
