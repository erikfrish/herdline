package io.github.erikfrish.herdline.ui.chat.tsp

import io.github.erikfrish.herdline.core.tsp.TspBadge
import io.github.erikfrish.herdline.core.tsp.TspChip
import io.github.erikfrish.herdline.core.tsp.TspColumn
import io.github.erikfrish.herdline.core.tsp.TspCompletion
import io.github.erikfrish.herdline.core.tsp.TspCompletionItem
import io.github.erikfrish.herdline.core.tsp.TspFact
import io.github.erikfrish.herdline.core.tsp.TspMark
import io.github.erikfrish.herdline.core.tsp.TspMeter
import io.github.erikfrish.herdline.core.tsp.TspPicker
import io.github.erikfrish.herdline.core.tsp.TspPickerItem
import io.github.erikfrish.herdline.core.tsp.TspPickerRow
import io.github.erikfrish.herdline.core.tsp.TspScope
import io.github.erikfrish.herdline.core.tsp.TspSpan
import io.github.erikfrish.herdline.core.tsp.TspTone
import io.github.erikfrish.herdline.core.tsp.factNumber
import io.github.erikfrish.herdline.core.tsp.highlighted
import io.github.erikfrish.herdline.core.OmpCommand
import io.github.erikfrish.herdline.core.OmpContext
import io.github.erikfrish.herdline.core.OmpModel
import io.github.erikfrish.herdline.core.OmpModels
import io.github.erikfrish.herdline.core.OmpControl
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import java.util.WeakHashMap

// An ordinary OMP's controls as the same plain data the omp-native UI draws, so one set of composables serves both.

/** The message field's side of an [OmpControl]: UI state the control itself knows nothing of. */
class ControlField {
    /** What the field holds now, for the slash list over it. */
    val typed = MutableStateFlow("")

    /** Text a tap on the slash list puts into the field. */
    val inserts = MutableSharedFlow<String>(extraBufferCapacity = 1)
}

private val fields = WeakHashMap<OmpControl, ControlField>()

/** The field state of this pane's control: one per control, gone with it. */
fun OmpControl.field(): ControlField = synchronized(fields) { fields.getOrPut(this) { ControlField() } }

/** One of OMP's own slash commands, bundled (src/main/resources/omp/builtins.json). */
data class SlashBuiltin(val name: String, val description: String, val icon: String?)

object SlashBuiltins {
    fun parse(text: String): List<SlashBuiltin> {
        val a = JSONArray(text)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            SlashBuiltin(name, o.optString("description"), o.optString("icon").ifEmpty { null })
        }
    }

    val all: List<SlashBuiltin> by lazy {
        SlashBuiltins::class.java.getResourceAsStream("/omp/builtins.json")?.use { parse(it.readBytes().decodeToString()) }.orEmpty()
    }
}

/** How well [query] matches [name]: 0 prefix, 1 inside, 2 letters in order, null no match. */
fun slashRank(name: String, query: String): Int? {
    if (query.isEmpty()) return 0
    val n = name.lowercase()
    val q = query.lowercase()
    return when {
        n.startsWith(q) -> 0
        n.contains(q) -> 1
        else -> {
            var at = 0
            for (ch in q) {
                at = n.indexOf(ch, at) + 1
                if (at == 0) return null
            }
            2
        }
    }
}

/** The command a slash command's [source] makes of its [name]: skills are `skill:<name>`. */
fun slashName(c: OmpCommand): String = if (c.source == "skill" && !c.name.startsWith("skill:")) "skill:${c.name}" else c.name

/**
 * The slash list for what the field holds: only while it is one `/word` (no space yet), the bundled
 * builtins then the extension's commands, best matches first, the order they came in otherwise.
 */
fun slashCompletion(typed: String, commands: List<OmpCommand>, builtins: List<SlashBuiltin> = SlashBuiltins.all): TspCompletion? {
    if (!typed.startsWith("/") || typed.any { it.isWhitespace() }) return null
    val query = typed.drop(1)
    val all = builtins.map { Triple(it.name, TspCompletionItem("/" + it.name, it.icon, emptyList(), listOf(TspSpan(it.description, "muted")), null, true), it.name) } +
        commands.map { slashName(it) to it }.filter { (name, _) -> builtins.none { it.name == name } }.map { (name, c) ->
            Triple(name, TspCompletionItem("/$name", if (c.source == "skill") "skill" else null, emptyList(), listOf(TspSpan(c.description, "muted")), c.args?.takeIf { it.isNotBlank() }, true), name)
        }
    val ranked = all.mapIndexedNotNull { i, (name, item, _) -> slashRank(name, query)?.let { Triple(it, i, item.copy(label = highlightQuery(name, query))) } }
        .sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
    if (ranked.isEmpty()) return null
    return TspCompletion("slash", ranked, ranked.first().id, null)
}

private fun highlightQuery(name: String, query: String): List<TspSpan> {
    val at = if (query.isEmpty()) -1 else name.lowercase().indexOf(query.lowercase())
    return if (at < 0) listOf(TspSpan(name)) else highlighted(name, listOf(at until at + query.length))
}

/** The text the field takes for a tapped slash item: its id is `/name`. */
fun slashInsert(itemId: String): String = "$itemId "

/** The context meter from OMP's own numbers; null with none. */
fun contextMeter(c: OmpContext?): TspMeter? {
    val percent = c?.percent ?: c?.let { t -> if (t.tokens != null && t.contextWindow != null && t.contextWindow > 0) t.tokens * 100.0 / t.contextWindow else null } ?: return null
    val value = (percent / 100.0).coerceIn(0.0, 1.0).toFloat()
    val tone = when {
        value >= 0.9f -> TspTone.Error
        value >= 0.5f -> TspTone.Warning
        else -> null
    }
    return TspMeter("context", value, "${Math.round(percent)}%", c?.contextWindow?.let { factNumber(it.toDouble()) }.orEmpty(), tone, null)
}

