package io.github.erikfrish.herdline.data

import io.github.erikfrish.herdline.core.ChatFormAnswer
import io.github.erikfrish.herdline.core.ImageSource
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptEntry
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptKind
import io.github.erikfrish.herdline.core.TranscriptPage
import io.github.erikfrish.herdline.core.TranscriptSteer
import io.github.erikfrish.herdline.core.TranscriptSubagent
import io.github.erikfrish.herdline.core.TranscriptSubagentEnd
import io.github.erikfrish.herdline.core.TranscriptTodoPhase
import io.github.erikfrish.herdline.core.TranscriptUsage
import io.github.erikfrish.herdline.ui.chat.sameSession
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One pane's Chat on one saved node and Herdr session; the daemon boot is stored inside, since a cold start does not know it yet. */
data class PageKey(val nodeId: String, val session: String, val pane: String) {
    internal val file: String get() = UUID.nameUUIDFromBytes("$nodeId\u0000$session\u0000$pane".toByteArray()).toString() + ".json"
}

/**
 * The last history page Chat showed for a pane, as saved: [boot] is the daemon boot it was read
 * under, [savedAt] when. [page] is a reset page, so `ChatHistory.of(page)` starts Chat from it with
 * the same entry offsets (item keys) the live read will bring.
 */
data class CachedPage(val boot: String, val savedAt: Long, val page: TranscriptPage) {
    /**
     * Whether a live read under [boot] of [identity] continues this page: the same daemon boot
     * (pane ids are reused across boots) and the same agent session. When not, Chat drops the
     * cached page instead of merging it, so it is never shown as current.
     */
    fun continuedBy(boot: String, identity: TranscriptIdentity): Boolean =
        this.boot == boot && sameSession(page.identity, identity)
}

/**
 * Instant open (B1): the last ≤ [maxEntries] history entries per pane, at most [maxBytes] encoded,
 * for at most [maxPanes] panes (least recently used goes first), in app-private [dir]. Writes for one
 * pane come at most every [spacingMs]; the newest one waiting is written when that time is up.
 *
 * [load] is synchronous (one small file) so Chat can draw the page on its first frame. Every write
 * runs through [later] (a background thread). A file of another [VERSION], or one that does not parse, is deleted and reads as none.
 */
