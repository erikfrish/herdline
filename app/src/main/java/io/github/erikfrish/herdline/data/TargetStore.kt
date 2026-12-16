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
class TargetStore internal constructor(private val prefs: android.content.SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("targets", Context.MODE_PRIVATE))
    private val _pins = MutableStateFlow(load(PIN))
    private val _recent = MutableStateFlow(load(RECENT))
    val pins: StateFlow<Map<String, List<String>>> = _pins
    val recent: StateFlow<Map<String, List<String>>> = _recent
    private val _places = MutableStateFlow(prefs.all.mapNotNull { (encoded, value) ->
        if (!encoded.startsWith(PLACE) || value !is String) return@mapNotNull null
        val key = SessionKey.decode(encoded.removePrefix(PLACE)) ?: return@mapNotNull null
        key to (decodePlace(value) ?: return@mapNotNull null)
    }.toMap())
    val places: StateFlow<Map<SessionKey, SessionPlace>> = _places

    private val _last = MutableStateFlow(prefs.getString(LAST, null)?.split('\u0000')?.takeIf { it.size == 2 && it[0].isNotEmpty() }?.let { LastViewed(it[0], it[1].ifEmpty { null }) })

    /** The host and pane on screen when the app was last used: where a launch opens. */
    val last: StateFlow<LastViewed?> = _last

    // Explicit disconnect survives process death. A transport failure never sets this flag.
    private val _disconnected = MutableStateFlow(prefs.getStringSet(LEFT, emptySet()).orEmpty())
    val disconnected: StateFlow<Set<String>> = _disconnected

    fun setDisconnected(nodeId: String, left: Boolean) {
        val old = _disconnected.value
        if ((nodeId in old) == left) return
        updateDisconnected(if (left) old + nodeId else old - nodeId)
    }

    /** Import previews and undo must never initiate an SSH connection, even for the first host. */
    internal fun imported(ids: Collection<String>, added: Boolean) {
        val old = _disconnected.value
        updateDisconnected(if (added) old + ids else old - ids.toSet())
    }

    private fun updateDisconnected(next: Set<String>) {
        prefs.edit().putStringSet(LEFT, next).apply()
        _disconnected.value = next
    }

    fun viewed(nodeId: String, pane: String?) {
        val next = LastViewed(nodeId, pane)
        if (_last.value == next) return
        prefs.edit().putString(LAST, nodeId + "\u0000" + pane.orEmpty()).apply()
        _last.value = next
    }

    /** Only a settled selection from an authoritative view becomes the next entry target. */
    fun settled(key: SessionKey, place: SessionPlace) {
        val now = _places.value[key]
        // The chrome kept for this very pane stays; another pane's is not this one's.
        val next = if (now != null && now.tab == place.tab && now.pane == place.pane) {
            now.copy(boot = place.boot)
        } else {
            place.copy(title = null, chat = null, chatOk = null, bar = null)
        }
        if (now == next) return
        put(key, next)
    }

    /** How the settled place [pane] of [key] looked, for the next launch's first frame; nothing for a place not settled yet. */
    fun looked(key: SessionKey, pane: String, title: String, chat: Boolean, chatOk: Boolean, bar: Boolean) {
        val now = _places.value[key]?.takeIf { it.pane == pane } ?: return
        val next = now.copy(title = title, chat = chat, chatOk = chatOk, bar = bar)
        if (now == next) return
        put(key, next)
    }

    private fun put(key: SessionKey, place: SessionPlace) {
        prefs.edit().putString(PLACE + key.encode(), encodePlace(place)).apply()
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
        setDisconnected(nodeId, false)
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
        const val LEFT = "disconnected"
        const val SEPARATOR = "\n"
    }
}

/** How many recent targets the switcher remembers per node. */
const val RECENT_LIMIT = 5

/** [recent] after visiting [key]: it moves to the front, once. */
fun recentAfter(recent: List<String>, key: String): List<String> =
    (listOf(key) + recent.filter { it != key }).take(RECENT_LIMIT)

/**
 * Presentation/navigation only: never a draft binding or native delivery epoch. The rest is how the session
 * screen looked when it settled, so the next launch draws that chrome from its first frame instead of revealing
 * it once the link is up: [title] (the tab's name), [chat] (Chat, else Terminal), [chatOk] (Chat could read the
 * pane) and [bar] (a pane bar was shown under the header).
 */
data class SessionPlace(
    val boot: String, val tab: String, val pane: String,
    val title: String? = null, val chat: Boolean? = null, val chatOk: Boolean? = null, val bar: Boolean? = null,
)

private const val FIELD = "\u0000"

internal fun encodePlace(place: SessionPlace): String = listOf(
    place.boot, place.tab, place.pane, place.title.orEmpty(), flag(place.chat), flag(place.chatOk), flag(place.bar),
).joinToString(FIELD)

private fun flag(value: Boolean?) = when (value) { true -> "1"; false -> "0"; null -> "" }

private fun unflag(value: String?) = when (value) { "1" -> true; "0" -> false; else -> null }

/** The saved form of [encodePlace]; earlier versions saved the first three fields only. */
internal fun decodePlace(saved: String): SessionPlace? {
    val parts = saved.split(FIELD)
    if ((parts.size != 3 && parts.size != 7) || parts.take(3).any(String::isEmpty)) return null
    return SessionPlace(
        parts[0], parts[1], parts[2], parts.getOrNull(3)?.ifEmpty { null },
        unflag(parts.getOrNull(4)), unflag(parts.getOrNull(5)), unflag(parts.getOrNull(6)),
    )
}

/** The host and pane the app was last looking at; [pane] is null while only the host was opened. */
data class LastViewed(val nodeId: String, val pane: String?)
