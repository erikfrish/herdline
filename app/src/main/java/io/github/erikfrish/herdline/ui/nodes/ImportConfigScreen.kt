/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.ui.nodes

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.erikfrish.herdline.ui.components.importText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Native
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.components.Group
import io.github.erikfrish.herdline.ui.components.NodeAvatar
import io.github.erikfrish.herdline.ui.components.StatusLabel
import io.github.erikfrish.herdline.ui.components.SectionHeader
import io.github.erikfrish.herdline.ui.glass.GlassButton
import io.github.erikfrish.herdline.ui.glass.GlassField
import io.github.erikfrish.herdline.ui.glass.GlassScreen
import io.github.erikfrish.herdline.ui.glass.GroupShape
import org.json.JSONObject

/** One `Host` alias from an OpenSSH configuration, as `ssh_config.rs` reads it. */
data class ConfigEntry(
    val alias: String,
    val hostName: String?,
    val user: String?,
    val port: Int?,
    val proxyJump: List<String>,
    val identityFile: String?,
    val serverAliveInterval: Int?,
)

/** Turns parsed entries into nodes, with `ProxyJump` hops as jump-host nodes. */
object ConfigImport {
    fun parse(json: String): Pair<List<ConfigEntry>, List<String>> {
        val o = JSONObject(json)
        val entries = o.getJSONArray("entries")
        val skipped = o.getJSONArray("skipped")
        return List(entries.length()) {
            val e = entries.getJSONObject(it)
            val jumps = e.getJSONArray("proxy_jump")
            ConfigEntry(
                alias = e.getString("alias"),
                hostName = e.optString("host_name").takeUnless { _ -> e.isNull("host_name") },
                user = e.optString("user").takeUnless { _ -> e.isNull("user") },
                port = if (e.isNull("port")) null else e.getInt("port"),
                proxyJump = List(jumps.length()) { i -> jumps.getString(i) },
                identityFile = e.optString("identity_file").takeUnless { _ -> e.isNull("identity_file") },
                serverAliveInterval = if (e.isNull("server_alive_interval")) null else e.getInt("server_alive_interval"),
            )
        } to List(skipped.length()) { skipped.getString(it) }
    }

    /**
     * Nodes for [selected], plus a node for every jump hop that is not itself
     * an imported alias or an existing node. [fallbackUser] fills entries
     * without a `User`.
     */
    fun nodes(selected: List<ConfigEntry>, all: List<ConfigEntry>, existing: List<Node>, fallbackUser: String, group: String): List<Node> {
        val made = mutableMapOf<String, Node>()
        fun nodeFor(entry: ConfigEntry): Node = made.getOrPut(entry.alias) {
            Node(
                name = entry.alias,
                address = entry.hostName ?: entry.alias,
                port = entry.port ?: 22,
                user = entry.user ?: fallbackUser,
                group = group,
                color = (entry.alias.hashCode() and 0x7fffffff) % 8,
                keepAlive = entry.serverAliveInterval ?: 15,
            )
        }
        for (entry in selected) {
            var previous: Node? = null
            for (spec in entry.proxyJump) {
                val alias = all.firstOrNull { it.alias == spec }
                val known = existing.firstOrNull { it.name == spec }
                // An alias or a saved node keeps its own route; a bare
                // `user@host:port` hop continues the chain so far.
                previous = when {
                    alias != null -> nodeFor(alias)
                    known != null -> known
                    else -> made.getOrPut("jump:$spec") {
                        val (user, host, port) = splitSpec(spec)
                        Node(
                            name = host, address = host, port = port ?: 22, user = user ?: fallbackUser,
                            group = group, color = 0, jumpId = previous?.id,
                        )
                    }
                }
            }
            made[entry.alias] = nodeFor(entry).copy(jumpId = previous?.id)
        }
        return made.values.filter { new -> existing.none { it.id == new.id } }
    }

    /**
     * The hosts importing [selected] adds beyond the selection itself: jump aliases left unticked and bare
     * `user@host` hops. Names, in the order they are made, so the preview says what the button will do.
     */
    fun dependencies(selected: List<ConfigEntry>, made: List<Node>): List<String> {
        val chosen = selected.map { it.alias }.toSet()
        return made.map { it.name }.filter { it !in chosen }
    }

    /** Saved hosts a `ProxyJump` of [selected] reuses instead of making a new one. */
    fun reused(selected: List<ConfigEntry>, all: List<ConfigEntry>, existing: List<Node>): List<String> =
        selected.flatMap { it.proxyJump }.distinct().filter { spec -> all.none { it.alias == spec } && existing.any { it.name == spec } }

