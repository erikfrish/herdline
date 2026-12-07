package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.core.json.longOrNull
import io.github.erikfrish.herdline.core.json.nonEmptyOrNull
import io.github.erikfrish.herdline.core.json.objects
import org.json.JSONArray
import org.json.JSONObject

/**
 * One running agent and its reported session reference, never shared across programs.
 * [start] is the host-proved process start time, where available: the same PID with another start is another instance.
 */
data class TranscriptIdentity(
    val paneId: String, val terminalId: String, val pid: Long?, val path: String,
    val agent: String = "omp", val source: String = "herdr:omp", val kind: String = "path",
    val start: Long? = null,
) {
    /** A hookless OMP Chat only reads: no composer, no send, no keys to its terminal. */
    val readOnlyProbe: Boolean get() = source == PROBE_SOURCE

    /**
     * An omp-native host standing in for its OMP before that OMP wrote a session (the core's
     * `identity::pending_native`): no session file, no OMP pid. The core vouches for it only
     * while its live link to that very host lasts.
     */
    val hostStandIn: Boolean get() = path.isEmpty() && pid == null && source.startsWith("herdline-core:")

    fun toJson(): JSONObject = JSONObject()
        .put("pane_id", paneId)
        .put("terminal_id", terminalId)
        .put("pid", pid ?: JSONObject.NULL)
        .put("path", path)
        .put("agent", agent)
        .put("source", source)
        .put("kind", kind)
        .apply { start?.let { put("start", it) } }

    companion object {
        /** Native's `omp_probe::SOURCE`. */
        const val PROBE_SOURCE = "probe:omp"

        fun parse(json: JSONObject) = TranscriptIdentity(
            paneId = json.getString("pane_id"),
            terminalId = json.getString("terminal_id"),
            pid = if (json.isNull("pid")) null else json.getLong("pid"),
            path = json.getString("path"),
            agent = json.optString("agent", "omp"),
            source = json.optString("source", "herdr:omp"),
            kind = json.optString("kind", "path"),
            start = if (json.has("start") && !json.isNull("start")) json.getLong("start") else null,
        )
    }
}

/** Chat reads the existing session of these agent kinds ([Harness.chat]); other terminals stay Terminal. */
fun isChatAgent(agent: String?): Boolean = agent != null && Harness.of(agent).chat

/** Which bytes of the transcript to read next (see `transcript.rs`). */
sealed interface TranscriptRead {
    data object Tail : TranscriptRead
    data class After(val offset: Long) : TranscriptRead
    data class Before(val offset: Long) : TranscriptRead

    fun toJson(): JSONObject = when (this) {
        Tail -> JSONObject().put("mode", "tail")
        is After -> JSONObject().put("mode", "after").put("offset", offset)
        is Before -> JSONObject().put("mode", "before").put("offset", offset)
    }
}

fun transcriptRequest(pane: String, expect: TranscriptIdentity?, read: TranscriptRead): JSONObject = JSONObject()
    .put("pane", pane)
    .put("expect", expect?.toJson() ?: JSONObject.NULL)
    .put("read", read.toJson())

/**
 * One answer of the session-file watch ([Connection.transcriptWatch]): the
 * file's revision, and whether the host watches the file ([push]); without it
 * the caller polls. [live] is the reply the agent is writing, when it changed
 * since the revision asked from.
 */
data class TranscriptWatch(val rev: Long, val push: Boolean, val live: LiveReply? = null) {
    companion object {
        fun parse(json: String): TranscriptWatch = JSONObject(json).let {
            TranscriptWatch(it.getLong("rev"), it.getBoolean("push"), it.optJSONObject("live")?.let(LiveReply::parse))
        }
    }
}

/**
 * The message an OMP is writing now, as the host's watch relays it (`watch.rs`): [ts] is its own
 * timestamp, as the session file will record it, null once there is none (the endpoint closed);
 * [blocks] are read as a transcript entry's, so each keeps its index when the message lands.
 * [tools] are its tool calls as OMP runs them, in the order they started.
 */
