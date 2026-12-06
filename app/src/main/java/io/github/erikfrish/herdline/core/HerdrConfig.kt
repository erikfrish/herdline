package io.github.erikfrish.herdline.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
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

    /** The config needs nothing from the user (they added the [Needed] lines): a request still showing goes. */
    data object Settled : HerdrConfigNotice {
        override val id = "settled"
    }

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
                "settled" -> Settled
                else -> null
            }
        }
    }
}

/**
 * Config notices not told yet, by node id. Held apart from the [Connection]
 * that got one: a reconnect or a session screen rebuilt during start-up must
 * not lose it before the user saw it.
 */
object HerdrConfigPending {
    private val _byNode = MutableStateFlow<Map<String, HerdrConfigNotice>>(emptyMap())
    val byNode: StateFlow<Map<String, HerdrConfigNotice>> = _byNode

    /** A [HerdrConfigNotice.Settled] only takes back a [HerdrConfigNotice.Needed] not told out yet; any other stays to be told. */
    fun put(nodeId: String, notice: HerdrConfigNotice) = _byNode.update {
        when {
            notice != HerdrConfigNotice.Settled -> it + (nodeId to notice)
            it[nodeId] is HerdrConfigNotice.Needed -> it - nodeId
            else -> it
        }
    }

    /** [notice] was told; a newer one that came meanwhile stays. */
    fun told(nodeId: String, notice: HerdrConfigNotice) = _byNode.update { if (it[nodeId] == notice) it - nodeId else it }
}

/** How undoing a [HerdrConfigNotice.Changed] ended. */
sealed interface HerdrConfigUndo {
    /** The config is back and Herdr reloaded it. */
    data object Restored : HerdrConfigUndo
    /** The config is back, but no Herdr on the host could reload it. */
    data object RestoredNotReloaded : HerdrConfigUndo
    /** The user edited the config since: nothing was touched; the copy from before the change stays at [backup], when there is one. */
    data class ChangedSince(val backup: String?) : HerdrConfigUndo
    /** No copy from before the change is left: nothing was touched. */
    data object NoBackup : HerdrConfigUndo
    /** The host could not be asked. */
    data object Failed : HerdrConfigUndo

    companion object {
        fun parse(json: String): HerdrConfigUndo {
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return Failed
            return when (o.optString("result")) {
                "restored" -> Restored
                "restored_not_reloaded" -> RestoredNotReloaded
                "changed_since" -> ChangedSince(o.optString("backup").takeUnless { o.isNull("backup") || it.isEmpty() })
                "no_backup" -> NoBackup
                else -> Failed
            }
        }
    }
}
