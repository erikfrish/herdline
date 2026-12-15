package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R

/** The text a row shows, tools and delegated agents included, as one string per item. */
private fun ChatItem.searchText(): String = when (this) {
    is ChatItem.User -> text
    is ChatItem.Assistant -> text
    is ChatItem.Thinking -> text
    is ChatItem.Note -> text
    is ChatItem.Compaction -> summary
    is ChatItem.Marker -> text
    is ChatItem.Tool -> buildList {
        call?.let { add(it.name); add(it.intent.orEmpty()); add(it.args) } ?: add(result?.name.orEmpty())
        result?.let { add(it.text) }
        subagents.forEach { add(it.task.orEmpty()); add(it.output.orEmpty()); add(it.error.orEmpty()) }
    }.joinToString("\n")
    is ChatItem.Boundary, is ChatItem.Image -> ""
}

/** The indices in [lines] of the rows whose text holds [query], ignoring case; none for a blank query. */
fun findChatMatches(lines: List<ChatLine>, query: String): List<Int> {
    if (query.isBlank()) return emptyList()
    return lines.indices.filter { i ->
        when (val line = lines[i]) {
            is ChatLine.Single -> line.item.searchText().contains(query, ignoreCase = true)
            is ChatLine.ToolGroup -> line.steps.any { it.searchText().contains(query, ignoreCase = true) }
        }
    }
}

/** Opens what hides the [query] in [line]: the group, each matching tool, its arguments and its full output. */
internal fun revealMatch(line: ChatLine, query: String, expanded: MutableMap<String, Boolean>) {
    fun open(item: ChatItem) {
        if (item !is ChatItem.Tool || !item.searchText().contains(query, ignoreCase = true)) return
        expanded[item.key] = true
        expanded["more:" + item.key] = true
        expanded["args:" + item.key] = true
    }
    when (line) {
        is ChatLine.Single -> open(line.item)
        is ChatLine.ToolGroup -> {
            expanded[line.key] = true
            line.steps.forEach(::open)
        }
    }
}

/** The search row over the list: a field, "n/total", Previous and Next (48 dp targets), and Close. */
@Composable
fun ChatSearchBar(
    query: String,
    onQuery: (String) -> Unit,
    position: Int,
    total: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(modifier.fillMaxWidth().testTag("chat:search"), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text(stringResource(R.string.chat_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("chat:search:field"),
            )
            Text(
                "$position/$total",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("chat:search:count"),
            )
            IconButton(onPrevious, Modifier.size(48.dp).testTag("chat:search:prev"), enabled = total > 0) {
                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.chat_search_previous))
            }
            IconButton(onNext, Modifier.size(48.dp).testTag("chat:search:next"), enabled = total > 0) {
                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.chat_search_next))
            }
            IconButton(onClose, Modifier.size(48.dp).testTag("chat:search:close")) {
                Icon(Icons.Default.Close, stringResource(R.string.chat_search_close))
            }
        }
    }
}
