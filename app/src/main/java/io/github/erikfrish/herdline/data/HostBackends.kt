package io.github.erikfrish.herdline.data

import android.content.SharedPreferences
import org.json.JSONException
import org.json.JSONObject

data class DiscoveredBackend(val backend: Backend, val installed: Boolean, val running: Boolean)

fun parseDiscoveredBackends(json: String): List<DiscoveredBackend> {
    val rows = try {
        JSONObject(json).optJSONArray("backends") ?: return emptyList()
    } catch (_: JSONException) {
        return emptyList()
    }
    return buildList {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val backend = Backend.fromKey(row.optString("backend")) ?: continue
            val installed = row.optBoolean("installed")
            val running = row.optBoolean("running")
            if (installed || running) add(DiscoveredBackend(backend, installed, running))
        }
    }
}

fun hostKey(node: Node): String =
    "${node.address.trim().lowercase()}:${node.port}:${node.user.trim()}:${node.jumpId.orEmpty()}"

private fun dismissalKey(host: String, backend: Backend) = "$host|${backend.key}"

fun missingHostBackends(
    source: Node,
    existing: List<Node>,
    discovered: List<DiscoveredBackend>,
    dismissed: Set<String>,
): List<DiscoveredBackend> {
    val host = hostKey(source)
    val saved = buildSet {
        for (node in existing) if (hostKey(node) == host) add(node.backendKey)
    }
    return discovered.filter {
        it.backend != source.backend && it.backend.key !in saved && dismissalKey(host, it.backend) !in dismissed
    }.sortedWith(compareByDescending<DiscoveredBackend> { it.running }.thenBy { it.backend })
        .distinctBy { it.backend }
}

private const val LABEL = "(?:herdr|herdr[-_ ]?core|tern|opencode|t3 ?code|orca|gui|tui)"
private val backendTag = Regex(
    """\s*(?:\[$LABEL\]|\($LABEL\)|·\s*$LABEL|\s+$LABEL)(?: \d+)?$""",
    RegexOption.IGNORE_CASE,
)
private val bareBackend = Regex("""^$LABEL(?: \d+)?$""", RegexOption.IGNORE_CASE)

private fun stripHostBase(title: String): String {
    var cur = title.trim()
    while (true) {
        val next = cur.replace(backendTag, "").trim()
        if (next == cur) break
        cur = next
    }
    return if (bareBackend.matches(cur)) "" else cur
}

fun cloneNodeForBackend(source: Node, backend: Backend, existing: List<Node>): Node {
    val host = hostKey(source)
    val base = stripHostBase(source.title)
        .ifBlank {
            existing.asSequence()
                .filter { hostKey(it) == host }
                .map { stripHostBase(it.title) }
                .firstOrNull { it.isNotBlank() }
                .orEmpty()
        }
        .ifBlank { source.address.trim() }
    val label = when (backend) {
        Backend.HerdrCore -> "herdr-core"
        Backend.T3Code -> "T3 Code"
        else -> backend.name
    }
    val title = "$base · $label"
    var name = title
    var suffix = 2
    while (existing.any { it.title.equals(name, ignoreCase = true) }) name = "$title ${suffix++}"
    return Node(
        name = name,
        address = source.address,
        port = source.port,
        user = source.user,
        auth = source.auth,
        identityId = source.identityId,
        jumpId = source.jumpId,
        group = source.group,
        keepAlive = source.keepAlive,
        color = (source.color + backend.ordinal + 1) % 8,
        backendKey = backend.key,
    )
}

private const val DISMISSED = "host_discovery_dismissed"

class HostDiscoveryPrefs(private val prefs: SharedPreferences) {
    fun dismissed(): Set<String> = prefs.getStringSet(DISMISSED, null).orEmpty()

    fun dismiss(hostKey: String, backends: Collection<Backend>) {
        if (backends.isEmpty()) return
        val updated = backends.mapTo(dismissed().toMutableSet()) { dismissalKey(hostKey, it) }
        prefs.edit().putStringSet(DISMISSED, updated).apply()
    }
}
