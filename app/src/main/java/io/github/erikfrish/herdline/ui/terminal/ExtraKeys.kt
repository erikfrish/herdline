/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.terminal

import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.StrokeCap
import io.github.erikfrish.herdline.ui.components.Haptic
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.theme.HerdlineShapes
import io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/** What one extra key does. */
sealed interface ExtraKey {
    val label: String

    data class Key(override val label: String, val keyCode: Int, val repeats: Boolean = false) : ExtraKey
    data class Text(override val label: String, val text: String) : ExtraKey
    data class Modifier(override val label: String, val meta: Int) : ExtraKey
    data class Action(override val label: String, val run: () -> Unit) : ExtraKey
    /** Picks a photo or file, stages it on the host and types its path (docs/attachments.md). */
    data class Attach(override val label: String) : ExtraKey
    /** Shows or hides the soft keyboard: the one key that is about the phone, not the host. */
    data class Keyboard(override val label: String) : ExtraKey
}

/** Every key the panel can hold, by a stable ID saved in settings. */
val AllExtraKeys: Map<String, ExtraKey> = linkedMapOf(
    "esc" to ExtraKey.Key("Esc", KeyEvent.KEYCODE_ESCAPE),
    "tab" to ExtraKey.Key("Tab", KeyEvent.KEYCODE_TAB),
    "ctrl" to ExtraKey.Modifier("Ctrl", KeyEvent.META_CTRL_ON),
    "alt" to ExtraKey.Modifier("Alt", KeyEvent.META_ALT_ON),
    "shift" to ExtraKey.Modifier("⇧", KeyEvent.META_SHIFT_ON),
    "left" to ExtraKey.Key("←", KeyEvent.KEYCODE_DPAD_LEFT, repeats = true),
    "down" to ExtraKey.Key("↓", KeyEvent.KEYCODE_DPAD_DOWN, repeats = true),
    "up" to ExtraKey.Key("↑", KeyEvent.KEYCODE_DPAD_UP, repeats = true),
    "right" to ExtraKey.Key("→", KeyEvent.KEYCODE_DPAD_RIGHT, repeats = true),
    "enter" to ExtraKey.Key("↵", KeyEvent.KEYCODE_ENTER),
    "backspace" to ExtraKey.Key("⌫", KeyEvent.KEYCODE_DEL, repeats = true),
    "del" to ExtraKey.Key("Del", KeyEvent.KEYCODE_FORWARD_DEL, repeats = true),
    "pipe" to ExtraKey.Text("|", "|"),
    "dash" to ExtraKey.Text("-", "-"),
    "slash" to ExtraKey.Text("/", "/"),
    "tilde" to ExtraKey.Text("~", "~"),
    "underscore" to ExtraKey.Text("_", "_"),
    "backtick" to ExtraKey.Text("`", "`"),
    "home" to ExtraKey.Key("Home", KeyEvent.KEYCODE_MOVE_HOME),
    "end" to ExtraKey.Key("End", KeyEvent.KEYCODE_MOVE_END),
    "pgup" to ExtraKey.Key("PgUp", KeyEvent.KEYCODE_PAGE_UP, repeats = true),
    "pgdn" to ExtraKey.Key("PgDn", KeyEvent.KEYCODE_PAGE_DOWN, repeats = true),
    "image" to ExtraKey.Attach("Image"),
    "keyboard" to ExtraKey.Keyboard("⌨"),
)

private fun swipeKey(keyCode: Int): ExtraKey.Key? {
    val id = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> "home"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "end"
        KeyEvent.KEYCODE_DPAD_UP -> "pgup"
        KeyEvent.KEYCODE_DPAD_DOWN -> "pgdn"
        else -> return null
    }
    return AllExtraKeys.getValue(id) as ExtraKey.Key
}

internal fun swipeUpKeyCode(keyCode: Int, repeating: Boolean = false): Int? = if (repeating) null else swipeKey(keyCode)?.keyCode
internal fun swipeUpLabel(keyCode: Int): String? = swipeKey(keyCode)?.label

internal val CtrlQuickKeys = "cdzrlae".map { ExtraKey.Text("^${it.uppercaseChar()}", it.toString()) }

/** The keys for saved [ids], in their order; unknown IDs from older builds are skipped. */
fun extraKeysFrom(ids: List<String>): List<ExtraKey> = ids.mapNotNull(AllExtraKeys::get)

