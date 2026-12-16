package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReturnReadingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun returnAfterOlderHistoryRestoresPartialRowBelowHeader() {
        val lines = mutableStateOf(chatLines(List(50) { ChatItem.User("u$it", "Question $it") }))
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        compose.setContent {
            list = rememberLazyListState(13, 29)
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.height(300.dp), state = list) {
                item(key = "older") { Box(Modifier.height(32.dp)) }
                items(lines.value.size, key = { lines.value[it].key }) { Box(Modifier.height(60.dp)) }
            }
        }
        val anchor = compose.runOnIdle { requireNotNull(list.layoutInfo.readingPosition(lines.value, 1)) }
        assertEquals("u12" to -29, anchor)
        compose.runOnIdle { scope.launch { list.scrollToItem(35) } }
        compose.runOnIdle { lines.value = chatLines(listOf(ChatItem.User("old", "Older"))) + lines.value }
        compose.runOnIdle { scope.launch { list.scrollToItem(1 + lines.value.indexOfItem(anchor.first), -anchor.second) } }
        compose.runOnIdle { assertEquals(anchor, list.layoutInfo.readingPosition(lines.value, 1)) }
    }
}
