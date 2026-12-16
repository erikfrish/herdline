package io.github.erikfrish.herdline.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.ui.components.DRAWER_ZONE
import io.github.erikfrish.herdline.ui.components.Group
import io.github.erikfrish.herdline.ui.components.ItemRow
import io.github.erikfrish.herdline.ui.components.SectionHeader
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import io.github.erikfrish.herdline.ui.drawerEdge
import io.github.erikfrish.herdline.ui.drawerSettlesOpen
import io.github.erikfrish.herdline.ui.glass.GlassScreen
import io.github.erikfrish.herdline.ui.session.HeaderSwipe
import io.github.erikfrish.herdline.ui.session.TabPeek
import io.github.erikfrish.herdline.ui.session.TabPeekLayer
import io.github.erikfrish.herdline.ui.session.headerSwipes
import io.github.erikfrish.herdline.ui.session.rememberTabSwipeState
import io.github.erikfrish.herdline.ui.session.tabLanding
import io.github.erikfrish.herdline.ui.session.tabSwipe
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the practice session teaches; each is ticked off the first time it is done for real. */
internal enum class Practice { EdgeSwipe, Crook, ContentSwipe, TitleSwipe, TitleDown, TitleUp }

/** [done] with [step] added, as a bitmask over [Practice] (it survives rotation). */
internal fun practiced(done: Int, step: Practice): Int = done or (1 shl step.ordinal)

internal fun isPracticed(done: Int, step: Practice): Boolean = done and (1 shl step.ordinal) != 0

private const val TAB_COUNT = 3

/** The Gestures guide page under Settings › Layout. */
@Composable
internal fun GesturesGuideScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onBack)
    GlassScreen(title = stringResource(R.string.gestures_guide_title), onBack = onBack, modifier = modifier) { padding ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).testTag("settings:gestures_guide")) {
            GesturesGuide()
        }
    }
}

/**
 * A real, local practice session: the same swipes the session screen listens to (the drawer edge, the tab swipe
 * with its peek card, the title's four swipes, the crook), working on three made-up tabs; nothing touches a host.
 * The list under it says what each does and ticks what has been tried. The bottom bar is plain on purpose: it does
 * not swipe.
 */
