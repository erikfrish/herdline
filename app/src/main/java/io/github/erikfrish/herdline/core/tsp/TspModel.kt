package io.github.erikfrish.herdline.core.tsp

import org.json.JSONObject
import kotlin.math.roundToInt

// What the live view means, as plain data. No Compose and no native calls, so the
// mappings below are tested against the captured documents.

// ─── spans ────────────────────────────────────────────────────────────────────

/** The colour roles a span's tokens resolve to; the UI maps them to the Material scheme. */
enum class TspTone { Muted, Dim, Accent, Success, Warning, Error, Info }

data class TspStyle(
    val tone: TspTone? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val mono: Boolean = false,
    val code: Boolean = false,
    val mark: Boolean = false,
    val hidden: Boolean = false,
)

private val WARN_WORDS = Regex("dirty|warn|pending|modified")
private val INFO_WORDS = Regex("untracked|info|cyan")
private val ERROR_WORDS = Regex("error|fail|deleted|removed")
private val SUCCESS_WORDS = Regex("success|clean|added|ok")
private val ACCENT_WORDS = Regex("model|accent|title|tool")
private val MUTED_WORDS = Regex("cost|muted|dim|path|cwd|time")

/** A span's whitespace-separated style tokens as a style (omp's own theme tokens by their name's meaning). */
fun spanStyle(tokens: String?): TspStyle {
    var s = TspStyle()
    for (token in tokens.orEmpty().split(' ', '\t', '\n').filter { it.isNotEmpty() }) {
        s = when (token) {
            "muted" -> s.copy(tone = TspTone.Muted)
            "dim" -> s.copy(tone = TspTone.Dim)
            "strong" -> s.copy(bold = true)
            "em" -> s.copy(italic = true)
            "accent" -> s.copy(tone = TspTone.Accent)
            "link" -> s.copy(tone = TspTone.Accent, underline = true)
            "success", "ins" -> s.copy(tone = TspTone.Success)
            "warning" -> s.copy(tone = TspTone.Warning)
            "error" -> s.copy(tone = TspTone.Error)
            "del" -> s.copy(tone = TspTone.Error, strike = true)
            "info" -> s.copy(tone = TspTone.Info)
            "code" -> s.copy(mono = true, code = true)
            "mono", "path", "key", "num" -> s.copy(mono = true)
            "mark" -> s.copy(mark = true)
            "typo" -> s.copy(underline = true)
            "hide" -> s.copy(hidden = true)
            "icon" -> s
            else -> {
                val k = token.lowercase()
                when {
                    token == "thinkingText" -> s.copy(tone = TspTone.Muted, italic = true)
                    WARN_WORDS.containsMatchIn(k) -> s.copy(tone = TspTone.Warning)
                    INFO_WORDS.containsMatchIn(k) -> s.copy(tone = TspTone.Info)
                    ERROR_WORDS.containsMatchIn(k) -> s.copy(tone = TspTone.Error)
                    SUCCESS_WORDS.containsMatchIn(k) -> s.copy(tone = TspTone.Success)
                    ACCENT_WORDS.containsMatchIn(k) -> s.copy(tone = TspTone.Accent)
                    k.contains("thinking") -> s.copy(tone = TspTone.Muted, italic = true)
                    MUTED_WORDS.containsMatchIn(k) -> s.copy(tone = TspTone.Muted)
                    else -> s
                }
            }
        }
    }
    return s
}

/** A node's `tone` prop (`error`, `accent`, …) as a tone; null for none or one without a colour of its own. */
fun toneOf(tone: String?): TspTone? = when (tone) {
    "accent", "user" -> TspTone.Accent
    "info" -> TspTone.Info
    "success" -> TspTone.Success
    "warning" -> TspTone.Warning
    "error" -> TspTone.Error
    "pending" -> TspTone.Accent
    "muted" -> TspTone.Muted
    else -> null
}

/** [label] with the character ranges [hits] set apart as `mark` spans (a search's matches). */
fun highlighted(label: String, hits: List<IntRange>): List<TspSpan> {
    if (hits.isEmpty()) return listOf(TspSpan(label))
    val out = ArrayList<TspSpan>()
    var at = 0
    for (r in hits.sortedBy { it.first }) {
        val a = r.first.coerceIn(at, label.length)
        val b = (r.last + 1).coerceIn(a, label.length)
        if (a > at) out += TspSpan(label.substring(at, a))
        if (b > a) out += TspSpan(label.substring(a, b), "mark")
        at = b
    }
    if (at < label.length) out += TspSpan(label.substring(at))
    return out
}

