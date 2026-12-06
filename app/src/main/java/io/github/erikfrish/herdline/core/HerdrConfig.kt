package io.github.erikfrish.herdline.core

import org.json.JSONObject

/**
 * What the core said about a host's Herdr config.toml on connect (see
 * `herdr_config.rs`). [id] is the same for the same change, so the UI tells
 * each change once.
 */
sealed interface HerdrConfigNotice {
    val id: String

    /** Herdline wrote [keys]; [before] and [after] are the file's sums around the write, which undo checks. */
    data class Changed(override val id: String, val keys: List<String>, val before: String, val after: String) : HerdrConfigNotice

    /** Herdline may not write the config and it lacks a setting: add [lines], inside the `[section]` table when there is one. */
    data class Needed(override val id: String, val section: String?, val lines: String) : HerdrConfigNotice

    companion object {
        fun parse(event: JSONObject): HerdrConfigNotice? {
            val id = event.optString("id").ifEmpty { return null }
            return when (event.optString("change")) {
                "changed" -> Changed(
                    id,
                    event.optJSONArray("keys")?.let { keys -> List(keys.length()) { keys.getString(it) } }.orEmpty(),
                    event.optString("before"),
                    event.optString("after"),
                )
                "needed" -> Needed(id, event.optString("section").takeUnless { event.isNull("section") || it.isEmpty() }, event.optString("lines"))
                else -> null
            }
        }
    }
}

/** How undoing a [HerdrConfigNotice.Changed] ended. */
enum class HerdrConfigUndo {
    /** The config is back and Herdr reloaded it. */
    Restored,
    /** The config is back, but no Herdr on the host could reload it. */
    RestoredNotReloaded,
    /** The user edited the config since: nothing was touched. */
    ChangedSince,
    /** No copy from before the change is left: nothing was touched. */
    NoBackup,
    /** The host could not be asked. */
    Failed,
    ;

    companion object {
        fun parse(json: String): HerdrConfigUndo = when (runCatching { JSONObject(json).optString("result") }.getOrNull()) {
            "restored" -> Restored
            "restored_not_reloaded" -> RestoredNotReloaded
            "changed_since" -> ChangedSince
            "no_backup" -> NoBackup
            else -> Failed
        }
    }
}