private fun price(m: OmpModel): String? {
    fun p(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, v)
    val i = m.costIn
    val o = m.costOut
    return if (i == null || o == null) null else if (i == 0.0 && o == 0.0) "free" else "$${p(i)}·${p(o)}"
}

private val WORD_SPLIT = Regex("[-_/.: ]+")

/** A term's tier on [m]: 0 the id or `provider/id` itself, 1 inside `provider/id` or the name, 2 starting a word, 3 letters in order; null no match. */
private fun termTier(m: OmpModel, term: String): Int? {
    val key = m.key.lowercase()
    val t = term.lowercase()
    if (m.id.lowercase() == t || key == t) return 0
    if (key.contains(t) || m.name.lowercase().contains(t)) return 1
    if ((key.split(WORD_SPLIT) + m.name.lowercase().split(WORD_SPLIT)).any { it.startsWith(t) }) return 2
    return if (slashRank(key, t) != null) 3 else null
}

/**
 * [items] matching [query], best first: the id exactly, then the text inside `provider/id`, then word starts;
 * letters in order only where nothing better matched. Several words must all match; the list's order
 * breaks ties.
 */
fun rankModels(items: List<OmpModel>, query: String): List<OmpModel> {
    val terms = query.trim().split(' ').filter { it.isNotEmpty() }
    if (terms.isEmpty()) return items
    val tiers = items.mapNotNull { m ->
        val each = terms.map { termTier(m, it) ?: return@mapNotNull null }
        m to each.max()
    }
    val solid = tiers.filter { it.second <= 2 }
    return (solid.ifEmpty { tiers }).sortedBy { it.second }.map { it.first }
}

/** Whether [m] matches [query] at all. */
fun modelMatches(m: OmpModel, query: String): Boolean = rankModels(listOf(m), query).isNotEmpty()

/**
 * The picker's rows. Searching: one list under a header counting what matched. Not searching: the current
 * model first, then the rest grouped by provider in the order they came.
 */
private fun modelRows(items: List<TspPickerItem>, current: String?, plain: Boolean): List<TspPickerRow> {
    if (items.isEmpty()) return emptyList()
    fun rows(list: List<TspPickerItem>) = list.map { TspPickerRow.Item(it) }
    if (!plain) return listOf<TspPickerRow>(TspPickerRow.Group("Models", items.size)) + rows(items)
    val now = items.firstOrNull { it.id == current }
    val out = ArrayList<TspPickerRow>()
    if (now != null) {
        out += TspPickerRow.Group("Current", 1)
        out += TspPickerRow.Item(now)
    }
    val byProvider = items.filter { it !== now }.groupBy { it.prefix.removeSuffix("/") }
    for ((provider, list) in byProvider) {
        out += TspPickerRow.Group(provider.ifEmpty { "Models" }, list.size)
        out += rows(list)
    }
    return out
}

/** The model picker over OMP's own list: provider scopes, the search text and current model applied here. */
fun modelPicker(models: OmpModels, query: String, scope: String?): TspPicker {
    val current = models.current?.key
    val providers = models.items.groupingBy { it.provider }.eachCount()
    val shown = rankModels(models.items.filter { scope == null || scope == "all" || it.provider == scope }, query)
    val items = shown.map { m ->
        TspPickerItem(
            id = m.key,
            label = listOf(TspSpan(m.id)),
            prefix = m.provider + "/",
            mono = true,
            mark = TspMark(m.provider.take(2).replaceFirstChar { it.uppercase() }, m.provider),
            icon = null,
            dot = null,
            chips = if (m.reasoning) listOf(TspChip("think", false)) else emptyList(),
            badges = if (price(m) == "free") listOf(TspBadge("free", TspTone.Success)) else emptyList(),
            detail = emptyList(),
            facts = listOf(
                TspFact(m.contextWindow?.let { factNumber(it.toDouble()) }, null, false).takeIf { m.contextWindow != null },
                price(m)?.takeIf { it != "free" }?.let { TspFact(it, null, true) },
            ),
            disabled = false,
            current = m.key == current,
            selected = m.key == current,
        )
    }
    return TspPicker(
        id = "models",
        title = null,
        subtitle = null,
        icon = "cpu",
        placeholder = "Search models…",
        query = query,
        scopes = providers.map { (p, n) -> TspScope(p, p, TspMark(p.take(2).replaceFirstChar { it.uppercase() }, p), null, n, null, false) },
        scope = scope ?: "all",
        columns = listOf(TspColumn("ctx", "Ctx", "num"), TspColumn("price", "$/M", "price")),
        rows = modelRows(items, current, query.isBlank()),
        total = models.total,
        selected = current,
        empty = if (query.isBlank()) "No models" else "No models match “$query”",
        loading = false,
        actions = emptyList(),
        tabs = emptyList(),
        tab = null,
        noun = "models",
        count = items.size,
    )
}

/**
 * The chip's label, as Tern draws it: the provider muted, then the model's id. A long pair gives up the
 * provider, never the id; a model without an id falls back to its name.
 */
fun modelChipSpans(models: OmpModels?): List<TspSpan>? {
    val m = models?.current ?: return null
    val id = m.id.ifBlank { m.name }
    if (id.isBlank()) return null
    return if (m.provider.isNotBlank() && m.provider.length + 1 + id.length <= 26) listOf(TspSpan(m.provider + "/", "muted"), TspSpan(id, "accent")) else listOf(TspSpan(id, "accent"))
}
