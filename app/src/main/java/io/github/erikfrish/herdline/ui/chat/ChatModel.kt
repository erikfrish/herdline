package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.Agent
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.IngressSubagent
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.MarkerKind
import io.github.erikfrish.herdline.core.ImageSource
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptImage
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.core.TranscriptTodoPhase
import io.github.erikfrish.herdline.core.TranscriptSteer
import io.github.erikfrish.herdline.core.isChatAgent
import java.text.Normalizer

/** Appends beyond this many loaded entries drop the oldest; "Load older" brings them back. */
const val MAX_LOADED_ENTRIES = 2000

/**
 * The part of one agent's session file chat has loaded: complete lines in
 * bytes [start, end), each entry once, keyed by where its line starts.
 */
data class ChatHistory(
    val identity: TranscriptIdentity,
    val start: Long,
    val end: Long,
    val entries: List<TranscriptEntry>,
    val hasOlder: Boolean = start > 0,
    /** This history began when the pane's agent changed to another session; Chat shows a divider above it (R1, C-2). */
    val newSession: Boolean = false,
    /** OMP's current todo list, from the newest page that carried one. */
    val todos: List<TranscriptTodoPhase>? = null,
    /** Claude Code's context fill, from the newest page that carried one. */
    val context: OmpContext? = null,
) {

    /**
     * This history with [page] read into it. A reset page replaces it, marked
     * [newSession] when it is another session ([sameSession]) or continues one
     * that was; a page of another agent's transcript that is not a reset is a
     * stale answer from before a switch, and is ignored.
     */
    fun merge(page: TranscriptPage, appended: Boolean): ChatHistory {
        if (page.reset) return of(page).copy(newSession = newSession || !sameSession(identity, page.identity))
        if (page.identity != identity) return this
        val byOffset = LinkedHashMap<Long, TranscriptEntry>(entries.size + page.entries.size)
        (entries + page.entries).sortedBy { it.offset }.forEach { byOffset[it.offset] = it }
        var merged = byOffset.values.toList()
        var start = minOf(start, page.start)
        var older = if (page.start <= this.start) page.hasOlder else hasOlder
        if (appended && merged.size > MAX_LOADED_ENTRIES) {
            merged = merged.takeLast(MAX_LOADED_ENTRIES)
            start = merged.first().offset
            older = true
        }
        // An older page never replaces the list a newer read already gave.
        val todos = if (page.todos != null && page.end >= end) page.todos else todos
        val context = if (page.context != null && page.end >= end) page.context else context
        return copy(start = start, end = maxOf(end, page.end), entries = merged, hasOlder = older, todos = todos, context = context)
    }

    companion object {
        fun of(page: TranscriptPage) = ChatHistory(page.identity, page.start, page.end, page.entries.sortedBy { it.offset }, page.hasOlder, todos = page.todos, context = page.context)
    }
}

/**
 * Whether [a] and [b] name one session: the same agent kind and session
 * reference. Another pid or terminal of that session (a restart that resumed
 * it) is the same session; `/new`, `/clear`, a resume or fork of another
 * session, or another agent in the pane is not.
 */
internal fun sameSession(a: TranscriptIdentity, b: TranscriptIdentity): Boolean =
    a.paneId == b.paneId && a.agent == b.agent && a.kind == b.kind && a.path == b.path

/**
 * A pane send is confirmed only by a new user turn in the exact bound
 * instance, past the pre-send history boundary. OMP's pinned editor folds
 * pasted line ends/NFC/tabs and trims on submit; compare that expected form
 * with the complete recorded text, never trim or loosely match the record.
 * Other programs keep their exact-text contract. A receipt alone, a reset,
 * a truncated block or an earlier identical message proves nothing.
 * [hashes] names each sent image whose bytes OMP keeps; a turn recording
 * other bytes in its place is someone else's. A turn of images alone, with
 * no markers and no such proof, could be anyone's: it confirms nothing.
 */