// ─── composer: meter, model chip, rate, cost ──────────────────────────────────

/** The context meter over the field: how full, its label ("24%") and the total ("1M"). */
data class TspMeter(val id: String, val value: Float, val label: String, val total: String, val tone: TspTone?, val action: String?)

private fun TspNode.meterModel(): TspMeter {
    val v = (double("value") ?: 0.0).coerceIn(0.0, 1.0)
    val th = obj("thresholds")
    val bad = th?.takeIf { it.has("bad") }?.optDouble("bad")
    val warn = th?.takeIf { it.has("warn") }?.optDouble("warn")
    val tone = when {
        bad != null && v >= bad -> TspTone.Error
        warn != null && v >= warn -> TspTone.Warning
        else -> null
    }
    return TspMeter(id, v.toFloat(), plainText(text("label")), plainText(text("total")), tone, click)
}

/** The composer's bar as the field's bottom row shows it. */
data class TspComposer(
    val editor: TspNode?,
    val ghost: String?,
    val meter: TspMeter?,
    val modelId: String?,
    val modelClick: String?,
    val effort: TspNode?,
    val modelName: List<TspSpan>,
    val rate: String?,
    val cost: String?,
    val costId: String?,
    val costClick: String?,
) {
    val hasBar: Boolean get() = modelId != null || cost != null || rate != null
}


/** The thinking level as OMP's own status line draws it (pi-tui symbols: `thinking.*`, off is `status.disabled`). */
fun effortGlyph(level: String?): String = when (level) {
    "off" -> "⦸"
    "auto" -> "◌"
    "minimal" -> "○"
    "low" -> "◔"
    "medium" -> "◑"
    "high" -> "◒"
    "xhigh" -> "◕"
    "max" -> "◉"
    else -> "◌"
}

/**
 * A model name split for the chip: what the provider part is (muted, ellipsized first) and the model's own
 * tail. Several spans: the last is the tail; one span `provider/model`: cut after its last slash; else no prefix.
 */
fun chipSplit(spans: List<TspSpan>): Pair<List<TspSpan>?, List<TspSpan>> {
    if (spans.size >= 2) return spans.dropLast(1) to listOf(spans.last())
    val only = spans.singleOrNull() ?: return null to spans
    val cut = only.text.lastIndexOf('/')
    return if (cut <= 0 || cut == only.text.lastIndex) null to spans else listOf(TspSpan(only.text.substring(0, cut + 1), "muted")) to listOf(only.copy(text = only.text.substring(cut + 1)))
}

/** A long display name without its trailing parenthetical ("QA mock (synthetic, not a model)" → "QA mock"); short names as they are. */
fun shortModelName(spans: List<TspSpan>): List<TspSpan> {
    val text = plainText(spans)
    if (text.length <= 24) return spans
    val short = text.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "")
    return if (short.isBlank() || short == text) spans else listOf(TspSpan(short, spans.firstOrNull()?.style.orEmpty()))
}

/** A tok/s reading: 95.7 tok/s, 120 tok/s. */
fun rateText(value: Double, unit: String?): String =
    ((if (value >= 100) value.roundToInt().toString() else "%.1f".format(java.util.Locale.ROOT, value)) + " " + unit.orEmpty()).trim()

fun tspComposer(dock: TspNode?): TspComposer {
    if (dock == null) return TspComposer(null, null, null, null, null, null, emptyList(), null, null, null, null)
    val editor = (dock.find { it.role == "omp.editor" }?.find { it.kind == "editor" && !it.hidden }) ?: dock.find { it.kind == "editor" && !it.hidden }
    val ghost = editor?.let { e -> plainText(e.text("ghost")).trim().ifEmpty { e.str("ghost")?.trim().orEmpty() } }?.takeIf { it.isNotEmpty() }
    // Found by role, not by id: ids differ between omp versions, and an ask that replaces the composer leaves none of these.
    val meter = (dock.find { it.kind == "meter" && it.role == "omp.composer.context" && !it.hidden } ?: dock.find { it.kind == "meter" && it.role.startsWith("omp.composer") && !it.hidden })?.meterModel()
    val bar = dock.find { it.role == "omp.composer.bar" }
    val model = bar?.find { it.role == "omp.composer.model" }
    val rate = bar?.find { it.kind == "rate" && !it.hidden }
    val usage = bar?.find { it.role == "omp.composer.usage" }
    val cost = usage?.let { plainText(it.words()).trim() }?.takeIf { it.isNotEmpty() }
    return TspComposer(
        editor = editor,
        ghost = ghost,
        meter = meter,

        modelId = model?.id,
        modelClick = model?.click,
        effort = model?.find { it.kind == "effort" } ?: bar?.find { it.kind == "effort" },
        modelName = shortModelName(model?.find { it.kind == "text" }?.words().orEmpty()),
        rate = rate?.double("value")?.let { rateText(it, rate.str("unit")) },
        cost = cost,
        costId = usage?.id,
        costClick = usage?.click,
    )
}

