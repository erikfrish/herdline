package io.github.erikfrish.herdline.ui.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import io.github.erikfrish.herdline.core.ImageSource
import io.github.erikfrish.herdline.core.MediaAnswer
import io.github.erikfrish.herdline.core.TranscriptBlock
import io.github.erikfrish.herdline.core.TranscriptIdentity
import io.github.erikfrish.herdline.core.TranscriptImage
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Real swipes page across the chat's images, pinch and pan keep their own, and the attachments menu lists and opens. */
class ChatGalleryTest {
    @get:Rule val compose = createComposeRule()

    private val identity = TranscriptIdentity("p", "t", 1, "/s.jsonl")
    private fun image(n: Int) = TranscriptImage("e$n", n * 100L, n * 100L + 99, 0, ImageSource.Inline(10))
    private val colors: ChatColors @androidx.compose.runtime.Composable get() = chatColors(Color.Cyan)

    private fun png(color: Int): String {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun images() = ChatImages(ChatMedia(), identity) { Result.success(MediaAnswer.Image("image/png", png(android.graphics.Color.RED))) }

    private fun user(vararg n: Int) = ChatItem.User("u${n.first()}", "", images = n.map(::image))

    @Test fun swipesAcrossMessagesFromTheTappedImageAndBack() {
        val items = listOf(user(1, 2), ChatItem.Assistant("a", "hi", false), user(3))
        val gallery = ChatGallery().apply { open(image(2)) }
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatGalleryViewer(gallery, items, images(), colors, hasOlder = false, loadingOlder = false, start = 0L, loadOlder = {})
            }
        }
        compose.onNodeWithTag("chat:gallery:count").assertTextEquals("2 of 3")
        compose.onNodeWithTag("chat:gallery:pager").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("chat:gallery:count").assertTextEquals("3 of 3")
        compose.onNodeWithTag("chat:gallery:pager").performTouchInput { swipeRight() }
        compose.onNodeWithTag("chat:gallery:pager").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("chat:gallery:count").assertTextEquals("1 of 3")
    }

    @Test fun pinchedImagePansBeforeThePagerTakesTheSwipe() {
        val items = listOf(user(1), user(2), user(3))
        val gallery = ChatGallery().apply { open(image(2)) }
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatGalleryViewer(gallery, items, images(), colors, hasOlder = false, loadingOlder = false, start = 0L, loadOlder = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("chat:gallery:pager").performTouchInput {
            down(0, centerLeft + Offset(width * .4f, 0f))
            down(1, centerRight - Offset(width * .4f, 0f))
            for (i in 1..6) {
                val span = Offset(width * (.1f + .04f * i), 0f)
                updatePointerTo(0, center - span)
                updatePointerTo(1, center + span)
                move()
            }
            up(0)
            up(1)
        }
        compose.onNodeWithTag("chat:gallery:pager").performTouchInput { swipeLeft(startX = centerX + width * .1f, endX = centerX - width * .1f) }
        compose.waitForIdle()
        compose.onNodeWithTag("chat:gallery:count").assertTextEquals("2 of 3")
    }

    @Test fun reachingTheOldestImageReadsEarlierPagesAndKeepsThePlace() {
        var items by mutableStateOf(listOf<ChatItem>(user(3), user(4)))
        var older by mutableStateOf(true)
        var loads = 0
        val gallery = ChatGallery().apply { open(image(3)) }
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatGalleryViewer(gallery, items, images(), colors, hasOlder = older, loadingOlder = false, start = if (older) 500L else 0L, loadOlder = {
                    loads++
                    items = listOf<ChatItem>(user(1), user(2)) + items
                    older = false
                })
            }
        }
        compose.waitForIdle()
        assertEquals(1, loads)
        compose.onNodeWithTag("chat:gallery:count").assertTextEquals("3 of 4")
        compose.onNodeWithTag("chat:gallery:pager").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("chat:gallery:count").assertTextEquals("2 of 4")
    }

    @Test fun uploadedFilesRemainListedEvenIfNoToolReadThem() {
        val file = "/tmp/my notes.txt"
        val references = ChatItem.User("u", "check @\"$file\" @\"$file\"")
        assertEquals(listOf(file), chatAttachments(listOf(references)).files.map { it.path })
    }

    @Test fun attachmentsMenuGroupsAndOpensItems() {
        val call = TranscriptBlock.ToolCall("c", "read", "{\"path\":\"/src/Main.kt\"}", null, false)
        val result = TranscriptBlock.ToolResult("c", "read", "fun main() {}", false, emptyList(), false)
        val items = listOf(
            user(1),
            ChatItem.Assistant("a", "see https://example.com/x.", false),
            ChatItem.Tool("t", call, result),
        )
        val opened = mutableListOf<String>()
        var image: TranscriptImage? = null
        compose.setContent {
            HerdlineTheme(dark = true) {
                CompositionLocalProvider(LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }) {
                    ChatAttachmentsSheet(chatAttachments(items), images(), colors, hasOlder = false, loadingOlder = false, onLoadOlder = {}, onOpenImage = { image = it }, onDismiss = {})
                }
            }
        }
        compose.onAllNodesWithTag("chat:attachments:image").assertCountEquals(1)
        compose.onAllNodesWithTag("chat:attachments:image")[0].performClick()
        assertEquals(image(1), image)
        compose.onNodeWithTag("chat:attachments:links").performClick()
        compose.onNodeWithTag("chat:attachments:link").performClick()
        assertEquals(listOf("https://example.com/x"), opened)
        compose.onNodeWithTag("chat:attachments:files").performClick()
        compose.onNodeWithTag("chat:attachments:file").performClick()
        compose.onNodeWithTag("chat:viewer").assertExists()
    }
}
