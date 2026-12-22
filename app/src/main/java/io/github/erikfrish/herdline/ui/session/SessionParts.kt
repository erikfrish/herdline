/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.session

import android.app.Activity
import io.github.erikfrish.herdline.ui.terminal.TerminalClipboard
import io.github.erikfrish.herdline.ui.terminal.pasteNeedsConfirm
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import io.github.erikfrish.herdline.ui.components.BraidProgress
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import io.github.erikfrish.herdline.ui.components.Haptic
import io.github.erikfrish.herdline.ui.components.haptic
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import io.github.erikfrish.herdline.ui.components.ConnectingCrook
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.AgentStatus
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.Native
import io.github.erikfrish.herdline.core.Pane
import io.github.erikfrish.herdline.core.RenderFrame
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.core.Tab
import io.github.erikfrish.herdline.core.Viewport
import io.github.erikfrish.herdline.core.paneTitle
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.ui.places.Ending
import io.github.erikfrish.herdline.ui.places.HostOps
import io.github.erikfrish.herdline.ui.chat.ChatType
import io.github.erikfrish.herdline.ui.chat.chatColors
import io.github.erikfrish.herdline.ui.components.ChatIcon
import io.github.erikfrish.herdline.ui.components.ConnectionGlyph
import io.github.erikfrish.herdline.ui.components.SplitDownIcon
import io.github.erikfrish.herdline.ui.components.SplitRightIcon
import io.github.erikfrish.herdline.ui.components.TerminalIcon
import io.github.erikfrish.herdline.ui.components.ZoomIcon
import io.github.erikfrish.herdline.ui.components.glide
import io.github.erikfrish.herdline.ui.components.motionAllowed
import io.github.erikfrish.herdline.ui.components.motionSpec
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassMenu
import io.github.erikfrish.herdline.ui.glass.GroupShape
import io.github.erikfrish.herdline.ui.glass.IconBadge
import io.github.erikfrish.herdline.ui.terminal.TerminalView
import io.github.erikfrish.herdline.ui.theme.color
import kotlin.math.max
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * When the terminal says typed input was not sent: every refusal buzzes, but the "Not sent" note shows only on
 * the first refusal of a streak (held-down typing would stack them) and again only after an input was accepted;
 * a refused paste, one deliberate act, always shows it.
 */
internal class RefusalNotes {
    private var streak = false

    /** Typed text was sent ([sent]) or refused; true when the note shows now. */
    fun typed(sent: Boolean): Boolean = note(sent, always = false)

    /** A paste was sent ([sent]) or refused; true when the note shows now. */
    fun pasted(sent: Boolean): Boolean = note(sent, always = true)

    private fun note(sent: Boolean, always: Boolean): Boolean {
        if (sent) {
            streak = false
            return false
        }
        val first = !streak
        streak = true
        return first || always
    }
}

