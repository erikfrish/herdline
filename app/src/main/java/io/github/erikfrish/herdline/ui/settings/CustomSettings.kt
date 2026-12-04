package io.github.erikfrish.herdline.ui.settings

import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.view.View
import android.widget.ImageView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.viewinterop.AndroidView
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.data.ComposerAction
import io.github.erikfrish.herdline.data.ComposerMenu
import io.github.erikfrish.herdline.data.Density
import io.github.erikfrish.herdline.data.IconVariant
import io.github.erikfrish.herdline.data.drawableRes
import io.github.erikfrish.herdline.data.labelRes
import io.github.erikfrish.herdline.data.HomeVariant
import io.github.erikfrish.herdline.data.LayoutMode
import io.github.erikfrish.herdline.data.LockDetail
import io.github.erikfrish.herdline.data.Settings
import io.github.erikfrish.herdline.data.SettingsStore
import io.github.erikfrish.herdline.data.SheetSection
import io.github.erikfrish.herdline.data.SheetSections
import io.github.erikfrish.herdline.data.StartFilter
import io.github.erikfrish.herdline.data.hiddenCount
import io.github.erikfrish.herdline.data.TargetOrder
import io.github.erikfrish.herdline.data.ThemeMode
import io.github.erikfrish.herdline.data.TabsView
import io.github.erikfrish.herdline.service.NoteContent
import io.github.erikfrish.herdline.service.NoteTexts
import io.github.erikfrish.herdline.service.ResourceTexts
import io.github.erikfrish.herdline.service.agentContent
import io.github.erikfrish.herdline.service.Promotion
import io.github.erikfrish.herdline.ui.components.ColorPicker
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.components.Group
import io.github.erikfrish.herdline.ui.components.ItemRow
import io.github.erikfrish.herdline.ui.components.SectionHeader
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassDivider
import io.github.erikfrish.herdline.ui.glass.GlassSegmented
import io.github.erikfrish.herdline.ui.glass.GlassScreen
import io.github.erikfrish.herdline.ui.glass.IconBadge
import io.github.erikfrish.herdline.ui.terminal.AllExtraKeys
import io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.ui.terminal.SpokenNames
import io.github.erikfrish.herdline.ui.terminal.extraKeysFrom
import io.github.erikfrish.herdline.ui.terminal.isDefaultKeySet
import io.github.erikfrish.herdline.ui.chat.chatPalette
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import io.github.erikfrish.herdline.ui.theme.LocalCompact
import io.github.erikfrish.herdline.ui.theme.LocalThemeTokens
import io.github.erikfrish.herdline.ui.theme.NodeColors
import io.github.erikfrish.herdline.data.TerminalScheme
import io.github.erikfrish.herdline.ui.theme.dynamicColor
import io.github.erikfrish.herdline.ui.theme.isDark
import io.github.erikfrish.herdline.ui.theme.palette
import io.github.erikfrish.herdline.ui.theme.terminalScheme

/** Interface size, density and accent: part of Appearance. */
internal fun LazyListScope.interfaceSettings(store: SettingsStore, settings: Settings) {
    item { SectionHeader(stringResource(R.string.section_interface)) }
    item {
        Group {
            Column(Modifier.padding(18.dp)) {
                // Applied when the finger lifts: the slider itself would resize under it.
                var scale by remember(settings.uiScale) { mutableFloatStateOf(settings.uiScale) }
                Text(stringResource(R.string.ui_scale, Math.round(scale * 100)), style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = scale,
                    onValueChange = { scale = Math.round(it * 20) / 20f },
                    onValueChangeFinished = { store.update { it.copy(uiScale = scale) } },
                    valueRange = Settings.UI_SCALES,
                    steps = 8,
                    modifier = Modifier.testTag("settings:ui_scale"),
                )
                Help(stringResource(R.string.ui_scale_help), stringResource(R.string.ui_scale, Math.round(scale * 100)))
            }
            GlassDivider()
            Choice(
                stringResource(R.string.density),
                listOf(stringResource(R.string.density_comfortable), stringResource(R.string.density_compact)),
                Density.entries.indexOf(settings.density),
            ) { index -> store.update { it.copy(density = Density.entries[index]) } }
            GlassDivider()
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.accent), style = MaterialTheme.typography.titleMedium)
                ColorPicker(selected = settings.accent - 1) { index -> store.update { it.copy(accent = index + 1) } }
                Help(stringResource(R.string.accent_help), stringResource(R.string.accent))
                if (settings.dynamicColor && settings.accent != 0) Help(stringResource(R.string.accent_dynamic_help), stringResource(R.string.accent))
            }
            ItemRow(
                title = stringResource(R.string.accent_node),
                onClick = { store.update { it.copy(accent = 0) } },
                trailing = { RadioButton(selected = settings.accent == 0, onClick = { store.update { it.copy(accent = 0) } }) },
            )
        }
    }
}

