package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * How far the user got through an agent's `<booldeck>`: the verdicts so far (one digit per card, in
 * order; their count is the position), per open deck, so a tab switch or an app restart picks up at the
 * same card. A deck that was answered is dropped ([clear]); one that closed some other way (answered in
 * the terminal, the turn stopped) is dropped once it is [TTL_MS] old, and never more than [MAX] are kept.
 */
class DeckProgressStore internal constructor(
    private val prefs: SharedPreferences,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The verdicts saved for [key], or "" when none (or only stale ones). */
    fun get(key: String): String {
        val saved = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return ""
        return if (now() - saved.optLong("at") > TTL_MS) "" else saved.optString("codes")
    }

    /** Saves [codes] for [key]; nothing saved for an untouched deck. */
    fun put(key: String, codes: String) {
        if (codes.isEmpty()) return clear(key)
        val editor = prefs.edit().putString(key, JSONObject().put("codes", codes).put("at", now()).toString())
        val others = prefs.all.filterKeys { it != key }.mapNotNull { (k, v) ->
            (v as? String)?.let { runCatching { JSONObject(it).optLong("at") }.getOrNull() }?.let { k to it }
        }.sortedByDescending { it.second }
        others.forEachIndexed { i, (k, at) -> if (i >= MAX - 1 || now() - at > TTL_MS) editor.remove(k) }
        editor.apply()
    }

    fun clear(key: String) = prefs.edit().remove(key).apply()

    companion object {
        internal const val TTL_MS = 24L * 60 * 60 * 1000
        internal const val MAX = 32

        @Volatile
        private var instance: DeckProgressStore? = null

        fun get(context: Context): DeckProgressStore = instance ?: synchronized(this) {
            instance ?: DeckProgressStore(context.applicationContext.getSharedPreferences("deck_progress", Context.MODE_PRIVATE))
                .also { instance = it }
        }
    }
}
