package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.TranscriptImage
import io.github.erikfrish.herdline.ui.components.AppSheet
import io.github.erikfrish.herdline.ui.components.CrookSpinner
import org.json.JSONObject

/**
 * The full-screen image viewer of one chat. A thumbnail opens it ([open]); it pages across every
 * image of the loaded history, and closing it names the image it ended on in [returned], for the
 * thumbnail there to take focus back.
 */
internal class ChatGallery {
    var opened by mutableStateOf<TranscriptImage?>(null)
        private set
    var returned by mutableStateOf<String?>(null)

    fun open(image: TranscriptImage) {
        opened = image
    }

    fun close(endedOn: String?) {
        returned = endedOn
        opened = null
    }
}

internal val LocalChatGallery = staticCompositionLocalOf<ChatGallery?> { null }

/** Every image of [items], oldest first, each once: a user's, a tool's and an agent's alike. */
internal fun galleryImages(items: List<ChatItem>): List<TranscriptImage> {
    val seen = HashSet<String>()
    val out = ArrayList<TranscriptImage>()
    fun add(image: TranscriptImage) {
        if (seen.add(image.key)) out += image
    }
    for (item in items) {
        when (item) {
            is ChatItem.User -> item.images.forEach(::add)
            is ChatItem.Tool -> item.images.forEach(::add)
            is ChatItem.Image -> add(item.image)
            else -> Unit
        }
    }
    return out
}

/**
 * The gallery's window while [gallery] is open: the chat's images side by side, swiped across, each
 * with its own pinch, pan and double tap. Near the oldest loaded image it reads older history
 * ([loadOlder]) by itself, once per start, so the swipe goes on into earlier pages; the
 * position stays on the same image, by its key, as they go in.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatGalleryViewer(
    gallery: ChatGallery,
    items: List<ChatItem>,
    images: ChatImages,
    colors: ChatColors,
    hasOlder: Boolean,
    loadingOlder: Boolean,
    start: Long?,
    loadOlder: () -> Unit,
) {
    val opened = gallery.opened ?: return
    val all = remember(items) { galleryImages(items) }
    var current by remember(opened) { mutableStateOf(opened.key) }
    // What the pager shows holds still when the loaded window moves past the image: an older page
    // goes in above it, and a long chat's oldest entries drop off below the memory bound.
    var list by remember(opened) { mutableStateOf(if (all.any { it.key == opened.key }) all else listOf(opened)) }
    LaunchedEffect(all) {
        if (all.any { it.key == current }) list = all
    }
    val pager = rememberPagerState(initialPage = list.indexOfFirst { it.key == opened.key }.coerceAtLeast(0)) { list.size }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page -> list.getOrNull(page)?.let { current = it.key } }
    }
    LaunchedEffect(list) {
        val at = list.indexOfFirst { it.key == current }
        if (at >= 0 && at != pager.currentPage && !pager.isScrollInProgress) pager.scrollToPage(at)
    }
    val page = pager.currentPage
    val tried = remember(opened) { HashSet<Long?>() }
    LaunchedEffect(page, start, loadingOlder, hasOlder) {
        if (hasOlder && !loadingOlder && page <= 1 && tried.add(start)) loadOlder()
    }
    ViewerWindow(onClose = { gallery.close(current) }) {
        HorizontalPager(
            pager,
            Modifier.fillMaxSize().testTag("chat:gallery:pager"),
            key = { list.getOrNull(it)?.key ?: it },
        ) { at ->
            list.getOrNull(at)?.let { ViewerPage(it, images, colors) }
        }
        Row(
            Modifier.align(Alignment.TopStart).statusBarsPadding().displayCutoutPadding().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(if (hasOlder) R.string.chat_gallery_position_more else R.string.chat_gallery_position, page + 1, list.size),
                style = ChatType.meta.copy(color = Color.White),
                modifier = Modifier.testTag("chat:gallery:count"),
            )
            if (loadingOlder) CrookSpinner(Modifier.size(14.dp), color = Color.White)
        }
        if (hasOlder && !loadingOlder && page == 0) {
            Text(
                stringResource(R.string.chat_load_older),
                style = ChatType.button.copy(color = Color.White),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp)
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { loadOlder() }
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("chat:gallery:older"),
            )
        }
    }
}

/** A file the session touched, with the text the agent saw or wrote of it. */
internal data class AttachedFile(val path: String, val tool: String, val text: String)

/** The images, files and links of the loaded history: images oldest first, the rest newest first. */
internal class ChatAttachments(val images: List<TranscriptImage>, val files: List<AttachedFile>, val links: List<String>)