data class TspQueueItem(val id: String, val text: String, val tone: TspTone?, val click: String?)

private inline fun <T> mapQueue(dock: TspNode?, transform: (TspNode, TspNode) -> T): List<T> {
    val queue = dock?.find { it.role == "omp.queue" && !it.hidden } ?: return emptyList()
    return queue.children.mapNotNull { item ->
        if (item.hidden || item.role != "omp.queue.item") return@mapNotNull null
        val text = item.children.firstOrNull { it.kind == "text" && !it.hidden } ?: return@mapNotNull null
        transform(item, text)
    }
}

/** The texts of omp's queue under its composer (steers and follow-ups waiting on the turn), oldest first. */
fun tspQueued(dock: TspNode?): List<String> = mapQueue(dock) { _, text -> plainText(text.words()) }

fun tspQueueItems(dock: TspNode?): List<TspQueueItem> = mapQueue(dock) { item, text ->
    TspQueueItem(item.id, plainText(text.words()), toneOf(item.str("tone") ?: text.str("tone")), item.click)
}

/** Keep layout groups intact, but don't draw empty HUD slots or the wrapper around the editor. */
private fun TspNode.dockExtra(): TspNode? {
    if (hidden || kind == "editor" || kind == "meter" || kind == "toast") return null
    when (role) {
        "omp.editor", "omp.composer.bar", "omp.composer.context", "omp.queue" -> return null
        else -> if (role.isNotEmpty() && !role.startsWith("omp.hud")) return this
    }
    if ((kind != "col" && kind != "row") || click != null) return this
    val content = children.mapNotNull { it.dockExtra() }
    if (content.isEmpty()) return null
    return if (content == children) this else TspNode(id, kind, props, content)
}

fun tspDockExtras(dock: TspNode?): List<TspNode> = dock?.children?.mapNotNull { it.dockExtra() }.orEmpty()

// ─── layer: what is open over the chat ───────────────────────────────────────

/** The layer region split by what draws each part. */
data class TspLayer(val completion: TspNode?, val picker: TspNode?, val overlay: TspNode?, val toasts: List<TspNode>)

fun tspLayer(layer: TspNode?): TspLayer {
    var completion: TspNode? = null
    var picker: TspNode? = null
    var overlay: TspNode? = null
    val toasts = ArrayList<TspNode>()
    for (c in layer?.shown.orEmpty()) {
        when {
            c.role == "omp.autocomplete" || c.role == "omp.mention-picker" -> if (completion == null) completion = c
            c.kind == "picker" -> if (picker == null) picker = c
            c.kind == "toast" -> toasts += c
            else -> if (overlay == null) overlay = c
        }
    }
    return TspLayer(completion, picker, overlay, toasts)
}

/** The button that closes an overlay (its `close` or `cancel` action), as node id to action; null: Escape closes it. */
fun tspDismissAction(overlay: TspNode): Pair<String, String>? =
    overlay.find { it.kind == "button" && !it.hidden && (it.click == "close" || it.click == "cancel") }?.let { it.id to it.click.orEmpty() }

/** Toasts anywhere a view carries them, as one line each. */
fun tspNotices(view: TspView): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    for (root in listOfNotNull(view.dock, view.layer) + view.cards + view.toasts) {
        for (t in root.findAll({ it.kind == "toast" && !it.hidden })) {
            val line = listOfNotNull(t.str("text"), t.str("sub")).joinToString(" · ")
            if (line.isNotBlank()) out += t.id to line
        }
    }
    return out
}

// ─── completion (slash commands, @ mentions) ──────────────────────────────────

