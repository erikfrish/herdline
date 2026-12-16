package io.github.erikfrish.herdline.ui.components

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Enforce the limit while reading; providers need not supply a length. */
internal suspend fun ContentResolver.importText(uri: Uri, limit: Int = 64 * 1024): String? = withContext(Dispatchers.IO) {
    try {
        openInputStream(uri)?.bufferedReader()?.use { reader ->
            val chars = CharArray(4096)
            val text = StringBuilder()
            while (true) {
                val n = reader.read(chars)
                if (n < 0) break
                if (text.length + n >= limit) return@withContext null
                text.append(chars, 0, n)
            }
            text.toString().takeIf { it.isNotBlank() }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
