package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.components.motionAllowed
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

internal data class PatchFile(val path: String, val diff: String, val added: Int, val removed: Int)
internal class PatchReview(val files: List<PatchFile>) {
    val added = files.sumOf { it.added }
    val removed = files.sumOf { it.removed }
}

private val changesFiles = setOf("edit", "write", "ast_edit", "patch", "apply_patch")
private fun JSONObject.field(vararg names: String) = names.firstNotNullOfOrNull { opt(it) as? String }

/** Prefer recorded output over the request: the same patch often appears in both. */
private fun ChatItem.Tool.patch(): Pair<String, String>? {
    val output = result ?: return null
    if (output.isError) return null
    val unified = isUnifiedDiff(output.text)
    val tool = name.lowercase()
    if (!unified && tool !in changesFiles) return null
    val raw = call?.args.orEmpty().trimStart()
    val args = if (raw.startsWith('{')) try { JSONObject(raw) } catch (_: JSONException) { null } else null
    val path = args?.field("path", "file_path", "filePath", "file") ?: name
    if (unified) return path to output.text
    val input = args?.field("diff", "patch", "input") ?: raw
    if (isUnifiedDiff(input)) return path to input
    if (call?.truncated == true) return null
    if (tool == "edit" && input.startsWith("@@:open ")) return path to nativeEdits(input)
    if (args == null) return null
    val write = tool == "write"
    val after = args.field("newText", "new_string", "newString", "new_text")
        ?: args.field("content")?.takeIf { write } ?: return null
    val before = args.field("oldText", "old_string", "oldString", "old_text") ?: (if (write) "" else return null)
    fun lines(value: String) = if (value.isEmpty()) emptyList() else value.removeSuffix("\n").lines()
    return path to buildString { replacement(path, lines(before), lines(after)) }
}

private fun StringBuilder.replacement(path: String, old: List<String>, new: List<String>) {
    if (old == new) return
    appendLine("--- a/$path")
    appendLine("+++ b/$path")
    appendLine("@@ -${minOf(1, old.size)},${old.size} +${minOf(1, new.size)},${new.size} @@")
    old.forEach { append('-').appendLine(it) }
    new.forEach { append('+').appendLine(it) }
}

/** The native edit request may contain several files; insertion anchors are not deletions. */
private fun nativeEdits(input: String) = buildString {
    var path = ""
    val before = mutableListOf<String>()
    val after = mutableListOf<String>()
    var replacing = false
    fun finish() {
        if (replacing && path.isNotEmpty()) replacement(path, before, after)
        before.clear()
        after.clear()
        replacing = false
    }
    for (line in input.removeSuffix("\n").lineSequence()) when {
        line.startsWith("@@:open ") -> { finish(); path = line.drop(8).trim() }
        line == "@@:find" -> finish()
        line == "@@:rep" || line == "@@:repn" -> replacing = true
        line == "@@:before" || line == "@@:after" -> { before.clear(); replacing = true }
        line == "…" -> Unit
        replacing -> after += line
        else -> before += line
    }
    finish()
}

private class Capture {
    val diff = StringBuilder()
    var added = 0
    var removed = 0
}

internal fun patchReview(group: ChatLine.ToolGroup): PatchReview {
    val files = linkedMapOf<String, Capture>()
    for (tool in group.tools) {
        val (fallback, text) = tool.patch() ?: continue
        val rows = parseDiff(text)
        var path = fallback
        var start = 0
        var added = 0
        var removed = 0
        val source = text.lineSequence().iterator()
        fun flush(end: Int) {
            val file = if (added + removed == 0) null else files.getOrPut(path) { Capture() }
            if (file != null) {
                file.added += added
                file.removed += removed
            }
            for (i in start until end) {
                val line = source.next()
                file?.diff?.appendLine(line)
            }
            start = end
            added = 0
            removed = 0
        }
        rows.forEachIndexed { i, row -> when (row) {
            is DiffRow.Add -> added++
            is DiffRow.Del -> removed++
            is DiffRow.Meta -> when {
                row.text.startsWith("diff --git ") -> {
                    flush(i)
                    path = row.text.substringAfterLast(" b/", fallback)
                }
                row.text.startsWith("--- ") -> {
                    if (added + removed > 0) flush(i)
                    path = diffPath(row.text) ?: fallback
                }
                row.text.startsWith("+++ ") -> path = diffPath(row.text) ?: path
                else -> Unit
            }
            else -> Unit
        } }
        flush(rows.size)
    }
    return PatchReview(files.map { (path, f) -> PatchFile(path, f.diff.toString(), f.added, f.removed) })
}

