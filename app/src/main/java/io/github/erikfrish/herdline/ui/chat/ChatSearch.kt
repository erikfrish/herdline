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

/**
 * The [expanded] keys that hide [query] inside [line]: a thought, notice or summary, a tool and only the
 * parts of it that hold the text (its output, its arguments, each matching subagent and that child's output),
 * and the group or run around them.
 */
internal fun revealKeys(line: ChatLine, query: String): List<String> {
    if (query.isBlank()) return emptyList()
    fun has(text: String?) = !text.isNullOrEmpty() && text.contains(query, ignoreCase = true)
    val keys = LinkedHashSet<String>()
    // The output opens in full only when the hit lies in the lines its tail leaves out.
    fun hiddenHit(text: String?) = has(text) && !has(outputTail(text.orEmpty(), TOOL_TAIL_LINES).first)
    fun open(item: ChatItem) {
        when (item) {
            is ChatItem.Thinking, is ChatItem.Note, is ChatItem.Compaction -> if (has(item.searchText())) keys += item.key
            is ChatItem.Tool -> {
                val result = item.result?.text
                val args = item.call?.args
                val children = item.subagents.filter { has(it.task) || has(it.outputText) }
                if (has(result)) keys += item.key
                if (hiddenHit(result)) keys += "more:" + item.key
                if (has(args)) { keys += item.key; keys += "args:" + item.key }
                for (child in children) {
                    val key = "${item.key}:sub:${child.id}"
                    keys += item.key
                    keys += key
                    if (hiddenHit(child.outputText)) keys += "more:$key"
                }
            }
            else -> Unit
        }
    }
    when (line) {
        is ChatLine.Single -> open(line.item)
        is ChatLine.ToolGroup -> {
            keys += line.key
            line.steps.forEach(::open)
        }
    }
    return keys.toList()
}

/** Opens what hides the [query] in [line] ([revealKeys]). */
internal fun revealMatch(line: ChatLine, query: String, expanded: MutableMap<String, Boolean>) {
    revealKeys(line, query).forEach { expanded[it] = true }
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
