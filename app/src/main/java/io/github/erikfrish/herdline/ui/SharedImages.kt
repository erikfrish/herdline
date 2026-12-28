package io.github.erikfrish.herdline.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import io.github.erikfrish.herdline.core.AttachmentKind
import io.github.erikfrish.herdline.core.attachmentKind
import io.github.erikfrish.herdline.core.limit
import io.github.erikfrish.herdline.core.safeAttachmentName
import io.github.erikfrish.herdline.data.DraftStore
import io.github.erikfrish.herdline.data.MAX_ATTACHMENTS
import io.github.erikfrish.herdline.data.ReleaseChannel
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Whether another app is sharing one image or several. */
internal fun isImageShare(action: String?, type: String?): Boolean =
    (action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE) && type?.trim()?.startsWith("image/", ignoreCase = true) == true

/** The images [intent] carries, as the other app names them. */
internal fun sharedImageUris(intent: Intent): List<Uri> =
    if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
    } else {
        listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
    }

/**
 * Whether a shared URI may be read. Only another app's content provider is: a `file:` path or our own provider
 * ([ownAuthority]) would make Herdline read its own private files on another app's word.
 */
internal fun mayReadShared(scheme: String?, authority: String?, ownAuthority: String): Boolean =
    scheme == ContentResolver.SCHEME_CONTENT && !authority.isNullOrEmpty() && authority.substringAfterLast('@') != ownAuthority

/**
 * Copies [uris] into the app's own storage and answers the copies' content URIs, in order; one that can't be read, is
 * over the image limit or is no image by its own bytes, whatever the other app calls it, is left out. The other app's
 * read grant ends with the activity, while a draft keeps its files across restarts. No more are copied than fit one
 * draft beside [pending], the copies already waiting for a pick. Copies older than [KEEP_MS] that no draft names go
 * when the next share arrives.
 */
internal suspend fun keepSharedImages(context: Context, uris: List<Uri>, pending: List<String>): List<String> = withContext(Dispatchers.IO) {
    val authority = context.packageName + ReleaseChannel.AUTHORITY_SUFFIX
    val root = File(context.filesDir, SHARED_DIR)
    val oldest = System.currentTimeMillis() - KEEP_MS
    val drafts = DraftStore.get(context)
    root.listFiles()?.forEach { dir ->
        if (dir.lastModified() < oldest && pending.none { dir.name in it } && !drafts.mentions(dir.name)) dir.deleteRecursively()
    }
    val room = (MAX_ATTACHMENTS - pending.size).coerceAtLeast(0)
    uris.filter { mayReadShared(it.scheme, it.authority, authority) }.take(room).mapNotNull { uri ->
        val dir = File(root, UUID.randomUUID().toString())
        var kept = false
        try {
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (!dir.mkdirs()) return@mapNotNull null
            val copy = File(dir, "copy")
            val input = resolver.openInputStream(uri) ?: return@mapNotNull null
            input.use { from ->
                copy.outputStream().use { to ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val read = from.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > AttachmentKind.IMAGE.limit) return@mapNotNull null
                        to.write(buffer, 0, read)
                    }
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(copy.path, bounds)
            val mime = bounds.outMimeType?.takeIf { it.startsWith("image/") } ?: return@mapNotNull null
            val file = File(dir, safeAttachmentName(name, attachmentKind(mime), mime))
            if (file != copy && !copy.renameTo(file)) return@mapNotNull null
            FileProvider.getUriForFile(context, authority, file).toString().also { kept = true }
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            // The other app's provider does not know its own URI.
            null
        } finally {
            if (!kept) dir.deleteRecursively()
        }
    }
}

/** The directory of one copy, from its content URI: unique to it, so it tells whether a draft has that copy. */
private fun copyId(uri: String): String? = Uri.parse(uri).pathSegments.getOrNull(1)

/**
 * Whether a draft took the one delivery of [images] already. It goes into a draft whole or not at all, so one copy
 * found there answers for all of it, its text too.
 */
internal fun alreadyShared(drafts: DraftStore, images: List<String>): Boolean = drafts.mentions(*images.mapNotNull(::copyId).toTypedArray())

/** Deletes those of [copies] no draft names: the user closed the picker, or the share was refused. */
internal suspend fun dropSharedImages(context: Context, copies: List<String>) = withContext(Dispatchers.IO) {
    val root = File(context.filesDir, SHARED_DIR)
    val ids = copies.mapNotNullTo(HashSet(), ::copyId)
    val drafts = DraftStore.get(context)
    root.listFiles()?.forEach { if (it.name in ids && !drafts.mentions(it.name)) it.deleteRecursively() }
}

private const val SHARED_DIR = "shared"
private const val KEEP_MS = 24L * 60 * 60 * 1000