private val DefaultExtraKeys: List<ExtraKey> = extraKeysFrom(DEFAULT_EXTRA_KEY_IDS)

/** Whether [keys] are exactly the default set, in the default order: the one set that has a hand-placed layout. */
internal fun isDefaultKeySet(keys: List<ExtraKey>): Boolean = keys == DefaultExtraKeys

// ---------------------------------------------------------------------------------------------
// Layout: how many keys a line holds, what size they are, and which keys sit on which page.
// ---------------------------------------------------------------------------------------------

/** The narrowest cap and the tallest row a thumb can hit (Material's 48 dp row less the 4 dp between rows). */
internal const val MIN_CAP_DP = 44f
internal const val MAX_CAP_DP = 72f
internal const val OUTER_MARGIN_DP = 8f
internal const val ROOMY_GAP_DP = 6f
internal const val TIGHT_GAP_DP = 4f

/** A phone's two lines hold 7 or 8 keys; never fewer than 5, even where 44 dp caps no longer fit. */
internal const val MIN_COLUMNS = 5
internal const val PHONE_COLUMNS = 8

/** The page switch's tap height: Material's 48 dp minimum, a strip of its own under the key lines so it overlaps no key. */
internal const val PAGER_HIT_DP = 48

/** One line of a sideways phone typing, where the keyboard leaves room for a single row. */
internal const val FLAT_COLUMNS = 12

/** How many keys a line of a panel [panelDp] wide holds: as many [MIN_CAP_DP] caps as fit, [PHONE_COLUMNS] at most for two lines. */
internal fun keyColumns(panelDp: Float, linesPerPage: Int): Int {
    val fit = floor((panelDp - 2 * OUTER_MARGIN_DP + TIGHT_GAP_DP) / (MIN_CAP_DP + TIGHT_GAP_DP)).toInt()
    return fit.coerceIn(MIN_COLUMNS, if (linesPerPage == 1) FLAT_COLUMNS else PHONE_COLUMNS)
}

/** A cap's width and the gap between caps, in dp. */
internal data class CapLayout(val width: Float, val gap: Float)

/**
 * The caps of a line of [columns] in a panel [panelDp] wide: a 6 dp gap while
 * every cap stays [MIN_CAP_DP], else 4 dp. A cap never grows past [MAX_CAP_DP]
 * (the line is then centred); it is under [MIN_CAP_DP] only where [keyColumns]
 * had to hold [MIN_COLUMNS] on a panel too narrow for them.
 */
internal fun capLayout(panelDp: Float, columns: Int): CapLayout {
    val inner = panelDp - 2 * OUTER_MARGIN_DP
    val roomy = (inner - ROOMY_GAP_DP * (columns - 1)) / columns
    if (roomy >= MIN_CAP_DP) return CapLayout(min(roomy, MAX_CAP_DP), ROOMY_GAP_DP)
    return CapLayout((inner - TIGHT_GAP_DP * (columns - 1)) / columns, TIGHT_GAP_DP)
}

/** The panel's pages: each a list of lines, each a list of keys. */
internal typealias KeyPages = List<List<List<ExtraKey>>>

/**
 * The default set's hand-placed lines by id, for the widths that have one:
 * 8 keys on two lines (page one: Esc Tab Ctrl Alt ⇧ ↑ ⌫ ⌨ over / - | ~ ← ↓ → ↵,
 * ↑ directly above ↓; page two: paging, Del, _ ` and the image key at the edge),
 * 7 on two lines (the same, but ⌨ leads the second line and | ~ go to page two),
 * and 12 on one line. Any other width has none and fills row by row.
 */
private val EightWide = listOf(
    listOf("esc", "tab", "ctrl", "alt", "shift", "up", "backspace", "keyboard"),
    listOf("slash", "dash", "pipe", "tilde", "left", "down", "right", "enter"),
    listOf("home", "end", "pgup", "pgdn", "del", "underscore", "backtick", "image"),
)
private val SevenWide = listOf(
    listOf("esc", "tab", "ctrl", "alt", "shift", "up", "backspace"),
    listOf("keyboard", "slash", "dash", "enter", "left", "down", "right"),
    listOf("pipe", "tilde", "underscore", "backtick", "home", "end", "pgup"),
    listOf("pgdn", "del", "image"),
)
private val TwelveWide = listOf(
    listOf("esc", "tab", "ctrl", "alt", "shift", "left", "down", "up", "right", "backspace", "enter", "keyboard"),
    listOf("slash", "dash", "pipe", "tilde", "underscore", "backtick", "home", "end", "pgup", "pgdn", "del", "image"),
)

