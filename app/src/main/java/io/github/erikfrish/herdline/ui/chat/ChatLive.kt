package io.github.erikfrish.herdline.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.erikfrish.herdline.core.LiveReply
import io.github.erikfrish.herdline.core.LiveToolRun
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.ui.components.motionAllowed
import kotlinx.coroutines.flow.first
import kotlin.math.ceil

/**
 * The reply an OMP is writing, drawn as it grows (the host's watch relays it, `watch.rs`), until
 * the history read has the finished message. A reply that ended stays this long while no read
 * shows it yet (one that was cut off before OMP saved it then goes), so nothing blinks out
 * between the two.
 */
internal const val LIVE_HOLD_MS = 5_000L

/** Live replies Chat keeps at once: the one being written and the few just before it. */
private const val HELD_MAX = 4

/** One live reply Chat draws, and when it ended (null while it is being written). */
internal data class HeldReply(val reply: LiveReply, val endedAt: Long?)

/**
 * [held] with [update]: the reply it names takes its new state; any other one ended (a new message
 * starts after the last one ended). One seen only once finished is not drawn: the history has it,
 * or will at once. An update without a message (the endpoint closed) ends them all. A message whose
 * tool calls still run has not ended yet: OMP runs them after it wrote it, so its hold starts when
 * the last one ends.
 */
internal fun heldReplies(held: List<HeldReply>, update: LiveReply, now: Long): List<HeldReply> {
    val ts = update.ts ?: return endedReplies(held, now)
    val known = held.indexOfFirst { it.reply.ts == ts }
    val running = update.tools.any { it.state == LiveToolRun.State.Running }
    if (known < 0 && update.ended && !running) return endedReplies(held, now)
    val out = held.mapTo(ArrayList(held.size + 1)) { if (it.reply.ts != ts && it.endedAt == null) it.copy(endedAt = now) else it }
    val endedAt = if (running || !update.ended) null else (out.getOrNull(known)?.endedAt ?: now)
    if (known >= 0) out[known] = HeldReply(update, endedAt)
    else out += HeldReply(update, endedAt)
    return out.takeLast(HELD_MAX)
}

/** [held] with every reply ended, as when the watch stops telling more. */
internal fun endedReplies(held: List<HeldReply>, now: Long): List<HeldReply> =
    if (held.all { it.endedAt != null }) held else held.map { if (it.endedAt == null) it.copy(endedAt = now) else it }

/** [held] without the replies that ended [LIVE_HOLD_MS] or more ago. */
internal fun prunedReplies(held: List<HeldReply>, now: Long): List<HeldReply> =
    held.filter { it.endedAt == null || now - it.endedAt < LIVE_HOLD_MS }

/** The key a live reply's block [index] has, and the history's rows of that message take once it lands. */
internal fun liveKey(ts: Long, index: String): String = "live:$ts:$index"

/** The rows of one message, as the history will show it: the same indexes, blank ones left out. */
internal fun liveItems(reply: LiveReply): List<ChatItem> {
    val ts = reply.ts ?: return emptyList()
    return reply.blocks.mapIndexedNotNull { index, block ->
        val key = liveKey(ts, index.toString())
        when (block) {
            is TranscriptBlock.Text -> ChatItem.Assistant(key, block.text, block.truncated, ts, streaming = !reply.ended).takeIf { block.text.isNotBlank() }
            is TranscriptBlock.Thinking -> ChatItem.Thinking(key, block.text, ts).takeIf { block.text.isNotBlank() }
            is TranscriptBlock.ToolCall -> ChatItem.Tool(key, block, null, ts)
            else -> null
        }
    }
}

/**
 * [items] with the live replies [held] drawn after them, and the history's rows of every message
 * Chat ever drew live ([shown], by timestamp) keyed as its live rows were ([liveKey]): when the
 * finished message lands it takes the very rows the live one had, so nothing fades, moves or
 * shows twice. A reply whose message the history has is not drawn. Only the first entry with a
 * timestamp takes its keys; another with the same keeps its own, so no key repeats.
 */
