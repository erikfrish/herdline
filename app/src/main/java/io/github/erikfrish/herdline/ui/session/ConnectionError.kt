package io.github.erikfrish.herdline.ui.session

import android.content.ClipData
import android.content.ClipboardManager
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.ui.glass.GlassButton

/** What kind of trouble a connection state is, so the card can say what to do about it. */
internal enum class ConnectionErrorKind { Network, Auth, HostKey, Setup, Update, MissingSession, Other }

/** The most technical text the card keeps and copies: a host's output is unbounded. */
internal const val DETAILS_LIMIT = 4_000

/** The saved jump chain may have changed since this attempt started. */
internal fun Connection.State.AuthRejected.failedHop(route: List<io.github.erikfrish.herdline.data.Node>) =
    route.getOrNull(hop)?.takeIf { it.hostKeyName == host }

private val NETWORK_MARKERS = listOf(
    "timed out", "timeout", "refused", "unreachable", "no route", "resolve", "dns", "name or service",
    "network", "broken pipe", "connection reset", "host is down", "failed to lookup",
)

/** The kind [state] is, from its type and, for free native text, from what it says; null while nothing is wrong. */
internal fun connectionErrorKind(state: Connection.State): ConnectionErrorKind? = when (state) {
    is Connection.State.Connecting, is Connection.State.Connected, is Connection.State.AuthPrompt, is Connection.State.SettingUp -> null
    is Connection.State.AuthRejected, is Connection.State.SecondFactor -> ConnectionErrorKind.Auth
    is Connection.State.UntrustedHostKey -> ConnectionErrorKind.HostKey
    is Connection.State.Incompatible, Connection.State.HerdrMissing, Connection.State.CoreMissing,
    Connection.State.TernMissing, Connection.State.OpenCodeMissing -> ConnectionErrorKind.Update
    is Connection.State.SetupFailed -> ConnectionErrorKind.Setup
    is Connection.State.Failed -> if (looksLikeNetwork(state.reason)) ConnectionErrorKind.Network else ConnectionErrorKind.Other
    is Connection.State.Disconnected -> when {
        state.byUser -> null
        state.reason == Connection.State.Disconnected.INVALID_SESSION -> ConnectionErrorKind.MissingSession
        looksLikeNetwork(state.reason) -> ConnectionErrorKind.Network
        else -> ConnectionErrorKind.Other
    }
}

private fun looksLikeNetwork(text: String): Boolean = text.lowercase().let { lower -> NETWORK_MARKERS.any { it in lower } }

/** The one-line advice for [state], or null where its own body already says what to do. */
@StringRes
internal fun connectionErrorHint(state: Connection.State): Int? = when (connectionErrorKind(state)) {
    ConnectionErrorKind.Network -> R.string.conn_hint_network
    ConnectionErrorKind.Auth -> if (state is Connection.State.AuthRejected) R.string.conn_hint_auth else null
    ConnectionErrorKind.MissingSession -> R.string.conn_hint_session
    ConnectionErrorKind.Other -> if (state is Connection.State.Failed) R.string.conn_hint_settings else null
    else -> null
}

/**
 * Whether the card offers the host's settings: where a wrong address, port, key or session name is the likely
 * cause. Opening them changes nothing by itself.
 */
internal fun connectionErrorOffersSettings(state: Connection.State): Boolean = when (connectionErrorKind(state)) {
    ConnectionErrorKind.Network, ConnectionErrorKind.Auth, ConnectionErrorKind.MissingSession -> true
    ConnectionErrorKind.Other -> state is Connection.State.Failed
    else -> false
}

/**
 * The raw facts of [state] for the person who has to debug it, untranslated and bounded; null when the state
 * holds nothing beyond its words. Carries what the app already shows or holds (host, fingerprint, native
 * text). Treat remote output as untrusted; copy only on explicit request.
 */
internal fun connectionErrorDetails(state: Connection.State): String? {
    val text = when (state) {
        is Connection.State.Failed -> "failed: ${state.reason}"
        is Connection.State.Disconnected -> state.reason
            .takeIf { !state.byUser && it.isNotBlank() && it != Connection.State.Disconnected.UNNAMED && coreReasonRes(it) == null }
            ?.let { "disconnected: $it" }
        is Connection.State.AuthRejected -> "sign-in rejected\nhost: ${state.host} (hop ${state.hop + 1})"
        is Connection.State.SecondFactor -> "second factor required\nhost: ${state.host} (hop ${state.hop + 1})"
        is Connection.State.UntrustedHostKey ->
            "host key ${if (state.changed) "changed" else "unknown"}\nhost: ${state.host} (hop ${state.hop + 1})\nfingerprint: ${state.fingerprint}"
        is Connection.State.SetupFailed -> {
            val header = "setup failed, exit status: ${state.exitStatus ?: "unknown"}\n"
            header + state.output.takeLast(DETAILS_LIMIT - header.length)
        }
        is Connection.State.Incompatible ->
            "incompatible ${if (state.daemonOutdated) "host" else "app"}\nserver version: ${state.serverVersion ?: "unknown"}\nminimum version: ${state.minVersion}"
        else -> null
    }?.trim()
    return text?.take(DETAILS_LIMIT)?.takeIf { it.isNotEmpty() }
}

/** "Technical details", folded; opened it shows [details] selectable and copies them on request. */
@Composable
internal fun ConnectionDetails(details: String, modifier: Modifier = Modifier) {
    var open by remember(details) { mutableStateOf(false) }
    val context = LocalContext.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { open = !open }
                .padding(vertical = 4.dp)
                .testTag("session:details_toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.conn_details),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (open) {
            SelectionContainer {
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("session:details_text"),
                )
            }
            GlassButton(
                stringResource(R.string.conn_details_copy),
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("connection details", details))
                },
                modifier = Modifier.fillMaxWidth().testTag("session:details_copy"),
            )
        }
    }
}