// attach::with_files quotes uploaded paths, including names containing spaces.
private val FILE_MENTION = Regex("""(?:^|\s)@"([^"\r\n]+)"""" )
private val FILE_KEYS = listOf("file_path", "filePath", "path", "file")
private val FILE_TOOLS = listOf("read", "write", "edit", "patch", "view", "notebook")

private fun fileOf(call: io.github.erikfrish.herdline.core.TranscriptBlock.ToolCall): String? {
    val json = runCatching { JSONObject(call.args.trim()) }.getOrNull() ?: return null
    val path = FILE_KEYS.firstNotNullOfOrNull { key -> (json.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() } } ?: return null
    if (path.contains('\n') || path.contains("://")) return null
    val name = path.substringAfterLast('/')
    val tool = call.name.lowercase()
    return path.takeIf { name.contains('.') || FILE_TOOLS.any { tool.contains(it) } }
}

/** What [items] attach to the chat: every image, each file a tool read or wrote, and each http(s) link. */
internal fun chatAttachments(items: List<ChatItem>): ChatAttachments {
    val files = LinkedHashMap<String, AttachedFile>()
    val links = LinkedHashSet<String>()
    fun scan(text: String?) {
        if (text.isNullOrEmpty()) return
        outputLinks(text).forEach { links += text.substring(it.first, it.last + 1) }
    }
    for (item in items.asReversed()) {
        when (item) {
            is ChatItem.User -> {
                scan(item.text)
                for (match in FILE_MENTION.findAll(item.text)) {
                    val path = match.groupValues[1]
                    files.putIfAbsent(path, AttachedFile(path, "", path))
                }
            }
            is ChatItem.Assistant -> scan(item.text)
            is ChatItem.Note -> scan(item.text)
            is ChatItem.Tool -> {
                scan(item.call?.args)
                scan(item.result?.text)
                item.call?.let { call ->
                    fileOf(call)?.let { path ->
                        val text = item.result?.text?.takeIf { it.isNotBlank() } ?: call.args
                        if (files[path]?.tool.isNullOrEmpty()) files[path] = AttachedFile(path, call.name, text)
                    }
                }
            }
            else -> Unit
        }
    }
    return ChatAttachments(galleryImages(items), files.values.toList(), links.toList())
}

/**
 * The attachments menu: the chat's images, files and links in three lists, from the loaded history
 * only, with Load older for the rest. An image opens in the gallery ([onOpenImage]), a file in the
 * full-screen text viewer, a link as links open in chat.
 */
@Composable
internal fun ChatAttachmentsSheet(
    attachments: ChatAttachments,
    images: ChatImages?,
    colors: ChatColors,
    hasOlder: Boolean,
    loadingOlder: Boolean,
    onLoadOlder: () -> Unit,
    onOpenImage: (TranscriptImage) -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf<AttachedFile?>(null) }
    val uri = LocalUriHandler.current
    AppSheet(title = stringResource(R.string.chat_attachments), onDismiss = onDismiss, closeTag = "chat:attachments:close") {
        Column(Modifier.testTag("chat:attachments")) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    Triple(R.string.chat_attachments_images, attachments.images.size, "images"),
                    Triple(R.string.chat_attachments_files, attachments.files.size, "files"),
                    Triple(R.string.chat_attachments_links, attachments.links.size, "links"),
                ).forEachIndexed { i, (label, n, tag) ->
                    FilterChip(tab == i, { tab = i }, { Text("${stringResource(label)} $n") }, Modifier.testTag("chat:attachments:$tag"))
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(16.dp)) {
                val empty = when (tab) {
                    0 -> attachments.images.isEmpty()
                    1 -> attachments.files.isEmpty()
                    else -> attachments.links.isEmpty()
                }
                if (empty) {
                    Text(stringResource(R.string.chat_attachments_empty), style = ChatType.meta.copy(color = colors.muted))
                } else when (tab) {
                    0 -> LazyVerticalGrid(GridCells.Adaptive(96.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        gridItems(attachments.images.asReversed(), key = { it.key }) { image ->
                            AttachmentThumb(image, images, colors) { onOpenImage(image) }
                        }
                    }
                    1 -> LazyColumn {
                        items(attachments.files, key = { it.path }) { file ->
                            val source = file.tool.ifEmpty { stringResource(R.string.chat_file_path) }
                            val folder = file.path.substringBeforeLast('/', "")
                            AttachmentRow(file.path.substringAfterLast('/'), if (folder.isEmpty()) source else "$source · $folder", "chat:attachments:file") { viewing = file }
                        }
                    }
                    else -> LazyColumn {
                        items(attachments.links, key = { it }) { link ->
                            AttachmentRow(link, "", "chat:attachments:link") { runCatching { uri.openUri(link) } }
                        }
                    }
                }
            }
            if (hasOlder) {
                LoadOlder(loadingOlder, colors, onLoadOlder)
            }
        }
    }
    viewing?.let { file ->
        val ext = file.path.substringAfterLast('.', "").lowercase()
        CodeViewer(file.text, ext.takeIf { syntaxKind(it) != null }.orEmpty(), colors) { viewing = null }
    }
}

@Composable
private fun AttachmentRow(title: String, detail: String, tag: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp).testTag(tag),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AttachmentThumb(image: TranscriptImage, images: ChatImages?, colors: ChatColors, onClick: () -> Unit) {
    val load by produceState<ImageLoad>(ImageLoad.Loading, images, image.key) {
        value = images?.cached(image)?.let(ImageLoad::Shown) ?: images?.load(image, thumb = true) ?: ImageLoad.Failed(null)
    }
    val shape = RoundedCornerShape(10.dp)
    val described = stringResource(R.string.chat_image_open)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(colors.codeBg)
            .border(1.dp, colors.border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = described }
            .testTag("chat:attachments:image"),
        contentAlignment = Alignment.Center,
    ) {
        when (val now = load) {
            ImageLoad.Loading -> CrookSpinner(Modifier.size(16.dp), color = colors.accent)
            is ImageLoad.Shown -> Image(now.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            is ImageLoad.Failed -> Text("!", style = ChatType.meta.copy(color = colors.muted))
        }
    }
}