private fun defaultLines(columns: Int, linesPerPage: Int): List<List<String>>? = when {
    linesPerPage == 1 && columns >= FLAT_COLUMNS -> TwelveWide
    linesPerPage == 2 && columns == 8 -> EightWide
    linesPerPage == 2 && columns == 7 -> SevenWide
    else -> null
}

/**
 * [pages] with [chat], the cap that goes back to Chat (H6), at the end: on the last line if it has room, else on a
 * new line of the last page if the page has room, else on a page of its own. No other key moves.
 */
internal fun withChatKey(pages: KeyPages, chat: ExtraKey, columns: Int, linesPerPage: Int): KeyPages {
    val page = pages.lastOrNull() ?: return listOf(listOf(listOf(chat)))
    val line = page.last()
    return when {
        line.size < columns -> pages.dropLast(1) + listOf(page.dropLast(1) + listOf(line + chat))
        page.size < linesPerPage -> pages.dropLast(1) + listOf(page + listOf(listOf(chat)))
        else -> pages + listOf(listOf(listOf(chat)))
    }
}

/**
 * [keys] as pages of [linesPerPage] lines of at most [columns] keys. The
 * default set takes its hand-placed lines where it has them; any other set,
 * the user's own order included, fills line after line in saved order, so
 * what is first stays on the first page. Every key is on exactly one page.
 */
internal fun extraKeyPages(keys: List<ExtraKey>, columns: Int, linesPerPage: Int): KeyPages {
    val lines = defaultLines(columns, linesPerPage)?.takeIf { isDefaultKeySet(keys) }
        ?.map { line -> line.map { AllExtraKeys.getValue(it) } }
        ?: keys.chunked(columns)
    return lines.chunked(linesPerPage)
}

// ---------------------------------------------------------------------------------------------
// Labels: what a cap says, in full or in its short form where a large font leaves no room.
// ---------------------------------------------------------------------------------------------

/**
 * How TalkBack reads the caps whose glyphs name nothing, by label, so every
 * cap with the glyph reads the same; any other cap reads its label as printed.
 * The keyboard key reads its action instead (shown or hidden), see [ExtraKey.Keyboard].
 */
internal val SpokenNames: Map<String, Int> = mapOf(
    "←" to R.string.extra_key_spoken_left, "↓" to R.string.extra_key_spoken_down,
    "↑" to R.string.extra_key_spoken_up, "→" to R.string.extra_key_spoken_right,
    "↵" to R.string.extra_key_spoken_enter, "⌫" to R.string.extra_key_spoken_backspace,
    "⇧" to R.string.extra_key_spoken_shift, "⌨" to R.string.extra_key_spoken_keyboard,
    "Image" to R.string.extra_key_spoken_image,
)

/** The drawn glyph of a cap, by label; the caps without one print their label. */
private val KeyIcons: Map<String, Int> = mapOf(
    "↑" to R.drawable.ic_key_up, "↓" to R.drawable.ic_key_down,
    "←" to R.drawable.ic_key_left, "→" to R.drawable.ic_key_right,
    "↵" to R.drawable.ic_key_enter, "⌫" to R.drawable.ic_key_backspace,
    "⇧" to R.drawable.ic_key_shift, "Image" to R.drawable.ic_attachment_image,
)

/** Keys that change form together, so a pair never reads "⇱ … End". */
internal enum class LabelGroup { Modifiers, LineEnds, Pages, Editing }

/** A key's short form: its keycap [glyph], and the [alt] text where the font lacks it. */
internal data class ShortLabel(val group: LabelGroup, val glyph: String, val alt: String)

