package io.github.erikfrish.herdline.ui.places

import org.junit.Assert.assertEquals
import org.junit.Test

class DrawerActionsTest {
    private fun actions(tag: String, log: MutableList<String>) = DrawerActions(
        openPane = { node, pane, key -> log += "$tag open $node $pane $key" },
        prompt = { _, _ -> log += "$tag prompt" },
        pin = { node, key -> log += "$tag pin $node $key" },
        connect = { log += "$tag connect" },
        disconnect = { log += "$tag disconnect" },
        edit = { log += "$tag edit" },
        hosts = { log += "$tag hosts" },
        addHost = { log += "$tag addHost" },
        settings = { log += "$tag settings" },
    )

    /** J1: the drawer's one set of actions must act on the screen's state at the tap, not at the first composition. */
    @Test
    fun followingRunsTheCurrentActionsNotTheFirstOnes() {
        val log = mutableListOf<String>()
        var current = actions("first", log)
        val stable = DrawerActions.following { current }

        stable.openPane("n", "p1", "t:1")
        current = actions("later", log)
        stable.openPane("n", "p2", null)
        stable.pin("n", "p:2")
        stable.settings()

        assertEquals(
            listOf("first open n p1 t:1", "later open n p2 null", "later pin n p:2", "later settings"),
            log,
        )
    }
}

class AskedDetailTest {
    @org.junit.Test
    fun theHostLeadsTheQuestionSoTheSameTabOnTwoHostsTellsApart() {
        assertEquals("lab2 · rm -rf build/?", askedDetail("lab2", "rm -rf build/?"))
        assertEquals("rm -rf build/?", askedDetail(null, "rm -rf build/?"))
    }

    @org.junit.Test
    fun noQuestionLeavesTheUsualWhereLine() {
        assertEquals(null, askedDetail("lab", null))
        assertEquals(null, askedDetail("lab", "  "))
    }
}