/** The sidebar layout, the switcher's session order, header swipes, how the Tabs list opens, and the Controls page. */
internal fun LazyListScope.layoutSettings(store: SettingsStore, settings: Settings, onControls: () -> Unit) {
    item {
        Group {
            Choice(
                stringResource(R.string.layout_mode),
                listOf(stringResource(R.string.layout_auto), stringResource(R.string.layout_compact), stringResource(R.string.layout_wide)),
                LayoutMode.entries.indexOf(settings.layoutMode),
                help = stringResource(R.string.layout_help),
            ) { index -> store.update { it.copy(layoutMode = LayoutMode.entries[index]) } }
            GlassDivider()
            Choice(
                stringResource(R.string.order_title),
                listOf(stringResource(R.string.order_workspace), stringResource(R.string.order_last_activity)),
                TargetOrder.entries.indexOf(settings.targetOrder),
                help = stringResource(R.string.order_help),
            ) { index -> store.update { it.copy(targetOrder = TargetOrder.entries[index]) } }
            GlassDivider()
            Choice(
                stringResource(R.string.tab_strip),
                listOf(stringResource(R.string.tab_strip_show), stringResource(R.string.tab_strip_hide)),
                if (settings.showTabStrip) 0 else 1,
                help = stringResource(R.string.tab_strip_help),
            ) { index -> store.update { it.copy(showTabStrip = index == 0) } }
            GlassDivider()
            ChipChoice(
                stringResource(R.string.home_variant),
                listOf(
                    stringResource(R.string.home_variant_current),
                    stringResource(R.string.home_variant_agents_places),
                    stringResource(R.string.home_variant_board),
                    stringResource(R.string.home_variant_one_list),
                ),
                HomeVariant.entries.indexOf(settings.homeVariant),
                help = stringResource(R.string.home_variant_help),
            ) { index -> store.update { it.copy(homeVariant = HomeVariant.entries[index]) } }
        }
    }
    item { SectionHeader(stringResource(R.string.section_gestures)) }
    item {
        Group {
            Toggle(stringResource(R.string.header_gestures), stringResource(R.string.header_gestures_help), settings.headerGestures) { on ->
                store.update { it.copy(headerGestures = on) }
            }
        }
    }
    item { SectionHeader(stringResource(R.string.section_tabs_list)) }
    item {
        Group {
            ChipChoice(
                stringResource(R.string.start_filter),
                listOf(stringResource(R.string.filter_all), stringResource(R.string.start_filter_needs_you), stringResource(R.string.start_filter_working), stringResource(R.string.start_filter_ready)),
                StartFilter.entries.indexOf(settings.startFilter),
                help = stringResource(R.string.start_filter_help),
            ) { index -> store.update { it.copy(startFilter = StartFilter.entries[index]) } }
            GlassDivider()
            ChipChoice(
                stringResource(R.string.tabs_view),
                listOf(stringResource(R.string.tabs_view_list), stringResource(R.string.tabs_view_columns), stringResource(R.string.tabs_view_rails)),
                TabsView.entries.indexOf(settings.tabsView),
                help = stringResource(R.string.tabs_view_help),
            ) { index -> store.update { it.copy(tabsView = TabsView.entries[index]) } }
            GlassDivider()
            Toggle(stringResource(R.string.hide_shells), null, settings.hideShells) { on -> store.update { it.copy(hideShells = on) } }
            GlassDivider()
            Toggle(stringResource(R.string.hide_idle_done), null, settings.hideIdleDone) { on -> store.update { it.copy(hideIdleDone = on) } }
            Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) { Help(stringResource(R.string.hide_help), stringResource(R.string.section_tabs_list)) }
        }
    }
    item {
        Group(Modifier.padding(top = 16.dp)) {
            val hidden = hiddenCount(settings.composerMenu, ComposerMenu.DEFAULT) +
                hiddenCount(settings.sheetSections, SheetSections.DEFAULT)
            ItemRow(
                title = stringResource(R.string.controls_title),
                detail = if (hidden == 0) stringResource(R.string.controls_all_shown) else pluralStringResource(R.plurals.controls_hidden, hidden, hidden),
                detailMaxLines = Int.MAX_VALUE,
                onClick = onControls,
                chevron = true,
            )
        }
    }
}

