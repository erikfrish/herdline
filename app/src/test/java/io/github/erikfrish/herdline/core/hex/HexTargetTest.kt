package io.github.erikfrish.herdline.core.hex

import io.github.erikfrish.herdline.ui.session.HEX_COMPOSER_TARGET
import io.github.erikfrish.herdline.ui.session.HexTarget
import io.github.erikfrish.herdline.ui.session.HexTargetRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HexTargetTest {
    private val heard = mutableListOf<String>()
    private fun target(id: String) = HexTarget(id, id) { heard += "$id:$it" }

    @Test
    fun defaultsToComposerWhateverOpenedFirst() {
        val registry = HexTargetRegistry()
        registry.register(target("other"))
        registry.register(target(HEX_COMPOSER_TARGET))
        registry.deliver("hi")
        assertEquals(listOf("composer:hi"), heard)
    }

    @Test
    fun chosenTargetReceivesAndSwitchingMovesTheDestination() {
        val registry = HexTargetRegistry()
        registry.register(target(HEX_COMPOSER_TARGET))
        registry.register(target("notes"))
        registry.selectedId = "notes"
        registry.deliver("a")
        registry.selectedId = HEX_COMPOSER_TARGET
        registry.deliver("b")
        assertEquals(listOf("notes:a", "composer:b"), heard)
    }

    @Test
    fun closedFieldFallsBackToComposer() {
        val registry = HexTargetRegistry()
        registry.register(target(HEX_COMPOSER_TARGET))
        val close = registry.register(target("notes"))
        registry.selectedId = "notes"
        close()
        registry.deliver("late")
        assertEquals(listOf("composer:late"), heard)
        assertEquals(listOf(HEX_COMPOSER_TARGET), registry.targets.map { it.id })
    }

    @Test
    fun withoutComposerTheFirstOpenFieldTakesIt() {
        val registry = HexTargetRegistry()
        registry.register(target("a"))
        registry.register(target("b"))
        registry.selectedId = "gone"
        registry.deliver("x")
        assertEquals(listOf("a:x"), heard)
    }

    @Test
    fun staleHandleDoesNotRemoveAReplacement() {
        val registry = HexTargetRegistry()
        val old = registry.register(target("notes"))
        registry.register(target("notes"))
        old()
        assertEquals(1, registry.targets.size)
        registry.deliver("x")
        assertEquals(listOf("notes:x"), heard)
    }

    @Test
    fun nothingRegisteredDeliversNowhere() {
        val registry = HexTargetRegistry()
        registry.deliver("x")
        assertNull(registry.resolveTarget())
        assertEquals(emptyList<String>(), heard)
    }
}