internal fun terminalListener(
    app: HerdlineApp,
    connection: Connection,
    view: TerminalView,
    ready: () -> Boolean,
    confirmPaste: (String, () -> Unit) -> Unit,
    onCell: (Int) -> Unit,
    drew: (Viewport?) -> Unit,
    onLatchCleared: (Int) -> Unit,
    onPaneTapped: (String) -> Unit,
    /** Any key, text or scroll the user sent from the terminal: they found their way in. */
    onUsed: () -> Unit,
    /** A pinch's size and grid while it lasts; null once it ended (H2). */
    zoomed: (io.github.erikfrish.herdline.ui.terminal.ZoomShown?) -> Unit = {},
    /** A grid sent while Terminal owns it (not Chat's one grid): columns, rows. */
    onTerminalGrid: (Int, Int) -> Unit = { _, _ -> },
    /** The selection's text to the agent picker; null where there is none, which hides Send to agent. */
    transfer: (() -> ((String) -> Unit)?)? = null,
) = object : TerminalView.Listener {
    private fun pane() = view.frame?.panes?.firstOrNull { it.focused }?.id

    private val notes = RefusalNotes()

    // Native character ranges span entire middle rows. Never include a neighbouring pane in a block action.
    private fun selected(x: Int, y: Int, endX: Int, endY: Int) =
        view.selectedOutput ?: connection.selectionText(x, y, endX, endY)

    /** The latest "not sent" note, replaced by the next so they never queue up. */
    private var refusedNote: Toast? = null

    /** Typed text or a paste the core did not take: [Haptic.Failed] each time, and the note when [RefusalNotes] says. */
    private fun refused(note: Boolean) {
        view.haptic(Haptic.Failed)
        if (!note) return
        refusedNote?.cancel()
        refusedNote = Toast.makeText(view.context, R.string.terminal_input_not_sent, Toast.LENGTH_SHORT).also { it.show() }
    }

    override fun onGrid(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
        app.settings.lastGrid = intArrayOf(cols, rows, cellWidth, cellHeight)
        onCell(cellHeight)
        connection.resize(cols, rows, cellWidth, cellHeight)
        if (view.sharesGrid) onTerminalGrid(cols, rows)
    }

    override fun onViewport(viewport: Viewport?) = drew(viewport)

    override fun onFocusPane(pane: RenderFrame.PaneArea) {
        if (!ready()) return
        onPaneTapped(pane.id)
        connection.focusPane(pane.id)
    }

    override fun onTap(pane: RenderFrame.PaneArea?, column: Int, row: Int) {
        if (ready()) connection.touch(pane?.id ?: "", Native.TOUCH_TAP, column, row)
    }

    override fun onScroll(pane: RenderFrame.PaneArea?, column: Int, row: Int, up: Boolean, lines: Int) {
        if (!ready()) return
        onUsed()
        connection.touch(pane?.id ?: "", if (up) Native.TOUCH_SCROLL_UP else Native.TOUCH_SCROLL_DOWN, column, row, lines)
    }

    override fun onKey(keyCode: Int, metaState: Int, unicode: Int, repeat: Boolean): Boolean {
        if (!ready()) return false
        onUsed()
        val sent = connection.key(pane(), keyCode, metaState, unicode, repeat)
        // A key with a character falls back to typed text, which answers for itself; a held key buzzes once.
        if (!sent && unicode == 0 && !repeat) view.haptic(Haptic.Failed)
        return sent
    }

    override fun onText(text: String) {
        if (!ready()) return
        onUsed()
        val sent = connection.text(pane(), text)
        val note = notes.typed(sent)
        if (!sent) refused(note)
    }

    override fun onChord(codepoint: Int, metaState: Int) {
        if (!ready()) return
        onUsed()
        connection.chord(pane(), codepoint, metaState)
    }

    override fun onCopy(startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) {
        val text = selected(startColumn, startRow, endColumn, endRow)
        if (TerminalClipboard.copy(view.context, text)) view.haptic(Haptic.Tick)
    }

    override val transfers: Boolean get() = transfer?.invoke() != null

    override fun onShare(startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) {
        val text = selected(startColumn, startRow, endColumn, endRow)
        if (text.isBlank()) return
        // The system's own chooser: the text leaves only to the app the user picks there.
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
        view.context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onTransfer(startColumn: Int, startRow: Int, endColumn: Int, endRow: Int) {
        val text = selected(startColumn, startRow, endColumn, endRow)
        if (text.isNotBlank()) transfer?.invoke()?.invoke(text)
    }

    override fun onPaste() {
        if (!ready()) return
        val text = TerminalClipboard.text(view.context)
        if (text.isEmpty()) return
        val destination = pane()
        val boot = connection.view.value?.boot
        // Paste only the approved snapshot, never a later clipboard or another pane.
        val send = {
            val sent = ready() && pane() == destination && connection.view.value?.boot == boot &&
                view.listener === this && connection.paste(destination, text)
            val note = notes.pasted(sent)
            if (sent) onUsed() else refused(note)
        }
        if (pasteNeedsConfirm(text)) confirmPaste(text, send) else send()
    }

    override fun onFontSize(sp: Float) {
        app.settings.update { it.copy(fontSize = sp.coerceIn(TerminalView.MIN_FONT_SP, TerminalView.MAX_FONT_SP)) }
    }

    override fun onModifiersConsumed() = onLatchCleared(0)

    override fun onZoom(shown: io.github.erikfrish.herdline.ui.terminal.ZoomShown?) = zoomed(shown)
}

/**
 * The session ⋮, in the same groups at every width: the tab, the pane layout
 * group (Split right, Split down, Zoom, Close pane; Herdr's, so every
 * attached client sees them, said once in the subtitle of a wide window's
 * group), then Settings above Disconnect…. In a short window
 * ([settingsFirst], a phone held sideways) the menu cannot show every row, so
 * Settings and Disconnect… come first and stay reachable without scrolling
 * (lab.6 limit, DR10). Workspace actions live on the workspace rows of the
 * Tabs sheet and sidebar.
 */
@Composable
internal fun SessionMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    connection: Connection,
    workspaceId: String?,
    tabId: String?,
    tabLabel: String?,
    pane: String?,
    /** The tab has more than one pane: closing its only pane would close the tab. */
    split: Boolean,
    /** A wide window: the group is headed "Pane layout" and has Zoom; a phone shows one pane, so Zoom there would change only the desktop. */
    wide: Boolean,
    /** The focused tab's zoom, which flips Zoom to Unzoom. */
    zoomed: Boolean = false,
    /** Toggles the focused pane's zoom. */
    onZoom: () -> Unit = { pane?.let(connection::toggleZoom) },
    settingsFirst: Boolean,
    /** What the connected backend offers; an action it lacks is not listed. */
    ops: HostOps,
    onPrompt: (Prompt) -> Unit,
    onDisconnect: () -> Unit,
    /** Set while the link is lost: Retry stays here when the outage strip is hidden. */
    onReconnect: (() -> Unit)?,
    /** Opens "What works here"; null when the focused pane runs no Herdr agent. */
    onWorksHere: (() -> Unit)? = null,
    /** Opens the in-chat search; null outside Chat. */
    onSearch: (() -> Unit)? = null,
    /** Opens the chat's attachments (images, files, links); null outside Chat. */
    onAttachments: (() -> Unit)? = null,
) {
    @Composable
    fun item(
        label: Int,
        icon: ImageVector,
        enabled: Boolean = true,
        destructive: Boolean = false,
        tag: String? = null,
        run: () -> Unit,
    ) {
        val color = (if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            .let { if (enabled) it else it.copy(alpha = 0.38f) }
        DropdownMenuItem(
            text = { Text(stringResource(label), color = color) },
            leadingIcon = { Icon(icon, null, tint = color.copy(alpha = 0.8f), modifier = Modifier.size(20.dp)) },
            enabled = enabled,
            onClick = { onDismiss(); run() },
            contentPadding = PaddingValues(horizontal = 18.dp),
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
    }

    @Composable
    fun divider() = HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

    @Composable
    fun account() {
        onReconnect?.let { item(R.string.reconnect, Icons.Default.Refresh, tag = "session:menu:reconnect") { it() } }
        item(R.string.session_disconnect, Icons.AutoMirrored.Filled.ExitToApp, destructive = true, tag = "session:menu:disconnect") { onDisconnect() }
    }

    GlassMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (settingsFirst) {
            account()
            divider()
        }
        onSearch?.let {
            item(R.string.chat_search, Icons.Default.Search, tag = "session:menu:search") { it() }
            onAttachments?.let { item(R.string.chat_attachments, io.github.erikfrish.herdline.ui.components.AttachIcon, tag = "session:menu:attachments") { it() } }
            divider()
        }
        if (ops.can("tab.create")) item(R.string.new_tab, Icons.Default.Add, workspaceId != null, tag = "session:menu:new_tab") { workspaceId?.let { onPrompt(Prompt.NewTab(it)) } }
        if (ops.can("workspace.create")) item(R.string.new_workspace, Icons.Default.AddCircle, tag = "session:menu:new_workspace") { onPrompt(Prompt.NewWorkspace(workspaceId)) }
        if (ops.can("tab.rename")) item(R.string.rename_tab, Icons.Default.Edit, tabId != null) { tabId?.let { onPrompt(Prompt.RenameTab(it, tabLabel.orEmpty())) } }
        ops.tabEnding?.let { ending -> item(sessionEndingLabel(ending), Icons.Default.Close, tabId != null, destructive = true) { tabId?.let { onPrompt(Prompt.CloseTab(it, tabLabel.orEmpty())) } } }
        onWorksHere?.let {
            divider()
            item(R.string.harness_works_here, Icons.Default.Info, tag = "session:menu:works_here") { it() }
        }
        if (ops.can("pane.split")) {
            divider()
            if (wide) Column(Modifier.padding(horizontal = 18.dp).semantics(mergeDescendants = true) { heading() }) {
                Text(stringResource(R.string.pane_layout), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.pane_layout_subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(if (wide) R.string.session_split_right else R.string.session_split_right_shared, SplitRightIcon, pane != null, tag = "session:menu:split_right") { pane?.let { connection.split(it, "right") } }
            item(if (wide) R.string.session_split_down else R.string.session_split_down_shared, SplitDownIcon, pane != null, tag = "session:menu:split_down") { pane?.let { connection.split(it, "down") } }
            if (wide && ops.can("pane.zoom")) item(if (zoomed) R.string.session_unzoom else R.string.session_zoom, ZoomIcon, pane != null, tag = "session:menu:zoom") { onZoom() }
            // As in the pane toolbar: the only pane is closed with its tab, by Close tab.
            if (split && ops.can("pane.close")) {
                item(R.string.session_close_pane, Icons.Default.Close, pane != null, destructive = true) { pane?.let { onPrompt(Prompt.ClosePane(it)) } }
            }
        }
        if (!settingsFirst) {
            divider()
            account()
        }
    }
}

/** The ⋮ menu's name for ending a tab on its backend. */
internal fun sessionEndingLabel(ending: Ending): Int = when (ending) {
    Ending.Close -> R.string.session_close_tab
    Ending.Archive -> R.string.session_archive_tab
    Ending.EndSession -> R.string.session_close_session
}

/** Primary and secondary lines of the session header, adapted to actual tab-strip visibility. */
internal data class AdaptiveHeader(
    val title: String,
    val subtitle: String,
    val dotColor: Color? = null,
)

/**
 * Computes the header's primary/secondary lines:
 * - Strip hidden: tab name / "workspace · host"; a workspace equal to the tab or host, or a host equal to the tab, is not repeated.
 * - Strip visible: workspace (with its drawer dot) / host; falls back to tab name / host without a workspace.
 * A subtitle equal to the title is left empty.
 */
internal fun adaptiveHeader(
    tabStripVisible: Boolean,
    tabName: String,
    workspaceName: String?,
    hostName: String,
    workspaceColor: Color? = null,
): AdaptiveHeader {
    val tab = tabName.trim().ifEmpty { hostName.trim() }
    val host = hostName.trim()
    val ws = workspaceName?.trimEnd('/')?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
    if (tabStripVisible) {
        return if (ws != null) {
            AdaptiveHeader(title = ws, subtitle = host.takeUnless { it.equals(ws, ignoreCase = true) }.orEmpty(), dotColor = workspaceColor)
        } else {
            AdaptiveHeader(title = tab, subtitle = host.takeUnless { it.equals(tab, ignoreCase = true) }.orEmpty(), dotColor = null)
        }
    }
    // Each line says only what the title does not: a name equal to the title or to the host is said once.
    val subtitle = listOfNotNull(
        ws?.takeUnless { it.equals(tab, ignoreCase = true) || it.equals(host, ignoreCase = true) },
        host.takeUnless { it.isEmpty() || it.equals(tab, ignoreCase = true) },
    ).joinToString(" · ")
    return AdaptiveHeader(title = tab, subtitle = subtitle, dotColor = null)
}

/**
 * The session header's place (HEADER-COMPACT): the [tabName] on screen with a
 * ▾, then the link glyph and [PlaceLine] (host, marks, the desktop marker);
 * the tab's n/N is only spoken. A tap ([onClick]) goes to Tabs, where New tab is; a long
 * press is the tab's Rename / Close ([TabMenu]), as on the strip. TalkBack
 * reads one node: [spoken], with [marks] as its state.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlaceButton(
    tabName: String,
    workspace: String,
    marked: Boolean,
    desktopElsewhere: Boolean,
    desktop: String?,
    state: Connection.State,
    halo: Color,
    spoken: String,
    marks: String?,
    onClick: () -> Unit,
    onRename: (() -> Unit)?,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** What [onClose] does on this backend. */
    ending: Ending = Ending.Close,
    /** The ▾ that says a tap opens the tabs; off beside an open sidebar, which is already the switcher. */
    chevron: Boolean = true,
    /** Workspace colour dot shown beside the title when the tab strip is visible and a workspace is named. */
    dotColor: Color? = null,
) {
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    val canMenu = onRename != null || onClose != null
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                role = Role.Button,
                hapticFeedbackEnabled = false,
                onClick = onClick,
                onLongClick = if (canMenu) {
                    {
                        haptics.hold()
                        menu = true
                    }
                } else null,
                onLongClickLabel = if (canMenu) stringResource(R.string.more) else null,
            )
            .semantics {
                contentDescription = spoken
                if (marks != null) stateDescription = marks
            }
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("session:place"),
        contentAlignment = Alignment.CenterStart,
    ) {
        // W10152: the host is drawn at any width, wrapped before it is cut (ContextLine.kt). The tab's n/N is
        // spoken, not drawn: an unlabeled "4/68" reads as a count of unread.
        Column(Modifier.clearAndSetSemantics { }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (dotColor != null) {
                    Box(
                        Modifier
                            .padding(end = 6.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                            .testTag("session:workspace_dot"),
                    )
                }
                Text(
                    tabName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag("session:title"),
                )
                if (chevron) Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PlaceLine(workspace, null, marked, desktopElsewhere, desktop, halo, Modifier.weight(1f, fill = false).testTag("session:context"))
                // The loss survives the strip being dismissed: said in words, not only by the dot.
                if (state is Connection.State.Disconnected) {
                    Text(
                        "· " + stringResource(R.string.session_offline),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        modifier = Modifier.testTag("session:offline"),
                    )
                }
            }
        }
        if (canMenu) TabMenu(menu, onDismiss = { menu = false }, onRename = onRename, onClose = onClose, ending = ending)
    }
}