/**
 * Settings › Layout › Controls: which + menu entries
 * show and in what order, and whether the Tabs list shows its places and
 * status filters. Send, the mode control, Search and the order selector are
 * fixed. Insert without Enter or the larger editor (which has its own
 * Insert) always stays in the + menu (parent Q-2): the switch that would
 * hide the last of the two is off-limits and says why.
 */
@Composable
internal fun ControlsScreen(app: HerdlineApp, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val store = app.settings
    val settings by store.settings.collectAsState()
    var restoring by remember { mutableStateOf(false) }
    BackHandler(onBack = onBack)
    GlassScreen(title = stringResource(R.string.controls_title), onBack = onBack, modifier = modifier) { padding ->
        LazyColumn(contentPadding = padding, modifier = Modifier.fillMaxSize().testTag("settings:controls")) {
            item { SectionHeader(stringResource(R.string.section_composer_menu)) }
            item {
                Group {
                    val shown = settings.composerMenu
                    // Shown entries in their order, then the hidden ones in catalogue order.
                    ComposerMenu.actions(shown + ComposerMenu.DEFAULT.filter { it !in shown }).forEach { action ->
                        val label = stringResource(action.label())
                        val position = shown.indexOf(action.id)
                        val locked = position >= 0 && !ComposerMenu.mayHide(shown, action.id)
                        val toggle = { store.update { it.copy(composerMenu = ComposerMenu.toggled(it.composerMenu, action.id)) } }
                        ItemRow(
                            title = label,
                            detail = if (locked) stringResource(R.string.controls_keeps_insert) else null,
                            detailMaxLines = Int.MAX_VALUE,
                            onClick = if (locked) null else toggle,
                            trailing = {
                                if (position > 0) {
                                    IconButton(onClick = { store.update { it.copy(composerMenu = movedUp(it.composerMenu, action.id)) } }) {
                                        Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.controls_move_up, label))
                                    }
                                }
                                Switch(
                                    checked = position >= 0,
                                    onCheckedChange = { toggle() },
                                    enabled = !locked,
                                    modifier = Modifier.testTag("settings:control:${action.id}"),
                                )
                            },
                        )
                    }
                }
            }
            item { SectionHeader(stringResource(R.string.section_sheet_sections)) }
            item {
                Group {
                    SheetSection.entries.forEach { section ->
                        Toggle(
                            stringResource(section.label()),
                            if (section == SheetSection.Filters) stringResource(R.string.controls_filters_help) else null,
                            SheetSections.shows(settings.sheetSections, section),
                        ) { store.update { it.copy(sheetSections = toggled(it.sheetSections, section.id)) } }
                    }
                    Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) { Help(stringResource(R.string.controls_fixed), stringResource(R.string.section_sheet_sections)) }
                }
            }
            restoreSection(R.string.controls_title) { restoring = true }
        }
    }
    if (restoring) {
        ConfirmDialog(
            title = stringResource(R.string.restore_section, stringResource(R.string.controls_title)),
            text = stringResource(R.string.restore_controls_confirm),
            confirm = stringResource(R.string.restore),
            onConfirm = {
                restoring = false
                store.update { it.copy(composerMenu = ComposerMenu.DEFAULT, sheetSections = SheetSections.DEFAULT) }
            },
            onDismiss = { restoring = false },
        )
    }
}

private fun ComposerAction.label(): Int = when (this) {
    ComposerAction.Insert -> R.string.composer_insert_no_enter
    ComposerAction.LargerEditor -> R.string.composer_larger_editor
    ComposerAction.TerminalKeyboard -> R.string.composer_terminal_keyboard
    ComposerAction.Paste -> R.string.composer_paste_clipboard
}

private fun SheetSection.label(): Int = when (this) {
    SheetSection.Places -> R.string.controls_places
    SheetSection.Filters -> R.string.controls_filters
}

