package io.github.erikfrish.herdline.data

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class NodeStoreOrderTest {
    private fun node(id: String, lastUsed: Long = 0) = Node(id = id, name = id, address = "192.0.2.1", user = "u", lastUsed = lastUsed)

    private fun NodeStore.ids() = nodes.value.map { it.id }

    private fun saved(vararg ids: String): Pair<MemoryPrefs, NodeStore> {
        val prefs = MemoryPrefs()
        val store = NodeStore(prefs)
        ids.forEach { store.upsert(node(it)) }
        return prefs to store
    }

    @Test
    fun theUsersOrderSurvivesARestart() {
        val (prefs, store) = saved("herdr", "core", "tern")
        store.reorder(listOf("tern", "herdr", "core"))
        assertEquals(listOf("tern", "herdr", "core"), NodeStore(prefs).ids())
    }

    @Test
    fun usingAHostNeverMovesIt() {
        val (prefs, store) = saved("herdr", "tern")
        store.touch(node("tern"))
        assertEquals(listOf("herdr", "tern"), store.ids())
        assertEquals(listOf("herdr", "tern"), NodeStore(prefs).ids())
    }

    @Test
    fun aNewHostGoesToTheEnd() {
        val (_, store) = saved("herdr", "core")
        store.reorder(listOf("core", "herdr"))
        store.upsert(node("tern"))
        store.upsertAll(listOf(node("lab"), node("herdr")))
        assertEquals(listOf("core", "herdr", "tern", "lab"), store.ids())
    }

    @Test
    fun aDeletedHostLeavesTheOrder() {
        val (prefs, store) = saved("herdr", "core", "tern")
        store.delete(node("core"))
        assertEquals(listOf("herdr", "tern"), store.ids())
        assertEquals(listOf("herdr", "tern"), NodeStore(prefs).ids())
    }

    @Test
    fun reorderingWhatOneListShowedLeavesTheRestInPlace() {
        // A group (or a search) showed a, c, e; the hosts between them keep their places.
        val (_, store) = saved("a", "b", "c", "d", "e")
        store.reorder(listOf("e", "a", "c"))
        assertEquals(listOf("e", "b", "a", "d", "c"), store.ids())
    }

    @Test
    fun anUpgradeKeepsTheOrderTheHostsScreenShowed() {
        // Saved before the order was the user's: the screen listed the last used first, then by name.
        val prefs = MemoryPrefs()
        val before = JSONArray()
        listOf(node("old", 10), node("new", 30), node("Beta"), node("alpha")).forEach { before.put(it.toJson()) }
        prefs.edit().putString("nodes", before.toString()).apply()
        assertEquals(listOf("new", "old", "alpha", "Beta"), NodeStore(prefs).ids())
        // Taken once: a later use no longer re-sorts it.
        NodeStore(prefs).touch(node("alpha"))
        assertEquals(listOf("new", "old", "alpha", "Beta"), NodeStore(prefs).ids())
    }
}
