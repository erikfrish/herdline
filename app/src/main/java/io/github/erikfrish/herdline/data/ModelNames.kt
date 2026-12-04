package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences

/**
 * The display name each model id last had while its agent answered ("QA mock" for `qa-mock-1`). A pane
 * that cannot be reached still names its model by the id its transcript recorded; this is how Chat shows
 * the name it knew instead of the raw id. A name equal to its id carries nothing and is not kept.
 */
class ModelNames internal constructor(private val prefs: SharedPreferences) {
    fun nameOf(id: String): String? = prefs.getString(id, null)

    /** Keeps each of [names] (id to display name) that differs from what is stored. */
    fun remember(names: Map<String, String>) {
        val changed = names.filter { (id, name) -> id.isNotBlank() && name.isNotBlank() && name != id && prefs.getString(id, null) != name }
        if (changed.isEmpty()) return
        prefs.edit().also { e -> changed.forEach { (id, name) -> e.putString(id, name) } }.apply()
    }

    companion object {
        @Volatile
        private var instance: ModelNames? = null

        fun get(context: Context): ModelNames = instance ?: synchronized(this) {
            instance ?: ModelNames(context.applicationContext.getSharedPreferences("model_names", Context.MODE_PRIVATE))
                .also { instance = it }
        }
    }
}