private val ModeTrackHeight = 34.dp

/**
 * One segmented control for the viewed pane: Chat or Terminal as two
 * glyph segments, the selected one filled, no ring. Each is a selectable Tab
 * spoken by its label. Chat reads OMP's transcript, so on any other pane it
 * is dimmed and a tap explains why.
 *
 * The pill is one indicator behind both segments, on the edges they were
 * placed at: a tap glides it across, its leading edge first and the trailing
 * one 25 ms after; anything else ([indicatorSnaps]) puts it there at once.
 */
@Composable
internal fun ModeSwitch(
    chat: Boolean,
    chatAvailable: Boolean,
    // The mode a tap asked for, hoisted so a tap elsewhere for the same switch (the keys' Chat cap, H6) glides it too.
    tappedTo: androidx.compose.runtime.MutableState<Boolean?> = remember { mutableStateOf(null) },
    onMode: (Boolean) -> Unit,
) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val pill = MaterialTheme.colorScheme.primary
    val allowed = motionAllowed()
    var chatEdges by remember { mutableStateOf<Edges?>(null) }
    var terminalEdges by remember { mutableStateOf<Edges?>(null) }
    val geometry = chatEdges?.let { c -> terminalEdges?.let { SegmentGeometry(c, it) } }
    val start = remember { Animatable(0f) }
    val end = remember { Animatable(0f) }
    // Effect-only bookkeeping: the geometry the pill was last put on, and the mode a tap asked for.
    val placed = remember { mutableStateOf<SegmentGeometry?>(null) }
    LaunchedEffect(geometry, chat) {
        val now = geometry ?: return@LaunchedEffect
        val to = if (chat) now.chat else now.terminal
        val tapped = tappedTo.value == chat
        tappedTo.value = null
        val snaps = indicatorSnaps(placed.value, now, tapped) || !allowed
        placed.value = now
        if (snaps) {
            start.snapTo(to.start)
            end.snapTo(to.end)
            return@LaunchedEffect
        }
        val forward = to.end > end.value
        val (lead, leadTo) = if (forward) end to to.end else start to to.start
        val (trail, trailTo) = if (forward) start to to.start else end to to.end
        coroutineScope {
            launch { lead.animateTo(leadTo, motionSpec(allowed, glide())) }
            launch {
                delay(25)
                trail.animateTo(trailTo, motionSpec(allowed, glide()))
            }
        }
    }
    val tick = io.github.erikfrish.herdline.ui.components.rememberTick()
    val pick = { toChat: Boolean ->
        // A tick only for a real change: tapping the mode already shown is silent (A3).
        if (selectionChanged(chat, toChat)) tick()
        tappedTo.value = toChat
        onMode(toChat)
    }
    Row(
        Modifier
            .height(48.dp)
            .drawBehind {
                // Only inset the drawing; the tabs keep the full header height.
                val h = ModeTrackHeight.roundToPx().toFloat()
                val top = (size.height - h) / 2
                val r = CornerRadius(h / 2)
                drawRoundRect(track, Offset(0f, top), Size(size.width, h), r)
                if (placed.value == null) return@drawBehind
                val w = end.value - start.value
                if (w <= 0f) return@drawBehind
                drawRoundRect(pill, Offset(start.value, top), Size(w, h), r)
            }
            .selectableGroup()
            .testTag("session:mode"),
    ) {
        ModeSegment(stringResource(R.string.chat), chat, chatAvailable, "session:chat", ChatIcon, state = stringResource(R.string.harness_chat_state), onEdges = { chatEdges = it }) { pick(true) }
        ModeSegment(stringResource(R.string.chat_terminal), !chat, true, "session:terminal", TerminalIcon, onEdges = { terminalEdges = it }) { pick(false) }
    }
}

