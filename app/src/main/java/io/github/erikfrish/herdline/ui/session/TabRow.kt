package io.github.erikfrish.herdline.ui.session

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import io.github.erikfrish.herdline.ui.places.Ending
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.ui.components.StatusGlyph
import io.github.erikfrish.herdline.ui.components.bumps
import io.github.erikfrish.herdline.ui.components.statusSpoken
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GlassMenuItem
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.util.lerp
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.enter
import io.github.erikfrish.herdline.ui.components.exit
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Titles in the tab row are cut here, so one long task title never hides its neighbours. */
private const val TAB_TITLE_CHARS = 18

/** [title] cut to [TAB_TITLE_CHARS] code points with an ellipsis. */
internal fun tabRowTitle(title: String): String {
    val count = title.codePointCount(0, title.length)
    if (count <= TAB_TITLE_CHARS) return title
    return title.substring(0, title.offsetByCodePoints(0, TAB_TITLE_CHARS - 1)).trimEnd() + "…"
}

/**
 * The first pane of [tab] whose delivery is unconfirmed ([held] pane ids,
 * from `DraftStore.held`), or null: a tab is held when any of its panes is
 *. The id names the badge's `held:<pane id>` tag.
 */
internal fun ShellView.heldPaneOf(tab: String, held: Set<String>): String? =
    if (held.isEmpty()) null else panes.firstOrNull { it.tab == tab && it.id in held }?.id

/**
 * The tabs marked "changed since you looked" after the tabs went from the
 * statuses [before] to [now]: a tab that was marked stays so, and a tab whose
 * glyph [bumps] (a real change into Blocked or Done) is marked, until it is
 * the [selectedId] tab, which never is. A tab with no earlier status is not
 * marked: nothing was seen before, so nothing changed since. When that is the
 * set [unseen] already holds, it is [unseen] itself, so a frame that changes
 * no mark hands the same instance down and the rows that take it can skip.
 */
internal fun nextUnseen(before: Map<String, AgentStatus>, now: List<Tab>, selectedId: String?, unseen: Set<String>): Set<String> =
    now.mapNotNullTo(HashSet()) { t ->
        t.id.takeIf { it != selectedId && (it in unseen || bumps(before[it], t.status)) }
    }.let { if (it == unseen) unseen else it }

/** What [rememberUnseenTabs] last applied: each tab's status and the marked tabs. */
internal class SeenTabs(
    var statuses: Map<String, AgentStatus> = emptyMap(),
    var unseen: Set<String> = emptySet(),
)

/**
 * [SeenTabs] as saved state: tab ids with their status names, then the
 * marked ids, so a font or locale change or a process death keeps the
 * marks. A status name this build doesn't know drops that tab's status.
 */
internal val SeenTabsSaver: Saver<SeenTabs, Any> = Saver(
    save = { arrayListOf(ArrayList(it.statuses.keys), ArrayList(it.statuses.values.map(AgentStatus::name)), ArrayList(it.unseen)) },
    restore = { saved ->
        @Suppress("UNCHECKED_CAST")
        val (ids, names, unseen) = saved as List<List<String>>
        val statuses = ids.zip(names).mapNotNull { (id, name) -> AgentStatus.entries.firstOrNull { it.name == name }?.let { id to it } }
        SeenTabs(statuses.toMap(), unseen.toSet())
    },
)

/**
 * The tabs marked changed since the user looked ([nextUnseen]), tracked over
 * recompositions and saved state, per [node] and [session]. Kept by the
 * session screen, so the strip, the place button and the Tabs sheet's rows
 * (SN-2) show one and the same set, whichever of them is on screen.
 */
@Composable
internal fun rememberUnseenTabs(tabs: List<Tab>, selectedId: String?, node: String, session: String): Set<String> {
    // Plain fields, written after each applied composition, so a discarded one changes nothing.
    val seen = rememberSaveable(node, session, saver = SeenTabsSaver) { SeenTabs() }
    val unseen = nextUnseen(seen.statuses, tabs, selectedId, seen.unseen)
    SideEffect {
        seen.statuses = tabs.associate { it.id to it.status }
        seen.unseen = unseen
    }
    return unseen
}