@Composable
internal fun GesturesGuide(modifier: Modifier = Modifier) {
    var done by rememberSaveable { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = guideTabs()
    var attempt by remember { mutableIntStateOf(0) }
    Column(modifier) {
        SectionHeader(stringResource(R.string.gestures_guide_practice))
        Box(Modifier.padding(horizontal = 16.dp)) {
            androidx.compose.runtime.key(attempt) {
                PracticeSession(tabs, tab, { tab = it }, { done = practiced(done, it) })
            }
        }
        SectionHeader(stringResource(R.string.gestures_guide_list))
        Group {
            GuideRow(Practice.EdgeSwipe, done, R.string.gestures_guide_edge, R.string.gestures_guide_edge_help)
            GuideRow(Practice.Crook, done, R.string.gestures_guide_crook, R.string.gestures_guide_crook_help)
            GuideRow(Practice.ContentSwipe, done, R.string.gestures_guide_content, R.string.gestures_guide_content_help)
            GuideRow(Practice.TitleSwipe, done, R.string.gestures_guide_title_swipe, R.string.gestures_guide_title_swipe_help)
            GuideRow(Practice.TitleDown, done, R.string.gestures_guide_title_down, R.string.gestures_guide_title_down_help)
            GuideRow(Practice.TitleUp, done, R.string.gestures_guide_title_up, R.string.gestures_guide_title_up_help)
            ItemRow(stringResource(R.string.gestures_guide_bar), stringResource(R.string.gestures_guide_bar_help), detailMaxLines = Int.MAX_VALUE)
            ItemRow(stringResource(R.string.gestures_guide_back), stringResource(R.string.gestures_guide_back_help), detailMaxLines = Int.MAX_VALUE)
            ItemRow(stringResource(R.string.gestures_guide_sheet), stringResource(R.string.gestures_guide_sheet_help), detailMaxLines = Int.MAX_VALUE)
        }
        TextButton(onClick = { done = 0; tab = 0; attempt++ }, Modifier.padding(horizontal = 8.dp, vertical = 8.dp).testTag("guide:reset")) {
            Text(stringResource(R.string.gestures_guide_reset))
        }
    }
}

@Composable
private fun GuideRow(step: Practice, done: Int, title: Int, help: Int) {
    val tried = isPracticed(done, step)
    val state = stringResource(if (tried) R.string.gestures_guide_tried else R.string.gestures_guide_untried)
    ItemRow(
        title = stringResource(title),
        detail = stringResource(help),
        detailMaxLines = Int.MAX_VALUE,
        trailing = {
            if (tried) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
        },
        modifier = Modifier.semantics { stateDescription = state }.testTag("guide:${step.name}"),
    )
}

private class GuideTab(val title: String, val status: AgentStatus, val says: String)

@Composable
private fun guideTabs(): List<GuideTab> = listOf(
    GuideTab(stringResource(R.string.gestures_guide_tab1), AgentStatus.Working, stringResource(R.string.gestures_guide_tab1_says)),
    GuideTab(stringResource(R.string.gestures_guide_tab2), AgentStatus.Blocked, stringResource(R.string.gestures_guide_tab2_says)),
    GuideTab(stringResource(R.string.gestures_guide_tab3), AgentStatus.Done, stringResource(R.string.gestures_guide_tab3_says)),
)

@Composable
private fun PracticeSession(tabs: List<GuideTab>, tab: Int, onTab: (Int) -> Unit, onDone: (Practice) -> Unit) {
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipe = rememberTabSwipeState(haptics)
    val host = stringResource(R.string.gestures_guide_host)
    swipe.has = { by -> by != 0 && tab + by in tabs.indices }
    swipe.onStep = { by ->
        onTab((tab + by).coerceIn(0, tabs.lastIndex))
        onDone(Practice.ContentSwipe)
    }
    fun peek(by: Int) = tabs.getOrNull(tab + by)?.let { TabPeek(it.title, it.status, it.says, host, null, tab + by + 1, tabs.size) }
    val working = tabs.withIndex().count { it.index != tab && it.value.status == AgentStatus.Working }

    // The sidebar, as a share 0..1 open; the finger and the settle both go through it.
    val open = remember { Animatable(0f) }
    var panelPx by remember { mutableIntStateOf(1) }
    var width by remember { mutableIntStateOf(1) }
    var note by remember { mutableStateOf<String?>(null) }
    val keyboardHidden = stringResource(R.string.gestures_guide_keyboard_hidden)
    val shape = RoundedCornerShape(16.dp)
    fun settle(to: Float) = scope.launch { open.animateTo(to, tween(200)) }
    fun title(direction: HeaderSwipe) {
        when (direction) {
            HeaderSwipe.Left, HeaderSwipe.Right -> {
                val by = if (direction == HeaderSwipe.Left) 1 else -1
                if (tab + by in tabs.indices) onTab(tab + by)
                onDone(Practice.TitleSwipe)
            }
            HeaderSwipe.Down -> { settle(1f); onDone(Practice.TitleDown) }
            HeaderSwipe.Up -> { note = keyboardHidden; onDone(Practice.TitleUp) }
        }
    }
    LaunchedEffect(note) {
        if (note != null) {
            delay(1_500)
            note = null
        }
    }
    val target = remember { Any() }
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().height(360.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).testTag("guide:sandbox"),
    ) {
        Box(
            Modifier.fillMaxSize().onSizeChanged { width = it.width }.drawerEdge(
                active = { open.value < 0.01f },
                edge = 0.dp,
                band = with(density) { (width * DRAWER_ZONE).toDp() },
                top = 56.dp,
                onStart = {},
                onDrag = { dx -> scope.launch { open.snapTo((open.value + dx / panelPx).coerceIn(0f, 1f)) } },
                onEnd = { velocity ->
                    val opens = drawerSettlesOpen(open.value, velocity / density.density)
                    settle(if (opens) 1f else 0f)
                    if (opens) onDone(Practice.EdgeSwipe)
                },
            ),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surfaceContainer), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { settle(1f); onDone(Practice.Crook) }, Modifier.testTag("guide:crook")) {
                        Icon(painterResource(R.drawable.ic_session_crook), stringResource(R.string.drawer_menu), Modifier.size(28.dp))
                    }
                    Row(
                        Modifier.weight(1f).fillMaxHeight().headerSwipes(true, target, ::title).clickable { settle(1f) }.testTag("guide:title"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tabs[tab].title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Icon(Icons.Default.KeyboardArrowDown, null)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().tabSwipe(true, swipe).testTag("guide:content")) {
                    Column(
                        Modifier.fillMaxSize().tabLanding(swipe, tab.toString()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Bubble(tabs[tab].title, MaterialTheme.colorScheme.secondaryContainer, Alignment.End)
                        Bubble(tabs[tab].says, MaterialTheme.colorScheme.surfaceContainerHigh, Alignment.Start)
                        Text(
                            stringResource(R.string.gestures_guide_here),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp),
                        )
                    }
                    TabPeekLayer(swipe, peek(-1), peek(1), working)
                    note?.let {
                        Surface(
                            shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme.inverseSurface,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).testTag("guide:note"),
                        ) { Text(it, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge) }
                    }
                }
                // The bottom bar: no swipe of any kind here.
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(8.dp).testTag("guide:bar"),
                ) {
                    Text(stringResource(R.string.gestures_guide_bar_placeholder), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
            if (open.value > 0f) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = open.value }.background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)).clickable { settle(0f) }.testTag("guide:scrim"))
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxHeight().width(220.dp).onSizeChanged { panelPx = it.width.coerceAtLeast(1) }
                    .graphicsLayer { translationX = -panelPx * (1f - open.value) }.testTag("guide:sidebar"),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(host, style = MaterialTheme.typography.titleMedium)
                    tabs.forEachIndexed { i, t ->
                        Text(
                            t.title,
                            Modifier.fillMaxWidth().clickable { onTab(i); settle(0f) }.padding(vertical = 8.dp),
                            color = if (i == tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Bubble(text: String, color: androidx.compose.ui.graphics.Color, side: Alignment.Horizontal) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = side) {
        Surface(shape = RoundedCornerShape(16.dp), color = color) {
            Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}