/** Keyboard suggestions, a Terminal setting: whether the terminal's keyboard offers words and corrections. */
internal fun LazyListScope.keyboardSuggestionSettings(store: SettingsStore, settings: Settings) {
    item {
        Group(Modifier.padding(top = 12.dp)) {
            Toggle(stringResource(R.string.terminal_suggestions), stringResource(R.string.terminal_suggestions_help), settings.terminalSuggestions) { on ->
                store.update { it.copy(terminalSuggestions = on) }
            }
        }
    }
}

/** Which extra keys show above the keyboard, and in what order. */
internal fun LazyListScope.extraKeySettings(store: SettingsStore, settings: Settings) {
    item { SectionHeader(stringResource(R.string.section_extra_keys)) }
    item {
        Group {
            Toggle(stringResource(R.string.show_extra_keys), null, settings.showExtraKeys) { on -> store.update { it.copy(showExtraKeys = on) } }
            if (settings.showExtraKeys) {
                GlassDivider()
                Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) { Help(stringResource(R.string.extra_keys_help), stringResource(R.string.section_extra_keys)) }
                // Enabled keys in their order, then the rest in catalogue order.
                val ids = settings.extraKeys + AllExtraKeys.keys.filter { it !in settings.extraKeys }
                ids.forEach { id ->
                    val key = AllExtraKeys[id] ?: return@forEach
                    val position = settings.extraKeys.indexOf(id)
                    // The row shows the cap's glyph; TalkBack reads the name the cap itself speaks.
                    val spoken = SpokenNames[key.label]?.let { stringResource(it) } ?: key.label
                    ItemRow(
                        title = key.label,
                        modifier = Modifier.semantics { contentDescription = spoken },
                        onClick = { store.update { it.copy(extraKeys = toggled(it.extraKeys, id)) } },
                        trailing = {
                            if (position > 0) {
                                IconButton(onClick = { store.update { it.copy(extraKeys = movedUp(it.extraKeys, id)) } }) {
                                    Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.extra_key_up, spoken))
                                }
                            }
                            Switch(position >= 0, { store.update { it.copy(extraKeys = toggled(it.extraKeys, id)) } }, Modifier.testTag("settings:key:$id"))
                        },
                    )
                }
                // Which layout rule applies to the saved list; the list itself is never rewritten.
                Box(Modifier.padding(horizontal = 18.dp, vertical = 10.dp).testTag("settings:keys_layout")) {
                    Help(
                        stringResource(if (isDefaultKeySet(extraKeysFrom(settings.extraKeys))) R.string.extra_keys_layout_default else R.string.extra_keys_layout_custom),
                        stringResource(R.string.section_extra_keys),
                    )
                }
                GlassDivider()
                Box(Modifier.padding(14.dp)) {
                    GlassButton(stringResource(R.string.extra_keys_default), onClick = { store.update { it.copy(extraKeys = DEFAULT_EXTRA_KEY_IDS) } }, icon = Icons.Default.Refresh)
                }
            }
        }
    }
}

/** Agent and connection notifications, the live card, and what a locked screen shows. */
internal fun LazyListScope.notificationSettings(store: SettingsStore, settings: Settings) {
    item {
        Group {
            Toggle(stringResource(R.string.notify_attention), null, settings.notifyAttention, Icons.Default.Warning, Color(0xFFF2A93B)) { on ->
                store.update { it.copy(notifyAttention = on) }
            }
            GlassDivider()
            Toggle(stringResource(R.string.notify_done), null, settings.notifyDone, Icons.Default.Notifications, Color(0xFF3FB868)) { on ->
                store.update { it.copy(notifyDone = on) }
            }
            GlassDivider()
            Toggle(stringResource(R.string.notify_connection), stringResource(R.string.notify_connection_help), settings.notifyConnection) { on ->
                store.update { it.copy(notifyConnection = on) }
            }
            GlassDivider()
            Toggle(stringResource(R.string.live_activity), stringResource(R.string.live_activity_help), settings.liveActivity, Icons.Default.Star, Color(0xFF4C8DF6)) { on ->
                store.update { it.copy(liveActivity = on) }
            }
            if (settings.liveActivity) {
                GlassDivider()
                PromotionRows()
            }
            GlassDivider()
            Choice(
                stringResource(R.string.lock_detail),
                listOf(stringResource(R.string.lock_hidden), stringResource(R.string.lock_names), stringResource(R.string.lock_full)),
                LockDetail.entries.indexOf(settings.lockDetail),
                help = stringResource(R.string.lock_detail_help),
            ) { index -> store.update { it.copy(lockDetail = LockDetail.entries[index]) } }
            LockPreview(settings.lockDetail)
        }
    }
}

