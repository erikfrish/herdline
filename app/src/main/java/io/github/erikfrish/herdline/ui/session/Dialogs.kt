/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.session

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.glass.GlassButton
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.data.NewTabMemory
import io.github.erikfrish.herdline.data.newTabChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import io.github.erikfrish.herdline.core.ShellView
import io.github.erikfrish.herdline.ui.components.rememberHaptics
import io.github.erikfrish.herdline.ui.places.Ending
import io.github.erikfrish.herdline.ui.places.HostOps
import io.github.erikfrish.herdline.ui.places.rememberHostOps
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.core.AgentLauncher
import io.github.erikfrish.herdline.core.CreatedWorkspace
import io.github.erikfrish.herdline.core.Workspace
import io.github.erikfrish.herdline.core.WorkspaceCreate
import io.github.erikfrish.herdline.core.WorkspaceCreateError
import io.github.erikfrish.herdline.core.WorkspaceCreateException
import io.github.erikfrish.herdline.core.HostError
import io.github.erikfrish.herdline.core.createTab
import io.github.erikfrish.herdline.core.hostError
import io.github.erikfrish.herdline.core.createWorkspace
import io.github.erikfrish.herdline.core.agentLaunchers
import io.github.erikfrish.herdline.ui.components.ConfirmDialog
import io.github.erikfrish.herdline.ui.glass.GlassAlertDialog
import io.github.erikfrish.herdline.ui.glass.GlassField
import io.github.erikfrish.herdline.ui.glass.MenuShape
import io.github.erikfrish.herdline.ui.glass.menuColor

/**
 * Renames ask for a label; closing anything Herdr runs, or leaving the host, asks first. A confirmed close
 * answers with `sent` once the view no longer has what it closed, on [outlives], a scope the prompt does not end.
 */
@Composable
internal fun PromptDialog(
    prompt: Prompt, connection: Connection, onDisconnect: () -> Unit,
    onCreated: (Connection.CreatedTab, String?) -> Unit, onDone: () -> Unit,
    outlives: CoroutineScope,
) {
    val haptics = rememberHaptics()
    val ops = rememberHostOps(connection)
    val action = when (prompt) {
        is Prompt.NewTab -> "tab.create"
        is Prompt.NewWorkspace -> "workspace.create"
        is Prompt.RenameTab -> "tab.rename"
        is Prompt.RenameWorkspace -> "workspace.rename"
        is Prompt.ColorWorkspace -> "workspace.color"
        is Prompt.ForkTab -> "tab.fork"
        is Prompt.DeleteTab -> "tab.delete"
        else -> null
    }
    if (action != null && !ops.can(action)) {
        LaunchedEffect(prompt) { onDone() }
        return
    }
    fun closing(id: String, close: (String) -> Unit) {
        close(id)
        outlives.cueWhenGone(connection, id, haptics::sent)
        onDone()
    }
    when (prompt) {
        is Prompt.NewTab -> key(connection, prompt.workspaceId) { NewTabSheet(connection, prompt.workspaceId, prompt.kind, prompt.quick, ops, onDone, onCreated) }
        is Prompt.NewWorkspace -> key(connection) { NewWorkspaceDialog(connection, prompt.current, ops, onDone, onCreated) }
        is Prompt.RenameTab -> RenameDialog(stringResource(R.string.rename_tab), prompt.label, onDone) {
            connection.renameTab(prompt.id, it)
        }
        is Prompt.RenameWorkspace -> RenameDialog(stringResource(R.string.rename_workspace), prompt.label, onDone) {
            connection.renameWorkspace(prompt.id, it)
        }
        is Prompt.ColorWorkspace -> WorkspaceColorDialog(
            label = prompt.label,
            current = prompt.current,
            ansi = ops.backend == io.github.erikfrish.herdline.data.Backend.HerdrCore,
            onDismiss = onDone,
        ) { color ->
            connection.colorWorkspace(prompt.id, color)
            onDone()
        }
        is Prompt.CloseTab -> {
            val ending = ops.tabEnding
            // Never offered where the backend cannot end a tab; a stale prompt does nothing.
            if (ending == null) {
                LaunchedEffect(prompt) { onDone() }
            } else {
                ConfirmDialog(
                    title = stringResource(closeTitle(ending), prompt.label),
                    text = stringResource(closeText(ending)),
                    confirm = stringResource(closeConfirm(ending)),
                    onConfirm = { closing(prompt.id, connection::closeTab) },
                    onDismiss = onDone,
                )
            }
        }
        is Prompt.ForkTab -> {
            LaunchedEffect(prompt) {
                connection.forkTab(prompt.id)
                onDone()
            }
        }
        is Prompt.DeleteTab -> ConfirmDialog(
            title = stringResource(R.string.delete_tab_title, prompt.label),
            text = stringResource(R.string.delete_tab_text),
            confirm = stringResource(R.string.delete_confirm),
            onConfirm = { closing(prompt.id, connection::deleteTab) },
            onDismiss = onDone,
        )
        is Prompt.ClosePane -> if (!ops.can("pane.close")) {
            LaunchedEffect(prompt) { onDone() }
        } else {
            ConfirmDialog(
                title = stringResource(R.string.close_pane_title),
                text = stringResource(R.string.close_pane_text),
                confirm = stringResource(R.string.close),
                onConfirm = { closing(prompt.id, connection::closePane) },
                onDismiss = onDone,
            )
        }
        is Prompt.CloseWorkspace -> if (!ops.can("workspace.close")) {
            LaunchedEffect(prompt) { onDone() }
        } else {
            ConfirmDialog(
                title = stringResource(R.string.close_workspace_title, prompt.label),
                text = stringResource(if (ops.backend == io.github.erikfrish.herdline.data.Backend.Tern)
                    R.string.close_tern_workspace_text else R.string.close_workspace_text),
                confirm = stringResource(R.string.close),
                onConfirm = { closing(prompt.id, connection::closeWorkspace) },
                onDismiss = onDone,
            )
        }
        is Prompt.Disconnect -> ConfirmDialog(
            title = stringResource(R.string.session_disconnect_title, prompt.host),
            text = stringResource(R.string.session_disconnect_text),
            confirm = stringResource(R.string.disconnect),
            onConfirm = { onDone(); onDisconnect() },
            onDismiss = onDone,
        )
    }
}