    /** `[user@]host[:port]`, with IPv6 in brackets. */
    fun splitSpec(spec: String): Triple<String?, String, Int?> {
        val at = spec.lastIndexOf('@')
        val user = if (at >= 0) spec.substring(0, at) else null
        val rest = spec.substring(at + 1)
        if (rest.startsWith("[")) {
            val end = rest.indexOf(']')
            if (end > 0) return Triple(user, rest.substring(1, end), rest.substring(end + 1).removePrefix(":").toIntOrNull())
        }
        val colon = rest.lastIndexOf(':')
        return if (colon > 0 && rest.indexOf(':') == colon) {
            Triple(user, rest.substring(0, colon), rest.substring(colon + 1).toIntOrNull())
        } else {
            Triple(user, rest, null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportConfigScreen(app: HerdlineApp, onDone: () -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var fallbackUser by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val parseResult = remember(text) {
        if (text.isBlank()) null else runCatching { ConfigImport.parse(Native.parseSshConfig(text)) }
    }
    val parsed = parseResult?.getOrNull()
    // What the last import added, so it can be taken back in one tap.
    var imported by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val existing by app.nodes.nodes.collectAsState()
    val unchecked = remember(parsed) { mutableStateListOf<String>().apply {
        parsed?.first?.filter { e -> existing.any { it.name == e.alias } }?.forEach { add(it.alias) }
    } }
    val group = stringResource(R.string.import_group)
    val entries = parsed?.first.orEmpty()
    val selected = entries.filter { it.alias !in unchecked }
    val made = remember(selected, entries, existing, fallbackUser, group) {
        ConfigImport.nodes(selected, entries, existing, fallbackUser, group)
    }
    val needsUser = made.any { it.user.isBlank() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = context.contentResolver.importText(uri, 512 * 1024)
            if (loaded == null) error = context.getString(R.string.import_unreadable)
            else { text = loaded; error = null }
        }
    }
    BackHandler(onBack = onDone)

    GlassScreen(
        title = stringResource(R.string.import_ssh_config),
        onBack = onDone,
        modifier = Modifier.imePadding(),
        bottomBar = if (imported != null || entries.isEmpty()) null else {
            @Composable {
                GlassButton(
                    pluralStringResource(R.plurals.import_nodes, selected.size, selected.size),
                    enabled = selected.isNotEmpty() && !needsUser,
                    primary = true,
                    onClick = {
                        val ids = made.mapTo(arrayListOf()) { it.id }
                        app.targets.imported(ids, added = true)
                        app.nodes.upsertAll(made)
                        imported = ids
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("import:apply"),
                )
            }
        },
    ) { padding ->
        imported?.let { added ->
            Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    pluralStringResource(R.plurals.import_done, added.size, added.size),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("import:done"),
                )
                Text(stringResource(R.string.import_done_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                GlassButton(stringResource(R.string.import_done_action), onClick = onDone, primary = true, modifier = Modifier.fillMaxWidth())
                GlassButton(
                    stringResource(R.string.import_undo),
                    onClick = {
                        app.nodes.deleteAll(added.toSet())
                        app.targets.imported(added, added = false)
                        imported = null
                    },
                    destructive = true,
                    modifier = Modifier.fillMaxWidth().testTag("import:undo"),
                )
            }
            return@GlassScreen
        }
        LazyColumn(contentPadding = padding) {
            item {
                Column(
                    Modifier.padding(horizontal = 16.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, GroupShape).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.import_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    GlassField(
                        text, { text = it; error = null },
                        placeholder = { Text("Host devbox\n    HostName 10.0.0.5\n    User me\n    ProxyJump bastion") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 260.dp).testTag("import:source"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassButton(stringResource(R.string.choose_file), onClick = { picker.launch(arrayOf("*/*")) })
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (parseResult?.isFailure == true) {
                        Text(stringResource(R.string.import_parse_failed), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("import:parse_failed"))
                    }
                    if (entries.any { it.user == null || it.proxyJump.isNotEmpty() }) {
                        GlassField(
                            fallbackUser, { fallbackUser = it.trim() },
                            label = { Text(stringResource(R.string.import_default_user)) },
                            isError = needsUser,
                            supportingText = if (needsUser) { { Text(stringResource(R.string.import_needs_user)) } } else null,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            if (entries.isNotEmpty()) {
                item { SectionHeader(pluralStringResource(R.plurals.import_found, entries.size, entries.size)) }
                item {
                    Group {
                        entries.forEach { entry ->
                            val checked = entry.alias !in unchecked
                            Row(
                                Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                                    if (it) unchecked.remove(entry.alias) else unchecked.add(entry.alias)
                                }.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Checkbox(checked, onCheckedChange = null)
                                NodeAvatar(entry.alias, (entry.alias.hashCode() and 0x7fffffff) % 8, size = 36.dp)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(entry.alias, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "${entry.user ?: fallbackUser.ifEmpty { "?" }}@${entry.hostName ?: entry.alias}" +
                                            (entry.port?.takeIf { it != 22 }?.let { ":$it" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (entry.proxyJump.isNotEmpty()) {
                                        StatusLabel(stringResource(R.string.via_jump, entry.proxyJump.joinToString(" → ")), MaterialTheme.colorScheme.tertiary, dot = false)
                                    }
                                    entry.identityFile?.let {
                                        Text(
                                            stringResource(R.string.import_identity_file, it),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                parsed?.second?.takeIf { it.isNotEmpty() }?.let { skipped ->
                    item {
                        Text(
                            stringResource(R.string.import_skipped, skipped.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                item {
                    val extra = remember(selected, made) { ConfigImport.dependencies(selected, made) }
                    val reused = remember(selected, entries, existing) { ConfigImport.reused(selected, entries, existing) }
                    if (extra.isNotEmpty()) {
                        Text(
                            stringResource(R.string.import_adds_jumps, extra.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("import:adds"),
                        )
                    }
                    if (reused.isNotEmpty()) {
                        Text(
                            stringResource(R.string.import_reuses_jumps, reused.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
            } else if (text.isNotBlank() && parseResult?.isSuccess == true) {
                item {
                    Text(stringResource(R.string.import_none), modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
