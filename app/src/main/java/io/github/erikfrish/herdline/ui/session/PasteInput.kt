package io.github.erikfrish.herdline.ui.session

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.DraftAttachment

internal typealias PasteImages = (List<Uri>, InputContentInfo?) -> Unit

/** Never coerce an image URI to a string, read a provider on the UI thread, or paste its path into a shell. */
private fun pasteImages(clip: ClipData?, images: PasteImages?): Boolean {
    if (clip == null || !clip.description.hasMimeType("image/*")) return false
    val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri?.takeIf { uri -> uri.scheme == "content" } }
    if (uris.isEmpty()) return false
    images?.invoke(uris, null)
    return true
}

internal fun pasteClip(clip: ClipData?, value: TextFieldValue, edit: (TextFieldValue) -> Unit, images: PasteImages?): Boolean {
    if (clip == null) return false
    if (pasteImages(clip, images)) return true
    val text = buildString {
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val part = item.text ?: item.uri?.takeIf { it.scheme == "https" || it.scheme == "http" }?.toString() ?: continue
            if (isNotEmpty()) append('\n')
            append(part)
        }
    }
    return pasteInto(value, text, held = false)?.let { edit(it); true } ?: false
}

@Composable
internal fun Modifier.imagePasteMenu(images: PasteImages?): Modifier {
    if (images == null) return this
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val label = stringResource(R.string.paste_image)
    fun paste() = pasteImages(clipboard?.primaryClip, images)
    return onPreviewKeyEvent {
        it.type == KeyEventType.KeyDown && it.isCtrlPressed && it.key == Key.V &&
            clipboard?.primaryClipDescription?.hasMimeType("image/*") == true && paste()
    }.appendTextContextMenuComponents {
        if (clipboard?.primaryClipDescription?.hasMimeType("image/*") == true) {
            item("paste-image", label) { close(); paste() }
        }
    }
}

/** The TextFieldValue editor does not receive IME rich content through the state-based field's contentReceiver. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ImageKeyboard(images: PasteImages?, content: @Composable () -> Unit) {
    val receive by rememberUpdatedState(images)
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod { info ->
                val connection = request.createInputConnection(info)
                info.contentMimeTypes = arrayOf("image/*")
                object : InputConnectionWrapper(connection, false) {
                    override fun commitContent(input: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
                        val paste = receive ?: return false
                        if (!input.description.hasMimeType("image/*") || input.contentUri.scheme != "content") return false
                        paste(listOf(input.contentUri), input)
                        return true
                    }
                }
            }
        }
    }
    InterceptPlatformTextInput(interceptor, content)
}

@Composable
internal fun pasteVisuals(
    files: List<DraftAttachment>, numbers: Map<String, Int>, blocks: List<PasteBlock>, accent: Color,
): VisualTransformation {
    if (files.isEmpty() && blocks.isEmpty()) return VisualTransformation.None
    val labels = mutableListOf<PasteLabel>()
    for (file in files) {
        val at = file.at ?: continue
        val number = numbers[file.id] ?: continue
        labels += PasteLabel(at, at, "[Image #$number]")
    }
    for (block in blocks) {
        if (!block.collapsed || labels.any { it.start > block.start && it.start < block.end }) continue
        val text = if (block.lines > 10) stringResource(R.string.paste_lines, block.id, block.lines)
            else stringResource(R.string.paste_chars, block.id, block.end - block.start)
        labels += PasteLabel(block.start, block.end, text)
    }
    if (labels.isEmpty()) return VisualTransformation.None
    return remember(labels, accent) {
        PasteTransformation(labels.sortedBy { it.start }, SpanStyle(color = accent, background = accent.copy(alpha = 0.13f)))
    }
}
