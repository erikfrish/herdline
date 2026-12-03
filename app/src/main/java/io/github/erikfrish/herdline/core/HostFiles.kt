package io.github.erikfrish.herdline.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

object HostFilesJson {
    /** The `files` of a host listing, or null for a refusal or an unreadable reply. */
    fun parse(text: String?): List<String>? {
        val json = try { JSONObject(text ?: return null) } catch (e: org.json.JSONException) { return null }
        if (!json.optBoolean("ok")) return null
        val list = json.optJSONArray("files") ?: return null
        return (0 until list.length()).mapNotNull { list.optString(it).takeIf(String::isNotEmpty) }
    }
}

/**
 * The files of a folder on the host, for `@` completion: one read per folder, kept for [ttlMs]. [read] makes
 * the host call (`{"cwd"}` in, the reply out, null where nothing can be asked). A failed read is not kept.
 */
class HostFiles(
    private val read: suspend (cwd: String) -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = 30_000,
) {
    private class Kept(val at: Long, val files: List<String>)

    private val kept = HashMap<String, Kept>()
    private val lock = Mutex()

    suspend fun list(cwd: String): List<String> = lock.withLock {
        kept[cwd]?.takeIf { now() - it.at < ttlMs }?.let { return@withLock it.files }
        val files = HostFilesJson.parse(read(cwd)) ?: return@withLock emptyList()
        kept[cwd] = Kept(now(), files)
        files
    }
}