@Composable
private fun ModeSegment(label: String, selected: Boolean, enabled: Boolean, tag: String, glyph: ImageVector, state: String? = null, onEdges: (Edges) -> Unit, onClick: () -> Unit) {
    val text = (if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface).let { if (enabled) it else it.copy(alpha = 0.38f) }
    // A stateDescription replaces the Tab's own Selected, so a selected unavailable
    // segment says both itself (M5-U1); unselected, it keeps the harness's reason (N1).
    val unavailable = when {
        enabled -> null
        selected -> stringResource(R.string.chat_mode_unavailable_selected)
        else -> state ?: stringResource(R.string.chat_mode_unavailable)
    }
    Box(
        Modifier
            .fillMaxHeight()
            .width(38.dp)
            .onPlaced {
                val x = it.positionInParent().x
                onEdges(Edges(x, x + it.size.width))
            }
            .clip(CircleShape)
            // Unavailable says so by shape too, not by the dimming alone: a dashed
            // ring, drawn inside the segment, so it costs no width. A selected one
            // has the switch's filled pill instead.
            .then(
                if (enabled || selected) Modifier else Modifier.drawBehind {
                    val w = 1.dp.toPx()
                    val h = ModeTrackHeight.roundToPx() - w
                    drawRoundRect(
                        text,
                        Offset(w / 2, (size.height - h) / 2),
                        Size(size.width - w, h),
                        CornerRadius(h / 2),
                        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))),
                    )
                },
            )
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .testTag(tag)
            .then(if (unavailable != null) Modifier.semantics { stateDescription = unavailable } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        // The filled pill says which mode is on; the label is what TalkBack reads, with the Tab's selected state.
        Icon(glyph, label, Modifier.size(18.dp), tint = text)
    }
}