data class TspCompletionItem(
    val id: String,
    val icon: String?,
    val label: List<TspSpan>,
    val detail: List<TspSpan>,
    /** The right-hand hint: an item's value, or a picker row's first fact. */
    val hint: String?,
    val mono: Boolean,
)

/** [listId] is the node `select` names: the list of an autocomplete, the picker of a mention picker. */
data class TspCompletion(val listId: String, val items: List<TspCompletionItem>, val selected: String?, val empty: String?)

fun tspCompletion(node: TspNode?): TspCompletion? {
    if (node == null) return null
    if (node.kind == "picker") {
        val picker = tspPicker(node)
        val items = picker.rows.filterIsInstance<TspPickerRow.Item>().map { it.item }.map { i ->
            TspCompletionItem(i.id, i.icon, i.label, i.detail, i.facts.firstNotNullOfOrNull { it?.text }, i.mono)
        }
        return TspCompletion(node.id, items, picker.selected, picker.empty)
    }
    val list = node.find { it.kind == "list" } ?: return null
    val items = list.shown.filter { it.kind == "item" }.map { i ->
        TspCompletionItem(
            id = i.id,
            icon = i.str("icon"),
            label = i.text("label"),
            detail = i.text("detail"),
            hint = plainText(i.text("value")).ifBlank { null },
            mono = true,
        )
    }
    return TspCompletion(list.id, items, list.str("selected"), list.str("empty"))
}

// ─── picker (models, sessions, …) ────────────────────────────────────────────

data class TspMark(val text: String, val seed: String)
data class TspChip(val text: String, val on: Boolean)
data class TspBadge(val text: String, val tone: TspTone?)
data class TspFact(val text: String?, val bar: Float?, val dim: Boolean)

data class TspPickerItem(
    val id: String,
    val label: List<TspSpan>,
    /** Muted text before the label: the provider of a model whose id is `provider/label`. */
    val prefix: String,
    val mono: Boolean,
    val mark: TspMark?,
    val icon: String?,
    val dot: TspTone?,
    val chips: List<TspChip>,
    val badges: List<TspBadge>,
    val detail: List<TspSpan>,
    /** One per shown column, null where the item has none. */
    val facts: List<TspFact?>,
    val disabled: Boolean,
    val current: Boolean,
    val selected: Boolean,
    /** Labelled specs for a details panel the row can open; empty when there are none. */
    val specs: List<Pair<String, String>> = emptyList(),
)

sealed interface TspPickerRow {
    data class Group(val label: String, val count: Int?) : TspPickerRow
    data class Item(val item: TspPickerItem) : TspPickerRow
}

data class TspColumn(val id: String, val head: String, val format: String?)
data class TspScope(val id: String, val label: String, val mark: TspMark?, val icon: String?, val count: Int?, val group: String?, val disabled: Boolean)
data class TspTab(val id: String, val label: String, val count: Int?)
data class TspAction(val id: String, val label: String, val on: Boolean, val primary: Boolean, val danger: Boolean, val disabled: Boolean)

data class TspPicker(
    val id: String,
    val title: String?,
    val subtitle: String?,
    val icon: String?,
    val placeholder: String?,
    /** The search text, or null where the sheet has no search. */
    val query: String?,
    val scopes: List<TspScope>,
    val scope: String?,
    val columns: List<TspColumn>,
    val rows: List<TspPickerRow>,
    val total: Int?,
    val selected: String?,
    val empty: String,
    val loading: Boolean,
    val actions: List<TspAction>,
    val tabs: List<TspTab>,
    val tab: String?,
    val noun: String?,
    val count: Int,
)

/** 1.1M, 120K, 7: a count as the picker's fact columns show it. */
fun factNumber(v: Double): String = when {
    v >= 1e6 -> ("%.${if (v >= 1e7) 0 else 1}f".format(java.util.Locale.ROOT, v / 1e6)).removeSuffix(".0") + "M"
    v >= 1e3 -> (v / 1e3).roundToInt().toString() + "K"
    v == Math.rint(v) -> v.toLong().toString()
    else -> v.toString()
}

/** A duration in ms the way the picker's `elapsed` columns say it: 5s, 12m, 3h, 2d. */
fun agoText(ms: Double): String {
    val s = maxOf(0L, (ms / 1000).toLong())
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m"
        s < 86400 -> "${s / 3600}h"
        else -> "${s / 86400}d"
    }
}

