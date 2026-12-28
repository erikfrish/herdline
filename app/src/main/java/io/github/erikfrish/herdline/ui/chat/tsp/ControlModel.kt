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
import io.github.erikfrish.herdline.core.tsp.shortModelName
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

    /** Where the caret is, for the `@` word under it. */
    val cursor = MutableStateFlow(0)

    /** Text a tap on the slash list puts into the field. */
    val inserts = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** A part of the field's text a tap on the file list swaps. */
    val edits = MutableSharedFlow<FieldEdit>(extraBufferCapacity = 1)
}

/** The text of [start] until [end] becomes [text]; the caret goes after it. */
data class FieldEdit(val start: Int, val end: Int, val text: String)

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

private val SESSION_ENDING = setOf("exit", "quit")

/**
 * The slash list for what the field holds: only while it is one `/word` (no space yet), the bundled
 * builtins then the extension's commands, best matches first, the order they came in otherwise; the commands that
 * end the session sit last and nothing is pre-selected, so one stray tap cannot pick `exit`.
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
        .let { list -> list.filter { it.id.drop(1) !in SESSION_ENDING } + list.filter { it.id.drop(1) in SESSION_ENDING } }
    if (ranked.isEmpty()) return null
    return TspCompletion("slash", ranked, null, null)
}

private fun highlightQuery(name: String, query: String): List<TspSpan> {
    val at = if (query.isEmpty()) -1 else name.lowercase().indexOf(query.lowercase())
    return if (at < 0) listOf(TspSpan(name)) else highlighted(name, listOf(at until at + query.length))
}

/** The `@word` under the caret: where it starts and what follows its `@`. */
data class MentionWord(val start: Int, val prefix: String)

/** The word ending at [cursor] when it starts with `@`; null otherwise. */
fun mentionWord(text: String, cursor: Int): MentionWord? {
    val end = cursor.coerceIn(0, text.length)
    var start = end
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    if (start >= end || text[start] != '@') return null
    return MentionWord(start, text.substring(start + 1, end))
}

private const val MENTIONS_SHOWN = 50

/** Where [query] sits in [path]: 0 a path prefix, 1 a file name prefix, 2 inside the file name, 3 inside the path; null no match. */
private fun fileRank(path: String, query: String): Int? {
    if (query.isEmpty()) return 0
    val p = path.lowercase()
    val q = query.lowercase()
    val name = p.substringAfterLast('/')
    return when {
        p.startsWith(q) -> 0
        name.startsWith(q) -> 1
        q in name -> 2
        q in p -> 3
        else -> null
    }
}

/**
 * The file list for the `@` word's [prefix] over the host's [files], best matches first (shallow and short on a tie),
 * at most 50. A name with a blank in it can't be one mention word, so it is left out.
 */
fun mentionCompletion(prefix: String, files: List<String>): TspCompletion? {
    val ranked = files.withIndex().filter { (_, f) -> f.none(Char::isWhitespace) }
        .mapNotNull { (i, f) -> fileRank(f, prefix)?.let { Triple(it, i, f) } }
        .sortedWith(compareBy({ it.first }, { it.third.count { c -> c == '/' } }, { it.third.length }, { it.second }))
        .take(MENTIONS_SHOWN)
    if (ranked.isEmpty()) return null
    val items = ranked.map { (_, _, path) ->
        val name = path.substringAfterLast('/')
        val at = if (prefix.isEmpty()) -1 else name.lowercase().indexOf(prefix.lowercase())
        TspCompletionItem(
            path, "file", if (at < 0) listOf(TspSpan(name)) else highlighted(name, listOf(at until at + prefix.length)),
            path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { listOf(TspSpan("$it/", "muted")) }.orEmpty(), null, true,
        )
    }
    return TspCompletion("mention", items, items.first().id, null)
}

/** What a tapped file does to the field: the `@word` becomes `@path ` (no second space where one follows). */
fun mentionEdit(text: String, word: MentionWord, cursor: Int, path: String): FieldEdit {
    val end = cursor.coerceIn(word.start, text.length)
    val spaced = text.getOrNull(end)?.isWhitespace() == true
    return FieldEdit(word.start, end, if (spaced) "@$path" else "@$path ")
}