/** Actual adaptive launcher artwork, with one selectable picture per persisted alias. */
internal fun LazyListScope.iconSettings(store: SettingsStore, settings: Settings) {
    item { SectionHeader(stringResource(R.string.section_icon)) }
    item {
        // Applying an icon disables the alias this task was opened through, and the
        // launcher drops the task: the app closes, so the user is asked first.
        var pending by remember { mutableStateOf<IconVariant?>(null) }
        Group {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    IconVariant.entries.forEach { variant ->
                        LauncherIconChoice(variant, settings.iconVariant == variant) {
                            if (settings.iconVariant != variant) pending = variant
                        }
                    }
                }
                Help(stringResource(R.string.icon_closes_help), stringResource(R.string.section_icon))
                Help(stringResource(R.string.icon_help), stringResource(R.string.section_icon))
                Help(stringResource(R.string.icon_fixed), stringResource(R.string.section_icon))
            }
        }
        pending?.let { variant ->
            ConfirmDialog(
                title = stringResource(R.string.icon_change_title),
                text = stringResource(R.string.icon_change_text),
                confirm = stringResource(R.string.icon_change_confirm),
                onConfirm = {
                    pending = null
                    store.update { it.copy(iconVariant = variant) }
                },
                onDismiss = { pending = null },
            )
        }
    }
}

@Composable
private fun LauncherIconChoice(variant: IconVariant, selected: Boolean, onClick: () -> Unit) {
    val label = stringResource(variant.labelRes)
    val context = LocalContext.current
    val drawable = remember(context, variant) { context.getDrawable(variant.drawableRes) }
    val outlineColor = MaterialTheme.colorScheme.outline.toArgb()
    Column(
        Modifier.width(88.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .testTag("settings:icon:${variant.name}")
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(72.dp)) {
            AndroidView(
                factory = { ctx -> LauncherIconPreview(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } },
                update = { it.setImageDrawable(drawable); it.outlineColor = outlineColor },
                modifier = Modifier.fillMaxSize(),
            )
            if (selected) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(3.dp))
        }
        Text(label, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** Outline the actual launcher's adaptive mask, without tinting or replacing its artwork. */
private class LauncherIconPreview(context: android.content.Context) : ImageView(context) {
    private val outline = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
    }
    var outlineColor: Int = 0
        set(value) { if (field != value) { field = value; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val adaptive = drawable as? AdaptiveIconDrawable ?: return
        outline.color = outlineColor
        val save = canvas.save()
        canvas.concat(imageMatrix)
        canvas.drawPath(adaptive.iconMask, outline)
        canvas.restoreToCount(save)
    }
}

/** Reset every setting to its default, after confirmation by the caller. */
internal fun LazyListScope.resetSettings(onReset: () -> Unit) {
    item {
        Group(Modifier.padding(top = 24.dp)) {
            ItemRow(
                title = stringResource(R.string.reset_settings),
                detail = stringResource(R.string.reset_settings_detail),
                detailMaxLines = Int.MAX_VALUE,
                leading = { IconBadge(Icons.Default.Build, Color(0xFFE5674F)) },
                onClick = onReset,
            )
        }
    }
}

/**
 * The last row of a section page: a muted "Restore {section} defaults" line,
 * 48 dp, without button chrome. [onRestore] asks for confirmation first.
 */
internal fun LazyListScope.restoreSection(section: Int, onRestore: () -> Unit) {
    item(key = "restore") {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp)
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable(role = Role.Button, onClick = onRestore)
                .padding(horizontal = 16.dp)
                .testTag("settings:restore"),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                stringResource(R.string.restore_section, stringResource(section)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The terminal line in the preview; output, so never translated. */
private const val PREVIEW_COMMAND = "\$ cargo test"
private const val PREVIEW_OUTPUT = "  · 364 passed"
private const val PREVIEW_CODE = "expires_at"
private const val PREVIEW_BLOCK = "return token.Refresh(ctx)"

/**
 * A static sample in the current settings, pinned above Appearance and
 * Terminal: built-in text only, never host data. On Appearance it is a chat
 * session wearing the chosen theme, interface size, density and accent as the
 * screen around it does; on Terminal ([terminal]) it is a terminal in the
 * chosen font, size and scheme. TalkBack reads the card as one node and skips
 * the sample. The variant shown follows the Theme setting, nothing else.
 */
@Composable
internal fun SettingsPreview(app: HerdlineApp, settings: Settings, tall: Boolean, terminal: Boolean, modifier: Modifier = Modifier) {
    val dark = settings.themeMode.isDark(isSystemInDarkTheme())
    val fontChanges by app.fonts.changes.collectAsState()
    // Spelled out rather than produceState, as in FontRow.
    var family by remember { mutableStateOf<FontFamily?>(null) }
    if (terminal) LaunchedEffect(settings.font, fontChanges) { family = FontFamily(app.fonts.typefaces(settings.font).regular) }
    val description = stringResource(if (terminal) R.string.preview_terminal_description else R.string.preview_description)
    val accent = settings.accent.takeIf { it != 0 }?.let { NodeColors.of(it - 1) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 32.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.preview_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
        }
        if (terminal) {
            Group(Modifier.padding(top = 4.dp)) {
                // The interface size scales this screen's sp; the terminal's text does not follow it.
                TerminalSample(
                    settings.terminalScheme(dark),
                    family ?: FontFamily.Monospace,
                    (settings.fontSize / settings.uiScale).sp,
                    Modifier.clearAndSetSemantics { contentDescription = description },
                )
            }
        } else {
            HerdlineTheme(dark = dark, palette = settings.palette, accent = accent, dynamic = settings.dynamicColor, compact = LocalCompact.current) {
                Group(Modifier.padding(top = 4.dp).height(if (tall) 400.dp else 168.dp)) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .clipToBounds()
                            .clearAndSetSemantics { contentDescription = description }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (LocalCompact.current) 4.dp else 6.dp),
                    ) {
                        PreviewSample(tall)
                    }
                }
            }
        }
    }
}