internal fun ptyTurnLanded(
    page: TranscriptPage, instance: TranscriptIdentity, before: Long, text: String, images: Int = 0, hashes: List<String?> = emptyList(),
): Boolean {
    if (page.reset || page.identity != instance || images < 0 || (text.isEmpty() && images == 0)) return false
    val expected = if (instance.agent == "omp") ompSubmittedText(text) else text
    if (expected.isEmpty() && images == 0) return false
    return page.entries.any { entry ->
        entry.offset >= before && entry.kind == TranscriptKind.Message && entry.role == "user" &&
            entry.blocks.filterIsInstance<TranscriptBlock.Text>().singleOrNull()?.let { block ->
                val recorded = entry.blocks.filterIsInstance<TranscriptBlock.Image>()
                if (block.truncated || recorded.size != images) false
                else if (recorded.zip(hashes).any { (image, hash) -> hash != null && image.source !is ImageSource.Inline && image.source != ImageSource.Blob(hash) }) false
                else if (images == 0 || instance.agent != "omp") block.text == expected
                else ompImageSubmissionMatches(block.text, expected, images, marked = true) ||
                    (block.text.isNotBlank() || recorded.map { it.source } == hashes.map { hash -> hash?.let(ImageSource::Blob) }) &&
                    ompImageSubmissionMatches(block.text, expected, images, marked = false)
            } == true
    }
}

/**
 * Only chip dimensions and the separator OMP may add after each chip can differ. [marked]: the record names every
 * chip in its text, as older OMP does; OMP 19.8.14 names none and leaves only the separator where each one stood.
 */
private fun ompImageSubmissionMatches(recorded: String, expected: String, images: Int, marked: Boolean): Boolean {
    val positioned = "[Image #1]" in expected
    var from = 0
    var at = 0
    repeat(images) { index ->
        if (positioned) {
            val label = "[Image #${index + 1}]"
            val next = expected.indexOf(label, from)
            if (next < 0 || !recorded.regionMatches(at, expected, from, next - from)) return false
            at += next - from
            from = next + label.length
        }
        if (marked) {
            val marker = OMP_IMAGE_MARKER.matchAt(recorded, at) ?: return false
            if (marker.groupValues[1].toIntOrNull() != index + 1) return false
            at = marker.range.last + 1
        }
        if (recorded.getOrNull(at) == ' ' && expected.getOrNull(from) != ' ') at++
    }
    return recorded.length - at == expected.length - from && recorded.regionMatches(at, expected, from, expected.length - from)
}

private val OMP_IMAGE_MARKER = Regex("\\[Image #([1-9][0-9]*)(?:, [1-9][0-9]*x[1-9][0-9]*)?\\]")

/** Native composer::clean, then OMP 6e48274 editor.ts:3899-3907 / :3996. */
private fun ompSubmittedText(text: String): String = Normalizer.normalize(
    text.replace("\r\n", "\n").replace('\r', '\n').filter { it == '\n' || it == '\t' || !it.isISOControl() },
    Normalizer.Form.NFC,
).replace("\t", "   ").trim { ch ->
    // ECMAScript String.trim, not Kotlin's wider Unicode whitespace set.
    ch in '\u0009'..'\u000d' || ch == ' ' || ch == '\u00a0' || ch == '\u1680' ||
        ch in '\u2000'..'\u200a' || ch == '\u2028' || ch == '\u2029' || ch == '\u202f' ||
        ch == '\u205f' || ch == '\u3000' || ch == '\uFEFF'
}

/**
 * The baseline [ptyTurnLanded] reads on from: where [instance]'s history
 * ends, from a Tail read [page] taken before the text went, or null when
 * none was read or it is another session. A Tail page always says reset
 * (its entries replace whatever chat showed, native `transcript.rs`), so
 * only the identity decides here.
 */
internal fun historyEnd(page: TranscriptPage?, instance: TranscriptIdentity): Long? =
    page?.takeIf { it.identity == instance }?.end

/**
 * What chat says the supported agent in [pane] is doing, only while the
 * same pane is live on this connection. A lost link or unknown program is
 * [AgentStatus.Unknown]; stale history never claims a Working status.
 *
 * [running] is the agent's own server answer for this exact instance (OpenCode
 * `GET /api/session/active`), null when none was read: a session it runs is
 * Working, one it doesn't run is not, and the pane's Blocked stays Blocked.
 */
fun chatStatus(connected: Boolean, pane: String, agent: Agent?, running: Boolean? = null): AgentStatus = when {
    !connected || agent == null || agent.pane != pane || !isChatAgent(agent.agent) -> AgentStatus.Unknown
    running == null || agent.status == AgentStatus.Blocked -> agent.status
    running -> AgentStatus.Working
    agent.status == AgentStatus.Working -> AgentStatus.Idle
    else -> agent.status
}