data class LiveReply(val rev: Long, val ts: Long?, val ended: Boolean, val blocks: List<TranscriptBlock>, val tools: List<LiveToolRun> = emptyList()) {
    companion object {
        fun parse(json: JSONObject) = LiveReply(
            rev = json.getLong("rev"),
            ts = json.longOrNull("ts"),
            ended = json.optBoolean("ended"),
            blocks = json.optJSONArray("blocks").objects().mapNotNull(TranscriptBlock::parse),
            tools = json.optJSONArray("tools").objects().mapNotNull(LiveToolRun::parse),
        )
    }
}

/** One tool call as OMP runs it: by its call id, the newest end of its output, and once it ended how long it took. */
data class LiveToolRun(val callId: String, val state: State, val out: String, val ms: Long?) {
    enum class State { Running, Done, Error }

    companion object {
        fun parse(json: JSONObject): LiveToolRun? {
            val id = json.optString("id").takeIf { it.isNotEmpty() } ?: return null
            val state = when (json.optString("state")) {
                "running" -> State.Running
                "done" -> State.Done
                "error" -> State.Error
                else -> return null
            }
            return LiveToolRun(id, state, json.optString("out"), json.longOrNull("ms"))
        }
    }
}

/** Where an image's bytes are; the bytes themselves stay on the host until a media read. */
sealed interface ImageSource {
    /** Base64 in the line; [bytes] is the decoded size its length claims. */
    data class Inline(val bytes: Long) : ImageSource
    /** A file in OMP's blob store, named by this SHA-256 (64 lower-case hex). */
    data class Blob(val hash: String) : ImageSource
    /** No data, a reference that is no valid blob, or a kind this app does not know. */
    data object Unreadable : ImageSource

    companion object {
        private val HASH = Regex("[0-9a-f]{64}")

        fun parse(json: JSONObject?): ImageSource = when (json?.optString("kind")) {
            "inline" -> json.longOrNull("bytes")?.let(::Inline) ?: Unreadable
            "blob" -> json.optString("hash").takeIf(HASH::matches)?.let(::Blob) ?: Unreadable
            else -> Unreadable
        }
    }
}

sealed interface TranscriptBlock {
    data class Text(val text: String, val truncated: Boolean) : TranscriptBlock
    data class Thinking(val text: String, val truncated: Boolean) : TranscriptBlock
    data class ToolCall(val callId: String, val name: String, val args: String, val intent: String?, val truncated: Boolean) : TranscriptBlock
    data class ToolResult(
        val callId: String,
        val name: String,
        val text: String,
        val isError: Boolean,
        val images: List<Image>,
        val truncated: Boolean,
        /** The command's exit code, for tools that report one. */
        val exitCode: Long? = null,
        val answers: List<ChatFormAnswer> = emptyList(),
        val timedOut: Boolean = false,
        /** The children a `task` call spawned and this result lists (wire `subagents`, bounded 64). */
        val subagents: List<TranscriptSubagent> = emptyList(),
    ) : TranscriptBlock
    /** An image at [part] of its message's content. */
    data class Image(val part: Int, val source: ImageSource) : TranscriptBlock
    /** A turn's stop or one plan item; the app words [kind], [text] is the item's own (empty for a stop). */
    data class Marker(val kind: MarkerKind, val text: String, val truncated: Boolean) : TranscriptBlock

    companion object {
        fun parse(json: JSONObject): TranscriptBlock? = when (json.optString("type")) {
            "text" -> Text(json.getString("text"), json.optBoolean("truncated"))
            "thinking" -> Thinking(json.getString("text"), json.optBoolean("truncated"))
            "tool_call" -> ToolCall(
                callId = json.optString("call_id"),
                name = json.optString("name"),
                args = json.optString("args"),
                intent = json.nonEmptyOrNull("intent"),
                truncated = json.optBoolean("truncated"),
            )
            "tool_result" -> ToolResult(
                callId = json.optString("call_id"),
                name = json.optString("name"),
                text = json.optString("text"),
                isError = json.optBoolean("is_error"),
                images = json.optJSONArray("images").objects().map(::image),
                truncated = json.optBoolean("truncated"),
                exitCode = json.longOrNull("exit_code"),
                answers = BoolDeck.withVerdicts(json.optJSONArray("answers").objects().map(ChatFormAnswer::parse), json.optString("text")),
                timedOut = json.optBoolean("timed_out"),
                subagents = json.optJSONArray("subagents").objects().mapNotNull(TranscriptSubagent.Companion::parse).take(MAX_SUBAGENTS),
            )
            "image" -> image(json)
            "marker" -> marker(json)
            else -> null
        }

        private fun image(json: JSONObject) = Image(json.optInt("part"), ImageSource.parse(json.optJSONObject("source")))

        // A kind from a newer core keeps its words when it has any, so nothing is lost and nothing crashes.
        private fun marker(json: JSONObject): TranscriptBlock? {
            val text = json.optString("text")
            val truncated = json.optBoolean("truncated")
            val kind = MarkerKind.entries.firstOrNull { it.wire == json.optString("marker") }
            return when {
                kind != null -> Marker(kind, text, truncated)
                text.isNotBlank() -> Text(text, truncated)
                else -> null
            }
        }
    }
}