/** The short forms by full label; drawn glyphs, ⇧ and one-character keys have none and never switch. */
internal val ShortLabels: Map<String, ShortLabel> = mapOf(
    "Ctrl" to ShortLabel(LabelGroup.Modifiers, "⌃", "^"),
    "Alt" to ShortLabel(LabelGroup.Modifiers, "⌥", "Al"),
    "Home" to ShortLabel(LabelGroup.LineEnds, "⇱", "Hm"),
    "End" to ShortLabel(LabelGroup.LineEnds, "⇲", "En"),
    "PgUp" to ShortLabel(LabelGroup.Pages, "⇞", "PU"),
    "PgDn" to ShortLabel(LabelGroup.Pages, "⇟", "PD"),
    "Tab" to ShortLabel(LabelGroup.Editing, "⇥", "Tb"),
    "Esc" to ShortLabel(LabelGroup.Editing, "⎋", "Es"),
    "Del" to ShortLabel(LabelGroup.Editing, "⌦", "Dl"),
)

/**
 * Whether a full label measured [width] × [height] px fits a cap [capWidth] px
 * wide with [inset] px clear either side, in its visible box [capHeight] px high.
 */
internal fun fitsFull(width: Float, height: Float, capWidth: Float, capHeight: Float, inset: Float): Boolean =
    width <= capWidth - 2 * inset && height <= capHeight

/** The groups of [labels] in which some key's full label does not [fit]: those keys all go short. */
internal fun shortGroups(labels: Collection<String>, fit: (String) -> Boolean): Set<LabelGroup> =
    labels.mapNotNullTo(mutableSetOf()) { full -> ShortLabels[full]?.group?.takeIf { !fit(full) } }

/**
 * The visible label for [full]: itself, unless its group is [short]; then its
 * keycap glyph, or the group's alternative text where [hasGlyph] fails for any
 * glyph of the group, so a group never mixes the two.
 */
internal fun labelFor(full: String, short: Set<LabelGroup>, hasGlyph: (String) -> Boolean): String {
    val form = ShortLabels[full]?.takeIf { it.group in short } ?: return full
    val glyphs = ShortLabels.values.filter { it.group == form.group }.all { hasGlyph(it.glyph) }
    return if (glyphs) form.glyph else form.alt
}

// ---------------------------------------------------------------------------------------------
// The panel
// ---------------------------------------------------------------------------------------------

private val KeyShape = HerdlineShapes.medium

/**
 * A cap label's style, drawn and measured alike. It sets the whole style, so
 * the theme's body line height is not inherited: under it the text box
 * outgrew the cap and the glyph lost its bottom.
 */
private val KeyLabelStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)

/** The cap's height; the row around it is 4 dp taller (2 dp on a compact screen), so a thumb's miss lands on a gap. */
private val CapHeight = 44.dp

/**
 * The panel of keys a phone keyboard lacks, above the keyboard in raw input:
 * a tray of two lines of 7 or 8 caps (one line on a landscape phone typing)
 * on `surfaceContainer`, its top edge a 1 dp `outlineVariant` rule. What does
 * not fit one page is on the next, a swipe or a tap on the dots away
 * ([extraKeyPages]); every key the user has enabled is on some page. Ctrl, Alt
 * and ⇧ latch for the next key or character, as on Termux, and show it:
 * `secondaryContainer` with a dot, and TalkBack reads them as a switch, On or
 * Off, so the next key is never silently Ctrl+key. A double tap locks one on
 * until it is tapped again ([latchTap]): a bar instead of the dot, read Locked. Return is `primaryContainer`.
 * Arrows and paging keys repeat while held and stop at the moment the cap is
 * released. The ⌨ key shows the keyboard, or hides it while it is up.
 */