/** The rows of [SettingsPreview], in the theme around them. */
@Composable
private fun PreviewSample(tall: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThemeTokens.current
    val chat = chatPalette(tokens.chat, colors.primary)
    val small = MaterialTheme.typography.bodySmall
    val replyText = stringResource(R.string.preview_reply)
    val link = stringResource(R.string.preview_link)
    val reply = buildAnnotatedString {
        append(replyText)
        val at = replyText.indexOf(PREVIEW_CODE)
        if (at >= 0) addStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = chat.codeChip), at, at + PREVIEW_CODE.length)
        if (tall) {
            append(' ')
            withStyle(SpanStyle(color = chat.accentText, textDecoration = TextDecoration.Underline)) { append(link) }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.preview_header),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Text(stringResource(R.string.preview_modes), style = MaterialTheme.typography.labelSmall, color = colors.primary, maxLines = 1)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "‹  " + stringResource(R.string.preview_tabs) + "  ›",
            style = small,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Text("1/3", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
    }
    Box(Modifier.fillMaxWidth(0.3f).height(2.dp).background(colors.primary))
    Text(
        stringResource(R.string.preview_user),
        style = small,
        color = chat.text,
        modifier = Modifier.clip(MaterialTheme.shapes.medium).background(chat.userBubble).padding(horizontal = 10.dp, vertical = 4.dp),
    )
    if (tall) Text(stringResource(R.string.preview_thinking), style = small, color = chat.muted, fontStyle = FontStyle.Italic, maxLines = 1)
    Text(reply, style = small, color = chat.text, maxLines = 1)
    if (tall) {
        Text(
            stringResource(R.string.preview_tool),
            style = small,
            color = chat.text,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(chat.surf).padding(horizontal = 10.dp, vertical = 4.dp),
        )
        Text(
            PREVIEW_BLOCK,
            style = small,
            fontFamily = FontFamily.Monospace,
            color = chat.text,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(chat.codeBg).padding(horizontal = 10.dp, vertical = 4.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                AgentStatus.Idle to R.string.status_idle,
                AgentStatus.Working to R.string.status_working,
                AgentStatus.Done to R.string.status_done,
                AgentStatus.Blocked to R.string.status_blocked,
            ).forEach { (status, label) -> StatusChip(stringResource(label), tokens.status.of(status), tokens.statusText.of(status)) }
            StatusChip(stringResource(R.string.status_error), colors.error, colors.error)
        }
    }
    if (tall) {
        Text(
            stringResource(R.string.preview_notice),
            style = small,
            color = chat.blocked,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(chat.warnBg).padding(horizontal = 10.dp, vertical = 4.dp),
        )
        val pill = CircleShape
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.preview_composer),
                style = small,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f).clip(pill).background(colors.surfaceContainerLow).padding(horizontal = 14.dp, vertical = 6.dp),
            )
            Text(
                stringResource(R.string.preview_insert),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSecondaryContainer,
                modifier = Modifier.clip(pill).background(colors.secondaryContainer).padding(horizontal = 12.dp, vertical = 6.dp),
            )
            // Disabled: the label stays readable, so the reason it cannot send does too.
            Text(
                stringResource(R.string.preview_send),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.clip(pill).background(colors.surfaceContainerHighest).padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

/** A status word with its dot, the dot never the only cue. */
@Composable
private fun StatusChip(label: String, dot: Color, text: Color) {
    Row(
        Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(dot))
        Text(label, style = MaterialTheme.typography.labelSmall, color = text, maxLines = 1)
    }
}