/** A provider mark's colour slot (0 until [slots]), seeded as omp's sheets seed it so a provider keeps its colour. */
fun markSlot(seed: String, slots: Int): Int {
    var h = 7L
    for (c in seed) h = (h * 31 + c.code) and 0xFFFFFFFFL
    return (h % slots).toInt()
}

private fun JSONObject.markOf(): TspMark? = optJSONObject("mark")?.let { m ->
    val text = m.optString("text")
    TspMark(text, m.optString("seed").ifEmpty { text })
}

fun tspPicker(node: TspNode): TspPicker {
    val p = node.props
    val columns = node.arr("columns")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { TspColumn(it.optString("id"), it.optString("head"), it.optString("format").ifEmpty { null }) to it.optInt("priority", 0) }
    }.orEmpty()
    // A phone keeps the one fact column that matters most.
    val shown = columns.sortedByDescending { it.second }.take(1).map { it.first }
    val current = node.arr("current")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
    val selected = node.str("selected")
    val hits = p.optJSONObject("hits")
    val items = HashMap<String, JSONObject>()
    node.arr("items")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { items[it.optString("id")] = it } }
    val order = node.arr("order")
    val rows = ArrayList<TspPickerRow>()
    fun item(o: JSONObject): TspPickerItem {
        val id = o.optString("id")
        val label = o.opt("label")
        val ranges = (hits?.optJSONArray(id) ?: o.optJSONArray("hits"))?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONArray(it) }.map { it.optInt(0) until it.optInt(1) }
        }.orEmpty()
        val spans = if (label is String) highlighted(label, ranges) else parseTspText(label)
        val labelText = plainText(spans)
        val mark = o.markOf()
        val prefix = if (mark != null && id != labelText && id.endsWith("/$labelText")) id.removeSuffix(labelText) else ""
        val facts = o.optJSONObject("facts")
        val disabledProp = o.opt("disabled")
        return TspPickerItem(
            id = id,
            label = spans,
            prefix = prefix,
            mono = o.optBoolean("mono"),
            mark = mark,
            icon = o.optString("icon").ifEmpty { null },
            dot = toneOf(o.optString("dot")),
            chips = o.optJSONArray("chips")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { TspChip(it.optString("text"), it.optBoolean("on")) } }.orEmpty(),
            badges = o.optJSONArray("badges")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { TspBadge(it.optString("text"), toneOf(it.optString("tone"))) } }.orEmpty(),
            detail = parseTspText(o.opt("detail")),
            facts = shown.map { c ->
                if (facts == null || !facts.has(c.id) || facts.isNull(c.id)) null else fact(facts.opt(c.id), c)
            },
            disabled = disabledProp == true || disabledProp is String,
            current = id in current,
            selected = id == selected,
        )
    }
    if (order != null) {
        for (i in 0 until order.length()) {
            when (val o = order.opt(i)) {
                is String -> items[o]?.let { rows += TspPickerRow.Item(item(it)) }
                is JSONObject -> if (o.has("group")) rows += TspPickerRow.Group(plainText(parseTspText(o.opt("label"))).ifEmpty { o.optString("group") }, if (o.has("count")) o.optInt("count") else null)
            }
        }
    } else {
        node.arr("items")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { rows += TspPickerRow.Item(item(it)) } }
    }
    val query = if (p.has("query") && !p.isNull("query")) p.optString("query") else null
    val scopes = node.arr("scopes")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            TspScope(
                it.optString("id"), plainText(parseTspText(it.opt("label"))), it.markOf(), it.optString("icon").ifEmpty { null },
                if (it.has("count")) it.optInt("count") else null, it.optString("group").ifEmpty { null }, it.opt("disabled") == true || it.opt("disabled") is String,
            )
        }
    }.orEmpty()
    val actions = node.arr("actions")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            TspAction(it.optString("id"), it.optString("label"), it.optBoolean("on"), it.optBoolean("primary"), it.optBoolean("danger"), it.opt("disabled") == true || it.opt("disabled") is String)
        }
    }.orEmpty()
    val noun = node.str("noun")
    return TspPicker(
        id = node.id,
        title = plainText(node.text("title")).ifEmpty { null },
        subtitle = plainText(node.text("subtitle")).ifEmpty { null },
        icon = node.str("icon"),
        placeholder = node.str("placeholder") ?: "Search ${noun.orEmpty()}…".replace("  ", " "),
        query = query,
        scopes = scopes,
        scope = node.str("scope"),
        columns = columns.map { it.first }.filter { c -> shown.any { it.id == c.id } },
        rows = rows,
        total = node.int("total"),
        selected = selected,
        empty = node.str("message") ?: node.str("empty") ?: if (!query.isNullOrEmpty()) "No ${noun ?: "items"} match “$query”" else "No ${noun ?: "items"}",
        loading = node.str("state") == "loading",
        actions = actions,
        tabs = node.arr("tabs")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { TspTab(it.optString("id"), plainText(parseTspText(it.opt("label"))), if (it.has("count")) it.optInt("count") else null) }
        }.orEmpty(),
        tab = node.str("tab"),
        noun = noun,
        count = rows.count { it is TspPickerRow.Item },
    )
}

