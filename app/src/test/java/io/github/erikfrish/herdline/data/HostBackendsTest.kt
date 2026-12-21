package io.github.erikfrish.herdline.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostBackendsTest {
    private val source = Node(
        name = "compik [herdr-core]", address = " Compik.local ", port = 2222, user = " Dev ",
        session = "work", auth = AuthMethod.Password, identityId = "identity", jumpId = "jump",
        group = "lab", color = 7, keepAlive = 45, lastUsed = 100, backendKey = Backend.HerdrCore.key,
    )

    @Test fun parsesKnownAvailableEntriesWithoutDefaultingUnknownKeys() {
        val json = """{"backends":[
            {"backend":"herdr_core","installed":true,"running":true},
            {"backend":"future","installed":true}, null, {"running":true},
            {"backend":"orca","installed":false,"running":false},
            {"backend":"tern","installed":true,"running":false}
        ]}"""
        assertEquals(
            listOf(DiscoveredBackend(Backend.HerdrCore, true, true), DiscoveredBackend(Backend.Tern, true, false)),
            parseDiscoveredBackends(json),
        )
        assertTrue(parseDiscoveredBackends("{bad").isEmpty())
        assertTrue(parseDiscoveredBackends("""{"backends":{}}""").isEmpty())
    }

    @Test fun excludesSourceAndOnlySavedOrDismissedBackendsOnThisRoute() {
        val saved = source.copy(address = "compik.local", user = "Dev", backendKey = Backend.Tern.key)
        val other = saved.copy(backendKey = Backend.OpenCode.key)
        val existing = listOf(
            saved, other.copy(port = 22), other.copy(user = "dev"), other.copy(jumpId = null),
            other.copy(address = "another.local"),
        )
        val dismissed = setOf("compik.local:2222:Dev:jump|orca", "compik.local:2222:Dev:other|opencode")
        val discovered = listOf(Backend.HerdrCore, Backend.Tern, Backend.Orca, Backend.OpenCode)
            .map { DiscoveredBackend(it, true, true) }
        val result = missingHostBackends(source, existing, discovered, dismissed)
        assertEquals(listOf(Backend.OpenCode), result.map { it.backend })
    }

    @Test fun runningFirstThenBackendOrderWithinEachGroup() {
        val discovered = listOf(
            DiscoveredBackend(Backend.Orca, true, false), DiscoveredBackend(Backend.T3Code, true, true),
            DiscoveredBackend(Backend.Herdr, true, false), DiscoveredBackend(Backend.Tern, true, true),
        )
        assertEquals(
            listOf(Backend.Tern, Backend.T3Code, Backend.Herdr, Backend.Orca),
            missingHostBackends(source, emptyList(), discovered, emptySet()).map { it.backend },
        )
    }

    @Test fun cloneKeepsSshSettingsButStartsFreshWithoutStackingTagsOrReusingNames() {
        val clone = cloneNodeForBackend(source, Backend.OpenCode, listOf(source))
        assertNotEquals(source.id, clone.id)
        assertTrue(clone.color in 0..7 && clone.color != source.color)
        assertEquals(
            source.copy(
                id = clone.id, name = "compik · OpenCode", color = clone.color, session = "default",
                backendKey = Backend.OpenCode.key, lastUsed = 0,
            ),
            clone,
        )
        val next = cloneNodeForBackend(source, Backend.OpenCode, listOf(source, clone))
        assertNotEquals(clone.id, next.id)
        assertNotEquals(clone.title, next.title)
        assertTrue(next.title.startsWith("compik · OpenCode"))
    }

    @Test fun cloneUsesHostBaseWhenSourceIsNamedAfterItsBackend() {
        val bare = source.copy(id = "t1", name = "tern", backendKey = Backend.Tern.key)
        val sibling = source.copy(id = "g1", name = "compik.home.arpa [GUI]", backendKey = Backend.HerdrCore.key)
        val withSibling = cloneNodeForBackend(bare, Backend.T3Code, listOf(bare, sibling))
        assertEquals("compik.home.arpa · T3 Code", withSibling.title)
        val alone = cloneNodeForBackend(bare, Backend.Orca, listOf(bare))
        assertEquals("Compik.local · Orca", alone.title)
        assertEquals("CT", io.github.erikfrish.herdline.ui.components.nodeInitials("compik · T3 Code"))
        assertEquals("CH", io.github.erikfrish.herdline.ui.components.nodeInitials("compik.home.arpa [GUI]"))
    }
}
