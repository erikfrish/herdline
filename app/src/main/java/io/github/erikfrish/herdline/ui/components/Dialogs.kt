/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.data.IconVariants
import io.github.erikfrish.herdline.ui.glass.GlassAlertDialog
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassField

/** Red confirm only when [destructive]: work or data is lost. Restart, unlock, consent stay neutral (P7, P8). */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
) {
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirm, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
fun TextDialog(
    title: String,
    initial: String,
    confirm: String,
    onDone: () -> Unit,
    label: String? = null,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    GlassAlertDialog(
        onDismissRequest = onDone,
        title = { Text(title) },
        text = {
            GlassField(
                value, { value = it },
                label = label?.let { { Text(it) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(enabled = value.isNotBlank(), onClick = { onConfirm(value.trim()); onDone() }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(android.R.string.cancel)) } },
    )
}

private const val WEBSITE = "https://github.com/erikfrish/herdline"

/** Links to the project's repository, with the installed version underneath. */
@Composable
fun HelpSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val settings by (context.applicationContext as HerdlineApp).settings.settings.collectAsState()
    val logo = remember(context, settings.iconVariant) { IconVariants.icon(context, settings.iconVariant).asImageBitmap() }
    val uri = LocalUriHandler.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    // No browser installed is the only way this fails; there is nothing better to offer then.
    fun open(link: String) {
        runCatching { uri.openUri(link) }
        onDismiss()
    }
    InfoSheet(stringResource(R.string.help), onDismiss) {
        // The selected icon variant is the app's logo here (brand rules);
        // semantic glyphs elsewhere keep their meaning.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(logo, null, Modifier.size(40.dp).align(Alignment.CenterHorizontally))
            GlassButton(stringResource(R.string.visit_website), onClick = { open(WEBSITE) }, primary = true, modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.about_text, version),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
}

/**
 * Asks for the password of every node on a route that signs in with one and
 * has none saved, jump hosts included. [onConnect] receives the passwords and
 * whether to save them. [reason], when given, says why it opened on its own
 * (a rejected device key), above the fields; then saving starts off, since
 * the user never asked to sign in with a password and must choose to keep one.
 */
@Composable
fun PasswordsDialog(hops: List<Node>, onConnect: (Map<String, String>, Boolean) -> Unit, onDismiss: () -> Unit, reason: String? = null) {
    val secrets = remember { mutableStateMapOf<String, String>() }
    var remember by remember { mutableStateOf(reason == null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.passwords_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                hops.forEachIndexed { index, node ->
                    GlassField(
                        secrets[node.id].orEmpty(), { secrets[node.id] = it },
                        label = { Text(node.destination) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(focus) else Modifier),
                    )
                }
                // One 48 dp target and one TalkBack node: the label toggles too.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(remember, role = Role.Checkbox) { remember = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(remember, null)
                    Text(stringResource(R.string.remember_password))
                }
                Text(
                    stringResource(if (remember) R.string.password_saved_encrypted else R.string.password_not_stored),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = hops.all { !secrets[it.id].isNullOrEmpty() },
                onClick = { onConnect(secrets.toMap(), remember) },
            ) { Text(stringResource(R.string.connect)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
