package io.github.erikfrish.herdline.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DeckProgressStoreTest {
    private var clock = 1_000L
    private val prefs = MemoryPrefs()
    private val store = DeckProgressStore(prefs) { clock }

    @Test
    fun progressIsKeptPerDeckUntilClearedOrStale() {
        store.put("a", "01")
        store.put("b", "2")
        assertEquals("01", store.get("a"))
        assertEquals("2", store.get("b"))
        store.clear("a")
        assertEquals("", store.get("a"))
        // An untouched deck saves nothing.
        store.put("b", "")
        assertEquals("", store.get("b"))
        store.put("c", "0")
        clock += DeckProgressStore.TTL_MS + 1
        assertEquals("", store.get("c"))
    }

    @Test
    fun savingDropsStaleDecksAndKeepsOnlyTheNewest() {
        store.put("old", "0")
        clock += DeckProgressStore.TTL_MS + 1
        repeat(DeckProgressStore.MAX + 5) { i ->
            clock += 1
            store.put("d$i", "1")
        }
        assertEquals(DeckProgressStore.MAX, prefs.values.size)
        assertEquals("", store.get("old"))
        assertEquals("", store.get("d0"))
        assertEquals("1", store.get("d${DeckProgressStore.MAX + 4}"))
    }
}
