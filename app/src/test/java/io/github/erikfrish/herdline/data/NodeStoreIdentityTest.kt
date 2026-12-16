package io.github.erikfrish.herdline.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NodeStoreIdentityTest {
    private fun node(id: String, identity: String? = null, jump: String? = null) =
        Node(id = id, name = id, address = "192.0.2.1", user = "u", identityId = identity, jumpId = jump)

    private fun store(vararg nodes: Node) = NodeStore(MemoryPrefs()).apply { nodes.forEach(::upsert) }

    @Test
    fun deletingAKeyReturnsOnlyItsHostsToTheDeviceKey() {
        val s = store(node("a", "k1"), node("b", "k2"), node("c"))
        assertEquals(1, s.forgetIdentity("k1"))
        assertEquals(listOf(null, "k2", null), s.nodes.value.map { it.identityId })
    }

    @Test
    fun undoingAnImportRemovesItsNodesAndUnlinksSurvivors() {
        val s = store(node("keep", jump = "added"), node("added"), node("other"))
        s.deleteAll(setOf("added"))
        assertEquals(listOf("keep", "other"), s.nodes.value.map { it.id })
        assertEquals(null, s.get("keep")?.jumpId)
    }
}