/** Program output for [TerminalSample], each line with the ANSI colour it is drawn in (null: the foreground). */
private val TerminalLines = listOf(
    "\$ cargo test" to null,
    "   Compiling herdline v0.4.1" to 2,
    "warning: unused variable: `tmp`" to 3,
    "error[E0308]: mismatched types" to 1,
    "test result: ok. 364 passed" to 2,
)

/** A terminal in the chosen scheme, font and size: output in the ANSI colours, a selection, a prompt with the cursor, and the 16-colour palette. */
@Composable
private fun TerminalSample(scheme: TerminalScheme, font: FontFamily, size: TextUnit, modifier: Modifier = Modifier) {
    fun c(v: Long) = Color(0xff000000 or v)
    Column(
        modifier.fillMaxWidth().background(c(scheme.background)).clipToBounds().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TerminalLines.forEachIndexed { index, (line, ansi) ->
            Text(
                line,
                color = c(ansi?.let { scheme.ansi[it] } ?: scheme.foreground),
                fontFamily = font,
                fontSize = size,
                maxLines = 1,
                softWrap = false,
                modifier = if (index == TerminalLines.lastIndex) Modifier.background(Color(scheme.selection)) else Modifier,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("\$ ", color = c(scheme.foreground), fontFamily = font, fontSize = size, maxLines = 1)
            Box(Modifier.size(8.dp, 16.dp).background(c(scheme.cursor)))
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            scheme.ansi.forEach { Box(Modifier.weight(1f).height(8.dp).background(c(it))) }
        }
    }
}

/** [ids] with [id] removed, or appended when it was off. */
internal fun toggled(ids: List<String>, id: String): List<String> = if (id in ids) ids - id else ids + id

/** [ids] with [id] one place earlier. */
internal fun movedUp(ids: List<String>, id: String): List<String> {
    val index = ids.indexOf(id)
    if (index <= 0) return ids
    return ids.toMutableList().also { it[index] = it[index - 1]; it[index - 1] = id }
}

/**
 * [text]'s first sentence (or line): what a row shows under its title. The
 * rest is read behind the info button, so no row carries a paragraph.
 */
internal fun helpLine(text: String): String {
    val end = SentenceEnd.find(text)?.range?.last?.plus(1) ?: text.length
    return text.substring(0, end).trim()
}

private val SentenceEnd = Regex("""[.!?](?=\s)|[。！？]|(?=\n)""")

/** One muted line of help, with an info button that opens the whole text when there is more. */
@Composable
private fun Help(text: String, title: String?) {
    val line = helpLine(text)
    var overflow by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            line,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { overflow = it.hasVisualOverflow },
            modifier = Modifier.weight(1f),
        )
        if (line != text || overflow) InfoButton(text, title)
    }
}

/** ⓘ: opens [text] in a bottom sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InfoButton(text: String, title: String?) {
    var open by rememberSaveable { mutableStateOf(false) }
    Icon(
        Icons.Default.Info,
        stringResource(R.string.help_more_info),
        Modifier
            .clip(CircleShape)
            .clickable(role = Role.Button) { open = true }
            .padding(8.dp)
            .size(20.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (open) {
        ModalBottomSheet(onDismissRequest = { open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                title?.let { Text(it, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() }) }
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Fixed sample names for the lock-screen preview: never the user's own hosts. */
private const val PREVIEW_NODE = "my-host"
private const val PREVIEW_AGENT = "agent"
private const val PREVIEW_TITLE = "omp finished"