/** A sibling of the disclosure, so its custom expand/collapse semantics cannot hide the button. */
@Composable
internal fun WorkHeader(group: ChatLine.ToolGroup, colors: ChatColors, disclosure: @Composable () -> Unit) {
    val review = remember(group) { patchReview(group) }
    var frozen by remember(group.key) { mutableStateOf<PatchReview?>(null) }
    frozen?.let { PatchReviewSheet(it, colors) { frozen = null } }
    if (review.files.isEmpty()) {
        disclosure()
        return
    }
    val description = stringResource(R.string.chat_patch_action, review.added, review.removed)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { disclosure() }
        Box(
            Modifier.testTag("chat:work_diff").heightIn(min = 48.dp).widthIn(min = 48.dp)
                .clickable(role = Role.Button) { frozen = review }
                .clearAndSetSemantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            Row(Modifier.background(colors.codeBg, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("+${review.added}", style = ChatType.meta.copy(color = diffTextColor(colors.done, colors.codeBg)), maxLines = 1)
                Text("−${review.removed}", style = ChatType.meta.copy(color = diffTextColor(colors.err, colors.codeBg)), maxLines = 1)
            }
        }
    }
}

@Composable
internal fun PatchReviewSheet(review: PatchReview, colors: ChatColors, dismiss: () -> Unit) {
    val list = rememberLazyListState()
    val chips = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val activeIndex by remember(list) { derivedStateOf { list.firstVisibleItemIndex } }
    val motion = motionAllowed()
    val count = review.files.size
    fun jump(index: Int) {
        scope.launch {
            if (motion) list.animateScrollToItem(index) else list.scrollToItem(index)
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.bg).safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = dismiss, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.Close, stringResource(R.string.chat_viewer_close), tint = colors.text)
                }
                Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.chat_patch_title), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, color = colors.text)
                    PatchCounts(review.added, review.removed, colors, pluralStringResource(R.plurals.chat_patch_files, count, count))
                }
                if (count > 1) {
                    IconButton(onClick = { jump(activeIndex - 1) }, enabled = activeIndex > 0, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_patch_previous))
                    }
                    IconButton(onClick = { jump(activeIndex + 1) }, enabled = activeIndex < review.files.lastIndex, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.chat_patch_next))
                    }
                }
            }
            if (count > 1) {
                LaunchedEffect(activeIndex, motion) {
                    val layout = chips.layoutInfo
                    val chip = layout.visibleItemsInfo.firstOrNull { it.index == activeIndex }
                    if (chip == null || chip.offset < 0 || chip.offset + chip.size > layout.viewportEndOffset) {
                        if (motion) chips.animateScrollToItem(activeIndex) else chips.scrollToItem(activeIndex)
                    }
                }
                LazyRow(
                    state = chips,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(review.files, key = { _, file -> file.path }) { i, file ->
                        val description = stringResource(R.string.chat_patch_counts, file.path, file.added, file.removed)
                        FilterChip(
                            selected = i == activeIndex,
                            onClick = { jump(i) },
                            label = {
                                Row(Modifier.clearAndSetSemantics { contentDescription = description },
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(file.path.substringAfterLast('/').substringAfterLast('\\'), Modifier.widthIn(max = 160.dp),
                                        maxLines = 1, overflow = TextOverflow.StartEllipsis)
                                    Text("+${file.added} −${file.removed}", maxLines = 1)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // Even a short final card must be able to reach the top for file navigation.
                val page = (maxHeight - 24.dp).coerceAtLeast(0.dp)
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(review.files, key = { _, file -> file.path }) { index, file ->
                        Box(if (index == review.files.lastIndex && count > 1) Modifier.heightIn(min = page) else Modifier) {
                            PatchCard(file, colors)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PatchCard(file: PatchFile, colors: ChatColors) {
    var open by rememberSaveable { mutableStateOf(true) }
    val state = stringResource(if (open) R.string.chat_state_expanded else R.string.chat_state_collapsed)
    val action = stringResource(if (open) R.string.chat_patch_collapse else R.string.chat_patch_expand)
    val description = stringResource(R.string.chat_patch_counts, file.path, file.added, file.removed)
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = action) { open = !open }
                    .clearAndSetSemantics {
                        heading()
                        stateDescription = state
                        contentDescription = description
                    }
                    .heightIn(min = 56.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(file.path, Modifier.weight(1f), style = ChatType.codeBar, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.StartEllipsis)
                PatchCounts(file.added, file.removed, colors)
                Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
            }
            if (open) DiffBlock(file.diff, colors, openable = false)
        }
    }
}

@Composable
private fun PatchCounts(added: Int, removed: Int, colors: ChatColors, files: String? = null) {
    val spoken = files?.let { stringResource(R.string.chat_patch_counts, it, added, removed) }
    Text(
        buildAnnotatedString {
            if (files != null) append("$files · ")
            withStyle(SpanStyle(color = diffTextColor(colors.done, colors.codeBg))) { append("+$added") }
            append(' ')
            withStyle(SpanStyle(color = diffTextColor(colors.err, colors.codeBg))) { append("−$removed") }
        },
        Modifier.background(colors.codeBg, MaterialTheme.shapes.medium).padding(horizontal = 8.dp, vertical = 3.dp)
            .clearAndSetSemantics { if (spoken != null) contentDescription = spoken },
        style = ChatType.meta, color = colors.text,
    )
}