/** The changed mark: a [color] dot cut out of what is under it by a [halo] ring at [center]. */
internal fun DrawScope.drawUnseenMark(center: Offset, halo: Color, color: Color) {
    drawCircle(halo, radius = 4.dp.toPx(), center = center)
    drawCircle(color, radius = 2.5.dp.toPx(), center = center)
}

/**
 * Where the changed mark sits on a status glyph [glyph] px wide, centred in
 * a [box] (StatusGlyph's slot): the glyph's top end corner, so a 24 dp row
 * slot puts it on the glyph, not on the slot's corner.
 */
internal fun unseenCorner(box: Size, glyph: Float, rtl: Boolean): Offset {
    val half = glyph / 2
    return Offset(box.width / 2 + if (rtl) -half else half, box.height / 2 - half)
}

/**
 * The changed mark ([drawUnseenMark]) over a status glyph [glyph] wide, on
 * its corner ([unseenCorner]), when [marked]. Drawn over the glyph and
 * outside its bump's layer, so it holds still and overflows into the gap:
 * the row keeps its bounds. [halo] is the colour the row is drawn on.
 */
internal fun Modifier.unseenMark(marked: Boolean, glyph: Dp, halo: Color, color: Color): Modifier =
    if (!marked) this else drawWithContent {
        drawContent()
        drawUnseenMark(unseenCorner(size, glyph.toPx(), layoutDirection == LayoutDirection.Rtl), halo, color)
    }

/** A row's spoken state (SN-2): [changed], when there is one, first, then the [others] in order; null when it has none. */
internal fun changedFirst(changed: String?, others: List<String?>): String? =
    (listOf(changed) + others).filterNotNull().joinToString(", ").takeIf { it.isNotEmpty() }

/** A tab's Rename and Close tab, from a long press on it in the strip or on the session's place button. */
@Composable
internal fun TabMenu(expanded: Boolean, onDismiss: () -> Unit, onRename: (() -> Unit)?, onClose: (() -> Unit)?, ending: Ending = Ending.Close) {
    GlassMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onRename != null) GlassMenuItem(stringResource(R.string.rename_tab), Icons.Default.Edit, onClick = { onDismiss(); onRename() })
        if (onClose != null) GlassMenuItem(stringResource(sessionEndingLabel(ending)), Icons.Default.Close, onClick = { onDismiss(); onClose() }, destructive = true)
    }
}

