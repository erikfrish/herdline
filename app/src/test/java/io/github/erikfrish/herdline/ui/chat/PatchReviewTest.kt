package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.TranscriptBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PatchReviewTest {
    private fun tool(id: String, name: String, args: String, text: String, failed: Boolean = false) = ChatItem.Tool(
        id, TranscriptBlock.ToolCall(id, name, args, null, false),
        TranscriptBlock.ToolResult(id, name, text, failed, emptyList(), false),
    )

    @Test fun groupsRepeatedPathsAndUsesOldNameForDeletion() {
        val patch = "--- a/f.kt\n+++ b/f.kt\n@@ -1 +1,2 @@\n-a\n+b\n+c\n--- a/g.py\n+++ /dev/null\n@@ -1 +0,0 @@\n-d"
        val review = patchReview(ChatLine.ToolGroup(listOf(
            tool("1", "shell", "", patch),
            tool("2", "edit", """{"path":"f.kt"}""", "@@ -2 +2 @@\n-c\n+C"),
            tool("3", "patch", patch, "refused", failed = true),
            tool("4", "read", "", "-noise\n+noise"),
        ), Gap.Tool, false))
        assertEquals(3, review.added)
        assertEquals(3, review.removed)
        assertEquals(listOf("f.kt", "g.py"), review.files.map { it.path })
        assertFalse(review.files.first().diff.contains("g.py"))
        assertTrue(review.files.first().diff.endsWith("-c\n+C\n"))
        assertEquals(1, review.files.last().removed)
    }

    @Test fun insertionAnchorIsNotCountedAsADeletion() {
        val args = "@@:open a.kt\n@@:find\nfirst\n@@:after\nsecond\n@@:open b.kt\n@@:find\nbefore\n@@:rep\nafter"
        val review = patchReview(ChatLine.ToolGroup(listOf(tool("1", "edit", args, "ok")), Gap.Tool, false))
        assertEquals(listOf("a.kt", "b.kt"), review.files.map { it.path })
        assertEquals(2, review.added)
        assertEquals(1, review.removed)
    }

    @Test fun prefersResultOverCallAndCapturesWritesWithoutPhantomTrailingLine() {
        val review = patchReview(ChatLine.ToolGroup(listOf(
            tool("1", "patch", "@@ -1 +1 @@\n-request\n+replacement", "@@ -0,0 +1 @@\n+actual"),
            tool("2", "write", """{"path":"new.txt","content":"one\ntwo\n"}""", "written"),
        ), Gap.Tool, false))
        assertEquals(3, review.added)
        assertEquals(0, review.removed)
        assertTrue(review.files.first().diff.contains("+actual"))
        assertEquals("new.txt", review.files.last().path)
    }
}
