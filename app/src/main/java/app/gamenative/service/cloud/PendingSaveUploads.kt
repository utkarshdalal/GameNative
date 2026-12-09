package app.gamenative.service.cloud

import android.content.Context
import app.gamenative.data.GameSource

object PendingSaveUploads {
    private const val PREFS = "pending_save_uploads"
    private const val KEY = "app_ids"

    @Volatile
    private var ids: Set<String>? = null

    @Volatile
    var waiting: Boolean = false

    @Synchronized
    fun all(context: Context): Set<String> =
        ids ?: prefs(context).getStringSet(KEY, emptySet()).orEmpty().toSet().also { ids = it }

    @Synchronized
    fun add(context: Context, appId: String) = store(context, all(context) + appId)

    @Synchronized
    fun remove(context: Context, appId: String) {
        val current = all(context)
        if (appId in current) store(context, current - appId)
    }

    @Synchronized
    fun clear(context: Context) = store(context, emptySet())

    fun has(source: GameSource): Boolean = waiting && ids.orEmpty().any { source.matches(it) }

    private fun store(context: Context, value: Set<String>) {
        ids = value
        prefs(context).edit().putStringSet(KEY, value).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
