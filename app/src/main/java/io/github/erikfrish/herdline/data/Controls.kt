package io.github.erikfrish.herdline.data

/** An entry of the composer's + menu. [id] is saved in settings: never rename one. */
enum class ComposerAction(val id: String) {
    Insert("insert"),
    LargerEditor("larger_editor"),
    TerminalKeyboard("terminal_keyboard"),
    Paste("paste"),
}

/**
 * A Tabs sheet and sidebar section that may be hidden. Their order is fixed
 * (Search → Order → Filters → Places → list); Search and Order never hide.
 */
enum class SheetSection(val id: String) {
    Places("places"),
    Filters("filters"),
}

/**
 * The + menu's shown entries, as ids in their order. Send and the mode
 * control are not entries and never hide.
 *
 * Insert without Enter must keep a labelled route whenever Send is
 * unavailable (parent Q-2): the + menu entry itself, or the larger editor,
 * which has its own Insert button. The larger editor's inline arrow only
 * shows from the second line, so the + menu entry is what keeps it
 * reachable. Hence one of the two always stays in the menu. The hold notice's
 * Insert and Append are notices, never menu entries, and never hide.
 */
object ComposerMenu {
    val DEFAULT: List<String> = ComposerAction.entries.map { it.id }
    private val insert = ComposerAction.Insert.id
    private val editor = ComposerAction.LargerEditor.id

    /** The saved [ids] as actions, in their order; unknown ids are skipped. */
    fun actions(ids: List<String>): List<ComposerAction> =
        ids.mapNotNull { id -> ComposerAction.entries.firstOrNull { it.id == id } }

    /** Whether [ids] still reach Insert without Enter: from the menu, or through the larger editor. */
    fun keepsInsert(ids: List<String>): Boolean = insert in ids || editor in ids

    /** Whether the shown entry [id] may be hidden without losing Insert's route. */
    fun mayHide(ids: List<String>, id: String): Boolean = id in ids && keepsInsert(ids - id)

    /** [ids] with [id] shown at the end, or hidden; a hide that would lose Insert's route changes nothing. */
    fun toggled(ids: List<String>, id: String): List<String> = when {
        id !in ids -> ids + id
        mayHide(ids, id) -> ids - id
        else -> ids
    }

    /** [ids] with Insert shown again if neither route is left; for saved lists from any source. */
    fun repaired(ids: List<String>): List<String> = if (keepsInsert(ids)) ids else ids + insert
}

/** The Tabs sheet and sidebar's shown sections, as ids. */
object SheetSections {
    val DEFAULT: List<String> = SheetSection.entries.map { it.id }

    fun shows(ids: List<String>, section: SheetSection): Boolean = section.id in ids
}

/**
 * A saved list of shown controls read back against today's [catalogue]:
 * unknown ids are dropped, and a control the saved [known] list has never
 * seen (one added in a later version) is appended shown, so an update never
 * hides a control silently. Nothing saved yet means [catalogue] in order.
 */
fun savedControls(shown: List<String>?, known: List<String>?, catalogue: List<String>): List<String> {
    if (shown == null) return catalogue
    val kept = shown.filter { it in catalogue }.distinct()
    val seen = known.orEmpty().toSet()
    return kept + catalogue.filter { it !in seen && it !in kept }
}

/** How many of [catalogue] are hidden from [shown]. */
fun hiddenCount(shown: List<String>, catalogue: List<String>): Int = catalogue.count { it !in shown }

/**
 * The panel's default: every key, in pages of two rows. Page one is the hand's
 * own set: Esc Tab Ctrl Alt ⇧ ↑ ⌫ and the keyboard toggle over / - | ~ ← ↓ →
 * and Return, ↑ directly above ↓. Page two holds what is reached less often:
 * Home End PgUp PgDn, Del, _ ` and the image key at the bottom edge. The panel
 * draws it by table ([extraKeyPages]), so a narrower phone moves keys to page
 * two without breaking the arrows' shape.
 */
val DEFAULT_EXTRA_KEY_IDS: List<String> = listOf(
    "esc", "tab", "ctrl", "alt", "shift", "up", "backspace", "keyboard",
    "slash", "dash", "pipe", "tilde", "left", "down", "right", "enter",
    "home", "end", "pgup", "pgdn", "del", "underscore", "backtick", "image",
)

/**
 * Earlier defaults: the sixteen keys before 0.6.x's fourteen, the fourteen in
 * one flat run, the 7 × 2 grid, and the 10 × 2 grid. A saved row equal to the
 * first three, or starting with the last (it may have had keys added), is that
 * default, not a choice, and migrates to [DEFAULT_EXTRA_KEY_IDS], which holds
 * all of their keys; any other saved row is the user's and is kept
 * ([migratedExtraKeys]).
 */
val LEGACY_EXTRA_KEY_IDS: List<String> = listOf(
    "esc", "tab", "ctrl", "alt", "left", "down", "up", "right", "pipe", "dash", "slash", "tilde", "home", "end", "pgup", "pgdn",
)
val PREVIOUS_DEFAULT_EXTRA_KEY_IDS: List<String> = listOf(
    "esc", "tab", "ctrl", "left", "down", "up", "right",
    "alt", "enter", "backspace", "pipe", "slash", "home", "end",
)
val GRID_DEFAULT_EXTRA_KEY_IDS: List<String> = listOf(
    "tab", "esc", "home", "up", "end", "slash", "backspace",
    "ctrl", "alt", "left", "down", "right", "pipe", "enter",
)
val TEN_BY_TWO_EXTRA_KEY_IDS: List<String> = listOf(
    "esc", "shift", "alt", "tilde", "home", "end", "pgup", "up", "pgdn", "backspace",
    "tab", "ctrl", "slash", "dash", "image", "pipe", "left", "down", "right", "enter",
)

/** The layout generation saved beside the key list: 2 is the paged panel with the keyboard toggle. */
const val EXTRA_KEYS_LAYOUT = 2

/**
 * A key list saved before [EXTRA_KEYS_LAYOUT] 2, read for the paged panel. An
 * old default becomes [DEFAULT_EXTRA_KEY_IDS]. Any other list is the user's
 * order and keeps every key; it only gains the keyboard toggle, which no
 * earlier build had, at its end. An empty list (every key off) stays empty.
 */
fun migratedExtraKeys(saved: List<String>): List<String> = when {
    saved.isEmpty() -> saved
    saved == LEGACY_EXTRA_KEY_IDS || saved == PREVIOUS_DEFAULT_EXTRA_KEY_IDS || saved == GRID_DEFAULT_EXTRA_KEY_IDS ||
        (saved.size >= TEN_BY_TWO_EXTRA_KEY_IDS.size && saved.subList(0, TEN_BY_TWO_EXTRA_KEY_IDS.size) == TEN_BY_TWO_EXTRA_KEY_IDS) ->
        DEFAULT_EXTRA_KEY_IDS
    "keyboard" in saved -> saved
    else -> saved + "keyboard"
}
