/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.ui.theme.HerdlineShapes
import io.github.erikfrish.herdline.ui.components.pressScale
import io.github.erikfrish.herdline.ui.components.rememberTick
import io.github.erikfrish.herdline.ui.theme.contrast
import io.github.erikfrish.herdline.ui.theme.ensureContrast
import io.github.erikfrish.herdline.ui.theme.onColor

/** M3 `shapes.large`; a val, so it needs no composable context. */
val GroupShape = HerdlineShapes.large

/** M3 `shapes.extraSmall`, the OutlinedTextField default. */
val FieldShape = HerdlineShapes.extraSmall

/**
 * A Material 3 screen: a top app bar (large and collapsing when [large]) over
 * the page, an optional [bottomBar] above the navigation bar on an opaque
 * surfaceContainer bar with a top divider (content scrolls under it), an optional
 * [floatingActionButton] at the bottom end, and [snackbar]. [content] gets
 * Scaffold's inner padding.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassScreen(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    large: Boolean = false,
    titleAccessory: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: (@Composable () -> Unit)? = null,
    snackbar: SnackbarHostState? = null,
    /** The screen's primary action within thumb reach (M8); none by default. */
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = if (large) TopAppBarDefaults.exitUntilCollapsedScrollBehavior() else TopAppBarDefaults.pinnedScrollBehavior()
    val heading = @Composable {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                titleAccessory?.invoke()
            }
            subtitle?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    val navigation = @Composable {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
        }
    }
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            if (large) {
                LargeTopAppBar(title = heading, navigationIcon = navigation, actions = actions, scrollBehavior = scroll)
            } else {
                TopAppBar(title = heading, navigationIcon = navigation, actions = actions, scrollBehavior = scroll)
            }
        },
        bottomBar = {
            bottomBar?.let {
                // QF-8b: opaque, so content scrolled under it never shows through; the fill runs under the nav bar.
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
                    Column(Modifier.fillMaxWidth()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 12.dp), contentAlignment = Alignment.Center) { it() }
                    }
                }
            }
        },
        snackbarHost = { snackbar?.let { GlassSnackbarHost(it) } },
        floatingActionButton = floatingActionButton,
        floatingActionButtonPosition = FabPosition.End,
        containerColor = MaterialTheme.colorScheme.background,
        content = content,
    )
}

/**
 * Material snackbars in the app's own surface, with an outline edge so they
 * stand clear of a terminal behind them: never the white inverseSurface card
 * over a dark terminal (BN-1 §6).
 */
@Composable
fun GlassSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        val scheme = MaterialTheme.colorScheme
        Snackbar(
            data,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .border(1.dp, scheme.outline, SnackbarDefaults.shape),
            containerColor = scheme.surfaceContainerHighest,
            contentColor = scheme.onSurface,
            actionColor = scheme.primary,
            actionContentColor = scheme.primary,
            dismissActionContentColor = scheme.onSurfaceVariant,
        )
    }
}

/**
 * One icon as a standard [IconButton]; a caller that passes a [tint] gets a
 * [FilledTonalIconButton]. [size] is the visual container; the touch target
 * stays 48 dp.
 */
@Composable
fun GlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    tint: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val sized = if (size == 40.dp) modifier else modifier.size(size)
    if (tint == Color.Unspecified) {
        IconButton(onClick, sized, colors = IconButtonDefaults.iconButtonColors(contentColor = contentColor)) {
            Icon(icon, contentDescription)
        }
    } else {
        FilledTonalIconButton(onClick, sized) { Icon(icon, contentDescription) }
    }
}