/**
 * The Panes row: on a split tab, the focused tab's panes as outlined chips,
 * so a phone too narrow to read a split can still pick a pane by name. As the
 * wide layout's Terminal toolbar ([toolbar]) it also carries Split, Zoom and
 * Close pane as icons. Chat has them in the header ⋮ instead.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PaneBar(
    panes: List<Pane>,
    view: ShellView,
    focused: String?,
    zoomed: Boolean,
    accent: Color,
    toolbar: Boolean,
    onPane: (String) -> Unit,
    onZoom: () -> Unit,
    onSplit: (String) -> Unit,
    onClosePane: () -> Unit,
    ops: HostOps,
    onPeekPane: ((String) -> Unit)? = null,
) {
    val split = panes.size > 1
    val peekLabel = stringResource(R.string.peek_pane)
    // The focused pane's ring is a non-text cue: 3:1 on the bar's surfaceContainer, as on the page.
    val scheme = MaterialTheme.colorScheme
    val paneRing = remember(accent, scheme) {
        io.github.erikfrish.herdline.ui.theme.ensureContrast(accent, listOf(scheme.surfaceContainer, scheme.surface), 3f, if (scheme.background.luminance() < 0.5f) Color.White else Color.Black)
    }
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (split) {
            Text(
                stringResource(R.string.session_panes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        LazyRow(
            Modifier.weight(1f).testTag("session:panes"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (split) {
                itemsIndexed(panes, key = { _, pane -> pane.id }) { _, pane ->
                    val chosen = pane.id == focused
                    val peek: (() -> Unit)? = if (!chosen && onPeekPane != null) ({ onPeekPane(pane.id) }) else null
                    val outline = if (chosen) paneRing else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
                    // The 48 dp row is the touch target; the 30 dp outline is drawn inside it.
                    Box(
                        Modifier
                            .height(48.dp)
                            .widthIn(max = 200.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                role = Role.Tab,
                                onLongClick = peek,
                                onLongClickLabel = if (peek != null) peekLabel else null,
                                onClick = { onPane(pane.id) },
                            )
                            .semantics {
                                selected = chosen
                                if (peek != null) customActions = listOf(CustomAccessibilityAction(peekLabel) { peek(); true })
                            }
                            .testTag("pane-chip:${pane.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                    Row(
                        Modifier
                            .height(30.dp)
                            .clip(CircleShape)
                            .border(1.dp, outline, CircleShape)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        view.agentIn(pane.id)?.let { Box(Modifier.size(7.dp).clip(CircleShape).background(it.status.color())) }
                        Text(
                            view.paneTitle(pane.id),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (chosen) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    }
                }
            }
        }
        if (toolbar) {
            if (ops.can("pane.split")) {
                PaneAction(SplitRightIcon, stringResource(R.string.session_split_right), false, accent, "session:split_right") { onSplit("right") }
                PaneAction(SplitDownIcon, stringResource(R.string.session_split_down), false, accent, "session:split_down") { onSplit("down") }
            }
            if (ops.can("pane.zoom")) PaneAction(ZoomIcon, stringResource(if (zoomed) R.string.session_unzoom else R.string.session_zoom), zoomed, accent, "session:zoom", onZoom)
        }
        if (toolbar && split && ops.can("pane.close")) {
            PaneAction(Icons.Default.Close, stringResource(R.string.session_close_pane), false, accent, "session:close_pane", onClosePane)
        }
    }
}

/** One 48 dp pane action of the Terminal toolbar; its name is spoken, not drawn. */
@Composable
private fun PaneAction(icon: ImageVector, label: String, on: Boolean, accent: Color, tag: String, onClick: () -> Unit) {
    val fill by animateColorAsState(if (on) accent.copy(alpha = 0.28f) else Color.Transparent, label = "paneAction")
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A job the user can run on the host from the state card. */
internal enum class HostJob { SetupHerdr, StartServer }

/** What the state card offers to run on the host besides Reconnect, and with which [label]. */
internal enum class HostAction(val job: HostJob, @StringRes val label: Int) {
    InstallHerdr(HostJob.SetupHerdr, R.string.install_herdr),
    UpdateHerdr(HostJob.SetupHerdr, R.string.update_herdr),
    RetrySetup(HostJob.SetupHerdr, R.string.try_again),
    StartServer(HostJob.StartServer, R.string.start_server_tern),
    StartOpenCode(HostJob.StartServer, R.string.start_server_opencode),
    StartT3Code(HostJob.StartServer, R.string.start_server_t3code),
    StartOrca(HostJob.StartServer, R.string.start_server_orca),
    RetryStart(HostJob.StartServer, R.string.try_again),
}

/**
 * The host job [state] offers on a [backend] node, or null: Tern's daemon is started only where SSH reached a
 * host with none running, and a failed start is retried as a start; Herdr is installed or updated only where that
 * is the fix, never on herdr-core (the user keeps it on the host) or Tern.
 */
internal fun hostAction(state: Connection.State, backend: Backend?): HostAction? = when {
    state is Connection.State.Disconnected && state.reason == Connection.State.Disconnected.TERN_NOT_RUNNING -> HostAction.StartServer
    state is Connection.State.Disconnected && state.reason == Connection.State.Disconnected.OPENCODE_NOT_RUNNING -> HostAction.StartOpenCode
    state is Connection.State.Disconnected && state.reason == Connection.State.Disconnected.T3CODE_NOT_RUNNING -> HostAction.StartT3Code
    state is Connection.State.Disconnected && state.reason == Connection.State.Disconnected.ORCA_NOT_RUNNING -> HostAction.StartOrca
    backend == Backend.Tern || backend == Backend.OpenCode || backend == Backend.T3Code || backend == Backend.Orca -> HostAction.RetryStart.takeIf { state is Connection.State.SetupFailed }
    backend == Backend.HerdrCore -> null
    state is Connection.State.Incompatible && state.daemonOutdated -> HostAction.UpdateHerdr
    state is Connection.State.HerdrMissing -> HostAction.InstallHerdr
    state is Connection.State.SetupFailed -> HostAction.RetrySetup
    else -> null
}

@Composable
internal fun StateCard(
    state: Connection.State,
    accent: Color,
    // What was rejected (the body) and what can be done (the action) differ: a rejected
    // device key still offers its password, but only a password actually sent was rejected as one.
    passwordUsed: Boolean,
    signIn: Boolean,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
    onTrust: (Connection.State.UntrustedHostKey) -> Unit,
    /** Run [HostJob] on the host only because the user tapped it (see [hostAction]), then reconnect. */
    onHostJob: (HostJob) -> Unit,
    backend: Backend?,
    onLeave: () -> Unit,
    /** J1: an attempt the user's tap started runs: the action says "Reconnecting…" with a turning arc and takes no tap. */
    waiting: Boolean = false,
    /** Each increase shakes the card: the tapped attempt failed, and the card now says why. */
    shakes: Int = 0,
    /** The answers to an [Connection.State.AuthPrompt], or null to cancel it. */
    onAnswer: (List<String>?) -> Unit = {},
    /** Opens this host's settings; the card offers it where a wrong setting is the likely cause. */
    onEditHost: (() -> Unit)? = null,
) {
    if (state is Connection.State.AuthPrompt) {
        AuthPromptCard(state, accent, onAnswer)
        return
    }
    val allowed = motionAllowed()
    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakes) {
        if (shakes == 0 || !allowed) return@LaunchedEffect
        shake.animateTo(0f, androidx.compose.animation.core.keyframes {
            durationMillis = 240
            0f at 0
            8f at 60
            -8f at 120
            4f at 180
        })
    }
    val core = backend == Backend.HerdrCore
    val tern = backend == Backend.Tern
    val opencode = backend == Backend.OpenCode
    val t3code = backend == Backend.T3Code
    val orca = backend == Backend.Orca
    val (title, body) = when (state) {
        is Connection.State.Connecting, is Connection.State.Connected, is Connection.State.AuthPrompt -> return
        // Free native text is a technical detail, folded under the card; the body says it in words.
        is Connection.State.Disconnected -> stringResource(R.string.disconnected) to
            (coreReasonRes(state.reason)?.let { stringResource(it) } ?: stringResource(R.string.conn_body_lost))
        is Connection.State.AuthRejected -> stringResource(R.string.sign_in_rejected) to stringResource(
            if (passwordUsed) R.string.password_rejected_text else R.string.key_rejected_text,
            state.host,
        )
        is Connection.State.SecondFactor -> stringResource(R.string.second_factor_title) to stringResource(
            R.string.second_factor_text,
            state.host,
        )
        is Connection.State.Incompatible -> {
            val version = state.serverVersion ?: stringResource(R.string.unknown_version)
            if (state.daemonOutdated && core) {
                stringResource(R.string.hc_incompatible_title) to stringResource(R.string.hc_incompatible_text, version)
            } else if (state.daemonOutdated) {
                stringResource(R.string.incompatible_daemon_title) to
                    stringResource(R.string.incompatible_daemon_text, version, state.minVersion)
            } else {
                stringResource(R.string.incompatible_app_title) to stringResource(R.string.incompatible_app_text, version)
            }
        }
        is Connection.State.Failed -> stringResource(R.string.could_not_connect) to stringResource(R.string.conn_body_failed)
        is Connection.State.HerdrMissing -> stringResource(R.string.herdr_missing_title) to stringResource(R.string.herdr_missing_text)
        is Connection.State.CoreMissing -> stringResource(R.string.hc_missing_title) to stringResource(R.string.hc_missing_text)
        is Connection.State.TernMissing -> stringResource(R.string.tern_missing_title) to stringResource(R.string.tern_missing_text)
        is Connection.State.OpenCodeMissing -> stringResource(R.string.opencode_missing_title) to stringResource(R.string.opencode_missing_text)
        is Connection.State.SettingUp -> if (t3code) {
            stringResource(R.string.t3code_start_running_title) to stringResource(R.string.t3code_start_running_text)
        } else if (orca) {
            stringResource(R.string.orca_start_running_title) to stringResource(R.string.orca_start_running_text)
        } else if (opencode) {
            stringResource(R.string.opencode_start_running_title) to stringResource(R.string.opencode_start_running_text)
        } else if (tern) {
            stringResource(R.string.tern_start_running_title) to stringResource(R.string.tern_start_running_text)
        } else {
            stringResource(R.string.herdr_setup_running_title) to stringResource(R.string.herdr_setup_running_text)
        }
        is Connection.State.SetupFailed -> stringResource(if (t3code) R.string.t3code_start_failed_title else if (orca) R.string.orca_start_failed_title else if (opencode) R.string.opencode_start_failed_title else if (tern) R.string.tern_start_failed_title else R.string.herdr_setup_failed_title) to stringResource(
            R.string.herdr_setup_failed_text,
            state.exitStatus?.toString() ?: stringResource(R.string.unknown_exit_status),
        )
        is Connection.State.UntrustedHostKey -> stringResource(
            if (state.changed) R.string.host_key_changed else R.string.host_key_unknown,
        ) to stringResource(
            if (state.changed) R.string.host_key_changed_text else R.string.host_key_unknown_text,
            if (state.hop > 0) stringResource(R.string.host_on_hop, state.host, state.hop + 1) else state.host,
            state.fingerprint,
        )
    }
    val warning = state is Connection.State.UntrustedHostKey && state.changed
    val (icon, tone) = when (state) {
        is Connection.State.UntrustedHostKey -> Icons.Default.Lock to if (warning) MaterialTheme.colorScheme.error else accent
        is Connection.State.AuthRejected, is Connection.State.SecondFactor -> Icons.Default.Lock to MaterialTheme.colorScheme.error
        is Connection.State.Incompatible, is Connection.State.HerdrMissing, is Connection.State.CoreMissing, is Connection.State.TernMissing, is Connection.State.OpenCodeMissing, is Connection.State.SetupFailed ->
            Icons.Default.Warning to AgentStatus.Blocked.color()
        is Connection.State.SettingUp -> Icons.Default.Refresh to accent
        else -> Icons.Default.Refresh to MaterialTheme.colorScheme.error
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(20.dp)
            .testTag("session:state_card"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .graphicsLayer { translationX = shake.value.dp.toPx() }
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .shadow(1.dp, GroupShape)
                .clip(GroupShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, GroupShape)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconBadge(icon, tone, Modifier.size(44.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            connectionErrorHint(state)?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("session:error_hint"))
            }
            connectionErrorDetails(state)?.let { ConnectionDetails(it) }
            if (state is Connection.State.SettingUp) {
                BraidProgress(Modifier.fillMaxWidth().testTag("session:setup_progress"), color = accent)
                GlassButton(stringResource(R.string.nodes), onClick = onLeave, modifier = Modifier.fillMaxWidth())
                return@Column
            }
            // A job on the host runs only on this tap: Herdr's install or update where it is the fix, Tern's
            // daemon where SSH reached the host and none runs (see hostAction).
            val hostAction = hostAction(state, backend)
            hostAction?.let {
                GlassButton(
                    stringResource(it.label),
                    onClick = { onHostJob(it.job) },
                    primary = true,
                    accent = accent,
                    modifier = Modifier.fillMaxWidth().testTag(
                        if (it.job == HostJob.StartServer) "session:start_server" else "session:setup_herdr",
                    ),
                )
            }
            if (onEditHost != null && connectionErrorOffersSettings(state)) {
                GlassButton(
                    stringResource(R.string.conn_host_settings),
                    onClick = onEditHost,
                    modifier = Modifier.fillMaxWidth().testTag("session:host_settings"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                GlassButton(stringResource(R.string.nodes), onClick = onLeave, primary = warning, modifier = Modifier.weight(1f))
                val (label, action) = when (state) {
                    is Connection.State.UntrustedHostKey -> stringResource(R.string.trust_and_connect) to { onTrust(state) }
                    is Connection.State.AuthRejected -> if (signIn) {
                        stringResource(R.string.enter_password) to onSignIn
                    } else {
                        stringResource(R.string.reconnect) to onRetry
                    }
                    else -> stringResource(R.string.reconnect) to onRetry
                }
                Box(Modifier.weight(1.4f), contentAlignment = Alignment.CenterStart) {
                    GlassButton(
                        if (waiting) stringResource(R.string.reconnect_waiting) else label,
                        onClick = { if (!waiting) action() },
                        primary = hostAction == null && !warning,
                        destructive = warning,
                        accent = accent,
                        modifier = Modifier.fillMaxWidth().testTag("session:primary_action"),
                    )
                    if (waiting) {
                        val ink = if (hostAction == null) io.github.erikfrish.herdline.ui.theme.onColor(accent) else MaterialTheme.colorScheme.onSurface
                        val arc = Modifier.padding(start = 14.dp).size(16.dp).testTag("session:reconnect_waiting")
                        CrookSpinner(arc, ink)
                    }
                }
            }
        }
    }
}

/**
 * What the host asks while signing in (a verification code, a hardware token's passcode): one field per
 * question, hidden unless the host says its answer may show. The input stays in this card's memory and
 * goes to the core on Submit; it is never logged or saved.
 */
@Composable
private fun AuthPromptCard(state: Connection.State.AuthPrompt, accent: Color, onAnswer: (List<String>?) -> Unit) {
    val answers = remember(state) { mutableStateListOf(*Array(state.prompts.size) { "" }) }
    val host = if (state.hop > 0) stringResource(R.string.host_on_hop, state.host, state.hop + 1) else state.host
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .padding(20.dp)
            .testTag("session:state_card"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .shadow(1.dp, GroupShape)
                .clip(GroupShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, GroupShape)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                IconBadge(Icons.Default.Lock, accent, Modifier.size(44.dp))
                Text(
                    state.name.ifBlank { stringResource(R.string.auth_prompt_title) },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                state.instructions.ifBlank { stringResource(R.string.auth_prompt_text, host) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.prompts.forEachIndexed { i, question ->
                val last = i == state.prompts.lastIndex
                androidx.compose.material3.OutlinedTextField(
                    value = answers[i],
                    onValueChange = { answers[i] = it },
                    label = { Text(question.prompt.trim().trimEnd(':').trim()) },
                    singleLine = true,
                    visualTransformation = if (question.echo) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        autoCorrectEnabled = false,
                        imeAction = if (last) ImeAction.Done else ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onAnswer(answers.toList()) }),
                    modifier = Modifier.fillMaxWidth().testTag("session:auth_prompt_$i"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                GlassButton(
                    stringResource(R.string.auth_prompt_cancel),
                    onClick = { onAnswer(null) },
                    modifier = Modifier.weight(1f).testTag("session:auth_prompt_cancel"),
                )
                GlassButton(
                    stringResource(R.string.auth_prompt_submit),
                    onClick = { onAnswer(answers.toList()) },
                    primary = true,
                    accent = accent,
                    modifier = Modifier.weight(1.4f).testTag("session:auth_prompt_submit"),
                )
            }
        }
    }
}

/** Marks the terminal and transcript box among [SessionColumn]'s children. */
internal object ContentSlot

/** The pane and Herdr program a harness card was opened for; null [program] is a shell. */
internal data class HarnessCardKey(val pane: String?, val program: String?)

internal data class SessionPresentation(val view: ShellView, val pane: String, val chat: Boolean, val probed: Boolean, val memory: io.github.erikfrish.herdline.ui.chat.ChatMemory)

/** The outage strip's words, kept so the strip leaving does not change them mid-fade. */
internal data class OutageWords(val title: String, val detail: String, val retrying: Boolean, val reason: String? = null)

/**
 * The session column: what comes before the [ContentSlot] child stacks on
 * top at full width; what comes after it is the composer. That goes under
 * the content, or, with a [side] width, into a column of that width at the
 * bottom right, beside the content, which then keeps the full height (J2).
 * One tree for both, so the terminal view and the draft survive the switch.
 * [onRoom] hears the height under the header, before the content is measured.
 * With a [column] width, a stacked composer is centered at no more than it
 * (Chat on a wide window shares one column with its transcript).
 */
@Composable
internal fun SessionColumn(side: Dp?, modifier: Modifier, onRoom: (Int) -> Unit, column: Dp? = null, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val at = measurables.indexOfFirst { it.layoutId == ContentSlot }
        var top = 0
        val header = measurables.take(if (at < 0) measurables.size else at).map { m ->
            m.measure(Constraints(maxWidth = width, maxHeight = max(0, height - top))).also { top += it.height }
        }
        if (at < 0) {
            return@Layout layout(width, height) {
                var y = 0
                header.forEach { it.place(0, y); y += it.height }
            }
        }
        val left = max(0, height - top)
        onRoom(left)
        val sidePx = side?.roundToPx()?.coerceAtMost(width)
        val columnPx = if (sidePx == null) column?.roundToPx()?.coerceAtMost(width) else null
        val composerWidth = sidePx ?: columnPx ?: width
        var composerHeight = 0
        val composer = measurables.drop(at + 1).map { m ->
            val bounds = Constraints(minWidth = if (sidePx != null) composerWidth else 0, maxWidth = composerWidth, maxHeight = max(0, left - composerHeight))
            m.measure(bounds).also { composerHeight += it.height }
        }
        val body = measurables[at].measure(
            if (sidePx != null) Constraints.fixed(width - sidePx, left) else Constraints.fixed(width, max(0, left - composerHeight)),
        )
        layout(width, height) {
            var y = 0
            header.forEach { it.place(0, y); y += it.height }
            body.place(0, y)
            var composerY = if (sidePx != null) y + left - composerHeight else y + body.height
            val composerX = if (sidePx != null) width - sidePx else if (columnPx != null) (width - columnPx) / 2 else 0
            composer.forEach { it.place(composerX, composerY); composerY += it.height }
        }
    }
}

/**
 * Where the composer is for a program whose history Chat only shows
 * (design NIGHT-READONLY-HARNESS section 1): plain text, not tappable;
 * the mode toggle above is the way to Terminal. [subline], under it, says
 * why this one is read only. One TalkBack node, no live region, no
 * animation, never cut short. [action], under it in its muted colour, is
 * the one way out a hookless OMP offers (Restart with Chat).
 */
@Composable
internal fun ReadOnlyFooter(agent: String, accent: Color, sendReason: String? = null, subline: String? = null, action: (@Composable (muted: Color) -> Unit)? = null) {
    val colors = chatColors(accent)
    // One quiet line on screen; why Send is not here (§3.5) is read out with it, not printed as a paragraph.
    val spoken = stringResource(R.string.chat_readonly_footer_spoken, agent) + sendReason?.let { "\n$it" }.orEmpty() + subline?.let { "\n$it" }.orEmpty()
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.bg)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 13.dp)
            .testTag("chat:readonly"),
    ) {
        Column(Modifier.clearAndSetSemantics { contentDescription = spoken }) {
            Text(stringResource(R.string.chat_readonly_footer), style = ChatType.body.copy(color = colors.muted))
            subline?.let { Text(it, style = ChatType.meta.copy(color = colors.muted), modifier = Modifier.testTag("chat:readonly:subline")) }
        }
        action?.invoke(colors.muted)
    }
}