/** The `^word` model mention under the caret: where it starts and what follows `^`. */
fun modelMentionWord(text: String, cursor: Int): MentionWord? {
    val end = cursor.coerceIn(0, text.length)
    var start = end
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    if (start >= end || text[start] != '^') return null
    return MentionWord(start, text.substring(start + 1, end))
}

/** Inline `^model` completion over [models], ranked with [rankModels]. */
fun modelMentionCompletion(prefix: String, models: List<OmpModel>): TspCompletion? {
    if (models.isEmpty()) return null
    val ranked = rankModels(models, prefix).take(MENTIONS_SHOWN)
    if (ranked.isEmpty()) return null
    val items = ranked.map { m ->
        val label = m.name.ifBlank { m.id }
        val detail = m.provider.takeIf { it.isNotBlank() }?.let { listOf(TspSpan(it, "muted")) }.orEmpty()
        val hint = m.contextWindow?.let { factNumber(it.toDouble()) }
        TspCompletionItem(m.key, "model", highlightQuery(label, prefix), detail, hint, true)
    }
    return TspCompletion("model_mention", items, items.first().id, null)
}

/** Replaces the `^word` under [cursor] with `^provider/id ` (no duplicate trailing space). */
fun modelMentionEdit(text: String, word: MentionWord, cursor: Int, modelKey: String): FieldEdit {
    val end = cursor.coerceIn(word.start, text.length)
    val spaced = text.getOrNull(end)?.isWhitespace() == true
    return FieldEdit(word.start, end, if (spaced) "^$modelKey" else "^$modelKey ")
}

/** The `skill://word` inline skill mention under the caret. */
fun skillMentionWord(text: String, cursor: Int): MentionWord? {
    val end = cursor.coerceIn(0, text.length)
    var start = end
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    val token = text.substring(start, end)
    if (!token.startsWith("skill://")) return null
    return MentionWord(start, token.removePrefix("skill://"))
}

/** Inline `skill://name` completion over skill commands. */
fun skillMentionCompletion(prefix: String, commands: List<OmpCommand>): TspCompletion? {
    val skills = commands.filter { it.source == "skill" }
    if (skills.isEmpty()) return null
    val ranked = skills.mapIndexedNotNull { i, c ->
        val name = c.name.removePrefix("skill:")
        slashRank(name, prefix)?.let { Triple(it, i, name to c) }
    }.sortedWith(compareBy({ it.first }, { it.second })).take(MENTIONS_SHOWN)
    if (ranked.isEmpty()) return null
    val items = ranked.map { (_, _, pair) ->
        val (name, cmd) = pair
        TspCompletionItem(
            name,
            "skill",
            highlightQuery(name, prefix),
            cmd.description.takeIf { it.isNotBlank() }?.let { listOf(TspSpan(it, "muted")) }.orEmpty(),
            null,
            true,
        )
    }
    return TspCompletion("skill_mention", items, items.first().id, null)
}

/** Replaces `skill://word` under [cursor] with `skill://name `. */
fun skillMentionEdit(text: String, word: MentionWord, cursor: Int, skillName: String): FieldEdit {
    val end = cursor.coerceIn(word.start, text.length)
    val spaced = text.getOrNull(end)?.isWhitespace() == true
    return FieldEdit(word.start, end, if (spaced) "skill://$skillName" else "skill://$skillName ")
}

/** The text the field takes for a tapped slash item: its id is `/name`. */
fun slashInsert(itemId: String): String = "$itemId "

/** The share of the context window from which every meter (composer line, chip, usage sheet) warns. */
internal const val CONTEXT_WARN = 0.75f

/** The share from which every meter reads as nearly full. */
internal const val CONTEXT_FULL = 0.90f

/** The context meter from OMP's own numbers; null with none. */
fun contextMeter(c: OmpContext?): TspMeter? {
    val percent = c?.percent ?: c?.let { t -> if (t.tokens != null && t.contextWindow != null && t.contextWindow > 0) t.tokens * 100.0 / t.contextWindow else null } ?: return null
    val value = (percent / 100.0).coerceIn(0.0, 1.0).toFloat()
    val tone = when {
        value >= CONTEXT_FULL -> TspTone.Error
        value >= CONTEXT_WARN -> TspTone.Warning
        else -> null
    }
    return TspMeter("context", value, "${Math.round(percent)}%", c?.contextWindow?.let { factNumber(it.toDouble()) }.orEmpty(), tone, null)
}

