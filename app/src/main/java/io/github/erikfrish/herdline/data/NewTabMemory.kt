package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences
import io.github.erikfrish.herdline.core.AgentLauncher
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the New tab sheet remembers per host: the program last chosen (empty
 * for Shell) and the programs the host listed last, so the sheet opens on that
 * choice with its list already drawn, and a fresh listing only confirms it.
 */
class NewTabMemory internal constructor(private val prefs: SharedPreferences) {
    /** The kind last created with on [host]; "" for Shell, null before any. */
    fun lastKind(host: String): String? = prefs.getString("kind:$host", null)

    fun chose(host: String, kind: String?) {
        prefs.edit().putString("kind:$host", kind.orEmpty()).apply()
    }

    fun launchers(host: String): List<AgentLauncher> =
        prefs.getString("list:$host", null)?.let { runCatching { AgentLauncher.parse(it) }.getOrNull() }.orEmpty()

    fun listed(host: String, launchers: List<AgentLauncher>) {
        val list = JSONArray()
        launchers.forEach { list.put(JSONObject().put("kind", it.kind).put("label", it.label)) }
        prefs.edit().putString("list:$host", JSONObject().put("launchers", list).toString()).apply()
    }

    companion object {
        @Volatile
        private var instance: NewTabMemory? = null

        fun get(context: Context): NewTabMemory = instance ?: synchronized(this) {
            instance ?: NewTabMemory(context.applicationContext.getSharedPreferences("new_tab", Context.MODE_PRIVATE))
                .also { instance = it }
        }
    }
}

/**
 * The program the New tab sheet opens on: the one asked for when listed, else
 * the one last chosen on this host when listed ("" is Shell), else the native
 * omp, else omp (with Chat where it can be staged) when listed, else Shell (null).
 */
internal fun newTabChoice(asked: String?, last: String?, listed: List<String>): String? = when {
    asked != null && asked in listed -> asked
    last != null && (last.isEmpty() || last in listed) -> last.ifEmpty { null }
    else -> listOf("omp-native", "herdline-omp", "omp").firstOrNull { it in listed }
}