private fun closeTitle(ending: Ending) = when (ending) {
    Ending.Close -> R.string.close_tab_title
    Ending.Archive -> R.string.archive_tab_title
    Ending.EndSession -> R.string.close_session_title
}

private fun closeText(ending: Ending) = when (ending) {
    Ending.Close -> R.string.close_tab_text
    Ending.Archive -> R.string.archive_tab_text
    Ending.EndSession -> R.string.close_session_text
}

private fun closeConfirm(ending: Ending) = when (ending) {
    Ending.Close -> R.string.close
    Ending.Archive -> R.string.archive
    Ending.EndSession -> R.string.close_session_confirm
}

/** How long a close may take to leave the view before it no longer says `sent`. */
private const val CLOSE_CUE_MS = 10_000L

/** Whether [view] no longer has the workspace, tab or pane [id]. */
internal fun lacks(view: ShellView, id: String): Boolean =
    view.workspaces.none { it.id == id } && view.tabs.none { it.id == id } && view.panes.none { it.id == id }

/** Plays [cue] once [connection]'s view no longer has [id], if that comes within [CLOSE_CUE_MS]. */
internal fun CoroutineScope.cueWhenGone(connection: Connection, id: String, cue: () -> Unit) {
    launch {
        withTimeoutOrNull(CLOSE_CUE_MS) { connection.view.first { it != null && lacks(it, id) } } ?: return@launch
        cue()
    }
}

/** The New tab launcher that stages Herdline's Chat extensions and starts OMP with them. */
internal const val HERDLINE_OMP = "herdline-omp"

/** The launcher for herdr-app's omp-native panel, offered only where that mod is installed. */
internal const val OMP_NATIVE = "omp-native"

