package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class DiffEnhanceTest {
    @Test fun hunkResetsCountersAndDistinguishesHeaderLikeCode() {
        val rows = parseDiff("--- a/a.kt\r\n+++ b/a.kt\r\n@@ -3,2 +8,3 @@ fun size()\r\n--- x\r\n+++ y\r\n+extra\r\n same\r\n@@ -20 +26 @@\n-old\n+new\n")
        assertEquals(listOf(
            DiffRow.Meta("--- a/a.kt"), DiffRow.Meta("+++ b/a.kt"),
            DiffRow.Hunk(3, 8, "-3,2 +8,3", "fun size()"),
            DiffRow.Del(3, "-- x"), DiffRow.Add(8, "++ y"), DiffRow.Add(9, "extra"),
            DiffRow.Context(4, 10, "same"), DiffRow.Hunk(20, 26, "-20 +26", ""),
            DiffRow.Del(20, "old"), DiffRow.Add(26, "new"),
        ), rows)
    }

    @Test fun changedTokensExcludeSharedWordsAndPunctuation() {
        val (del, add) = wordChanges("f(old, x);", "f(newName, x)!")
        assertEquals(listOf(2..4, 9..9), del)
        assertEquals(listOf(2..8, 13..13), add)
    }

    @Test fun insertionDoesNotHighlightUnchangedSuffix() {
        val (del, add) = wordChanges("a.b", "a?.b")
        assertEquals(emptyList<IntRange>(), del)
        assertEquals(listOf(1..1), add)
    }
}
