package io.github.erikfrish.herdline.ui.chat.tsp

import androidx.compose.material3.minimumInteractiveComponentSize
import io.github.erikfrish.herdline.ui.components.Press
import io.github.erikfrish.herdline.ui.components.pressScale
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.fillMaxHeight
import io.github.erikfrish.herdline.core.tsp.TspCompletion
import io.github.erikfrish.herdline.core.tsp.TspComposer
import io.github.erikfrish.herdline.core.tsp.TspLive
import io.github.erikfrish.herdline.core.tsp.TspMeter
import io.github.erikfrish.herdline.core.tsp.TspSpan
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.tsp.TspView
import io.github.erikfrish.herdline.core.tsp.chipSplit
import io.github.erikfrish.herdline.core.tsp.effortGlyph
import io.github.erikfrish.herdline.core.tsp.tspCompletion
import io.github.erikfrish.herdline.core.tsp.tspComposer
import io.github.erikfrish.herdline.core.tsp.tspDockExtras
import io.github.erikfrish.herdline.core.tsp.tspLayer
import io.github.erikfrish.herdline.core.tsp.tspQueueItems
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The composer's bottom-row parts from omp's bar: the model chip (effort glyph, name, chevron) at the
 * start, the token rate and cost as one group after it. Send follows in the caller's row.
 */
@Composable
fun RowScope.TspBarParts(composer: TspComposer, live: TspLive, c: TspColors) {
    val model = composer.modelId
    BarParts(
        modelName = if (model != null) composer.modelName else null,
        effort = composer.effort?.str("level"),
        rate = composer.rate,
        cost = composer.cost,
        c = c,
        onModel = composer.modelClick?.let { act -> { live.action(model.orEmpty(), act) } },
        onCost = composer.costId?.let { id -> composer.costClick?.let { act -> { live.action(id, act) } } },
    )
    composer.meter?.let { m -> MeterChip(m, c, m.action?.let { act -> { live.action(m.id, act) } }) }
}

/**
 * The composer's second-row chips, whoever feeds them: the model pill, then (omp-native only) rate and cost.
 * The model pill is a 32 dp outline in a 48 dp touch target, as the context pill is, so the two read as
 * one pair. The rate/cost group keeps at most [FACTS_MAX] and drops the rate first, then the cost; the
 * pill takes the rest, its provider prefix ellipsized before the model's own id.
 */
@Composable
fun RowScope.BarParts(
    modelName: List<TspSpan>?,
    effort: String?,
    rate: String?,
    cost: String?,
    c: TspColors,
    onModel: (() -> Unit)?,
    onCost: (() -> Unit)?,
) {
    if (modelName != null) {
        Row(
            Modifier.padding(start = 8.dp).weight(1f, fill = false).let { if (rate != null || cost != null) it.widthIn(max = 156.dp) else it }.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).animateContentSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The row is the 48 dp target; the 32 dp outline is drawn inside it, so the effort glyph gets the full height too.
            val edge = c.outline
            Row(
                Modifier.weight(1f, fill = false).heightIn(min = 48.dp)
                    .drawBehind {
                        val inset = 8.dp.toPx()
                        drawRoundRect(
                            edge, Offset(0f, inset), Size(size.width, size.height - 2 * inset),
                            CornerRadius(size.height), style = Stroke(1.dp.toPx()),
                        )
                    }
                    .padding(start = 10.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (prefix, tail) = chipSplit(modelName)
                Row(
                    Modifier.weight(1f, fill = false).fillMaxHeight().clip(RoundedCornerShape(24.dp))
                        .let { if (onModel != null) it.clickable(role = Role.Button, onClick = onModel) else it }
                        .padding(horizontal = 2.dp).testTag("tsp:model"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (effort != null) {
                        val described = stringResource(R.string.tsp_effort_description, effort)
                        Text(effortGlyph(effort), Modifier.clearAndSetSemantics { contentDescription = described }.testTag("tsp:effort"), color = effortTint(effort, c), fontSize = 14.sp)
                    }
                    // Read as one id, "provider/model": the provider gives way, ellipsized, before the model does.
                    if (prefix != null) TspText(prefix, c, Modifier.weight(1f, fill = false), TextStyle(fontSize = 13.sp), c.muted, maxLines = 1)
                    TspText(tail, c, Modifier.wrapContentWidth(), TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium), c.accent, maxLines = 1)
                    if (onModel != null) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp), tint = c.muted)
                    else Spacer(Modifier.width(8.dp))
                }
            }
        }
    }
    if (rate != null || cost != null) TrailingFacts(rate, cost, c, onCost, Modifier.widthIn(max = FACTS_MAX))
}

