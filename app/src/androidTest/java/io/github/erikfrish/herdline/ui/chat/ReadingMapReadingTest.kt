package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.swipeUp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReadingMapReadingTest {
    @get:Rule
    val compose = createComposeRule()

    private val colors = ChatColors(
        Color.Black, Color.DarkGray, Color.DarkGray, Color.DarkGray, Color.DarkGray, Color.Gray, Color.Gray,
        Color.White, Color.Gray, Color.Gray, Color.Cyan, Color.Cyan, Color.Cyan, Color.Cyan, Color.Cyan, Color.Red,
        Color.Red, Color.Red, Color.Transparent,
    )

    // Every fifth line is a user turn.
    private val lines = List(100) { i ->
        val item = if (i % 5 == 0) ChatItem.User("u$i", "question $i") else ChatItem.Assistant("a$i", "reply $i", false)
        ChatLine.Single(item, Gap.Turn, false)
    }

    private lateinit var list: LazyListState

    private val jumps = mutableListOf<Int>()

    private fun setUp() {
        compose.setContent {
            list = rememberLazyListState()

            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().testTag("history"), state = list) {
                    items(lines.size) { Box(Modifier.fillMaxWidth().height(40.dp)) }
                }
                ReadingMap(lines, list, colors, Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(32.dp)) { jumps += it }
            }
        }
    }

    @Test
    fun hiddenMapTakesNoDrag() {
        setUp()
        compose.onNodeWithTag(READING_MAP_TAG).performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertTrue(jumps.isEmpty())
    }

    @Test
    fun dragWhileScrollingJumpsToAUserTurnOnRelease() {
        compose.mainClock.autoAdvance = false
        setUp()
        compose.onNodeWithTag("history").performTouchInput { swipeUp() }
        repeat(5) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithTag(READING_MAP_TAG).performTouchInput { swipeDown() }

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1, jumps.size)
        assertEquals(0, jumps.single() % 5)
        assertTrue("swipe down reaches the end: ${jumps.single()}", jumps.single() >= 80)
    }
}