class PageCache(
    private val dir: File,
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxBytes: Int = MAX_BYTES,
    private val maxPanes: Int = MAX_PANES,
    private val spacingMs: Long = SPACING_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val later: (delayMs: Long, run: () -> Unit) -> Unit = { delay, run -> IO.schedule(run, delay, TimeUnit.MILLISECONDS) },
) {
    private class Pending(
        val key: PageKey,
        val boot: String,
        val identity: TranscriptIdentity,
        val entries: List<TranscriptEntry>,
        val hasOlder: Boolean,
        val todos: List<TranscriptTodoPhase>?,
        val context: OmpContext?,
    )

    private val lock = Any()
    private val written = HashMap<PageKey, Long>()
    private val pending = HashMap<PageKey, Pending>()

    /** File names, least recently used first; read from disk on first use. */
    private var order: MutableList<String>? = null

    /** The page saved for [key], or null. Marks [key] as just used. */
    fun load(key: PageKey): CachedPage? = synchronized(lock) {
        val file = File(dir, key.file)
        if (!file.exists()) return null
        val cached = try {
            decode(JSONObject(file.readText()), key)
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
        if (cached == null) {
            drop(key.file)
        } else {
            touch(key.file)
        }
        cached
    }

    /**
     * Chat showed [entries] of [identity] under [boot] for [key]: saved off the calling thread,
     * at most once per [spacingMs], the latest call winning.
     */
    fun record(
        key: PageKey,
        boot: String,
        identity: TranscriptIdentity,
        entries: List<TranscriptEntry>,
        hasOlder: Boolean,
        todos: List<TranscriptTodoPhase>? = null,
        context: OmpContext? = null,
    ) {
        val delay = synchronized(lock) {
            val first = pending.put(key, Pending(key, boot, identity, entries, hasOlder, todos, context)) == null
            if (!first) return
            ((written[key] ?: Long.MIN_VALUE / 2) + spacingMs - clock()).coerceAtLeast(0)
        }
        later(delay) { flush(key) }
    }

    /** Writes [key]'s waiting page now; for tests and for the schedule. */
    internal fun flush(key: PageKey) {
        synchronized(lock) {
            val next = pending.remove(key) ?: return
            bounded(next.identity, next.entries, next.hasOlder, next.todos, next.context)?.let { write(next.key, next.boot, it) }
            written[key] = clock()
        }
    }

    /** Forgets every page of [nodeId]: its host was deleted. */
    fun forgetNode(nodeId: String) = synchronized(lock) {
        pending.keys.removeAll { it.nodeId == nodeId }
        written.keys.removeAll { it.nodeId == nodeId }
        val names = order().toList()
        for (name in names) {
            val json = try { JSONObject(File(dir, name).readText()) } catch (e: Exception) { null }
            if (json == null || json.optString("node") == nodeId) drop(name)
        }
    }

    /** Forgets every page. */
    fun clear() = synchronized(lock) {
        pending.clear()
        written.clear()
        order().toList().forEach(::drop)
        File(dir, INDEX).delete()
    }

    /**
     * The page as saved: the newest [maxEntries] entries, then fewer until it encodes within
     * [maxBytes]; null when not even the newest entry fits. Dropping any entry marks it [hasOlder].
     */
    internal fun bounded(
        identity: TranscriptIdentity,
        entries: List<TranscriptEntry>,
        hasOlder: Boolean,
        todos: List<TranscriptTodoPhase>?,
        context: OmpContext?,
    ): TranscriptPage? {
        val sorted = entries.sortedBy { it.offset }
        var kept = sorted.takeLast(maxEntries)
        val sizes = kept.map { it.wire().toString().toByteArray().size + 1 }
        val fixed = 512 + identity.toJson().toString().toByteArray().size
        var total = fixed + sizes.sum()
        var from = 0
        while (total > maxBytes && from < kept.size) total -= sizes[from++]
        kept = kept.drop(from)
        if (kept.isEmpty()) return null
        val older = hasOlder || kept.size < sorted.size
        return TranscriptPage(identity, reset = true, size = kept.last().end, start = kept.first().offset, end = kept.last().end, entries = kept, hasOlder = older, todos = todos, context = context)
    }

    private fun write(key: PageKey, boot: String, page: TranscriptPage) {
        dir.mkdirs()
        val json = JSONObject()
            .put("v", VERSION)
            .put("node", key.nodeId)
            .put("session", key.session)
            .put("pane", key.pane)
            .put("boot", boot)
            .put("saved", clock())
            .put("identity", page.identity.toJson())
            .put("start", page.start)
            .put("end", page.end)
            .put("has_older", page.hasOlder)
            .put("entries", JSONArray(page.entries.map { it.wire() }))
        page.todos?.let { todos ->
            json.put("todos", JSONArray(todos.map { phase -> JSONObject().put("name", phase.name).put("tasks", JSONArray(phase.tasks.map { JSONObject().put("content", it.content).put("status", it.status) })) }))
        }
        page.context?.let { c ->
            json.put("context", JSONObject().apply {
                c.tokens?.let { put("tokens", it) }
                c.contextWindow?.let { put("contextWindow", it) }
                c.percent?.let { put("percent", it) }
            })
        }
        val tmp = File(dir, key.file + ".tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(File(dir, key.file))
        touch(key.file)
        val names = order()
        while (names.size > maxPanes) drop(names.first())
    }

    private fun decode(json: JSONObject, key: PageKey): CachedPage? {
        if (json.optInt("v") != VERSION) return null
        if (json.optString("node") != key.nodeId || json.optString("session") != key.session || json.optString("pane") != key.pane) return null
        // The page's own wire shape, so the core's parser reads it exactly as a live read.
        val wire = JSONObject()
            .put("identity", json.getJSONObject("identity"))
            .put("reset", true)
            .put("size", json.getLong("end"))
            .put("start", json.getLong("start"))
            .put("end", json.getLong("end"))
            .put("has_older", json.getBoolean("has_older"))
            .put("entries", json.getJSONArray("entries"))
        json.optJSONArray("todos")?.let { wire.put("todos", it) }
        json.optJSONObject("context")?.let { wire.put("context", it) }
        val page = TranscriptPage.parse(wire.toString())
        return CachedPage(json.getString("boot"), json.getLong("saved"), page)
    }

    private fun order(): MutableList<String> = order ?: run {
        val index = File(dir, INDEX)
        val saved = try {
            JSONArray(index.readText()).let { a -> (0 until a.length()).map(a::getString) }
        } catch (e: Exception) {
            emptyList()
        }
        // Files the index lost still count, oldest first.
        val onDisk = dir.listFiles { f -> f.name.endsWith(".json") && f.name != INDEX }.orEmpty().map { it.name }.toSet()
        (onDisk.filterNot { it in saved } + saved.filter { it in onDisk }).toMutableList().also { order = it }
    }

    private fun touch(name: String) {
        val names = order()
        names.remove(name)
        names.add(name)
        saveIndex()
    }

    private fun drop(name: String) {
        File(dir, name).delete()
        order().remove(name)
        saveIndex()
    }

    private fun saveIndex() {
        if (!dir.exists()) return
        File(dir, INDEX).writeText(JSONArray(order()).toString())
    }

    companion object {
        const val VERSION = 1
        const val MAX_ENTRIES = 60
        const val MAX_BYTES = 256 * 1024
        const val MAX_PANES = 32
        const val SPACING_MS = 2_000L

        /** Chat shows its Cached mark only when no live read replaced the saved page by then. */
        const val CACHED_MARK_MS = 1_500L
        private const val INDEX = "index.lru"

        /** One thread for every cache's writes. */
        private val IO = Executors.newSingleThreadScheduledExecutor { Thread(it, "page-cache").apply { isDaemon = true } }
    }
}

/** [this] in the transcript wire shape [TranscriptEntry.parse] reads. */
internal fun TranscriptEntry.wire(): JSONObject = JSONObject().also { j ->
    id?.let { j.put("id", it) }
    parentId?.let { j.put("parent_id", it) }
    j.put("offset", offset).put("end", end)
    j.put("kind", when (kind) {
        TranscriptKind.Message -> "message"
        TranscriptKind.Compaction -> "compaction"
        TranscriptKind.Boundary -> "boundary"
        TranscriptKind.Other -> "other"
    })
    role?.let { j.put("role", it) }
    j.put("blocks", JSONArray(blocks.map { it.wire() }))
    timestamp?.let { j.put("timestamp", it) }
    usage?.let { j.put("usage", it.wire()) }
    stopReason?.let { j.put("stop_reason", it) }
    steer?.let { j.put("steer", if (it == TranscriptSteer.Steering) "steering" else "live") }
    if (subagentEnds.isNotEmpty()) j.put("subagent_ends", JSONArray(subagentEnds.map { it.wire() }))
    model?.let { j.put("model", it) }
    provider?.let { j.put("provider", it) }
}

private fun TranscriptUsage.wire(): JSONObject = JSONObject()
    .put("input", input).put("output", output).put("total_tokens", totalTokens)
    .put("cost", cost ?: JSONObject.NULL)
    .apply {
        cacheRead?.let { put("cache_read", it) }
        cacheWrite?.let { put("cache_write", it) }
        durationMs?.let { put("duration_ms", it) }
        ttftMs?.let { put("ttft_ms", it) }
    }

private fun TranscriptSubagentEnd.wire(): JSONObject = JSONObject().put("id", id).put("status", status).apply { durationMs?.let { put("durationMs", it) } }

private fun TranscriptSubagent.wire(): JSONObject = JSONObject().put("id", id).put("status", status).apply {
    agent?.let { put("agent", it) }
    type?.let { put("type", it) }
    task?.let { put("task", it) }
    stage?.let { put("stage", it) }
    output?.let { put("output", it) }
    error?.let { put("error", it) }
    durationMs?.let { put("durationMs", it) }
    requests?.let { put("requests", it) }
    exitCode?.let { put("exitCode", it) }
}

private fun ChatFormAnswer.wire(): JSONObject = JSONObject().put("name", name).put("question", question).put("answer", answer)
    .put("options", JSONArray(options.map { JSONObject().put("label", it.label).put("selected", it.selected) }))

private fun ImageSource.wire(): JSONObject = when (this) {
    is ImageSource.Inline -> JSONObject().put("kind", "inline").put("bytes", bytes)
    is ImageSource.Blob -> JSONObject().put("kind", "blob").put("hash", hash)
    ImageSource.Unreadable -> JSONObject().put("kind", "none")
}

private fun TranscriptBlock.wire(): JSONObject = when (this) {
    is TranscriptBlock.Text -> JSONObject().put("type", "text").put("text", text).put("truncated", truncated)
    is TranscriptBlock.Thinking -> JSONObject().put("type", "thinking").put("text", text).put("truncated", truncated)
    is TranscriptBlock.ToolCall -> JSONObject().put("type", "tool_call").put("call_id", callId).put("name", name).put("args", args)
        .put("truncated", truncated).apply { intent?.let { put("intent", it) } }
    is TranscriptBlock.ToolResult -> JSONObject().put("type", "tool_result").put("call_id", callId).put("name", name).put("text", text)
        .put("is_error", isError).put("truncated", truncated).put("timed_out", timedOut)
        .put("images", JSONArray(images.map { it.wire() }))
        .put("answers", JSONArray(answers.map { it.wire() }))
        .put("subagents", JSONArray(subagents.map { it.wire() }))
        .apply { exitCode?.let { put("exit_code", it) } }
    is TranscriptBlock.Image -> JSONObject().put("type", "image").put("part", part).put("source", source.wire())
    is TranscriptBlock.Marker -> JSONObject().put("type", "marker").put("marker", kind.wire).put("text", text).put("truncated", truncated)
}