/** The windows a session on screen holds awake, and by how many sessions: two overlap while one cross-fades into the next. */
private val awakeHolds = java.util.WeakHashMap<Window, Int>()

/**
 * Keep screen on, while this session is composed: the activity window's own FLAG_KEEP_SCREEN_ON, set and cleared
 * here alone. A view's keepScreenOn only adds a derived flag to the window's layout params; once those were applied
 * again as the client's own flags, ViewRootImpl kept the window awake after the view cleared it.
 * Released when it turns off or the session leaves for Nodes or Settings.
 */
@Composable
internal fun KeepScreenOn(on: Boolean) {
    val host = LocalView.current
    DisposableEffect(on, host) {
        val window = if (on) {
            generateSequence(host.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
        } else {
            null
        }
        if (window != null) {
            awakeHolds[window] = (awakeHolds[window] ?: 0) + 1
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (window != null) {
                val left = (awakeHolds[window] ?: 1) - 1
                if (left > 0) {
                    awakeHolds[window] = left
                } else {
                    awakeHolds.remove(window)
                    // Window.setFlags always dispatches its attributes, so this also replaces a stale client flag.
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }
}

/**
 * The pane this phone holds interactively on herdr-core, so the core sizes it here: the one Terminal shows, as
 * before, or in Chat on herdr-core only the pane read here once a Fit tap named it ([fitPane]). Null releases it.
 */
internal fun coreControlPane(
    chatMode: Boolean,
    closed: Boolean,
    connected: Boolean,
    desktopPane: String?,
    desktopInteractive: Boolean?,
    core: Boolean,
    readPane: String?,
    readInteractive: Boolean?,
    fitPane: String?,
): String? = when {
    closed || !connected -> null
    !chatMode -> desktopPane?.takeIf { desktopInteractive != null }
    core && readInteractive != null && fitPane != null && fitPane == readPane -> fitPane
    else -> null
}

/**
 * A Fit outlives nothing that released it: once Chat is left or [controlPane] is not the fitted pane, the Fit is
 * gone for good, and only another tap takes the pane again.
 */
internal fun keptFit(chatMode: Boolean, fitPane: String?, controlPane: String?): String? =
    fitPane?.takeIf { chatMode && it == controlPane }

/** What a Fit tap on [pane] holds: herdr-core only; Herdr sizes the pane on the focus alone. */
internal fun fitAfterTap(core: Boolean, pane: String): String? = pane.takeIf { core }

/** Whether a resume of [controlPane]'s hold asks for it again: always in Terminal, in Chat only while still fitted. */
internal fun resumeTakes(chatMode: Boolean, controlPane: String, fitPane: String?): Boolean =
    !chatMode || fitPane == controlPane

/** The crook opens the drawer. Its centre shows the link; the badge counts requests separately. */
@Composable
fun MenuButton(needsYou: Int, onClick: () -> Unit, state: Connection.State?) {
    val spoken = if (needsYou > 0) {
        stringResource(R.string.drawer_menu_needs, pluralStringResource(R.plurals.need_you_chip, needsYou, needsYou))
    } else stringResource(R.string.drawer_menu)
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = spoken }.testTag("session:menu")) {
        BadgedBox(badge = {
            if (needsYou > 0) {
                val amber = AgentStatus.Blocked.color()
                Badge(containerColor = amber, contentColor = io.github.erikfrish.herdline.ui.theme.onColor(amber)) {
                    Text(if (needsYou > 99) "99+" else needsYou.toString())
                }
            }
        }) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.TopCenter) {
                if (state is Connection.State.Connecting) {
                    ConnectingCrook(Modifier.fillMaxSize(), androidx.compose.material3.LocalContentColor.current)
                } else {
                    Icon(painterResource(R.drawable.ic_session_crook), contentDescription = null, modifier = Modifier.fillMaxSize())
                }
                if (state != null) {
                    ConnectionGlyph(state, Modifier.padding(top = 5.dp).size(8.dp), lostIsError = true)
                }
            }
        }
    }
}