internal fun withLiveReplies(items: List<ChatItem>, held: List<HeldReply>, shown: Set<Long>): List<ChatItem> {
    if (shown.isEmpty()) return items
    val owners = HashMap<Long, String>()
    val landed = HashSet<Long>()
    val keyed = items.map { item ->
        val ts = item.timestamp
        if (ts == null || ts !in shown || !item.ofReply) return@map item
        val base = item.key.substringBeforeLast(':')
        if (owners.getOrPut(ts) { base } != base) return@map item
        landed += ts
        item.withKey(liveKey(ts, item.key.substringAfterLast(':')))
    }
    val live = held.filter { it.reply.ts != null && it.reply.ts !in landed }
    return if (live.isEmpty()) keyed else keyed + live.flatMap { liveItems(it.reply) }
}

/**
 * Whether a live reply must wait: the history [items] still ends on the turn before ([ChatItem.Assistant] is a turn's last
 * row), so the message it answers is not read yet, and drawn now the reply would stand above it and then jump.
 */
internal fun awaitsPrompt(items: List<ChatItem>, held: List<HeldReply>): Boolean {
    val last = items.lastOrNull() as? ChatItem.Assistant ?: return false
    return held.any { one -> one.reply.ts != null && items.none { it.timestamp == one.reply.ts } && one.reply.ts != last.timestamp }
}

/** The longest a live reply waits for its prompt ([awaitsPrompt]): a turn may have none. */
internal const val PROMPT_WAIT_MS = 1_200L

/** A row an assistant message makes: its text, thinking, tool calls, images and stop. */
private val ChatItem.ofReply: Boolean
    get() = this is ChatItem.Assistant || this is ChatItem.Thinking || this is ChatItem.Marker || this is ChatItem.Image ||
        this is ChatItem.Tool && call != null

private fun ChatItem.withKey(key: String): ChatItem = when (this) {
    is ChatItem.Assistant -> copy(key = key)
    is ChatItem.Thinking -> copy(key = key)
    is ChatItem.Tool -> copy(key = key)
    is ChatItem.Marker -> copy(key = key)
    is ChatItem.Image -> copy(key = key)
    is ChatItem.User -> copy(key = key)
    is ChatItem.Note -> copy(key = key)
    is ChatItem.Compaction -> copy(key = key)
    is ChatItem.Boundary -> copy(key = key)
}

/** The longest a character that arrived waits to be shown. */
internal const val REVEAL_LAG_MS = 200f
/** A backlog this long shows at once: the reader is not watching it type. */
internal const val REVEAL_SNAP = 8 * 1024
/** A token with no space in this many characters (a path, an address) is revealed by character. */
private const val WORD_MAX = 24

/**
 * How far into [text] the next frame shows, from [shown], [frameMs] after the last one: at least
 * two characters, a sixth of what waits, and enough that nothing waits past [REVEAL_LAG_MS].
 * The cut lands after a space (whole words), never inside a character cluster, and holds back the
 * word still being written. A backlog over
 * [REVEAL_SNAP] shows at once.
 */
internal fun nextReveal(text: String, shown: Int, frameMs: Float): Int {
    val backlog = text.length - shown
    if (backlog <= 0 || backlog > REVEAL_SNAP) return text.length
    val dt = frameMs.coerceIn(1f, 64f)
    // Normalized to native display refresh (60 Hz / 120 Hz): smooth catch-up per VSync frame.
    val step = maxOf(1, ceil(backlog * (dt / 16f) / 6f).toInt(), ceil(backlog * dt / REVEAL_LAG_MS).toInt())
    var end = minOf(text.length, shown + step)
    if (end < text.length && !text[end - 1].isWhitespace()) {
        val space = (end until minOf(text.length, end + WORD_MAX)).firstOrNull { text[it].isWhitespace() }
        end = when {
            space != null -> space + 1
            // The word runs on past what came: it waits for the rest, unless nothing else is left to show.
            end + WORD_MAX > text.length -> (text.lastIndexOf(' ', end - 1) + 1).takeIf { it > shown } ?: text.length
            else -> end
        }
    }
    end = syntaxSafeCut(text, shown, end)
    while (end in 1 until text.length && joins(text, end)) end++
    return end
}

/**
 * Avoids stopping inside an inline markdown link `[label](url)`, inline code span `` `...` ``,
 * or `$math$` span when its closing delimiter is already in [text], so raw syntax never flashes.
 */