private fun fact(v: Any?, column: TspColumn): TspFact {
    val dim = column.format == "dim"
    return when {
        v is Number && column.format == "bar" -> TspFact(null, v.toFloat().coerceIn(0f, 1f), dim)
        v is Number -> TspFact(if (column.format == "elapsed" || column.format == "time") agoText(v.toDouble()) else factNumber(v.toDouble()), null, dim)
        else -> TspFact(plainText(parseTspText(v)), null, dim)
    }
}

// ─── cards (ask) ──────────────────────────────────────────────────────────────

/** An ask option row: its label, a description under it, and the tone omp gave it (accent = chosen). */
data class TspOption(val id: String, val label: List<TspSpan>, val detail: List<TspSpan>, val value: List<TspSpan>, val selected: Boolean, val accent: Boolean, val error: Boolean, val disabled: Boolean, val other: Boolean)

fun tspOptions(list: TspNode): List<TspOption> = list.shown.filter { it.kind == "item" }.map { i ->
    TspOption(
        id = i.id,
        label = i.text("label"),
        detail = i.text("detail"),
        value = i.text("value"),
        selected = i.id == list.str("selected"),
        accent = i.str("tone") == "accent",
        error = i.str("tone") == "error",
        disabled = i.bool("disabled"),
        other = i.id.substringAfterLast('/') == "other",
    )
}

// ─── events ──────────────────────────────────────────────────────────────────

/** The client messages the host takes; the native core fills the surface in. */
object TspEvents {
    const val ESCAPE = "\u001b"
    const val BACKSPACE = "\u007f"

    private fun event(ev: JSONObject, surface: String?): String {
        if (surface != null) ev.put("sf", surface)
        return JSONObject().put("t", "ev").put("ev", ev).toString()
    }

    /** A node's action name: `name` or `name=value` (the value goes in `value`). */
    fun action(id: String, action: String, surface: String? = null): String {
        val ev = JSONObject().put("ev", "action").put("id", id)
        val eq = action.indexOf('=')
        if (eq < 0) ev.put("act", action) else ev.put("act", action.substring(0, eq)).put("value", action.substring(eq + 1))
        return event(ev, surface)
    }

    fun actionValue(id: String, act: String, value: String, surface: String? = null): String =
        event(JSONObject().put("ev", "action").put("id", id).put("act", act).put("value", value), surface)

    /** A tap on an item: it is picked (a list's highlight, an ask's choice). */
    fun select(id: String, item: String, surface: String? = null): String =
        event(JSONObject().put("ev", "select").put("id", id).put("item", item), surface)

    /** A double click in omp's sheets: the item is chosen and acted on. */
    fun activate(id: String, item: String, surface: String? = null): String =
        event(JSONObject().put("ev", "activate").put("id", id).put("item", item), surface)

    /** The editor's text replaced as a whole: [oldLength] is what omp's copy holds now. */
    fun replace(id: String, oldLength: Int, text: String, cursor: Int, surface: String? = null): String =
        event(
            JSONObject().put("ev", "edit").put("id", id).put("from", 0).put("to", oldLength)
                .put("text", text).put("cursor", cursor.coerceIn(0, text.length)).put("len", oldLength),
            surface,
        )

    /** Raw keys to omp's terminal. */
    fun keys(data: String): String = JSONObject().put("t", "in").put("data", data).toString()

    /**
     * The keys that turn the search text [old] into [new] in a picker omp owns:
     * what was typed appends, anything else erases back to the shared start.
     */
    fun searchKeys(old: String, new: String): String {
        var common = 0
        while (common < old.length && common < new.length && old[common] == new[common]) common++
        return BACKSPACE.repeat(old.codePointCount(common, old.length)) + new.substring(common)
    }
}