/** The widest the rate/cost group gets beside the model chip. */
private val FACTS_MAX = 120.dp

/** Rate then cost, the rate dropped first and the cost next when [modifier]'s width is short. */
@Composable
private fun TrailingFacts(rate: String?, cost: String?, c: TspColors, onCost: (() -> Unit)?, modifier: Modifier) {
    Layout(
        content = {
            Text(rate.orEmpty(), color = c.muted, style = monoStyle(11.5.sp), maxLines = 1, softWrap = false)
            Text(
                cost.orEmpty(),
                Modifier.let { m -> if (onCost != null) m.minimumInteractiveComponentSize().clip(RoundedCornerShape(6.dp)).clickable(onClick = onCost) else m }
                    .padding(horizontal = 6.dp, vertical = 6.dp).testTag("tsp:cost"),
                color = c.muted, style = monoStyle(12.sp), maxLines = 1, softWrap = false,
            )
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0)
        val gap = 8.dp.roundToPx()
        val r = if (rate != null) measurables[0].measure(loose.copy(maxWidth = Int.MAX_VALUE)) else null
        val k = if (cost != null) measurables[1].measure(loose.copy(maxWidth = Int.MAX_VALUE)) else null
        val room = constraints.maxWidth
        val showCost = k != null && k.width <= room
        val showRate = r != null && showCost.let { it || k == null } && r.width + (if (showCost) k!!.width + gap else 0) <= room
        val shownCost = k.takeIf { showCost }
        val shownRate = r.takeIf { showRate }
        val width = (shownRate?.width ?: 0) + (shownCost?.width ?: 0) + if (shownRate != null && shownCost != null) gap else 0
        val height = maxOf(shownRate?.height ?: 0, shownCost?.height ?: 0)
        layout(width, height) {
            var x = 0
            shownRate?.let { it.placeRelative(x, (height - it.height) / 2); x += it.width + gap }
            shownCost?.let { it.placeRelative(x, (height - it.height) / 2) }
        }
    }
}

/** omp's completion for what is typed: a card of rows (icon, name, description, hint) right over the field. */
@Composable
fun TspCompletionCard(completion: TspCompletion, live: TspLive, c: TspColors, modifier: Modifier = Modifier) {
    // Match Tern's mobile completion behaviour: tapping a `/` command runs it via `activate`,
    // whereas `@file` rows (icon `file`/`folder`) insert via `select`.
    val runCommand = completion.items.none { it.icon == "file" || it.icon == "folder" }
    CompletionCard(completion, c, modifier) { live.accept(completion.listId, it, activate = runCommand) }
}