/**
 * The workspace's tabs in Herdr order, one optional 48 dp row (Settings › Layout › Tab strip): a scrolling strip
 * that keeps the active tab centred and fades where tabs are hidden; it moves
 * by swipe or scroll only. The header's place button opens Tabs. A long
 * press on a tab offers rename and close, as the ⋮ menu does for the focused one.
 * [heldPane] names a tab's pane with an unconfirmed delivery, which marks
 * the tab with a lock and "delivery not confirmed" (AUDIT R7); no tap of its own.
 * [tabState] adds a spoken state of the caller's, such as Chat's "Reading here" (CT-1).
 * A background tab in [unseen] ([rememberUnseenTabs]) gets a dot on its
 * glyph's corner and "changed" until it is selected; the glyph's own bump is
 * the one-off cue. [backdrop] is the colour the row is drawn on, so the dot's
 * halo matches it exactly. [hostOffline] draws every tab's dot as the offline ring.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TabRow(
    tabs: List<Tab>,
    title: (Tab) -> String,
    selectedId: String?,
    accent: Color,
    onTab: (String) -> Unit,
    onRename: ((Tab) -> Unit)?,
    onClose: ((Tab) -> Unit)?,
    /** What [onClose] does on this backend, for the menu's label. */
    ending: Ending = Ending.Close,
    // Required: the row draws on the header's colour, not surface, and a default would hide a missed caller.
    backdrop: Color,
    heldPane: (Tab) -> String? = { null },
    tabState: (Tab) -> String? = { null },
    // Required, as the header's: a default would hide a caller that forgot to track it.
    unseen: Set<String>,
    // The host is unreachable: its tabs' dots all show the offline ring, not a status that cannot be known.
    hostOffline: Boolean = false,
    // A tab swipe's pull toward a neighbour (TabSwipeState.lean), read at draw time: the underline leans that way.
    lean: () -> Float = { 0f },
) {
    val list = rememberLazyListState()
    val haptics = rememberHaptics()
    val selected = tabs.indexOfFirst { it.id == selectedId }
    LaunchedEffect(selected, tabs.size) {
        if (selected < 0) return@LaunchedEffect
        if (list.layoutInfo.visibleItemsInfo.none { it.index == selected }) list.scrollToItem(selected)
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == selected } ?: return@LaunchedEffect
        val viewport = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
        list.animateScrollBy((item.offset + item.size / 2 - viewport / 2).toFloat())
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // Guarded to 3:1 on the bar (surfaceContainer) and the page: a raw node colour can fall to 2.59.
    val scheme = MaterialTheme.colorScheme
    val indicator = remember(accent, scheme) {
        ensureContrast(accent, listOf(scheme.surfaceContainer, scheme.surface), 3f, if (scheme.background.luminance() < 0.5f) Color.White else Color.Black)
    }
    val heldState = stringResource(R.string.held_state)
    val changedState = stringResource(R.string.tab_changed)
    val markColor = MaterialTheme.colorScheme.onSurface
    // The halo cuts the dot out of the glyph beneath it, in the row's own backdrop.
    val haloColor = backdrop
    // I1: one underline over the strip that glides between tabs as the mode pill does, its leading edge
    // first and the trailing one 25 ms after. Its edges are read from the live layout every frame, so the
    // strip's own scroll carries it; a tab that was off screen (or motion off) puts it there at once.
    val allowed = motionAllowed()
    val lead = remember { Animatable(1f) }
    val trail = remember { Animatable(1f) }
    val from = remember { mutableStateOf<String?>(null) }
    val placedOn = remember { mutableStateOf(selectedId) }
    LaunchedEffect(selectedId) {
        val before = placedOn.value
        placedOn.value = selectedId
        val shown = list.layoutInfo.visibleItemsInfo
        if (!allowed || !selectionChanged(before, selectedId) || shown.none { it.key == before } || shown.none { it.key == selectedId }) {
            from.value = null
            lead.snapTo(1f)
            trail.snapTo(1f)
            return@LaunchedEffect
        }
        from.value = before
        lead.snapTo(0f)
        trail.snapTo(0f)
        coroutineScope {
            launch { lead.animateTo(1f, glide()) }
            launch {
                delay(25)
                trail.animateTo(1f, glide())
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().height(48.dp).testTag("session:tabrow"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val fade = 40.dp
            LazyRow(
                state = list,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp)
                    // Offscreen for the edge fades.
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                        clip = true
                    }
                    .drawWithContent {
                        drawContent()
                        val inset = 10.dp.toPx()
                        fun edges(id: String?) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.let { (it.offset + inset) to (it.offset + it.size - inset) }
                        edges(selectedId)?.let { at ->
                            // While a swipe drags, the underline leans toward the neighbour it pulls in (I1).
                            val pull = if (allowed && from.value == null) lean() else 0f
                            val toward = if (pull == 0f) null else tabs.getOrNull(selected + if (pull > 0f) 1 else -1)?.let { edges(it.id) }
                            val to = toward?.let { n -> lerp(at.first, n.first, abs(pull)) to lerp(at.second, n.second, abs(pull)) } ?: at
                            val was = edges(from.value) ?: to
                            val forward = to.first > was.first
                            val s = lerp(was.first, to.first, if (forward) trail.value else lead.value)
                            val e = lerp(was.second, to.second, if (forward) lead.value else trail.value)
                            val line = 3.dp.toPx()
                            if (e > s) drawRect(indicator, topLeft = Offset(s, size.height - line), size = Size(e - s, line))
                        }
                        val edge = fade.toPx()
                        if (list.canScrollBackward) {
                            drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), 0f, edge), size = Size(edge, size.height), blendMode = BlendMode.DstOut)
                        }
                        if (list.canScrollForward) {
                            drawRect(
                                Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), size.width - edge, size.width),
                                topLeft = Offset(size.width - edge, 0f),
                                size = Size(edge, size.height),
                                blendMode = BlendMode.DstOut,
                            )
                        }
                    }
                    .testTag("session:tabs"),
            ) {
                itemsIndexed(tabs, key = { _, t -> t.id }) { _, t ->
                    val chosen = t.id == selectedId
                    // Tabs that come or go fade, and the others glide to their new places (I3).
                    val arrive = if (allowed) Modifier.animateItem(fadeInSpec = enter(), placementSpec = glide(), fadeOutSpec = exit()) else Modifier
                    val text by animateColorAsState(if (chosen) MaterialTheme.colorScheme.onSurface else muted, label = "tabText")
                    var menu by remember { mutableStateOf(false) }
                    val held = heldPane(t)
                    val mark = t.id in unseen
                    val state = listOfNotNull(tabState(t), statusSpoken(t.status), changedState.takeIf { mark }, held?.let { heldState }).joinToString(", ")
                    Box(arrive.fillMaxHeight()) {
                        Row(
                            Modifier
                                .fillMaxHeight()
                                .semantics {
                                    this.selected = chosen
                                    if (state.isNotEmpty()) stateDescription = state
                                }
                                .combinedClickable(
                                    role = Role.Tab,
                                    hapticFeedbackEnabled = false,
                                    // A tick only when the pick changes the tab: a re-tap of the shown one is silent.
                                    onClick = {
                                        if (selectionChanged(selectedId, t.id)) haptics.tick()
                                        onTab(t.id)
                                    },
                                    onLongClick = if (onRename != null || onClose != null) ({
                                        haptics.hold()
                                        menu = true
                                    }) else null,
                                    onLongClickLabel = stringResource(R.string.more),
                                )
                                .padding(horizontal = 12.dp)
                                .testTag("tab:${t.label}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Only reserve the 10 dp glyph slot when something is actually drawn (Working/Blocked/Done,
                            // offline ring, or unseen mark). An Idle tab draws nothing, so reserving the empty slot +
                            // 6 dp gap shifted the title 16 dp right of the tab's underline indicator.
                            val hasGlyph = hostOffline || t.status == AgentStatus.Working || t.status == AgentStatus.Blocked || t.status == AgentStatus.Done
                            if (hasGlyph) {
                                StatusGlyph(t.status, 10.dp, Modifier.unseenMark(mark, 10.dp, haloColor, markColor), offline = hostOffline)
                            } else if (mark) {
                                // NIT-2: a marked tab whose agent is Idle/Unknown keeps the mark on a bare glyph-sized box.
                                Box(Modifier.size(10.dp).unseenMark(true, 10.dp, haloColor, markColor))
                            }
                            Text(
                                tabRowTitle(title(t)),
                                color = text,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (chosen) FontWeight.Medium else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (held != null) {
                                Icon(Icons.Filled.Lock, null, tint = muted, modifier = Modifier.size(12.dp).testTag("held:$held"))
                            }
                        }
                        TabMenu(menu, onDismiss = { menu = false }, onRename = onRename?.let { rename -> { rename(t) } }, onClose = onClose?.let { close -> { close(t) } }, ending = ending)
                    }
                }
            }
        }
    }
}

/** Whether picking [picked] changes a selection now on [current]: only then does the pick tick. */
internal fun <T> selectionChanged(current: T, picked: T): Boolean = current != picked
