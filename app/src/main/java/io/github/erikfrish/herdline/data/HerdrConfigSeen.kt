package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Which Herdr config notice each host last told, so a change is told once
 * and never again on the next connect, while a new change is told anew.
 */
class HerdrConfigSeen internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("herdr_config_seen", Context.MODE_PRIVATE))

    /** Whether [id] is new for [nodeId]; it counts as told from now on. */
    fun firstTime(nodeId: String, id: String): Boolean {
        if (prefs.getString(nodeId, null) == id) return false
        prefs.edit().putString(nodeId, id).apply()
        return true
    }
}
