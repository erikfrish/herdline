/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.nodes

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.withContext
import io.github.erikfrish.herdline.ui.keys.ImportKeyDialog
import io.github.erikfrish.herdline.ui.components.TextDialog
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.ui.components.importText
import androidx.compose.runtime.remember
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.AuthMethod
import io.github.erikfrish.herdline.data.Backend
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.Keychain
import io.github.erikfrish.herdline.ui.components.ColorPicker
import io.github.erikfrish.herdline.ui.components.Group
import io.github.erikfrish.herdline.ui.components.NodeAvatar
import io.github.erikfrish.herdline.ui.components.SectionHeader
import io.github.erikfrish.herdline.ui.glass.GlassAlertDialog
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassField
import io.github.erikfrish.herdline.ui.glass.GlassScreen
import io.github.erikfrish.herdline.ui.glass.GlassSegmented
import io.github.erikfrish.herdline.ui.glass.MenuShape
import io.github.erikfrish.herdline.ui.glass.menuColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private enum class EditorKeyDialog { None, Generate, Import }

/** Adds or edits a node: where it is, how to sign in, how to reach it, how it looks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NodeEditor(app: HerdlineApp, initial: Node?, onDone: () -> Unit) {
    val identities by app.keychain.identities.collectAsState()
    val nodes by app.nodes.nodes.collectAsState()
    var name by rememberSaveable { mutableStateOf(initial?.name ?: "") }
    var address by rememberSaveable { mutableStateOf(initial?.address ?: "") }
    var port by rememberSaveable { mutableStateOf((initial?.port ?: 22).toString()) }
    var user by rememberSaveable { mutableStateOf(initial?.user ?: "") }
    var session by rememberSaveable { mutableStateOf(initial?.session ?: "default") }
    // Null only for a saved key this app does not know: kept as saved until the user picks one.
    var backend by rememberSaveable { mutableStateOf(if (initial == null) Backend.Herdr else initial.backend) }
    var auth by rememberSaveable { mutableStateOf(initial?.auth ?: AuthMethod.Key) }
    // A saved key that was deleted since is the device key now, and said so; saving writes that.
    val keyMissing = initial?.identityId?.let { id -> identities.none { it.id == id } } == true
    val startIdentity = initial?.identityId?.takeUnless { keyMissing }
    var identityId by rememberSaveable { mutableStateOf(startIdentity) }
    var keyDialog by rememberSaveable { mutableStateOf(EditorKeyDialog.None) }
    var keyError by remember { mutableStateOf<String?>(null) }
    var jumpId by rememberSaveable { mutableStateOf(initial?.jumpId) }
    var group by rememberSaveable { mutableStateOf(initial?.group ?: "") }
    // The colour a new node starts with, fixed so a node added elsewhere does not make this one dirty.
    val startColor = rememberSaveable { initial?.color ?: nodes.size % 8 }
    var color by rememberSaveable { mutableStateOf(startColor) }
    var keepAlive by rememberSaveable { mutableStateOf((initial?.keepAlive ?: 15).toString()) }
    // Blank keeps whatever is saved; the saved password itself is never shown.
    var password by rememberSaveable { mutableStateOf("") }
    var forgetPassword by rememberSaveable { mutableStateOf(false) }
    val hasSaved = initial?.let { app.keychain.hasPassword(it.id) } == true && !forgetPassword

    val portValue = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val keepAliveValue = keepAlive.toIntOrNull()?.takeIf { it in 0..3600 }
    val addressIssue = addressProblem(address, saved = initial?.address)
    val sessionValid = Node.validSession(backend, session)
    val sessionLabel = stringResource(if (backend == Backend.HerdrCore) R.string.hc_session else R.string.host_session)
    val userValid = Node.validUser(user)
    val valid = addressIssue == null && userValid && portValue != null &&
        sessionValid && keepAliveValue != null
    val candidates = app.nodes.jumpCandidates(initial)
    // Anything Back would lose: what the fields say against what was opened.
    val dirty = name != (initial?.name ?: "") || address != (initial?.address ?: "") ||
        port != (initial?.port ?: 22).toString() || user != (initial?.user ?: "") ||
        session != (initial?.session ?: "default") || backend != (if (initial == null) Backend.Herdr else initial.backend) ||
        auth != (initial?.auth ?: AuthMethod.Key) ||
        identityId != startIdentity || jumpId != initial?.jumpId || group != (initial?.group ?: "") ||
        color != startColor || keepAlive != (initial?.keepAlive ?: 15).toString() ||
        password.isNotEmpty() || forgetPassword
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    // The reasons only follow a Save that was refused, never a form nobody has touched yet.
    var attempted by rememberSaveable { mutableStateOf(false) }
    val leave: () -> Unit = {
        if (dirty) {
            confirmDiscard = true
        } else {
            onDone()
        }
    }
    val addressError = (attempted || address.isNotEmpty()) && addressIssue != null
    val userError = (attempted || user.isNotEmpty()) && !userValid
    val portError = (attempted || port.isNotEmpty()) && portValue == null
    val sessionError = (attempted || session.isNotEmpty()) && !sessionValid
    val keepAliveError = (attempted || keepAlive.isNotEmpty()) && keepAliveValue == null
    val blockedText = if (valid || !attempted) null else {
        val blocked = listOfNotNull(
            stringResource(R.string.host_address).takeIf { addressError },
            stringResource(R.string.host_user).takeIf { userError },
            stringResource(R.string.host_port).takeIf { portError },
            sessionLabel.takeIf { sessionError },
            stringResource(R.string.keepalive).takeIf { keepAliveError },
        )
        stringResource(R.string.editor_save_needs, blocked.joinToString(", "))
    }

    fun save() {
        val saved = (initial ?: Node(name = "", address = "", user = "")).copy(
            name = name.trim(),
            address = address.trim(),
            port = portValue ?: 22,
            user = user.trim(),
            session = session.trim(),
            backendKey = backend?.key ?: initial?.backendKey ?: Backend.Herdr.key,
            auth = auth,
            identityId = identityId.takeIf { auth == AuthMethod.Key },
            jumpId = jumpId,
            group = group.trim(),
            color = color,
            keepAlive = keepAliveValue ?: 15,
        )
        app.nodes.upsert(saved)
        val secret = password.takeIf { auth == AuthMethod.Password && it.isNotEmpty() }
        val forget = auth != AuthMethod.Password || forgetPassword
        app.scope.launch(Dispatchers.IO) {
            when {
                secret != null -> app.keychain.savePassword(saved.id, secret)
                forget -> app.keychain.forgetPassword(saved.id)
            }
        }
        onDone()
    }

    if (confirmDiscard) {
        GlassAlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.editor_discard_title)) },
            text = { Text(stringResource(R.string.editor_discard_text)) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onDone() }) {
                    Text(stringResource(R.string.editor_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.editor_keep_editing)) }
            },
        )
    }
    val context = LocalContext.current
    val keyScope = androidx.compose.runtime.rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var fileText by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        keyScope.launch {
            val loaded = context.contentResolver.importText(uri)
            if (loaded == null) keyError = context.getString(R.string.import_unreadable)
            else {
                keyError = null
                fileText = loaded
                keyDialog = EditorKeyDialog.Import
            }
        }
    }
    when (keyDialog) {
        EditorKeyDialog.None -> {}
        EditorKeyDialog.Generate -> TextDialog(
            title = stringResource(R.string.generate_key),
            initial = stringResource(R.string.new_key_name),
            confirm = stringResource(R.string.generate),
            label = stringResource(R.string.key_name),
            onDone = { keyDialog = EditorKeyDialog.None },
        ) { keyName ->
            keyError = null
            app.scope.launch {
                runCatching { withContext(Dispatchers.IO) { app.keychain.generate(keyName) } }
                    .onSuccess { identityId = it.id }
                    .onFailure { keyError = context.getString(R.string.key_import_failed, it.message.orEmpty()) }
            }
        }
        EditorKeyDialog.Import -> ImportKeyDialog(fileText, error = keyError, onDismiss = { keyDialog = EditorKeyDialog.None; keyError = null; fileText = "" }) { keyName, text, passphrase ->
            app.scope.launch {
                runCatching { withContext(Dispatchers.IO) { app.keychain.import(keyName, text, passphrase) } }
                    .onSuccess { identityId = it.id; keyError = null; keyDialog = EditorKeyDialog.None; fileText = "" }
                    .onFailure { keyError = context.getString(R.string.key_import_failed, it.message.orEmpty()) }
            }
        }
    }
    BackHandler(onBack = leave)
    GlassScreen(
        title = stringResource(if (initial == null) R.string.add_node else R.string.edit_node),
        onBack = leave,
        snackbar = snackbar,
        actions = {
            GlassButton(
                stringResource(R.string.save),
                onClick = { if (valid) save() else attempted = true },
                primary = true,
                icon = Icons.Default.Check,
                // The bottom reason hides under the keyboard; TalkBack hears it on this one too.
                modifier = Modifier
                    .testTag("save")
                    .then(if (blockedText != null) Modifier.semantics { stateDescription = blockedText } else Modifier),
            )
        },
        // After a refused Save, announce the remaining errors above the navigation bar.
        bottomBar = blockedText?.let { reason ->
            @Composable {
                Text(
                    reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("save:blocked")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                // Scaffold's bottom padding is the blocked reason's measured height
                // when Save is off, else the nav bar inset; 16 dp more so the last
                // field ends fully above it at scroll end, not flush under its edge.
                .padding(top = padding.calculateTopPadding(), bottom = maxOf(padding.calculateBottomPadding(), WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()) + 16.dp),
        ) {
            SectionHeader(stringResource(R.string.section_connection))
            Fields {
                GlassField(
                    name, { name = it },
                    label = { Text(stringResource(R.string.node_name)) },
                    placeholder = { Text(stringResource(R.string.node_name_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().testTag("field:name"),
                )
                GlassField(
                    address,
                    { typed ->
                        // Only a paste splits: typing `host:2` on the way to `host:22` must not move the 2.
                        val pasted = splitPastedAddress(typed).takeIf { typed.length > address.length + 1 }
                        if (pasted == null) {
                            address = typed.trim()
                        } else {
                            address = pasted.address
                            pasted.user?.let { user = it }
                            pasted.port?.let { port = it }
                        }
                    },
                    label = { Text(stringResource(R.string.host_address)) },
                    placeholder = { Text(stringResource(R.string.host_address_hint)) },
                    supportingText = when (addressIssue.takeIf { addressError }) {
                        AddressProblem.Missing -> { { Text(stringResource(R.string.form_required)) } }
                        AddressProblem.Invalid -> { { Text(stringResource(R.string.editor_address_invalid)) } }
                        AddressProblem.PortInAddress -> { { Text(stringResource(R.string.editor_address_port)) } }
                        else -> null
                    },
                    singleLine = true,
                    isError = addressError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().testTag("field:address"),
                )
                portInAddress(address)?.let { split ->
                    // One tap fixes it, for a typed port and for a node saved this way before.
                    TextButton(
                        onClick = {
                            address = split.address
                            split.port?.let { port = it }
                        },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("field:address:split"),
                    ) {
                        Text(stringResource(R.string.editor_move_port, split.port.orEmpty()))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassField(
                        user, { user = it.trim() },
                        label = { Text(stringResource(R.string.host_user)) },
                        supportingText = if (userError) {
                            { Text(stringResource(if (user.isEmpty()) R.string.form_required else R.string.editor_user_invalid)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                        isError = userError,
                        modifier = Modifier.weight(2f).testTag("field:user"),
                    )
                    GlassField(
                        // Typed: digits only. A pasted bad port is kept as pasted, so it is named, not lost.
                        port, { port = it.filter(Char::isDigit).take(5) },
                        label = { Text(stringResource(R.string.host_port)) },
                        singleLine = true,
                        isError = portError,
                        supportingText = if (portError) { { Text("1–65535") } } else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).testTag("field:port"),
                    )
                }
                Text(stringResource(R.string.backend_label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth().testTag("field:backend"),
                ) {
                    Backend.entries.forEach { item ->
                        val label = stringResource(
                            when (item) {
                                Backend.Herdr -> R.string.backend_herdr
                                Backend.HerdrCore -> R.string.backend_herdr_core
                                Backend.Tern -> R.string.backend_tern
                                Backend.OpenCode -> R.string.backend_opencode
                                Backend.T3Code -> R.string.backend_t3code
                                Backend.Orca -> R.string.backend_orca
                            },
                        )
                        val isSelected = backend == item
                        FilterChip(
                            selected = isSelected,
                            onClick = { backend = item },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                            leadingIcon = if (isSelected) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                        )
                    }
                }
                Hint(
                    when (backend) {
                        Backend.Herdr -> stringResource(R.string.backend_herdr_help)
                        Backend.HerdrCore -> stringResource(R.string.backend_herdr_core_help)
                        Backend.Tern -> stringResource(R.string.backend_tern_help)
                        Backend.OpenCode -> stringResource(R.string.backend_opencode_help)
                        Backend.T3Code -> stringResource(R.string.backend_t3code_help)
                        Backend.Orca -> stringResource(R.string.backend_orca_help)
                        null -> stringResource(R.string.backend_unknown_help, initial?.backendKey.orEmpty())
                    },
                )
                // Tern, OpenCode, T3 Code and Orca run one server per user: there is no session to name.
                if (backend != Backend.Tern && backend != Backend.OpenCode && backend != Backend.T3Code && backend != Backend.Orca) GlassField(
                    session, { session = it.trim() },
                    label = { Text(sessionLabel) },
                    // The rules show only once the name broke them.
                    supportingText = when {
                        backend == Backend.HerdrCore && sessionValid -> null
                        backend == Backend.HerdrCore -> { { Text(stringResource(R.string.hc_session_help)) } }
                        sessionError && session.isEmpty() -> { { Text(stringResource(R.string.form_required)) } }
                        else -> { { Text(stringResource(R.string.host_session_help)) } }
                    },
                    singleLine = true,
                    isError = sessionError,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            SectionHeader(stringResource(R.string.section_sign_in))
            Fields {
                GlassSegmented(
                    options = AuthMethod.entries.map { stringResource(if (it == AuthMethod.Key) R.string.auth_key else R.string.auth_password) },
                    selected = AuthMethod.entries.indexOf(auth),
                    onSelect = { auth = AuthMethod.entries[it] },
                )
                if (auth == AuthMethod.Key) {
                    val selectedKey = identities.firstOrNull { it.id == (identityId ?: Keychain.DEVICE) }
                    Picker(
                        label = stringResource(R.string.identity),
                        selected = selectedKey?.let { identity ->
                            identity.name + if (identity.certificate != null) " · " + stringResource(R.string.certificate) else ""
                        } ?: stringResource(R.string.device_key_name),
                        options = identities.map { identity ->
                            identity.id to identity.name + "  " + identity.algorithm.removePrefix("ssh-") +
                                if (identity.certificate != null) " · " + stringResource(R.string.certificate) else ""
                        },
                        onSelect = { identityId = it.takeUnless { id -> id == Keychain.DEVICE } },
                    )
                    if (keyMissing && identityId == null) Hint(stringResource(R.string.editor_key_missing))
                    Hint(stringResource(R.string.auth_key_help))
                    if (selectedKey != null) {
                        TextButton(
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("ssh public key", selectedKey.publicKey))
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    keyScope.launch { snackbar.showSnackbar(context.getString(R.string.public_key_copied)) }
                                }
                            },
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) { Text(stringResource(R.string.copy_public_key)) }
                    }
                    var addKey by remember { mutableStateOf(false) }
                    androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 16.dp)) {
                        TextButton(onClick = { addKey = true }, modifier = Modifier.testTag("key:add")) { Text(stringResource(R.string.add_key)) }
                        io.github.erikfrish.herdline.ui.glass.GlassMenu(addKey, { addKey = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.generate_key)) }, onClick = { addKey = false; keyDialog = EditorKeyDialog.Generate })
                            DropdownMenuItem(text = { Text(stringResource(R.string.paste_key)) }, onClick = { addKey = false; keyError = null; keyDialog = EditorKeyDialog.Import })
                            DropdownMenuItem(text = { Text(stringResource(R.string.key_from_file)) }, onClick = { addKey = false; picker.launch(arrayOf("*/*")) })
                        }
                    }
                    keyError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
                } else {
                    var showPassword by remember { mutableStateOf(false) }
                    GlassField(
                        password, { password = it },
                        label = { Text(stringResource(R.string.auth_password)) },
                        placeholder = { if (hasSaved) Text(stringResource(R.string.password_saved_placeholder)) },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                val ink = MaterialTheme.colorScheme.onSurfaceVariant
                                Icon(
                                    painterResource(android.R.drawable.ic_menu_view),
                                    stringResource(if (showPassword) R.string.editor_hide_password else R.string.editor_show_password),
                                    modifier = Modifier.size(24.dp).drawWithContent {
                                        drawContent()
                                        if (showPassword) drawLine(ink, Offset.Zero, Offset(size.width, size.height), 2.dp.toPx())
                                    },
                                    tint = ink,
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Hint(stringResource(if (hasSaved) R.string.password_saved_help else R.string.password_unsaved_help))
                    if (hasSaved && password.isEmpty()) {
                        GlassButton(stringResource(R.string.forget_password), onClick = { forgetPassword = true }, destructive = true)
                    }
                }
            }

            SectionHeader(stringResource(R.string.section_route))
            Fields {
                val none = stringResource(R.string.jump_none)
                Picker(
                    label = stringResource(R.string.jump_host),
                    selected = nodes.firstOrNull { it.id == jumpId }?.title ?: none,
                    options = listOf<Pair<String?, String>>(null to none) + candidates.map { it.id to "${it.title}  (${it.destination})" },
                    onSelect = { jumpId = it },
                )
                Hint(stringResource(R.string.jump_help))
            }

            SectionHeader(stringResource(R.string.section_more))
            Fields {
                GroupField(
                    group,
                    groups = nodes.map { it.group.trim() }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() },
                    onChange = { group = it },
                )
                GlassField(
                    keepAlive, { keepAlive = it.filter(Char::isDigit).take(4) },
                    label = { Text(stringResource(R.string.keepalive)) },
                    supportingText = { Text(if (keepAliveError) "0–3600" else stringResource(R.string.keepalive_help)) },
                    singleLine = true,
                    isError = keepAliveError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            SectionHeader(stringResource(R.string.section_appearance))
            Group {
                Row(
                    Modifier.padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NodeAvatar(name.ifBlank { address.ifBlank { "?" } }, color, size = 64.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.color_label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ColorPicker(color) { color = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun Fields(content: @Composable () -> Unit) {
    Group {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@Composable
private fun Hint(text: String) {
    // Indented like a text field's supporting text, so every hint lines up.
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

/** A group typed in, picked from the [groups] already in use, or left blank for none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupField(value: String, groups: List<String>, onChange: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded && groups.isNotEmpty(), onExpandedChange = { expanded = it }) {
        GlassField(
            value, onChange,
            label = { Text(stringResource(R.string.group)) },
            supportingText = { Text(stringResource(R.string.group_help)) },
            trailingIcon = { if (groups.isNotEmpty()) ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable),
        )
        ExposedDropdownMenu(expanded = expanded && groups.isNotEmpty(), onDismissRequest = { expanded = false }, shape = MenuShape, containerColor = menuColor()) {
            DropdownMenuItem(text = { Text(stringResource(R.string.no_group)) }, onClick = { onChange(""); expanded = false })
            groups.forEach { group ->
                DropdownMenuItem(text = { Text(group) }, onClick = { onChange(group); expanded = false })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Picker(label: String, selected: String, options: List<Pair<T, String>>, onSelect: (T) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        GlassField(
            selected, {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, shape = MenuShape, containerColor = menuColor()) {
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(value); expanded = false })
            }
        }
    }
}