enum class MarkerKind(val wire: String) {
    StoppedByYou("stopped_by_you"),
    Stopped("stopped"),
    /** An attempt that ended on an error; the text is its message. */
    Failed("failed"),
    Done("done"),
    ToDo("to_do"),
}

/** How many children one call's snapshot and one entry's ends may carry (wire bounds). */
const val MAX_SUBAGENTS = 64

/** How many chars of one child's output the wire may carry. */
const val MAX_SUBAGENT_OUTPUT_CHARS = 4096

/** The terminal statuses an end may carry; a running child is never an end. */
private val END_STATUSES = setOf("completed", "failed", "aborted", "cancelled")

/**
 * One child of a `task` call as the tool result snapshot lists it (wire
 * `subagents[]`, see `ChatSubagents.kt`'s canvas contract). [id] is its
 * exact child id; every other field may be missing.
 */
data class TranscriptSubagent(
    val id: String,
    val agent: String? = null,
    val type: String? = null,
    val status: String,
    val task: String? = null,
    val stage: String? = null,
    val output: String? = null,
    val error: String? = null,
    val durationMs: Long? = null,
    val requests: Int? = null,
    val exitCode: Int? = null,
) {
    companion object {
        fun parse(json: JSONObject): TranscriptSubagent? {
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            val status = json.optString("status").takeIf { it.isNotBlank() } ?: return null
            return TranscriptSubagent(
                id = id,
                agent = json.optString("agent").takeIf { it.isNotBlank() },
                type = json.optString("type").takeIf { it.isNotBlank() },
                status = status,
                task = json.optString("task").takeIf { it.isNotBlank() },
                stage = json.optString("stage").takeIf { it.isNotBlank() },
                output = json.optString("output").takeIf { it.isNotBlank() }?.take(MAX_SUBAGENT_OUTPUT_CHARS),
                error = json.optString("error").takeIf { it.isNotBlank() },
                durationMs = json.longOrNull("durationMs"),
                requests = json.longOrNull("requests")?.toInt(),
                exitCode = json.longOrNull("exitCode")?.toInt(),
            )
        }
    }
}

/**
 * A settled async job's end, as [TranscriptEntry.subagentEnds] records it
 * (`{id,status,durationMs}`). [id] matches a child's exact id; an unknown
 * status is not parsed at all ([parse] returns null).
 */
data class TranscriptSubagentEnd(
    val id: String,
    val status: String,
    val durationMs: Long? = null,
) {
    companion object {
        fun parse(json: JSONObject): TranscriptSubagentEnd? {
            val id = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            // Terminal only: an end never carries a running child, and a
            // status outside the terminal set is not read at all.
            val status = json.optString("status").takeIf { it in END_STATUSES } ?: return null
            return TranscriptSubagentEnd(id, status, json.longOrNull("durationMs"))
        }
    }
}

/**
 * How OMP recorded a user message that reached a running agent. Both are
 * already in the history; neither says anything about messages still waiting.
 */
enum class TranscriptSteer {
    /** `steering: true`: injected mid-turn. */
    Steering,
    /** `liveSteered: true`: taken into the active response. */
    Live,
}

/** [Boundary]: the history shown stops here at another session's turns, which are not shown. */
enum class TranscriptKind { Message, Compaction, Boundary, Other }

/**
 * An assistant message's tokens and OMP's own cost estimate in USD, null when OMP has no price;
 * cache reads/writes and the reply's duration and time to first token, null when not recorded.
 */