@Composable
fun CompletionCard(completion: TspCompletion, c: TspColors, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    if (completion.items.isEmpty()) return
    Column(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(c.surface)
            .border(1.dp, c.outline, RoundedCornerShape(16.dp)).heightIn(max = 308.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp).testTag("tsp:completion"),
    ) {
        for (item in completion.items) {
            val selected = item.id == completion.selected
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) c.hover else Color.Transparent)
                    .selectable(selected = selected, role = Role.Button) { onPick(item.id) }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                TspIconView(item.icon, c.muted, 20.dp)
                TspText(item.label, c, Modifier.widthIn(max = 180.dp), monoStyle(14.sp), c.text, mono = item.mono, maxLines = 1)
                if (item.detail.isNotEmpty()) TspText(item.detail, c, Modifier.weight(1f), TextStyle(fontSize = 13.sp), c.muted, maxLines = 1)
                else Spacer(Modifier.weight(1f))
                item.hint?.let { Text(it, Modifier.widthIn(max = 150.dp), color = c.dim, style = monoStyle(12.sp), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
fun TspDockOver(view: TspView, live: TspLive, c: TspColors) {
    val dock = view.dock ?: return
    val queue = remember(dock) { tspQueueItems(dock) }
    val extras = remember(dock) { tspDockExtras(dock) }
    if (queue.isEmpty() && extras.isEmpty()) return
    val shape = RoundedCornerShape(16.dp)
    val panel = Modifier.fillMaxWidth().clip(shape).background(c.surface).border(1.dp, c.outline, shape)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (queue.isNotEmpty()) Column(panel) {
            for (item in queue) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TspBadgeChip(stringResource(R.string.ingress_queue_kind_queue), c.tone(item.tone) ?: c.accent, Modifier)
                    Text(item.text, Modifier.weight(1f), color = c.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (item.click != null) {
                        IconButton(onClick = { live.action(item.id, item.click) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Close, stringResource(R.string.attachment_remove, item.text), Modifier.size(18.dp), tint = c.muted)
                        }
                    } else Spacer(Modifier.width(4.dp))
                }
            }
        }
        for (node in extras) {
            Box(panel.padding(12.dp)) { TspNodeView(node, c, live) }
        }
    }
}

/** omp's completion for what is typed, when it has one open; its prediction ghost is the field's own placeholder. */
@Composable
fun TspCompletionOver(view: TspView, live: TspLive, c: TspColors) {
    val completion = remember(view.layer) { tspCompletion(tspLayer(view.layer).completion) }
    if (completion != null) TspCompletionCard(completion, live, c)
}

/**
 * One compact row of terminal keys over the keyboard matching ExtraKeys' keycaps.
 * It slides open and closed with [visible]; still when [motion] is off.
 */
@Composable
fun TspKeyStrip(
    visible: Boolean,
    motion: Boolean,
    c: TspColors,
    onEsc: () -> Unit,
    onTab: () -> Unit,
    onLeft: () -> Unit,
    onDown: () -> Unit,
    onUp: () -> Unit,
    onRight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.animation.AnimatedVisibility(
        visible,
        modifier,
        enter = androidx.compose.animation.expandVertically(io.github.erikfrish.herdline.ui.chat.tsp.finite(motion, io.github.erikfrish.herdline.ui.components.glide()), expandFrom = Alignment.Top) +
            androidx.compose.animation.fadeIn(io.github.erikfrish.herdline.ui.chat.tsp.finite(motion, androidx.compose.animation.core.tween(160))),
        exit = androidx.compose.animation.shrinkVertically(io.github.erikfrish.herdline.ui.chat.tsp.finite(motion, androidx.compose.animation.core.tween(140)), shrinkTowards = Alignment.Top) +
            androidx.compose.animation.fadeOut(io.github.erikfrish.herdline.ui.chat.tsp.finite(motion, androidx.compose.animation.core.tween(100))),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).testTag("tsp:keys"),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TspKeyCap("Esc", null, null, onEsc, "tsp:key:esc")
            TspKeyCap("Tab", null, null, onTab, "tsp:key:tab")
            TspKeyCap(null, R.drawable.ic_key_left, stringResource(R.string.extra_key_spoken_left), onLeft, "tsp:key:left")
            TspKeyCap(null, R.drawable.ic_key_down, stringResource(R.string.extra_key_spoken_down), onDown, "tsp:key:down")
            TspKeyCap(null, R.drawable.ic_key_up, stringResource(R.string.extra_key_spoken_up), onUp, "tsp:key:up")
            TspKeyCap(null, R.drawable.ic_key_right, stringResource(R.string.extra_key_spoken_right), onRight, "tsp:key:right")
        }
    }
}

@Composable
private fun RowScope.TspKeyCap(label: String?, iconRes: Int?, spoken: String?, onClick: () -> Unit, tag: String) {
    val colors = androidx.compose.material3.MaterialTheme.colorScheme
    val fill = colors.surfaceContainerHighest
    val ink = colors.onSurface
    Box(
        Modifier.weight(1f).heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick).testTag(tag)
            .let { if (spoken != null) it.clearAndSetSemantics { contentDescription = spoken; role = Role.Button; onClick { onClick(); true } } else it },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxWidth().height(44.dp).clip(io.github.erikfrish.herdline.ui.theme.HerdlineShapes.medium).background(fill),
            contentAlignment = Alignment.Center,
        ) {
            if (iconRes != null) {
                Icon(androidx.compose.ui.res.painterResource(iconRes), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            } else if (label != null) {
                Text(label, color = ink, style = monoStyle(13.sp), fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
            }
        }
    }
}


/** [spec] while [motion] is allowed, else a snap (the finite flavour animation visibility specs need). */
internal fun <T> finite(motion: Boolean, spec: androidx.compose.animation.core.FiniteAnimationSpec<T>): androidx.compose.animation.core.FiniteAnimationSpec<T> =
    if (motion) spec else androidx.compose.animation.core.snap()