@Composable
fun CapsuleAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick, modifier) {
        Icon(icon, contentDescription, tint = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * A full-pill Material button: [primary] is filled with [accent], [destructive]
 * is an error-tonal button, anything else is tonal. An accent other than the
 * scheme's primary gets black or white text, the accent moved until it reads.
 */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    accent: Color = MaterialTheme.colorScheme.primary,
    destructive: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val label: @Composable RowScope.() -> Unit = {
        icon?.let {
            Icon(it, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    when {
        destructive -> FilledTonalButton(
            onClick,
            modifier,
            enabled = enabled,
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer),
            content = label,
        )
        primary -> {
            val colors = if (accent == scheme.primary) {
                ButtonDefaults.buttonColors()
            } else {
                val on = onColor(accent)
                val container = if (contrast(on, accent) >= 4.5f) accent else ensureContrast(accent, listOf(on), 4.5f, onColor(on))
                ButtonDefaults.buttonColors(containerColor = container, contentColor = on)
            }
            Button(onClick, modifier, enabled = enabled, colors = colors, content = label)
        }
        else -> FilledTonalButton(onClick, modifier, enabled = enabled, content = label)
    }
}

/**
 * A single-choice segmented button row; each segment keeps its `<tag>:<label>` test tag
 * (`segment:` by default; a second row of the same labels on one screen takes its own).
 * A label never cuts: it wraps, and every segment takes the tallest one's height.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tag: String = "segment",
) {
    val tick = rememberTick()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth < 86.dp * options.size * LocalDensity.current.fontScale) {
            Column(Modifier.selectableGroup()) {
                options.forEachIndexed { index, label ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(index == selected, role = Role.RadioButton) {
                                if (index != selected) tick()
                                onSelect(index)
                            }.testTag("$tag:$label"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = index == selected, onClick = null)
                        Text(label)
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                options.forEachIndexed { index, label ->
                    val press = remember { MutableInteractionSource() }
                    SegmentedButton(
                        selected = index == selected,
                        // A tick only for a real change: re-tapping the chosen segment is silent (A3).
                        onClick = { if (index != selected) tick(); onSelect(index) },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                        modifier = Modifier.fillMaxHeight().pressScale(press, 0.92f).testTag("$tag:$label"),
                        interactionSource = press,
                        label = { Text(label, textAlign = TextAlign.Center) },
                    )
                }
            }
        }
    }
}

/** A surfaceContainerLow group of rows, the container every settings-like list uses. */
@Composable
fun GlassGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = GroupShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(content = content)
    }
}

/** A divider between the rows of a [GlassGroup], inset past their leading content. */
@Composable
fun GlassDivider(start: Dp = 16.dp) {
    HorizontalDivider(Modifier.padding(start = start, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

/** A section caption above a group, in titleSmall primary. */
@Composable
fun GlassSectionHeader(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        trailing?.invoke()
    }
}

/** Scheme tones use their matching container; custom accents use contrasting ink. */
@Composable
fun IconBadge(icon: ImageVector, color: Color, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val container = when (color) {
        scheme.error -> scheme.errorContainer
        scheme.primary -> scheme.primaryContainer
        scheme.secondary -> scheme.secondaryContainer
        scheme.tertiary -> scheme.tertiaryContainer
        else -> color
    }
    val ink = when (container) {
        scheme.errorContainer -> scheme.onErrorContainer
        scheme.primaryContainer -> scheme.onPrimaryContainer
        scheme.secondaryContainer -> scheme.onSecondaryContainer
        scheme.tertiaryContainer -> scheme.onTertiaryContainer
        else -> onColor(container)
    }
    Box(modifier.size(40.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = ink, modifier = Modifier.size(24.dp))
    }
}

@Composable
fun glassFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors()

/** A Material [OutlinedTextField]; editors and Settings only, never the composer. */
@Composable
fun GlassField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        shape = FieldShape,
        colors = glassFieldColors(),
    )
}

/** Menus share the cards' rounded family rather than M3's 4 dp corner. */
val MenuShape = HerdlineShapes.medium

/** Popups, drawers and dialogs: surfaceContainer. */
@Composable
fun menuColor(): Color = MaterialTheme.colorScheme.surfaceContainer

/** A Material dropdown menu one tone above the sheet or screen it opens on, so it reads as a layer. */
@Composable
fun GlassMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        // A popup is its own window, outside the root that exposes test tags.
        modifier = modifier.semantics { testTagsAsResourceId = true },
        offset = offset,
        shape = MenuShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 8.dp,
        content = content,
    )
}

/** One action in a [GlassMenu]; [destructive] ones are drawn in the error colour. */
@Composable
fun GlassMenuItem(label: String, icon: ImageVector, onClick: () -> Unit, destructive: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val text = if (destructive) scheme.error else scheme.onSurface
    val glyph = if (destructive) scheme.error else scheme.onSurfaceVariant
    DropdownMenuItem(
        text = { Text(label, color = text) },
        leadingIcon = { Icon(icon, null, tint = glyph) },
        onClick = onClick,
    )
}

/** A Material [AlertDialog] with the M3 default shape and container. */
@Composable
fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        // A dialog is its own window, outside the root that exposes test tags.
        text = text?.let { { Box(Modifier.semantics { testTagsAsResourceId = true }) { it() } } },
    )
}