data class TranscriptUsage(
    val input: Long,
    val output: Long,
    val totalTokens: Long,
    val cost: Double?,
    val cacheRead: Long? = null,
    val cacheWrite: Long? = null,
    val durationMs: Long? = null,
    val ttftMs: Long? = null,
) {
    companion object {
        fun parse(json: JSONObject?): TranscriptUsage? = json?.let {
            fun long(key: String) = it.longOrNull(key)
            TranscriptUsage(
                input = it.optLong("input"),
                output = it.optLong("output"),
                totalTokens = it.optLong("total_tokens"),
                cost = if (it.has("cost") && !it.isNull("cost")) it.optDouble("cost") else null,
                cacheRead = long("cache_read"),
                cacheWrite = long("cache_write"),
                durationMs = long("duration_ms"),
                ttftMs = long("ttft_ms"),
            )
        }
    }
}

/**
 * One line of the session file; [offset] is where it starts, unique within
 * one file. [timestamp] (epoch milliseconds), [usage] and [stopReason] are
 * set only on messages that carry them.
 */
data class TranscriptEntry(
    val id: String?,
    val parentId: String?,
    val offset: Long,
    /** Where the line ends, after its newline. */
    val end: Long,
    val kind: TranscriptKind,
    val role: String?,
    val blocks: List<TranscriptBlock>,
    val timestamp: Long? = null,
    val usage: TranscriptUsage? = null,
    val stopReason: String? = null,
    val steer: TranscriptSteer? = null,
    /**
     * The settled ends a persisted custom/async-result entry carries (wire
     * `subagent_ends`): each `{id,status,durationMs}`, matched to children
     * by exact id only.
     */
    val subagentEnds: List<TranscriptSubagentEnd> = emptyList(),
    /** Recorded on this assistant message, never inferred from the harness name. */
    val model: String? = null,
    val provider: String? = null,
) {
    companion object {
        fun parse(json: JSONObject) = TranscriptEntry(
            id = json.nonEmptyOrNull("id"),
            parentId = json.nonEmptyOrNull("parent_id"),
            offset = json.getLong("offset"),
            end = json.getLong("end"),
            kind = when (json.optString("kind")) {
                "message" -> TranscriptKind.Message
                "compaction" -> TranscriptKind.Compaction
                "boundary" -> TranscriptKind.Boundary
                else -> TranscriptKind.Other
            },
            role = json.nonEmptyOrNull("role"),
            blocks = json.optJSONArray("blocks").objects().mapNotNull(TranscriptBlock::parse),
            timestamp = json.longOrNull("timestamp"),
            usage = TranscriptUsage.parse(json.optJSONObject("usage")),
            stopReason = json.nonEmptyOrNull("stop_reason"),
            steer = when (json.optString("steer")) {
                "steering" -> TranscriptSteer.Steering
                "live" -> TranscriptSteer.Live
                else -> null
            },
            subagentEnds = json.optJSONArray("subagent_ends").objects().mapNotNull(TranscriptSubagentEnd.Companion::parse).take(MAX_SUBAGENTS),
            model = (json.opt("model") as? String)?.takeIf { it.isNotBlank() },
            provider = (json.opt("provider") as? String)?.takeIf { it.isNotBlank() },
        )
    }
}

/** One task of OMP's todo list; [status] is `pending`, `in_progress`, `completed` or `abandoned`. */
data class TranscriptTodoTask(val content: String, val status: String)

/** One phase of OMP's todo list (wire `todos[]`: `{name, tasks:[{content,status}]}`). */
data class TranscriptTodoPhase(val name: String, val tasks: List<TranscriptTodoTask>) {
    companion object {
        fun parse(json: JSONObject) = TranscriptTodoPhase(
            name = json.optString("name"),
            tasks = json.optJSONArray("tasks").objects().mapNotNull { task ->
                val content = task.nonEmptyOrNull("content") ?: return@mapNotNull null
                TranscriptTodoTask(content, task.optString("status").ifEmpty { "pending" })
            }.take(MAX_TODO_TASKS),
        )
    }
}

private const val MAX_TODO_PHASES = 16
private const val MAX_TODO_TASKS = 64