/**
 * Creates exactly once, then opens the reply's pane before any explicitly selected agent starts; starts on [kind] if
 * offered, else on the program last created with on this host, else omp. The host's last listing draws at once and the
 * fresh one only confirms it, so neither the choice nor the button moves under the finger. [quick] (I5) creates at
 * once with that program and the default name, the sheet unseen; only a failure shows it, with its reason.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewTabSheet(
    connection: Connection, workspace: String, kind: String?, quick: Boolean, ops: HostOps, onDone: () -> Unit,
    onCreated: (Connection.CreatedTab, String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val memory = NewTabMemory.get(LocalContext.current)
    val host = connection.node.id
    var label by remember { mutableStateOf("") }
    var launchers by remember { mutableStateOf(memory.launchers(host)) }
    // The user's own pick is never moved by a listing that arrives after it.
    var picked by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(newTabChoice(kind, memory.lastKind(host), launchers.map { it.kind })) }
    var discovering by remember { mutableStateOf(true) }
    var discoveryError by remember { mutableStateOf<HostError?>(null) }
    var creating by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<HostError?>(null) }
    // A backend that starts no agents from here has no program to choose: the tab is its own conversation.
    val programs = ops.can("agent.start")
    LaunchedEffect(connection, programs) {
        if (!programs) {
            discovering = false
            return@LaunchedEffect
        }
        connection.agentLaunchers()
            .onSuccess { found ->
                launchers = found
                memory.listed(host, found)
                if (!picked && !attempted) selected = newTabChoice(kind, memory.lastKind(host), found.map { it.kind })
            }
            .onFailure { discoveryError = it.hostError }
        discovering = false
    }
    // Where herdr-app's omp-native panel can be made, it is "omp", as a native omp in Tern is; the omp
    // with Chat in a terminal pane is the other choice. On Tern the one omp is native itself.
    val native = launchers.any { it.kind == OMP_NATIVE }
    val create = {
        if (!attempted) {
            attempted = true
            creating = true
            scope.launch {
                connection.createTab(workspace, label).onSuccess { created ->
                    if (programs) memory.chose(host, selected)
                    haptics.sent()
                    onCreated(created, selected.takeIf { programs })
                    onDone()
                }.onFailure { failure -> haptics.failed(); error = failure.hostError }
                creating = false
            }
        }
    }
    if (quick) LaunchedEffect(Unit) { create() }
    if (quick && error == null) return
    AppSheet(stringResource(R.string.new_tab), onDone, dismissible = !creating) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom))) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GlassField(
                    label, { label = it },
                    enabled = !attempted,
                    label = { Text(stringResource(R.string.tab_name)) },
                    placeholder = { Text(stringResource(R.string.tab_name_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    modifier = Modifier.fillMaxWidth().testTag("new_tab:label"),
                )
                if (programs) Text(stringResource(R.string.new_tab_program), style = MaterialTheme.typography.labelLarge)
                // Before the first listing on this host, room for the usual few rows, so the help and Create stay put.
                if (programs) Column(Modifier.selectableGroup().heightIn(min = if (discovering && launchers.isEmpty()) 144.dp else 0.dp).testTag("new_tab:program")) {
                    StartOption(stringResource(R.string.new_tab_shell), selected == null, !attempted, "new_tab:shell") { picked = true; selected = null }
                    launchers.forEach { launcher ->
                        StartOption(launcherLabel(launcher, native), selected == launcher.kind, !attempted, "new_tab:kind:${launcher.kind}") { picked = true; selected = launcher.kind }
                    }
                }
                if (programs) Text(
                    stringResource(
                        when (selected) {
                            HERDLINE_OMP -> R.string.new_tab_omp_help
                            OMP_NATIVE -> R.string.new_tab_omp_native_help
                            else -> R.string.new_tab_program_help
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (programs && discovering) Text(stringResource(R.string.new_tab_discovering), style = MaterialTheme.typography.bodySmall)
                discoveryError?.let { Text(stringResource(R.string.new_tab_discovery_failed, stringResource(hostErrorRes(it))), color = MaterialTheme.colorScheme.error) }
                if (creating) Text(stringResource(R.string.new_tab_creating), modifier = Modifier.testTag("new_tab:creating"))
                error?.let { Text(stringResource(R.string.new_tab_create_failed, stringResource(hostErrorRes(it))), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("new_tab:error")) }
            }
            // Sticky: the primary action stays reachable above the keyboard however long the list is.
            GlassButton(
                stringResource(R.string.create),
                onClick = { create() },
                primary = true,
                enabled = !attempted,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).testTag("new_tab:create"),
            )
        }
    }
}

/** A launcher's name in the New tab sheet: where herdr-app's omp-native panel exists, it is "omp". */
@Composable
private fun launcherLabel(launcher: AgentLauncher, native: Boolean): String = when (launcher.kind) {
    HERDLINE_OMP -> stringResource(if (native) R.string.new_tab_omp_terminal else R.string.new_tab_omp)
    OMP_NATIVE -> stringResource(R.string.new_tab_omp)
    else -> launcher.label
}