/**
 * What a locked phone shows for a finished agent under [lock]: the publicVersion
 * of the real notification, from the same redaction the service posts with.
 */
internal fun lockPreview(t: NoteTexts, lock: LockDetail, sampleBody: String): NoteContent = agentContent(
    t, attention = false, node = PREVIEW_NODE, agent = PREVIEW_AGENT, title = PREVIEW_TITLE,
    body = sampleBody, stale = null, lock = lock, locked = true,
).public

/** A non-interactive notification row showing [lock]'s locked card; nothing is posted. */
@Composable
private fun LockPreview(lock: LockDetail) {
    val context = LocalContext.current
    val sample = stringResource(R.string.lock_preview_sample)
    val note = remember(lock, sample) { lockPreview(ResourceTexts(context), lock, sample) }
    val spoken = stringResource(R.string.lock_preview_description, listOfNotNull(note.title, note.subText, note.text).joinToString(", "))
    Column(
        Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Help(stringResource(R.string.lock_preview_title), stringResource(R.string.lock_detail))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clearAndSetSemantics { contentDescription = spoken }
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag("settings:lock_preview"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                listOfNotNull(stringResource(R.string.app_name), note.subText).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(note.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            note.text?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun Choice(title: String?, options: List<String>, selected: Int, help: String? = null, onSelect: (Int) -> Unit) {
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        GlassSegmented(options = options, selected = selected, onSelect = onSelect)
        help?.let { Help(it, title) }
    }
}

/**
 * [Choice] as pills that wrap, for options whose labels a segmented row would
 * break across lines: the Tabs filter, drawn as the Agents filter chips are,
 * and the Tabs view beside it.
 */
@Composable
private fun ChipChoice(title: String, options: List<String>, selected: Int, help: String? = null, onSelect: (Int) -> Unit) {
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { index, label ->
                FilterChip(
                    selected = index == selected,
                    onClick = { onSelect(index) },
                    shape = CircleShape,
                    label = { Text(label, maxLines = 1) },
                    leadingIcon = if (index == selected) {
                        { Icon(Icons.Filled.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                    } else {
                        null
                    },
                )
            }
        }
        help?.let { Help(it, title) }
    }
}

@Composable
private fun Toggle(
    title: String,
    detail: String?,
    checked: Boolean,
    icon: ImageVector? = null,
    tint: Color = Color(0xFF8A8F98),
    onChange: (Boolean) -> Unit,
) {
    // One node per setting: the whole row is the switch, named by its title; the Switch only draws.
    ItemRow(
        title = title,
        detail = detail?.let(::helpLine),
        detailMaxLines = 1,
        leading = icon?.let { { IconBadge(it, tint) } },
        trailing = {
            if (detail != null && needsInfo(detail)) InfoButton(detail, title)
            Switch(checked, onCheckedChange = null)
        },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
    )
}

/** Whether a row's one-line [helpLine] hides something: more sentences, or a line too long for a row beside its control. */
internal fun needsInfo(detail: String): Boolean = helpLine(detail).let { it != detail || it.length > 36 }

/** The live card's promotion state as Android reports it, re-read whenever Settings resumes. */
@Composable
private fun PromotionRows() {
    val context = LocalContext.current
    val notifications = (context.applicationContext as HerdlineApp).notifications
    var state by remember { mutableStateOf(notifications.promotion(liveActivity = true)) }
    LifecycleResumeEffect(Unit) {
        state = notifications.promotion(liveActivity = true)
        onPauseOrDispose { }
    }
    ItemRow(title = stringResource(R.string.live_promotion), detail = stringResource(promotionText(state)), detailMaxLines = Int.MAX_VALUE)
    GlassDivider()
    ItemRow(
        title = stringResource(R.string.live_promotion_settings),
        chevron = true,
        onClick = { notifications.openSettings() },
    )
}

private fun promotionText(state: Promotion): Int = when (state) {
    Promotion.Off -> R.string.promotion_off
    Promotion.NoCard -> R.string.promotion_no_card
    Promotion.Stale -> R.string.promotion_stale
    Promotion.Finished -> R.string.promotion_finished
    Promotion.Unsupported -> R.string.promotion_unsupported
    Promotion.NotAllowed -> R.string.promotion_not_allowed
    Promotion.NotPromotable -> R.string.promotion_not_promotable
    Promotion.Requested -> R.string.promotion_requested
    Promotion.Promoted -> R.string.promotion_promoted
}