/** One read: entries from bytes [start, end) of a file [size] long. */
data class TranscriptPage(
    val identity: TranscriptIdentity,
    val reset: Boolean,
    val size: Long,
    val start: Long,
    val end: Long,
    val entries: List<TranscriptEntry>,
    val hasOlder: Boolean = start > 0,
    /** OMP's current todo list as of the newest line this read holds (wire `todos`); null when it holds none. */
    val todos: List<TranscriptTodoPhase>? = null,
    /** Claude Code's context fill as of the newest turn this read holds (wire `context`); null when it holds none. */
    val context: OmpContext? = null,
) {
    companion object {
        /**
         * Fails with [TranscriptRefused] when the core refuses the session by type, and
         * with [TranscriptDetached] when a read-only binding the request showed no longer holds.
         */
        fun parse(text: String): TranscriptPage {
            val json = JSONObject(text)
            if (json.optJSONObject("pending")?.optString("agent") == "omp") throw TranscriptPending()
            json.optJSONObject("refused")?.let { refused -> TranscriptRefusal.parse(refused)?.let { throw TranscriptRefused(it) } }
            json.optJSONObject("detached")?.let { throw TranscriptDetached(TranscriptDetachment.parse(it)) }
            return TranscriptPage(
                identity = TranscriptIdentity.parse(json.getJSONObject("identity")),
                reset = json.optBoolean("reset"),
                size = json.getLong("size"),
                start = json.getLong("start"),
                end = json.getLong("end"),
                entries = json.optJSONArray("entries").objects().map(TranscriptEntry::parse),
                hasOlder = json.optBoolean("has_older", json.getLong("start") > 0),
                todos = json.optJSONArray("todos")?.objects()?.map(TranscriptTodoPhase::parse)?.take(MAX_TODO_PHASES),
                context = json.optJSONObject("context")?.let { c ->
                    OmpContext(c.optLong("tokens", -1).takeIf { it >= 0 }, c.optLong("contextWindow", -1).takeIf { it > 0 }, c.optDouble("percent").takeIf { !it.isNaN() })
                },
            )
        }
    }
}

/** Why Chat will never read this session (native `Refused`); it does not clear by itself. */
sealed interface TranscriptRefusal {
    /** The session is stored in a [format] Chat does not read, such as `managed_session_journal`. */
    data class UnsupportedFormat(val format: String) : TranscriptRefusal
    /** The agent keeps its sessions outside the SSH user's home folder. */
    data object OutsideHome : TranscriptRefusal
    /**
     * [agent]'s store is in a schema format the reader was not written for:
     * [found] is that format, or null when the store names no single one;
     * [supported] is the one the reader reads.
     */
    data class UnsupportedVersion(val agent: String, val found: Int?, val supported: Int) : TranscriptRefusal
    /** A hookless OMP no session is proved for, by [reason]; Chat stays Terminal. */
    data class Unbound(val reason: UnboundReason) : TranscriptRefusal

    companion object {
        /** Null for a kind from a newer core: the read then fails as any other. */
        fun parse(json: JSONObject): TranscriptRefusal? = when (json.optString("kind")) {
            "unsupported_format" -> UnsupportedFormat(json.optString("format"))
            "outside_home" -> OutsideHome
            // Without a supported format there is nothing true to say: the general text.
            "unsupported_version" -> json.optInt("supported", -1).takeIf { it >= 0 }?.let { supported ->
                UnsupportedVersion(
                    json.optString("agent"),
                    json.optInt("found", -1).takeIf { !json.isNull("found") && it >= 0 },
                    supported,
                )
            }
            "unbound" -> Unbound(UnboundReason.parse(json.optString("reason")))
            else -> null
        }
    }
}

/** A read the core refused by type; Chat says [refusal] in its own words, not the message. */
class TranscriptRefused(val refusal: TranscriptRefusal) : HostException(HostError.Refused("chat_refused"))

/** Why native will not bind a hookless OMP to a session (native `omp_probe::Unbound`). */
enum class UnboundReason(val wire: String) {
    /** No live OMP is the terminal's foreground process. */
    NoOmp("no_omp"),
    /** OMP is the terminal's own program: a launcher started it, not a shell. */
    LauncherStarted("launcher_started"),
    /** Another profile, folder override or HOME than the SSH shell's defaults. */
    ProfileMismatch("profile_mismatch"),
    /** OMP reads another tty than the terminal's shell. */
    TtyMismatch("tty_mismatch"),
    /** OMP has not written its session yet, or its breadcrumb names no session that checks out. */
    FreshOrBadBreadcrumb("fresh_or_bad_breadcrumb"),
    /** OMP is proved on its own fresh session, not written yet: a restart starts a new one there. */
    Fresh("fresh"),
    /** Another process holds the session's lease, or none does. */
    LeaseNotHeld("lease_not_held"),
    /** The process's lease evidence could not be read. */
    LeaseUnreadable("lease_unreadable"),
    /** Hook labels, another parent or user, or an unreadable process: nothing proves the session. */
    Ambiguous("ambiguous");