private fun syntaxSafeCut(text: String, shown: Int, candidate: Int): Int {
    if (candidate >= text.length) return candidate
    val lineStart = text.lastIndexOf('\n', candidate - 1) + 1
    var i = lineStart
    var inCode = false
    var inMath = false
    var linkBracket = -1
    var linkParen = -1
    while (i < candidate) {
        val ch = text[i]
        when {
            ch == '\\' -> i++
            ch == '`' -> inCode = !inCode
            inCode -> Unit
            ch == '$' -> {
                if (i + 1 < text.length && text[i + 1] == '$') i++
                inMath = !inMath
            }
            inMath -> Unit
            ch == '[' -> linkBracket = i
            ch == ']' && linkBracket >= 0 && i + 1 < text.length && text[i + 1] == '(' -> {
                linkParen = i + 1
                i++
            }
            ch == ')' && linkParen >= 0 -> { linkBracket = -1; linkParen = -1 }
            ch == ']' -> linkBracket = -1
        }
        i++
    }
    val spanEnd = when {
        linkParen >= 0 -> text.indexOf(')', candidate).takeIf { it >= 0 }?.plus(1)
        inCode -> text.indexOf('`', candidate).takeIf { it >= 0 && it - candidate <= 48 }?.plus(1)
        inMath -> text.indexOf('$', candidate).takeIf { it >= 0 && it - candidate <= 48 }?.let { idx ->
            if (idx + 1 < text.length && text[idx + 1] == '$') idx + 2 else idx + 1
        }
        else -> null
    }
    return when {
        spanEnd != null && spanEnd <= text.length -> spanEnd
        linkParen >= 0 && linkBracket > shown -> linkBracket
        else -> candidate
    }
}

/** Whether a cut before [at] would split the character cluster around it. */
private fun joins(text: String, at: Int): Boolean {
    val next = text[at]
    val type = Character.getType(next)
    return Character.isLowSurrogate(next) || next == '\u200D' || text[at - 1] == '\u200D' || next in '\uFE00'..'\uFE0F' ||
        type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt() ||
        // A skin tone (U+1F3FB..U+1F3FF) belongs to the emoji before it.
        next == '\uD83C' && text.getOrNull(at + 1)?.let { it in '\uDFFB'..'\uDFFF' } == true
}

/**
 * The text of each live reply row being written, by its key: updated on every relayed change and
 * read only by that row, so a growing reply recomposes its own row and never the history list
 * ([liveShape]).
 */
internal val LocalLiveText = staticCompositionLocalOf<Map<String, String>> { emptyMap() }

/** Whether a finger is on the list: a reply being revealed shows all that came at once while it is. */
internal val LocalRevealSnap = staticCompositionLocalOf { { false } }

/**
 * [held] as the list draws it while replies are written: their text and tool runs left out
 * ([liveTexts] carries them), so a change of text or of a tool's output alone leaves this equal
 * and the list untouched. A reply that ended keeps its text: it is the row's last change.
 */
internal fun liveShape(held: List<HeldReply>): List<HeldReply> = held.map { one ->
    one.copy(
        reply = one.reply.copy(
            rev = 0,
            tools = emptyList(),
            blocks = if (one.reply.ended) one.reply.blocks else one.reply.blocks.map { if (it is TranscriptBlock.Text && it.text.isNotBlank()) it.copy(text = LIVE_TEXT) else it },
        ),
    )
}

/** The text of every row of [held] still being written, by its key; and every tool run, by [liveToolKey]. */
internal fun liveTexts(held: List<HeldReply>): Map<String, String> = buildMap {
    for (one in held) {
        for (run in one.reply.tools) put(liveToolKey(run.callId), liveToolText(run))
        val ts = one.reply.ts ?: continue
        if (one.reply.ended) continue
        one.reply.blocks.forEachIndexed { index, block -> if (block is TranscriptBlock.Text) put(liveKey(ts, index.toString()), block.text) }
    }
}

/** Where [LocalLiveText] holds the run of the tool call [callId] ([liveToolText]). */
internal fun liveToolKey(callId: String): String = "tool:$callId"

/** A tool run as [LocalLiveText] holds it: its state's letter, then its output. */
internal fun liveToolText(run: LiveToolRun): String = when (run.state) {
    LiveToolRun.State.Running -> "r"
    LiveToolRun.State.Done -> "d"
    LiveToolRun.State.Error -> "e"
} + run.out