/**
 * One row of the chat list; [key] stays the same across reads. [timestamp]
 * is the entry's own time (epoch ms) when the transcript records one.
 * Immutable values: every read builds them anew, so rows compare them by
 * equality and an unchanged row skips while a reply streams below it.
 */
@androidx.compose.runtime.Immutable
sealed interface ChatItem {
    val key: String
    val timestamp: Long?

    /** [steer]: how OMP recorded a message that reached a running agent, null for an ordinary one. */
    data class User(
        override val key: String,
        val text: String,
        override val timestamp: Long? = null,
        val steer: TranscriptSteer? = null,
        /** The images the message carried, drawn with its bubble. */
        val images: List<TranscriptImage> = emptyList(),
        /** The host entry/message id for rewind, when the transcript recorded one. */
        val entryId: String? = null,
    ) : ChatItem
    /** [streaming]: the agent is still writing it (a live reply, ChatLive.kt); it is drawn as it is revealed. */
    data class Assistant(override val key: String, val text: String, val truncated: Boolean, override val timestamp: Long? = null, val streaming: Boolean = false) : ChatItem
    data class Thinking(override val key: String, val text: String, override val timestamp: Long? = null) : ChatItem
    /**
     * A tool call and, once it arrived, its result; either may be outside what is loaded. [timestamp] is the call's.
     * [images] are the result's, located on its line.
     */
    data class Tool(
        override val key: String,
        val call: TranscriptBlock.ToolCall?,
        val result: TranscriptBlock.ToolResult?,
        override val timestamp: Long? = null,
        val images: List<TranscriptImage> = emptyList(),
        /**
         * The children a `task` call spawned: one row per exact child id,
         * merged from every snapshot and settled end that names it.
         */
        val subagents: List<Subagent> = emptyList(),
    ) : ChatItem
    /** Text the agent's harness added, such as a developer or extension message. */
    data class Note(override val key: String, val role: String, val text: String, override val timestamp: Long? = null) : ChatItem
    data class Compaction(override val key: String, val summary: String, override val timestamp: Long? = null) : ChatItem
    /** Where the history shown stops: earlier turns belong to another session. */
    data class Boundary(override val key: String, override val timestamp: Long? = null) : ChatItem
    /** An image of an agent's message. */
    data class Image(override val key: String, val image: TranscriptImage, override val timestamp: Long? = null) : ChatItem
    /**
     * A stop or one plan item, worded by [kind]; [text] is the item's own, empty for a stop, a
     * failure's message for [MarkerKind.Failed]. [attempts]: how many failed attempts in a row it
     * stands for, as OMP retried them.
     */
    data class Marker(override val key: String, val kind: MarkerKind, val text: String, override val timestamp: Long? = null, val attempts: Int = 1) : ChatItem
}

/**
 * Whether the loaded [items] still lack what a reopened chat must show: the latest user question and
 * the agent's answer to it. A window with no question asks for older rows; while the agent [working]
 * and not yet answering, the previous answer counts instead. Settles by itself once the question and answer are loaded, or nothing older remains.
 */
internal fun needsOlderForLatestTurn(items: List<ChatItem>, working: Boolean, hasOlder: Boolean): Boolean {
    if (!hasOlder) return false
    val user = items.indexOfLast { it is ChatItem.User }
    if (user < 0) return true
    // During a run the last written answer may still belong to the preceding turn.
    return working && items.none { it is ChatItem.Assistant && it.text.isNotBlank() }
}

/** A row of the user's turn: their message, with the images it carried. */
val ChatItem.inUserTurn: Boolean get() = this is ChatItem.User

/**
 * The entries on the session's current branch. OMP appends every entry with
 * its parent's ID, and a branch made from an earlier message leaves the old
 * one in the file, so the branch is the ancestry of the newest entry. When
 * that walk leaves what is loaded, the older loaded entries are kept, since
 * which branch they are on is not known yet.
 */