@Composable
fun ExtraKeysRow(
    keys: List<ExtraKey>,
    latched: Int,
    /** The modifiers a double tap locked: still latched after a key uses them. */
    locked: Int,
    onLatch: (latched: Int, locked: Int) -> Unit,
    onKey: (keyCode: Int, repeat: Boolean) -> Unit,
    onText: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    /** Lines a page holds: two, or one on a landscape phone typing (QF-6, `extraKeyRowCount`). */
    rowsOf: Int = 2,
    /** The image key: pick a photo or file for the terminal. */
    onAttach: () -> Unit = {},
    /** Whether the soft keyboard is up, for the ⌨ key's glyph and name. */
    keyboardShown: Boolean = false,
    /** The ⌨ key: hide the keyboard while it is up, else show it. */
    onToggleKeyboard: () -> Unit = {},
    /** Back to Chat, as the header's Chat segment does; a Chat cap ends the keys only where this is set (H6). */
    onChat: (() -> Unit)? = null,
    /** Restores the active key-bar page across recompositions and activity returns (e.g. file picker). */
    initialPage: Int = 0,
    onPageChange: (Int) -> Unit = {},
) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val glyphs = remember { Paint().apply { typeface = Typeface.MONOSPACE } }
    val rowHeight = if (compact) CapHeight + 2.dp else CapHeight + 4.dp
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .drawBehind { drawRect(outline, size = size.copy(height = 1.dp.toPx())) }
            .then(modifier)
            .testTag("extra_keys"),
    ) {
        val panelWidth = maxWidth.value
        val columns = keyColumns(panelWidth, rowsOf)
        val chatNow by rememberUpdatedState(onChat)
        val chatLabel = stringResource(R.string.chat)
        val chatKey = remember(chatLabel) { ExtraKey.Action(chatLabel) { chatNow?.invoke() } }
        val chatShown = onChat != null
        // One line (a landscape phone typing) has no room for a 48 dp strip under it: the page switch is the
        // line's last cap instead, and the keys take one column fewer.
        fun pagesAt(perLine: Int): KeyPages =
            extraKeyPages(keys, perLine, rowsOf).let { if (chatShown) withChatKey(it, chatKey, perLine, rowsOf) else it }
        val capSlot = rowsOf == 1 && columns > MIN_COLUMNS && pagesAt(columns).size > 1
        val keysPerLine = if (capSlot) columns - 1 else columns
        val pages = remember(keys, keysPerLine, rowsOf, chatShown, chatKey) { pagesAt(keysPerLine) }
        if (pages.isEmpty()) return@BoxWithConstraints
        val layout = capLayout(panelWidth, columns)
        val lineWidth = (layout.width * columns + layout.gap * (columns - 1)).dp
        val pager = rememberPagerState(initialPage = initialPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))) { pages.size }
        LaunchedEffect(pager.currentPage) { onPageChange(pager.currentPage) }
        // One form per label group panel-wide: Bold, the latched weight, so a latch never flips the form.
        val short = remember(pages, layout.width, density) {
            val style = KeyLabelStyle.copy(fontWeight = FontWeight.Bold)
            val capWidthPx = with(density) { layout.width.dp.toPx() }
            val capHeightPx = with(density) { CapHeight.toPx() }
            val inset = with(density) { 1.dp.toPx() }
            val labels = buildSet {
                for (page in pages) for (line in page) for (key in line) {
                    add(key.label)
                    if (key is ExtraKey.Key && key.repeats) swipeUpLabel(key.keyCode)?.let { add(it) }
                }
            }
            shortGroups(labels) { full ->
                val size = measurer.measure(full, style, softWrap = false, maxLines = 1, density = density).size
                fitsFull(size.width.toFloat(), size.height.toFloat(), capWidthPx, capHeightPx, inset)
            }
        }
        val shown: (String) -> String = { label -> labelFor(label, short) { glyphs.hasGlyph(it) } }
        val paged = pages.size > 1
        val pageCap = paged && capSlot
        val moreLabel = stringResource(if (pager.currentPage == pages.size - 1) R.string.extra_keys_main else R.string.extra_keys_more)
        val pageState = stringResource(R.string.extra_keys_page, pager.currentPage + 1, pages.size)
        Column(Modifier.fillMaxWidth().semantics { isTraversalGroup = true }) {
            if (latched and KeyEvent.META_CTRL_ON != 0) CtrlQuickStrip(onText)
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxWidth().padding(top = if (compact) 2.dp else 4.dp).height(rowHeight * pages.maxOf { it.size }),
            ) { page ->
                Box(Modifier.fillMaxWidth().padding(horizontal = OUTER_MARGIN_DP.dp), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = lineWidth)) {
                        for (line in pages[page]) {
                            Row(
                                Modifier.fillMaxWidth().height(rowHeight),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(layout.gap.dp),
                            ) {
                                for (key in line) {
                                    KeyCap(
                                        key = key,
                                        shown = shown,
                                        latched = latched,
                                        locked = locked,
                                        // On a page that swipes, a first send waits for the release or the hold, so a swipe only pages.
                                        pages = paged,
                                        keyboardShown = keyboardShown,
                                        rowHeight = rowHeight,
                                        onLatch = onLatch,
                                        onKey = onKey,
                                        onText = onText,
                                        onAttach = onAttach,
                                        onToggleKeyboard = onToggleKeyboard,
                                    )
                                }
                                // A short line keeps its columns: the spare slots are empty, not stretched caps.
                                repeat(keysPerLine - line.size) { Spacer(Modifier.weight(1f)) }
                                if (pageCap) PageCap(
                                    label = "${pager.currentPage + 1}/${pages.size}",
                                    description = pageState,
                                    action = moreLabel,
                                    rowHeight = rowHeight,
                                    onClick = { scope.launch { pager.animateScrollToPage((pager.currentPage + 1) % pages.size) } },
                                )
                            }
                        }
                    }
                }
            }
            if (paged && !pageCap) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(PAGER_HIT_DP.dp)
                        .clickable(onClickLabel = moreLabel, role = Role.Button) {
                            scope.launch { pager.animateScrollToPage((pager.currentPage + 1) % pages.size) }
                        }
                        .semantics { contentDescription = pageState; stateDescription = pageState }
                        .testTag("extra_keys:pages"),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val on = MaterialTheme.colorScheme.onSurfaceVariant
                        repeat(pages.size) { page ->
                            Box(Modifier.size(6.dp).clip(CircleShape).background(if (page == pager.currentPage) on else outline))
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(if (compact) 2.dp else 4.dp))
            }
        }
    }
}

