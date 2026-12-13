package io.github.erikfrish.herdline.core.tsp

import org.json.JSONArray
import org.json.JSONObject

/**
 * One node of the Tern Surface Protocol document an omp-native pane keeps,
 * in the wire form `{id, k, p, c}` the native core hands over.
 */
class TspNode(val id: String, val kind: String, val props: JSONObject, val children: List<TspNode>) {
    fun has(key: String): Boolean = props.has(key) && !props.isNull(key)
    fun str(key: String): String? = if (has(key)) props.opt(key)?.let { it as? String ?: it.toString() } else null
    fun bool(key: String): Boolean = props.optBoolean(key, false)
    fun double(key: String): Double? = if (has(key)) props.optDouble(key).takeIf { !it.isNaN() } else null
    fun int(key: String): Int? = double(key)?.toInt()
    fun obj(key: String): JSONObject? = props.optJSONObject(key)
    fun arr(key: String): JSONArray? = props.optJSONArray(key)

    val role: String get() = str("role").orEmpty()
    val hidden: Boolean get() = bool("hidden")

    /** The node's text prop, a plain string or spans. */
    fun text(key: String): List<TspSpan> = parseTspText(if (has(key)) props.opt(key) else null)

    /** `p.spans`, else `p.text`: how text nodes carry their words. */
    fun words(): List<TspSpan> = if (has("spans")) text("spans") else text("text")

    /** The click action a node names (`actions.click`), or null. */
    val click: String? get() = obj("actions")?.let { a -> if (a.has("click") && !a.isNull("click")) a.opt("click")?.let { it as? String ?: (it as? JSONObject)?.optString("id") } else null }

    fun find(match: (TspNode) -> Boolean): TspNode? {
        if (match(this)) return this
        for (c in children) c.find(match)?.let { return it }
        return null
    }

    fun findAll(match: (TspNode) -> Boolean, into: MutableList<TspNode> = ArrayList()): List<TspNode> {
        if (match(this)) into += this
        for (c in children) c.findAll(match, into)
        return into
    }

    /** The visible children, in document order. */
    val shown: List<TspNode> get() = children.filter { !it.hidden }

    companion object {
        fun parse(json: JSONObject): TspNode {
            val c = json.optJSONArray("c")
            return TspNode(
                json.optString("id"),
                json.optString("k"),
                json.optJSONObject("p") ?: JSONObject(),
                if (c == null) emptyList() else (0 until c.length()).mapNotNull { c.optJSONObject(it)?.let(::parse) },
            )
        }
    }
}

/** A run of words with its style tokens (`strong`, `muted`, `accent`, …). */
data class TspSpan(val text: String, val style: String = "")

/** A TSP text value: a plain string, or an array of `{t, s}` spans. Anything else is empty. */
fun parseTspText(value: Any?): List<TspSpan> = when (value) {
    null, JSONObject.NULL -> emptyList()
    is String -> if (value.isEmpty()) emptyList() else listOf(TspSpan(value))
    is JSONArray -> (0 until value.length()).mapNotNull { i ->
        when (val e = value.opt(i)) {
            is JSONObject -> TspSpan(e.optString("t"), e.optString("s"))
            is String -> TspSpan(e)
            else -> null
        }
    }
    is Number, is Boolean -> listOf(TspSpan(value.toString()))
    else -> emptyList()
}

fun plainText(spans: List<TspSpan>): String = spans.joinToString("") { it.text }

/**
 * The live view the native core answers a poll with: [dock] is the composer
 * region, [layer] the overlays, [cards] the transcript's live interactive
 * cards (an ask). [available] false means the pane has no omp-native host.
 */
class TspView(
    val rev: Long,
    val available: Boolean,
    val open: Boolean,
    val surface: String?,
    val status: String?,
    val title: String?,
    val exited: Int?,
    val dock: TspNode?,
    val layer: TspNode?,
    val cards: List<TspNode>,
    val focus: String?,
    val error: String?,
    /** Notices omp raised (its toasts), each with an id of its own. */
    val toasts: List<TspNode> = emptyList(),
    /** Read-only activity, never a question or an action awaiting input. */
    val jobs: List<TspNode> = emptyList(),
) {
    companion object {
        val Unavailable = TspView(0, false, false, null, null, null, null, null, null, emptyList(), null, null)

        fun parse(text: String): TspView = parse(JSONObject(text))

        fun parse(json: JSONObject): TspView {
            val cards = json.optJSONArray("cards")
            val toasts = json.optJSONArray("toasts")
            val jobs = json.optJSONArray("jobs")
            fun opt(key: String) = if (json.has(key) && !json.isNull(key)) json.optString(key) else null
            return TspView(
                rev = json.optLong("rev"),
                available = json.optBoolean("available"),
                open = json.optBoolean("open"),
                surface = opt("surface"),
                status = opt("status"),
                title = opt("title"),
                exited = if (json.has("exited") && !json.isNull("exited")) json.optInt("exited") else null,
                dock = json.optJSONObject("dock")?.let(TspNode::parse),
                layer = json.optJSONObject("layer")?.let(TspNode::parse),
                cards = if (cards == null) emptyList() else (0 until cards.length()).mapNotNull { cards.optJSONObject(it)?.let(TspNode::parse) },
                focus = opt("focus"),
                error = opt("error"),
                toasts = if (toasts == null) emptyList() else (0 until toasts.length()).mapNotNull { toasts.optJSONObject(it)?.let(TspNode::parse) },
                jobs = buildList {
                    for (i in 0 until (jobs?.length() ?: 0)) {
                        val row = jobs?.optJSONObject(i)?.let(TspNode::parse) ?: continue
                        if (row.hidden) continue
                        if (row.role == "omp.job.tiles") addAll(row.shown.filter { it.role == "omp.job.tile" })
                        else if (row.role == "omp.tray.card") add(row)
                    }
                },
            )
        }
    }
}

/** Text for a node nothing here draws: its own words, then those of its children. */
fun tspFallbackText(n: TspNode): String {
    if (n.hidden) return ""
    val own = listOf("head", "title", "label", "text", "spans", "target")
        .firstNotNullOfOrNull { k -> plainText(n.text(k)).takeIf { it.isNotBlank() } }
    val inner = n.children.map(::tspFallbackText).filter { it.isNotBlank() }
    return (listOfNotNull(own) + inner).joinToString("\n")
}