/** Dollars per million tokens, cents kept: $0.25 and $1.25 stay what the provider charges, not $0.3 and $1.3. */
internal fun priceText(i: Double?, o: Double?): String? {
    fun p(v: Double) = "%.2f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
    return if (i == null || o == null) null else if (i == 0.0 && o == 0.0) "free" else "$${p(i)}·${p(o)}"
}

/** The details panel's rows for [m]: only what is known, Reasoning always. */
internal fun modelSpecs(m: OmpModel): List<Pair<String, String>> = listOfNotNull(
    m.intelligence?.let { "Intelligence" to it.toString() },
    m.contextWindow?.let { "Context" to factNumber(it.toDouble()) },
    m.maxOutput?.let { "Max output" to factNumber(it.toDouble()) },
    m.speed?.let { "Speed" to "~${Math.round(it)} t/s" },
    price(m)?.let { p -> "Price" to if (p == "free") p else "$p per M tokens (in·out)" },
    "Input" to if (m.vision) "Text, image" else "Text",
    "Reasoning" to if (m.reasoning) "Yes" else "No",
)

private fun price(m: OmpModel): String? = priceText(m.costIn, m.costOut)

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
    val withInt = shown.any { it.intelligence != null }
    val items = shown.map { m ->
        TspPickerItem(
            id = m.key,
            label = listOf(TspSpan(m.id)),
            prefix = m.provider + "/",
            mono = true,
            mark = TspMark(m.provider.take(2).replaceFirstChar { it.uppercase() }, m.provider),
            icon = null,
            dot = null,
            chips = if (m.reasoning) listOf(TspChip("reasoning", false)) else emptyList(),
            badges = listOfNotNull(
                TspBadge("free", TspTone.Success).takeIf { price(m) == "free" },
                TspBadge("vision", TspTone.Info).takeIf { m.vision },
            ),
            detail = emptyList(),
            facts = buildList {
                if (withInt) add(m.intelligence?.let { TspFact(it.toString(), null, false) })
                add(m.contextWindow?.let { TspFact(factNumber(it.toDouble()), null, false) })
                add(price(m)?.takeIf { it != "free" }?.let { TspFact(it, null, true) })
            },
            disabled = false,
            current = m.key == current,
            selected = m.key == current,
            specs = modelSpecs(m),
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
        columns = listOfNotNull(TspColumn("int", "Int", "num").takeIf { withInt }, TspColumn("ctx", "Ctx", "num"), TspColumn("price", "$/M", "price")),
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
 * The chip's label, as the omp-native bar draws it: the model's display name, a long one without its trailing
 * parenthetical ([shortModelName]). A model with no name of its own (blank, or just its id) shows as Tern does:
 * the provider muted, then the id; a long pair gives up the provider, never the id.
 */
fun modelChipSpans(models: OmpModels?): List<TspSpan>? {
    val m = models?.current ?: return null
    val name = m.name.trim()
    if (name.isNotEmpty() && name != m.id) return shortModelName(listOf(TspSpan(name, "accent")))
    val id = m.id.ifBlank { name }
    if (id.isBlank()) return null
    return if (m.provider.isNotBlank() && m.provider.length + 1 + id.length <= 26) listOf(TspSpan(m.provider + "/", "muted"), TspSpan(id, "accent")) else listOf(TspSpan(id, "accent"))
}

/** Each model of [models] that has a display name of its own, by id: what [ModelNames] keeps for a later unreachable pane. */
fun modelDisplayNames(models: OmpModels?): Map<String, String> {
    if (models == null) return emptyMap()
    return (listOfNotNull(models.current) + models.items)
        .mapNotNull { m -> m.name.trim().takeIf { it.isNotEmpty() && it != m.id }?.let { m.id to it } }
        .toMap()
}

/** The chip for a model known only by its recorded [id]: its [known] display name when there is one, else the raw id. */
fun recordedModelSpans(id: String, known: String?): List<TspSpan> =
    if (known.isNullOrBlank()) listOf(TspSpan(id, "accent")) else shortModelName(listOf(TspSpan(known.trim(), "accent")))