    companion object {
        /** A reason from a newer core proves nothing either: [Ambiguous]. */
        fun parse(wire: String): UnboundReason = entries.firstOrNull { it.wire == wire } ?: Ambiguous
    }
}

/** How a read-only binding ended (native `Detached`); nothing of the terminal's current session was read. */
sealed interface TranscriptDetachment {
    /** The terminal's OMP is no longer bound to any session Chat may read. */
    data class Refused(val reason: UnboundReason) : TranscriptDetachment
    /** Another process, session file or terminal holds it now; only a new read without `expect` binds it. */
    data object Rebound : TranscriptDetachment

    companion object {
        fun parse(json: JSONObject): TranscriptDetachment = when (json.optString("kind")) {
            "refused" -> Refused(UnboundReason.parse(json.optString("reason")))
            else -> Rebound
        }
    }
}

/** A read-only Chat whose binding no longer holds: keep what is shown, stop reading. */
class TranscriptDetached(val detachment: TranscriptDetachment) : HostException(HostError.Refused("chat_detached"))

/** A verified foreground OMP has not published a transcript reference yet. */
class TranscriptPending : HostException(HostError.Refused("chat_pending"))

/** The most image bytes one media read decodes (native `MAX_IMAGE`). */
const val MAX_IMAGE_BYTES = 20L * 1024 * 1024

/**
 * One image a transcript line names: the line [offset, end) of entry
 * [entry] (null for entries without an ID), the image's [part] in its
 * content, and where its bytes are. For a tool's image the line is the
 * tool result's. [key] is unique within one session file.
 */
data class TranscriptImage(val entry: String?, val offset: Long, val end: Long, val part: Int, val source: ImageSource) {
    val key: String get() = "${entry.orEmpty()}@$offset-$end:$part"
}

/** A media read of [image] from the instance [expect], through `Native.transcript`. */
fun mediaRequest(pane: String, expect: TranscriptIdentity, image: TranscriptImage): JSONObject = JSONObject()
    .put("pane", pane)
    .put("expect", expect.toJson())
    .put(
        "media",
        JSONObject()
            .put("v", MEDIA_VERSION)
            .put("entry", image.entry ?: JSONObject.NULL)
            .put("offset", image.offset)
            .put("end", image.end)
            .put("part", image.part)
            .apply { (image.source as? ImageSource.Blob)?.let { put("blob", it.hash) } },
    )

private const val MEDIA_VERSION = 1

/** Why the host shows no image. None is retried by the core. */
enum class MediaRefusal {
    InstanceChanged, Moved, Missing, Unconfined, UnknownStore, Corrupt, TooLarge, Unsupported, Version;

    companion object {
        /** A refusal this app does not know comes from a newer core: [Version]. */
        fun parse(value: String): MediaRefusal = when (value) {
            "instance_changed" -> InstanceChanged
            "moved" -> Moved
            "missing" -> Missing
            "unconfined" -> Unconfined
            "unknown_store" -> UnknownStore
            "corrupt" -> Corrupt
            "too_large" -> TooLarge
            "unsupported" -> Unsupported
            else -> Version
        }
    }
}

/** A media read's answer: one image's bytes as base64 with the mime read from them, or why there are none. */
sealed interface MediaAnswer {
    data class Image(val mime: String, val data: String) : MediaAnswer
    data class Refused(val refusal: MediaRefusal) : MediaAnswer

    companion object {
        fun parse(text: String): MediaAnswer {
            val media = JSONObject(text).getJSONObject("media")
            return when {
                media.optInt("v") != MEDIA_VERSION -> Refused(MediaRefusal.Version)
                media.has("error") -> Refused(MediaRefusal.parse(media.optString("error")))
                else -> Image(media.getString("mime"), media.getString("data"))
            }
        }
    }
}
