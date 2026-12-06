package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Which Herdr config notice each host last told, so a change is told once
 * and never again on the next connect, while a new change is told anew.
 */
class HerdrConfigSeen internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("herdr_config_seen", Context.MODE_PRIVATE))

    /**
     * Runs [show] unless notice [id] was already told for [nodeId], and
     * returns its answer, or null when it was told before. It counts as told
     * only once [show] returns: one cancelled before the user saw it out (the
     * screen left or was rebuilt) is shown again next time.
     */
    suspend fun <T : Any> tell(nodeId: String, id: String, show: suspend () -> T): T? {
        if (prefs.getString(nodeId, null) == id) return null
        return show().also { prefs.edit().putString(nodeId, id).apply() }
    }
}
