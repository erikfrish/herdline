/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: renamed to the Herdline package and identity. */
package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Why a node's route cannot be followed. */
sealed interface RouteProblem {
    data class MissingJump(val node: Node) : RouteProblem
    data class Loop(val node: Node) : RouteProblem
    data object TooLong : RouteProblem
}

/**
 * Saved nodes and the host keys the user trusted, in app-private preferences.
 * Saved passwords are secrets and live encrypted in the [Keychain] instead.
 *
 * [nodes] is in the order the user arranged the hosts in; every list of hosts follows it (see [inNodeOrder]).
 * A new node goes to the end.
 */
class NodeStore internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("nodes", Context.MODE_PRIVATE))

    private val _nodes = MutableStateFlow(load())
    val nodes: StateFlow<List<Node>> = _nodes
    private val _known = MutableStateFlow(loadKnown())
    val knownHosts: StateFlow<Map<String, String>> = _known

    private fun load(): List<Node> {
        val array = runCatching { JSONArray(prefs.getString("nodes", "[]")) }.getOrNull() ?: return emptyList()
        val nodes = List(array.length()) { Node.fromJson(array.getJSONObject(it)) }
        if (prefs.getBoolean(ORDERED, false)) return nodes
        // Before the order was the user's, the Hosts screen showed the last used first: that becomes the saved order.
        val visible = nodes.sortedWith(compareByDescending<Node> { it.lastUsed }.thenBy { it.title.lowercase() })
        write(visible)
        return visible
    }

    private fun write(nodes: List<Node>) {
        val array = JSONArray()
        nodes.forEach { array.put(it.toJson()) }
        prefs.edit().putString("nodes", array.toString()).putBoolean(ORDERED, true).apply()
    }

    private fun save(nodes: List<Node>) {
        write(nodes)
        _nodes.value = nodes
    }

    fun get(id: String?): Node? = id?.let { wanted -> _nodes.value.firstOrNull { it.id == wanted } }

    fun upsert(node: Node) {
        val nodes = _nodes.value.toMutableList()
        val index = nodes.indexOfFirst { it.id == node.id }
        if (index >= 0) nodes[index] = node else nodes += node
        save(nodes)
    }

    fun upsertAll(added: List<Node>) {
        val byId = _nodes.value.associateBy { it.id }.toMutableMap()
        added.forEach { byId[it.id] = it }
        save(_nodes.value.map { byId.getValue(it.id) } + added.filter { new -> _nodes.value.none { it.id == new.id } })
    }

    /** Removes the node; nodes that jumped through it now connect directly. */
    fun delete(node: Node) {
        save(_nodes.value.filterNot { it.id == node.id }.map { if (it.jumpId == node.id) it.copy(jumpId = null) else it })
    }

    /** Removes the nodes of [ids] (an undone import); nodes that jumped through one now connect directly. */
    fun deleteAll(ids: Set<String>) {
        if (ids.isEmpty() || _nodes.value.none { it.id in ids }) return
        save(_nodes.value.filterNot { it.id in ids }.map { if (it.jumpId in ids) it.copy(jumpId = null) else it })
    }

    /** Puts every node that signed in with key [id] back on the device key, as deleting that key does. */
    fun forgetIdentity(id: String): Int {
        val used = _nodes.value.count { it.identityId == id }
        if (used > 0) save(_nodes.value.map { if (it.identityId == id) it.copy(identityId = null) else it })
        return used
    }

    /**
     * Puts the nodes of [ids] in that order, in the places they hold now; every other node stays where it is.
     * [ids] is what one list showed (a group, a search), so moving within it never moves a node it did not show.
     */
    fun reorder(ids: List<String>) {
        val wanted = ids.toSet()
        val byId = _nodes.value.associateBy { it.id }
        val next = ids.mapNotNull { byId[it] }.iterator()
        val nodes = _nodes.value.map { if (it.id in wanted && next.hasNext()) next.next() else it }
        if (nodes != _nodes.value) save(nodes)
    }

    fun touch(node: Node) {
        get(node.id)?.let { upsert(it.copy(lastUsed = System.currentTimeMillis())) }
    }

    /** The node's jump hosts in order, then the node itself. */
    fun route(node: Node): Result<List<Node>> {
        val chain = ArrayDeque<Node>()
        var here = node
        while (true) {
            val id = here.id
            if (chain.any { it.id == id }) return Result.failure(RouteException(RouteProblem.Loop(here)))
            if (chain.size >= Node.MAX_HOPS) return Result.failure(RouteException(RouteProblem.TooLong))
            chain.addFirst(here)
            val jumpId = here.jumpId ?: break
            here = get(jumpId) ?: return Result.failure(RouteException(RouteProblem.MissingJump(here)))
        }
        return Result.success(chain.toList())
    }

    /** Nodes that may serve as [node]'s jump host without making a loop. */
    fun jumpCandidates(node: Node?): List<Node> = _nodes.value.filter { candidate ->
        candidate.id != node?.id && generateSequence(candidate) { get(it.jumpId) }.take(Node.MAX_HOPS).none { it.id == node?.id }
    }

    // Known hosts: "host:port" -> "SHA256:…", as the SSH layer names them.

    private fun loadKnown(): Map<String, String> {
        val o = runCatching { JSONObject(prefs.getString("known_hosts", null) ?: "{}") }.getOrNull() ?: return emptyMap()
        return o.keys().asSequence().associateWith { o.getString(it) }
    }

    private fun saveKnown(known: Map<String, String>) {
        prefs.edit().putString("known_hosts", JSONObject(known).toString()).apply()
        _known.value = known
    }

    fun trustedKey(hostKeyName: String): String? = _known.value[hostKeyName]

    fun trust(hostKeyName: String, fingerprint: String) = saveKnown(_known.value + (hostKeyName to fingerprint))

    fun forget(hostKeyName: String) = saveKnown(_known.value - hostKeyName)

    private companion object {
        /** Set once [nodes] holds the user's order (see [load]). */
        const val ORDERED = "ordered"
    }
}

class RouteException(val problem: RouteProblem) : Exception(problem.toString())

/** This list in the order [nodes] are saved in; an item whose node is not saved goes last, in its own order. */
fun <T> List<T>.inNodeOrder(nodes: List<Node>, id: (T) -> String): List<T> {
    val rank = HashMap<String, Int>(nodes.size).apply { nodes.forEachIndexed { i, node -> put(node.id, i) } }
    return sortedBy { rank[id(it)] ?: Int.MAX_VALUE }
}
