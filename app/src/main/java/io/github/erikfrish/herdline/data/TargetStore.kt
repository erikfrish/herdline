package io.github.erikfrish.herdline.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Switcher targets the user pinned or recently went to, per node, as the
 * switcher's row keys (`t:<tab>`, `p:<pane>`). Keys are resolved against the
 * live view every time, so a target that is gone is simply not shown, and
 * one whose ID a restarted daemon reused shows what it is now.
 */
class TargetStore(context: Context) {
    private val prefs = context.getSharedPreferences("targets", Context.MODE_PRIVATE)
    private val _pins = MutableStateFlow(load(PIN))
    private val _recent = MutableStateFlow(load(RECENT))
    val pins: StateFlow<Map<String, List<String>>> = _pins
    val recent: StateFlow<Map<String, List<String>>> = _recent
    private val _places = MutableStateFlow(prefs.all.mapNotNull { (encoded, value) ->
        if (!encoded.startsWith(PLACE) || value !is String) return@mapNotNull null
        val key = SessionKey.decode(encoded.removePrefix(PLACE)) ?: return@mapNotNull null
        val (boot, tab, pane) = value.split('\u0000').takeIf { it.size == 3 && it.none(String::isEmpty) } ?: return@mapNotNull null
        key to SessionPlace(boot, tab, pane)
    }.toMap())
    val places: StateFlow<Map<SessionKey, SessionPlace>> = _places

    private val _last = MutableStateFlow(prefs.getString(LAST, null)?.split('\u0000')?.takeIf { it.size == 2 && it[0].isNotEmpty() }?.let { LastViewed(it[0], it[1].ifEmpty { null }) })

    /** The host and pane on screen when the app was last used: where a launch opens. */
    val last: StateFlow<LastViewed?> = _last

    fun viewed(nodeId: String, pane: String?) {
        val next = LastViewed(nodeId, pane)
        if (_last.value == next) return
        prefs.edit().putString(LAST, nodeId + "\u0000" + pane.orEmpty()).apply()
        _last.value = next
    }

    /** Only a settled selection from an authoritative view becomes the next entry target. */
    fun settled(key: SessionKey, place: SessionPlace) {
        if (_places.value[key] == place) return
        prefs.edit().putString(PLACE + key.encode(), listOf(place.boot, place.tab, place.pane).joinToString("\u0000")).apply()
        _places.value = _places.value + (key to place)
    }

    private fun load(prefix: String): Map<String, List<String>> = prefs.all.mapNotNull { (key, value) ->
        if (!key.startsWith(prefix) || value !is String) return@mapNotNull null
        key.removePrefix(prefix) to value.split(SEPARATOR).filter { it.isNotEmpty() }
    }.toMap()

    fun togglePin(nodeId: String, key: String) {
        val now = _pins.value[nodeId].orEmpty()
        put(_pins, PIN, nodeId, if (key in now) now - key else now + key)
    }

    fun visited(nodeId: String, key: String) =
        put(_recent, RECENT, nodeId, recentAfter(_recent.value[nodeId].orEmpty(), key))

    /** Drops everything kept for [nodeId], as when the node is deleted. */
    fun forget(nodeId: String) {
        put(_pins, PIN, nodeId, emptyList())
        put(_recent, RECENT, nodeId, emptyList())
        val old = _places.value.keys.filter { it.nodeId == nodeId }
        prefs.edit().apply { old.forEach { remove(PLACE + it.encode()) } }.apply()
        _places.value = _places.value - old.toSet()
        if (_last.value?.nodeId == nodeId) {
            prefs.edit().remove(LAST).apply()
            _last.value = null
        }
    }

    private fun put(flow: MutableStateFlow<Map<String, List<String>>>, prefix: String, nodeId: String, keys: List<String>) {
        prefs.edit().apply {
            if (keys.isEmpty()) remove(prefix + nodeId) else putString(prefix + nodeId, keys.joinToString(SEPARATOR))
        }.apply()
        flow.value = if (keys.isEmpty()) flow.value - nodeId else flow.value + (nodeId to keys)
    }

    private companion object {
        const val PIN = "pin:"
        const val RECENT = "recent:"
        const val PLACE = "place:"
        const val LAST = "last_viewed"
        const val SEPARATOR = "\n"
    }
}

/** How many recent targets the switcher remembers per node. */
const val RECENT_LIMIT = 5

/** [recent] after visiting [key]: it moves to the front, once. */
fun recentAfter(recent: List<String>, key: String): List<String> =
    (listOf(key) + recent.filter { it != key }).take(RECENT_LIMIT)

/** Presentation/navigation only: never a draft binding or native delivery epoch. */
data class SessionPlace(val boot: String, val tab: String, val pane: String)

/** The host and pane the app was last looking at; [pane] is null while only the host was opened. */
data class LastViewed(val nodeId: String, val pane: String?)