fun currentBranch(entries: List<TranscriptEntry>): List<TranscriptEntry> {
    if (entries.none { it.parentId != null }) return entries
    val byId = entries.filter { it.id != null }.associateBy { it.id }
    var entry = entries.lastOrNull { it.id != null } ?: return entries
    val branch = mutableSetOf<String>()
    while (true) {
        entry.id?.let(branch::add)
        val parent = entry.parentId?.let(byId::get) ?: break
        // A cycle in a corrupt file ends the walk instead of looping.
        if (parent.id in branch) break
        entry = parent
    }
    val reachedRoot = entry.parentId == null
    val oldest = entry.offset
    return entries.filter { it.id == null || it.id in branch || (!reachedRoot && it.offset < oldest) }
}

/**
 * The chat rows for [entries], with each tool result paired to its call. A
 * `task` call's children are folded in per exact child id: a result's
 * `subagents` snapshot merges into the rows already there (an earlier
 * snapshot's children are kept, never discarded), and each entry's settled
 * `subagent_ends` closes exactly the rows whose id it names. There is one
 * row per id and a settled end is terminal sticky — no later snapshot
 * reopens it — and an end matching no row settles nothing at all.
 */
fun chatItems(entries: List<TranscriptEntry>): List<ChatItem> {
    val items = mutableListOf<ChatItem>()
    val calls = HashMap<String, Int>()
    // Every loaded entry's settled ends feed the pass below, not only the
    // ones the branch walk visits.
    val ends = entries.flatMapTo(mutableListOf()) { completionsOf(it.subagentEnds) }
    for (entry in currentBranch(entries)) {
        val base = entry.id ?: "@${entry.offset}"
        val at = entry.timestamp
        when (entry.kind) {
            TranscriptKind.Other -> Unit
            TranscriptKind.Compaction -> items += ChatItem.Compaction("$base:c", entry.blocks.text(), at)
            TranscriptKind.Boundary -> items += ChatItem.Boundary("$base:b")
            TranscriptKind.Message -> {
                val userImages = if (entry.role == "user") entry.blocks.filterIsInstance<TranscriptBlock.Image>().map { it.at(entry) } else emptyList()
                val first = items.size
                entry.blocks.forEachIndexed { index, block ->
                    val key = "$base:$index"
                    when (block) {
                        is TranscriptBlock.Text -> items += when (entry.role) {
                            "user" -> ChatItem.User(key, if (userImages.isEmpty()) block.text else stripImageTokens(block.text), at, entry.steer, entryId = entry.id)
                            "assistant" -> ChatItem.Assistant(key, block.text, block.truncated, at)
                            "custom" -> ChatItem.Note(key, "custom", noticeText(block.text), at)
                            else -> ChatItem.Note(key, entry.role.orEmpty(), block.text, at)
                        }
                        is TranscriptBlock.Thinking -> if (block.text.isNotBlank()) items += ChatItem.Thinking(key, block.text, at)
                        is TranscriptBlock.ToolCall -> {
                            calls[block.callId] = items.size
                            items += ChatItem.Tool(key, block, null, at)
                        }
                        is TranscriptBlock.ToolResult -> {
                            val images = block.images.map { it.at(entry) }
                            val children = subagentsOf(block.subagents)
                            val call = calls[block.callId]
                            val tool = call?.let { items[it] as? ChatItem.Tool }
                            if (call != null && tool != null) {
                                items[call] = tool.copy(result = block, images = images, subagents = mergeSubagents(tool.subagents, children))
                            } else {
                                items += ChatItem.Tool(key, null, block, at, images, children)
                            }
                        }
                        is TranscriptBlock.Image -> if (userImages.isEmpty()) items += ChatItem.Image(key, block.at(entry), at)
                        is TranscriptBlock.Marker -> items += ChatItem.Marker(key, block.kind, if (block.truncated) block.text + "…" else block.text, at)
                    }
                }
                if (userImages.isNotEmpty()) {
                    // The images ride with the message's last text; one without text is a bubble of its own.
                    val text = (first until items.size).lastOrNull { items[it] is ChatItem.User }
                    if (text != null) items[text] = (items[text] as ChatItem.User).copy(images = userImages)
                    else items += ChatItem.User("$base:img", "", at, entry.steer, userImages, entryId = entry.id)
                }
            }
        }
    }
    // The settled ends close the exact child ids they name, wherever the rows live.
    if (ends.isNotEmpty()) {
        for (at in items.indices) {
            val tool = items[at] as? ChatItem.Tool ?: continue
            if (tool.subagents.isNotEmpty()) items[at] = tool.copy(subagents = mergeSubagents(tool.subagents, emptyList(), ends))
        }
    }
    return finalFailures(items.filterNot { it is ChatItem.User && it.text.isBlank() && it.images.isEmpty() || it is ChatItem.Assistant && it.text.isBlank() || it is ChatItem.Note && it.text.isBlank() })
}