/** The run [text] ([liveToolText]) holds for the call [callId]; null for none. */
internal fun liveToolRun(callId: String, text: String?): LiveToolRun? {
    val state = when (text?.firstOrNull()) {
        'r' -> LiveToolRun.State.Running
        'd' -> LiveToolRun.State.Done
        'e' -> LiveToolRun.State.Error
        else -> return null
    }
    return LiveToolRun(callId, state, text.substring(1), null)
}

/** What a live row's item says until its own text is read: never drawn ([LocalLiveText] has it). */
private const val LIVE_TEXT = "\u2026"

/**
 * [text] as far as it is revealed while [streaming]: each frame shows a little more ([nextReveal]),
 * so a reply that arrives in bursts reads as it is typed. Only the caller recomposes per frame, and
 * no frame is asked for while nothing waits. A finger on the list ([LocalRevealSnap]) shows all
 * that came at once. Not streaming, with reduced motion, or a reply rewritten shorter, it is the whole text at once.
 */
@Composable
internal fun revealed(text: String, streaming: Boolean): String {
    val reduced = !motionAllowed()
    val snap = LocalRevealSnap.current
    var shown by remember { mutableIntStateOf(text.length) }
    val target by rememberUpdatedState(text)
    LaunchedEffect(streaming, reduced) {
        if (!streaming || reduced) return@LaunchedEffect
        while (true) {
            snapshotFlow { target.length > shown }.first { it }
            var last = withFrameNanos { it }
            while (shown < target.length) {
                withFrameNanos { now ->
                    shown = if (snap()) target.length else nextReveal(target, shown, (now - last) / 1_000_000f)
                    last = now
                }
            }
        }
    }
    return if (!streaming || reduced || shown >= text.length) text else text.substring(0, shown)
}

/**
 * The open end of a reply being written, made to read as it will once finished: an unclosed
 * code span, bold, italic or strike-through is closed, a link still being written shows as its
 * label, and a list, quote, table or heading mark alone on the last line waits for its text.
 * Text inside an open code fence is left as it is.
 */
internal fun healed(text: String): String {
    var fenced = false
    for (line in text.lineSequence()) {
        val mark = line.trimStart()
        if (mark.startsWith("```") || mark.startsWith("~~~")) fenced = !fenced
    }
    if (fenced) return text
    val start = text.lastIndexOf('\n') + 1
    val last = text.substring(start)
    if (LONE_MARK.matches(last)) return text.substring(0, start)
    var line = PARTIAL_LINK.replace(last) { "[" + it.groupValues[1] + "]()" }
    // Only the text after a list or quote mark: its `*` is no emphasis.
    val body = line.replaceFirst(LINE_MARK, "")
    var ticks = 0
    var bold = 0
    var strike = 0
    var single = 0
    var math = 0
    var displayMath = 0
    var i = 0
    while (i < body.length) {
        when {
            body[i] == '\\' -> i++
            body[i] == '`' -> ticks++
            ticks % 2 == 1 -> Unit
            body.startsWith("$$", i) -> { displayMath++; i++ }
            body[i] == '$' && (i == 0 || !body[i - 1].isLetterOrDigit()) && (i + 1 >= body.length || !body[i + 1].isWhitespace()) -> math++
            body.startsWith("**", i) -> { bold++; i++ }
            body.startsWith("~~", i) -> { strike++; i++ }
            body[i] == '*' -> single++
        }
        i++
    }
    if (ticks % 2 == 1) line += "`"
    if (displayMath % 2 == 1) line += "$$"
    else if (math % 2 == 1) line += "$"
    if (single % 2 == 1) line += "*"
    if (bold % 2 == 1) line += "**"
    if (strike % 2 == 1) line += "~~"
    return if (line == last) text else text.substring(0, start) + line
}

private val LONE_MARK = Regex("^\\s*(#{1,6}|[-*+>|]|\\d{1,3}[.)])\\s*$")
private val PARTIAL_LINK = Regex("\\[([^\\[\\]]*)]\\([^)]*$")
private val LINE_MARK = Regex("^\\s*(([-*+]|\\d{1,3}[.)])\\s+|(>\\s*)+)")