@Composable
private fun CtrlQuickStrip(onText: (String) -> Unit) {
    val haptics = rememberHaptics()
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = OUTER_MARGIN_DP.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        for (key in CtrlQuickKeys) {
            val spoken = stringResource(R.string.extra_key_ctrl_chord, key.text.uppercase())
            Box(
                Modifier.widthIn(min = 48.dp).height(48.dp)
                    .semantics { contentDescription = spoken }
                    .clickable(role = Role.Button) {
                        haptics.tick()
                        // TerminalView.sendText applies the latch and consumes only unlocked modifiers.
                        onText(key.text)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    key.label, style = KeyLabelStyle, color = colors.onSecondaryContainer, maxLines = 1,
                    modifier = Modifier.background(colors.secondaryContainer, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/** The page switch of a one-line panel: a cap that says which page is up and shows the next on a tap. */
@Composable
private fun RowScope.PageCap(label: String, description: String, action: String, rowHeight: Dp, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .weight(1f)
            .height(rowHeight)
            .testTag("extra_keys:page_cap")
            .clickable(onClickLabel = action, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description; stateDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxWidth().height(CapHeight).clip(KeyShape).background(colors.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = KeyLabelStyle, color = colors.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        }
    }
}

/** One cap: its own press state, latch look and TalkBack switch or button. A slot of its line, one [weight] wide. */
@Composable
private fun RowScope.KeyCap(
    key: ExtraKey,
    shown: (String) -> String,
    latched: Int,
    locked: Int,
    pages: Boolean,
    keyboardShown: Boolean,
    rowHeight: Dp,
    onLatch: (latched: Int, locked: Int) -> Unit,
    onKey: (keyCode: Int, repeat: Boolean) -> Unit,
    onText: (String) -> Unit,
    onAttach: () -> Unit,
    onToggleKeyboard: () -> Unit,
) {
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val latchOn = stringResource(R.string.extra_key_latch_on)
    val latchOff = stringResource(R.string.extra_key_latch_off)
    val lockedLabel = stringResource(R.string.extra_key_locked)
    val lockAction = stringResource(R.string.extra_key_lock_action)
    val unlockAction = stringResource(R.string.extra_key_unlock_action)
    val active = key is ExtraKey.Modifier && latched and key.meta != 0
    val lock = key is ExtraKey.Modifier && locked and key.meta != 0
    // When this cap last latched by a tap, for the double tap that locks it.
    var lastTap by remember { mutableLongStateOf(0L) }
    val tapModifier: (Long?) -> Unit = { now ->
        val meta = (key as ExtraKey.Modifier).meta
        val doubled = now != null && now - lastTap <= LOCK_TAP_MS && latched and meta != 0 && locked and meta == 0
        val tap = latchTap(latched, locked, meta, doubled)
        lastTap = if (now != null && tap.latched and meta != 0 && tap.locked and meta == 0) now else 0L
        if (now != null) haptics.play(tap.cue)
        onLatch(tap.latched, tap.locked)
    }
    val enter = key is ExtraKey.Key && key.keyCode == KeyEvent.KEYCODE_ENTER
    var down by remember { mutableStateOf(false) }
    val (rest, ink) = when {
        active -> colors.secondaryContainer to colors.onSecondaryContainer
        enter -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.surfaceContainerHighest to colors.onSurface
    }
    val fill by animateColorAsState(if (down) ink.copy(alpha = 0.16f).compositeOver(rest) else rest, label = "keyFill")
    val spoken = when (key) {
        is ExtraKey.Keyboard -> stringResource(if (keyboardShown) R.string.extra_key_hide_keyboard else R.string.extra_key_show_keyboard)
        else -> SpokenNames[key.label]?.let { stringResource(it) } ?: key.label
    }
    val alternate = if (key is ExtraKey.Key && key.repeats) swipeUpKeyCode(key.keyCode) else null
    val alternateLabel = if (key is ExtraKey.Key && key.repeats) swipeUpLabel(key.keyCode) else null
    val swipeAction = alternateLabel?.let { stringResource(R.string.extra_key_send_alternate, it) }
    var swiped by remember(key) { mutableStateOf(false) }
    val latchDot = colors.primary
    val hit = Modifier
        .weight(1f)
        .height(rowHeight)
        .testTag("key:${key.label}")
        .semantics {
            contentDescription = spoken
            if (key is ExtraKey.Modifier) {
                role = Role.Switch
                toggleableState = ToggleableState(active)
                stateDescription = if (lock) lockedLabel else if (active) latchOn else latchOff
                // The double tap that locks is not a TalkBack gesture: the lock is an action of its own.
                customActions = listOf(
                    CustomAccessibilityAction(if (lock) unlockAction else lockAction) {
                        val next = lockToggle(latched, locked, key.meta)
                        onLatch(next.latched, next.locked)
                        true
                    },
                )
            } else {
                role = Role.Button
                if (alternate != null && swipeAction != null) {
                    customActions = listOf(CustomAccessibilityAction(swipeAction) {
                        haptics.hold()
                        onKey(alternate, false)
                        true
                    })
                }
            }
            onClick {
                when (key) {
                    is ExtraKey.Key -> onKey(key.keyCode, false)
                    is ExtraKey.Text -> onText(key.text)
                    is ExtraKey.Modifier -> tapModifier(null)
                    is ExtraKey.Action -> key.run()
                    is ExtraKey.Attach -> onAttach()
                    is ExtraKey.Keyboard -> onToggleKeyboard()
                }
                true
            }
        }
    val gesture = when (key) {
        is ExtraKey.Key -> if (key.repeats) {
            hit.pointerInput(key, pages) {
                awaitEachGesture {
                    val start = awaitFirstDown()
                    down = true
                    try {
                        // Even on a single page an arrow may turn into a navigation key.
                        val deferred = pages || alternate != null
                        if (!deferred) {
                            haptics.tick()
                            onKey(key.keyCode, false)
                        }
                        var held = false
                        val repeat = scope.launch {
                            delay(400)
                            held = true
                            if (deferred) {
                                haptics.tick()
                                onKey(key.keyCode, false)
                                delay(60)
                            }
                            while (true) {
                                onKey(key.keyCode, true)
                                delay(60)
                            }
                        }
                        val tapped = try {
                            if (alternate == null) waitForUpOrCancellation() != null
                            else awaitArrowTap(start) {
                                val code = swipeUpKeyCode(key.keyCode, repeating = held) ?: return@awaitArrowTap
                                repeat.cancel()
                                swiped = true
                                haptics.hold()
                                onKey(code, false)
                            }
                        } finally {
                            // Up, a swipe stealing the gesture, or this cap
                            // leaving composition: the held job never outlives the hold.
                            repeat.cancel()
                        }
                        if (deferred && !held && tapped) {
                            haptics.tick()
                            onKey(key.keyCode, false)
                        }
                    } finally {
                        swiped = false
                        down = false
                    }
                }
            }
        } else {
            // Esc, Tab, Enter: one tick on the send (release), like the repeating keys.
            hit.press(key, { down = it }) {
                haptics.tick()
                onKey(key.keyCode, false)
            }
        }
        is ExtraKey.Text -> hit.press(key, { down = it }) {
            haptics.tick()
            onText(key.text)
        }
        is ExtraKey.Modifier -> hit.press(key to (latched to locked), { down = it }) {
            tapModifier(android.os.SystemClock.uptimeMillis())
        }
        is ExtraKey.Action -> hit.press(key, { down = it }) { haptics.tick(); key.run() }
        is ExtraKey.Attach -> hit.press(key, { down = it }) { onAttach() }
        is ExtraKey.Keyboard -> hit.press(key to keyboardShown, { down = it }) { onToggleKeyboard() }
    }
    Box(gesture, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(CapHeight)
                .pressScale(down, Press.Icon)
                .clip(KeyShape)
                .background(fill)
                .drawBehind {
                    if (!active) return@drawBehind
                    // The latch's non-colour mark, drawn only, so the cap keeps its size: a dot, or a bar when locked.
                    if (lock) {
                        val half = 6.dp.toPx()
                        val y = size.height - 6.dp.toPx()
                        drawLine(latchDot, Offset(size.width / 2 - half, y), Offset(size.width / 2 + half, y), 2.dp.toPx(), StrokeCap.Round)
                    } else drawCircle(latchDot, 2.dp.toPx(), Offset(size.width / 2, size.height - 6.dp.toPx()))
                },
            contentAlignment = Alignment.Center,
        ) {
            val icon = when (key) {
                is ExtraKey.Keyboard -> if (keyboardShown) R.drawable.ic_key_keyboard_hide else R.drawable.ic_key_keyboard
                else -> KeyIcons[key.label]
            }
            // The measured form ([labelFor]) in the measured style; the clip is only a guard.
            if (icon != null && !swiped) {
                Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            } else Text(
                shown(if (swiped && alternateLabel != null) alternateLabel else key.label),
                style = KeyLabelStyle,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

/** Follow the original finger past the cap's top edge; sideways drags still belong to the pager. */
private suspend fun AwaitPointerEventScope.awaitArrowTap(start: PointerInputChange, onSwipe: () -> Unit): Boolean {
    val threshold = 24.dp.toPx()
    var fired = false
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == start.id } ?: return false
        if (change.isConsumed) return false
        val delta = change.position - start.position
        val upward = -delta.y > abs(delta.x) * 1.3f
        if (!fired && upward && -delta.y > threshold) {
            fired = true
            onSwipe()
        }
        if (fired || (upward && -delta.y > viewConfiguration.touchSlop)) {
            change.consume()
        } else {
            val position = change.position
            if (position.x !in 0f..size.width.toFloat() || position.y > size.height || (position.y < 0 && !upward)) {
                return false
            }
        }
        if (!change.pressed) return !fired
        if (!change.isConsumed) {
            awaitPointerEvent(PointerEventPass.Final)
            if (change.isConsumed) return false
        }
    }
}

/** A tap that reports press state, for the cap's shrink, without a ripple. Redone on a key change. */
private fun Modifier.press(key: Any, onPressed: (Boolean) -> Unit, onTap: () -> Unit): Modifier = pointerInput(key) {
    detectTapGestures(
        onPress = {
            onPressed(true)
            val released = tryAwaitRelease()
            onPressed(false)
            // A cap that lost its press to a swipe sends nothing.
            if (released) onTap()
        },
    )
}

/** A second tap this soon after the one that latched a modifier locks it (H4). */
internal const val LOCK_TAP_MS = 300L

/** The modifiers after a tap on [meta]'s cap, and the word it says. */
internal data class LatchTap(val latched: Int, val locked: Int, val cue: Haptic)

/**
 * A tap on [meta]'s cap: a locked one releases (tick); a [doubled] tap, the second within [LOCK_TAP_MS] of the
 * one that latched it, locks it on until tapped again (hold); else it latches for the next key or unlatches (tick).
 */
internal fun latchTap(latched: Int, locked: Int, meta: Int, doubled: Boolean): LatchTap = when {
    locked and meta != 0 -> LatchTap(latched and meta.inv(), locked and meta.inv(), Haptic.Tick)
    doubled -> LatchTap(latched or meta, locked or meta, Haptic.Hold)
    else -> LatchTap(latched xor meta, locked, Haptic.Tick)
}

/** The modifiers after TalkBack's Lock or Unlock action on [meta]: a locked one releases, else it latches and locks. */
internal fun lockToggle(latched: Int, locked: Int, meta: Int): LatchTap =
    if (locked and meta != 0) LatchTap(latched and meta.inv(), locked and meta.inv(), Haptic.Tick)
    else LatchTap(latched or meta, locked or meta, Haptic.Hold)