private val NOTICE_WRAPPER = Regex("""^\s*<([A-Za-z][\w-]*)>\s*([\s\S]*?)\s*</\1>\s*$""")

/**
 * A harness notice's own words: OMP wraps an extension's notice (a background job's progress or
 * result) in a tag such as `<system-notice>` meant for the model; Chat shows what is inside.
 * One wrapping nothing is no notice at all, and the row goes.
 */
internal fun noticeText(text: String): String = NOTICE_WRAPPER.matchEntire(text)?.groupValues?.get(2) ?: text.trim()

/**
 * One line for how a run's failed attempts ended: OMP retries a failed attempt within the same
 * turn, each recording its own error. Where a reply follows the last of them, the run succeeded
 * and none is shown; else the last stands for all of them, with how many there were.
 */
internal fun finalFailures(items: List<ChatItem>): List<ChatItem> {
    if (items.none { it is ChatItem.Marker && it.kind == MarkerKind.Failed }) return items
    val out = ArrayList<ChatItem>(items.size)
    var turn = ArrayList<ChatItem>()
    fun close() {
        val failed = turn.filter { it is ChatItem.Marker && it.kind == MarkerKind.Failed }
        val last = failed.lastOrNull() as ChatItem.Marker?
        val recovered = last != null && turn.subList(turn.indexOf(last) + 1, turn.size).any { it is ChatItem.Assistant }
        turn.forEach { item ->
            when {
                item !in failed -> out += item
                item === last && !recovered -> out += last.copy(attempts = failed.size)
            }
        }
        turn = ArrayList()
    }
    for (item in items) {
        if (item is ChatItem.User) close()
        turn += item
    }
    close()
    return out
}

/**
 * [items] with the ingress endpoint's live children [live] folded in: a
 * live child joins the exact tool call its `parentCallId` names, else the
 * row already holding its exact id. Live state never closes children and
 * never reopens a settled row; a live child outside every call is dropped,
 * never drawn from nothing.
 */
internal fun withLiveSubagents(items: List<ChatItem>, live: List<IngressSubagent>): List<ChatItem> {
    if (live.isEmpty()) return items
    return items.map { item ->
        if (item !is ChatItem.Tool || (item.call?.callId == null && item.subagents.isEmpty())) {
            item
        } else {
            val mine = live.filter {
                (it.parentCallId != null && it.parentCallId == item.call?.callId) ||
                    (it.parentCallId == null && item.subagents.any { held -> held.id == it.child.id })
            }
            if (mine.isEmpty()) {
                item
            } else {
                item.copy(subagents = mergeSubagents(item.subagents, subagentsOf(mine.map { it.child })))
            }
        }
    }
}

private val IMAGE_TOKEN = Regex("^(?:\\[Image #\\d+(?:, \\d+x\\d+)?\\]\\s*)+")

/** Hide redundant leading chips, but preserve numbered references inside a sentence. */
internal fun stripImageTokens(text: String): String = text.replace(IMAGE_TOKEN, "").trim()

private fun TranscriptBlock.Image.at(entry: TranscriptEntry) = TranscriptImage(entry.id, entry.offset, entry.end, part, source)

/**
 * The tool call a blocked agent is asking about, joined fail-closed: the
 * newest tool must be the one call in [items] still waiting for its result.
 * With none, or with more than one unanswered (either could be the open
 * dialog), it is null and chat names no tool.
 */
fun pendingTool(items: List<ChatItem>): TranscriptBlock.ToolCall? {
    val open = items.filter { it is ChatItem.Tool && it.call != null && it.result == null }
    val newest = items.lastOrNull { it is ChatItem.Tool }
    return (open.singleOrNull()?.takeIf { it === newest } as? ChatItem.Tool)?.call
}

/** OMP's tool for a question dialog in the terminal. */
internal const val ASK_TOOL = "ask"

private fun List<TranscriptBlock>.text(): String =
    filterIsInstance<TranscriptBlock.Text>().joinToString("\n\n") { it.text }