/** The program a quick New tab on [host] starts (I5): the sheet's own first choice there, by its name. */
@Composable
internal fun quickTabProgram(host: String): String {
    val memory = NewTabMemory.get(LocalContext.current)
    val launchers = remember(host) { memory.launchers(host) }
    val kind = remember(host, launchers) { newTabChoice(null, memory.lastKind(host), launchers.map { it.kind }) }
    val native = launchers.any { it.kind == OMP_NATIVE }
    return launchers.firstOrNull { it.kind == kind }?.let { launcherLabel(it, native) } ?: stringResource(R.string.new_tab_shell)
}

/** One start choice of the New tab sheet: a whole-row radio, so Shell and every launcher read as options. */
@Composable
private fun StartOption(label: String, selected: Boolean, enabled: Boolean, tag: String, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** One environment row of the New workspace form, as typed. */
internal data class EnvRow(val key: String = "", val value: String = "")

/**
 * What the New workspace form sends: name and folder exactly as typed, or
 * omitted when blank so the daemon picks its own; rows left wholly empty
 * are dropped. Null when two rows name one key, since a map would keep
 * only one of them without a word.
 */
internal fun workspaceRequest(name: String, folder: String, source: String?, focus: Boolean, env: List<EnvRow>): WorkspaceCreate? {
    val rows = env.filterNot { it.key.isEmpty() && it.value.isEmpty() }
    val vars = rows.associate { it.key to it.value }
    if (vars.size != rows.size) return null
    return WorkspaceCreate(
        label = name.takeIf { it.isNotBlank() },
        cwd = folder.takeIf { it.isNotBlank() },
        sourceWorkspaceId = source,
        focus = focus,
        env = vars,
    )
}

/** Where one New workspace form stands; only the user's tap moves it to [Creating]. */
internal sealed interface CreatePhase {
    data object Editing : CreatePhase
    data object Creating : CreatePhase

    /** Definitely not created: the form keeps its values and may be sent again by hand. */
    data class Refused(val code: String, val message: String?) : CreatePhase

    /** It may or may not exist: nothing resends it; the user checks the list. */
    data object Unknown : CreatePhase
    data class Created(val workspace: CreatedWorkspace) : CreatePhase
}

/** The phase one tap of Create leads to, or null when that tap must do nothing (in flight, unknown, done). */
internal fun CreatePhase.submit(): CreatePhase? =
    if (this is CreatePhase.Editing || this is CreatePhase.Refused) CreatePhase.Creating else null

/** A reply as the form shows it: only a definite refusal lets the user send again. */
internal fun createdPhase(result: Result<CreatedWorkspace>): CreatePhase = result.fold(
    onSuccess = { CreatePhase.Created(it) },
    onFailure = { failure ->
        when (val error = (failure as? WorkspaceCreateException)?.error) {
            is WorkspaceCreateError.Refused -> CreatePhase.Refused(error.code, error.message)
            WorkspaceCreateError.NotReady -> CreatePhase.Refused("not_ready", null)
            WorkspaceCreateError.NotConnected -> CreatePhase.Refused("not_connected", null)
            // Answered without its ids, cut off, or an unknown failure: it may exist.
            is WorkspaceCreateError.OutcomeUnknown, null -> CreatePhase.Unknown
        }
    },
)

/** Whether a reply opens the new workspace at once: only when the user asked for focus. */
internal fun opensAtOnce(phase: CreatePhase, focus: Boolean) = focus && phase is CreatePhase.Created

/**
 * Asks for a workspace's name, folder, source, focus and environment, and
 * creates it at most once per tap; an uncertain outcome is never resent.
 * With focus it opens the reply's root tab; without, it offers Open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewWorkspaceDialog(
    connection: Connection, current: String?, ops: HostOps, onDone: () -> Unit,
    onCreated: (Connection.CreatedTab, String?) -> Unit,
) {
    // The host daemon's own create takes a name, a folder and focus only: a source or environment would be dropped silently.
    val extras = ops.workspaceSourceAndEnv
    val view by connection.view.collectAsState()
    val workspaces = view?.workspaces.orEmpty()
    val suffixes = remember(workspaces) { workspaceSuffixes(workspaces) }
    var name by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    // Null is the daemon's own choice; the current workspace is offered first.
    var source by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var focus by remember { mutableStateOf(true) }
    var advanced by remember { mutableStateOf(false) }
    var env by remember { mutableStateOf(emptyList<EnvRow>()) }
    var phase by remember { mutableStateOf<CreatePhase>(CreatePhase.Editing) }
    val scope = rememberCoroutineScope()
    val request = workspaceRequest(name, folder, source.takeIf { extras }, focus, if (extras) env else emptyList())
    val editable = phase.submit() != null
    val submit: () -> Unit = submit@{
        val sent = request ?: return@submit
        // Set before the coroutine starts: a second tap or IME Done finds it in flight.
        phase = phase.submit() ?: return@submit
        scope.launch {
            val next = createdPhase(connection.createWorkspace(sent))
            if (next is CreatePhase.Created && opensAtOnce(next, sent.focus)) {
                onCreated(next.workspace.rootTab(), null)
                onDone()
            } else {
                phase = next
            }
        }
    }
    val sourceName = when (val picked = source) {
        null -> stringResource(R.string.new_workspace_source_default)
        current -> stringResource(R.string.new_workspace_source_current)
        else -> workspaces.firstOrNull { it.id == picked }?.let { workspaceName(it, suffixes[it.id]) } ?: picked
    }
    GlassAlertDialog(
        onDismissRequest = { if (phase != CreatePhase.Creating) onDone() },
        title = { Text(stringResource(R.string.new_workspace)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassField(
                    name, { name = it },
                    enabled = editable,
                    label = { Text(stringResource(R.string.tab_name)) },
                    placeholder = { Text(stringResource(R.string.new_workspace_name_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().testTag("new_workspace:name"),
                )
                GlassField(
                    folder, { folder = it },
                    enabled = editable,
                    label = { Text(stringResource(R.string.new_workspace_folder)) },
                    placeholder = { Text(stringResource(R.string.new_workspace_folder_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth().testTag("new_workspace:folder"),
                )
                if (extras) Text(stringResource(R.string.new_workspace_source), style = MaterialTheme.typography.labelLarge)
                if (extras) ExposedDropdownMenuBox(expanded = choosing && editable, onExpandedChange = { if (editable) choosing = it }) {
                    GlassField(
                        sourceName, {},
                        readOnly = true,
                        enabled = editable,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(choosing) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, editable).testTag("new_workspace:source"),
                    )
                    ExposedDropdownMenu(expanded = choosing && editable, onDismissRequest = { choosing = false }, shape = MenuShape, containerColor = menuColor()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.new_workspace_source_default)) },
                            onClick = { source = null; choosing = false },
                            modifier = Modifier.testTag("new_workspace:source:default"),
                        )
                        if (current != null && workspaces.any { it.id == current }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.new_workspace_source_current)) },
                                onClick = { source = current; choosing = false },
                                modifier = Modifier.testTag("new_workspace:source:current"),
                            )
                        }
                        workspaces.filter { it.id != current }.forEach { workspace ->
                            DropdownMenuItem(
                                text = { Text(workspaceName(workspace, suffixes[workspace.id])) },
                                onClick = { source = workspace.id; choosing = false },
                                modifier = Modifier.testTag("new_workspace:source:${workspace.id}"),
                            )
                        }
                    }
                }
                if (extras) Text(
                    stringResource(if (folder.isNotBlank()) R.string.new_workspace_folder_wins else R.string.new_workspace_source_help),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("new_workspace:source_help"),
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(focus, enabled = editable, role = Role.Switch) { focus = it }
                        .testTag("new_workspace:focus"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.new_workspace_focus), Modifier.weight(1f))
                    Switch(checked = focus, onCheckedChange = null, enabled = editable)
                }
                if (extras) TextButton(
                    onClick = { advanced = !advanced },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("new_workspace:advanced"),
                ) { Text(stringResource(if (advanced) R.string.new_workspace_advanced_hide else R.string.new_workspace_advanced)) }
                if (extras && advanced) {
                    Text(stringResource(R.string.new_workspace_env_help), style = MaterialTheme.typography.bodySmall)
                    env.forEachIndexed { i, row ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            GlassField(
                                row.key, { k -> env = env.toMutableList().also { it[i] = row.copy(key = k) } },
                                enabled = editable,
                                label = { Text(stringResource(R.string.new_workspace_env_key)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                                modifier = Modifier.weight(1f).testTag("new_workspace:env:$i:key"),
                            )
                            GlassField(
                                row.value, { v -> env = env.toMutableList().also { it[i] = row.copy(value = v) } },
                                enabled = editable,
                                label = { Text(stringResource(R.string.new_workspace_env_value)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                                modifier = Modifier.weight(1f).testTag("new_workspace:env:$i:value"),
                            )
                            IconButton(
                                onClick = { env = env.filterIndexed { j, _ -> j != i } }, enabled = editable,
                                modifier = Modifier.testTag("new_workspace:env:$i:remove"),
                            ) { Icon(Icons.Default.Close, stringResource(R.string.new_workspace_env_remove)) }
                        }
                    }
                    TextButton(
                        onClick = { env = env + EnvRow() }, enabled = editable,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("new_workspace:env:add"),
                    ) { Text(stringResource(R.string.new_workspace_env_add)) }
                    if (request == null) {
                        Text(stringResource(R.string.new_workspace_env_duplicate), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("new_workspace:env:duplicate"))
                    }
                }
                when (val shown = phase) {
                    CreatePhase.Editing -> Unit
                    CreatePhase.Creating -> Text(stringResource(R.string.new_workspace_creating), modifier = Modifier.testTag("new_workspace:creating"))
                    is CreatePhase.Refused -> Text(
                        shown.message?.takeIf { it.isNotEmpty() }
                            ?.let { stringResource(R.string.new_workspace_refused, shown.code, it) }
                            ?: stringResource(R.string.new_workspace_refused_code, shown.code),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("new_workspace:error"),
                    )
                    CreatePhase.Unknown -> Text(
                        stringResource(R.string.new_workspace_unknown),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("new_workspace:unknown"),
                    )
                    is CreatePhase.Created -> Text(
                        stringResource(R.string.new_workspace_created, shown.workspace.label.ifEmpty { shown.workspace.workspace }),
                        modifier = Modifier.testTag("new_workspace:created"),
                    )
                }
            }
        },
        confirmButton = {
            when (val shown = phase) {
                is CreatePhase.Created -> TextButton(
                    onClick = { onCreated(shown.workspace.rootTab(), null); onDone() },
                    modifier = Modifier.testTag("new_workspace:open"),
                ) { Text(stringResource(R.string.new_workspace_open)) }
                // An unknown outcome offers only Close: Create would be a retry.
                CreatePhase.Unknown -> TextButton(onClick = onDone, modifier = Modifier.testTag("new_workspace:close")) {
                    Text(stringResource(R.string.close))
                }
                else -> TextButton(
                    onClick = submit, enabled = editable && request != null,
                    modifier = Modifier.testTag("new_workspace:create"),
                ) { Text(stringResource(R.string.create)) }
            }
        },
        dismissButton = {
            when (phase) {
                CreatePhase.Unknown -> Unit
                is CreatePhase.Created -> TextButton(onClick = onDone) { Text(stringResource(R.string.close)) }
                else -> TextButton(onClick = onDone, enabled = phase != CreatePhase.Creating) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun RenameDialog(title: String, initial: String, onDone: () -> Unit, onRename: (String) -> Unit) {
    var label by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    GlassAlertDialog(
        onDismissRequest = onDone,
        title = { Text(title) },
        text = {
            GlassField(label, { label = it }, singleLine = true, modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("prompt_field"))
        },
        confirmButton = {
            TextButton(enabled = label.isNotBlank(), onClick = { onRename(label.trim()); onDone() }) {
                Text(stringResource(R.string.rename))
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private data class WorkspaceSwatch(val ansi: String, val named: String, val rgb: Long, val labelRes: Int)

private val WORKSPACE_SWATCHES = listOf(
    WorkspaceSwatch("ansi1", "red", 0xFFE5484D, R.string.color_coral),
    WorkspaceSwatch("orange", "orange", 0xFFF76B15, R.string.color_orange),
    WorkspaceSwatch("ansi3", "yellow", 0xFFE5B800, R.string.color_brass),
    WorkspaceSwatch("ansi2", "green", 0xFF30A46C, R.string.color_green),
    WorkspaceSwatch("ansi6", "cyan", 0xFF12A594, R.string.color_teal),
    WorkspaceSwatch("ansi4", "blue", 0xFF3E63DD, R.string.color_blue),
    WorkspaceSwatch("ansi5", "purple", 0xFF8E4EC6, R.string.color_violet),
    WorkspaceSwatch("pink", "pink", 0xFFD6409F, R.string.color_rose),
)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun WorkspaceColorDialog(
    label: String,
    current: String?,
    ansi: Boolean,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val cur = current?.trim()?.lowercase().orEmpty()
    val hasColor = cur.isNotEmpty() && cur != "dim"
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.workspace_color)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val noneLabel = stringResource(R.string.workspace_color_none)
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .clickable(role = Role.RadioButton) { onPick("") }
                            .semantics {
                                contentDescription = noneLabel
                                selected = !hasColor
                            }
                            .testTag("workspace_color:none"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .border(
                                    width = if (!hasColor) 2.dp else 1.dp,
                                    color = if (!hasColor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = androidx.compose.foundation.shape.CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (!hasColor) Icons.Default.Check else Icons.Default.Close,
                                contentDescription = null,
                                tint = if (!hasColor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    WORKSPACE_SWATCHES.forEach { swatch ->
                        val token = if (ansi) swatch.ansi else swatch.named
                        val active = cur == swatch.ansi || cur == swatch.named
                        val name = stringResource(swatch.labelRes)
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .clickable(role = Role.RadioButton) { onPick(token) }
                                .semantics {
                                    contentDescription = name
                                    selected = active
                                }
                                .testTag("workspace_color:$token"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(androidx.compose.ui.graphics.Color(swatch.rgb))
                                    .border(
                                        width = if (active) 2.dp else 0.dp,
                                        color = if (active) MaterialTheme.colorScheme.onSurface else androidx.compose.ui.graphics.Color.Transparent,
                                        shape = androidx.compose.foundation.shape.CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (active) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        tint = androidx.compose.ui.graphics.Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/**
 * Each workspace's `#n` among those sharing its label, in Herdr's order;
 * absent for a label only one workspace has.
 */
internal fun workspaceSuffixes(workspaces: List<Workspace>): Map<String, Int> {
    val byLabel = workspaces.groupBy { it.label }
    return buildMap {
        for (same in byLabel.values) {
            if (same.size < 2) continue
            same.forEachIndexed { index, workspace -> put(workspace.id, index + 1) }
        }
    }
}

/** A workspace's name for a header or a row line: its label, with `#n` when another workspace shares it. */
@Composable
internal fun workspaceName(workspace: Workspace, suffix: Int?): String =
    suffix?.let { stringResource(R.string.overview_ws_suffix, workspace.label, it) } ?: workspace.label
