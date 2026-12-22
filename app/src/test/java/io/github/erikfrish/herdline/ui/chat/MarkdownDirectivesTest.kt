package io.github.erikfrish.herdline.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownDirectivesTest {
    private fun prose(text: String) = listOf(MdBlock.Paragraph(text))

    @Test fun stepsKeepStatusAndNestedContent() {
        val body = "- ✓ done\n- ✗ failed\n- ○ waiting\n- [x] tested\n- [ ] queued\n6. deploy\n  :::note\n- nested\n  :::"
        val expected = MdBlock.Steps(listOf(
            MdStep(StepStatus.Done, prose("done")), MdStep(StepStatus.Failed, prose("failed")),
            MdStep(StepStatus.Pending, prose("waiting")), MdStep(StepStatus.Done, prose("tested")),
            MdStep(StepStatus.Pending, prose("queued")), MdStep(StepStatus.Pending, listOf(
                MdBlock.Paragraph("deploy"), MdBlock.Callout("note", "", listOf(MdBlock.Bullet("•", "nested", 0))),
            )),
        ))
        for (kind in listOf("steps", "timeline")) assertEquals(expected, markdownBlocks("::::$kind\n$body\n::::").single())
    }

    @Test fun metricsKeepBeforeValueSeparate() {
        for (kind in listOf("stats", "metrics")) {
            assertEquals(MdBlock.Stats(listOf(MdStat("99%", "coverage"), MdStat("2 s", "build", "4 s"),
                MdStat("8", "hits", "3"), MdStat("0", "errors"))),
                markdownBlocks(":::$kind\n- 99% · coverage\n- 4 s → 2 s · build\n- 3 -> 8 | hits\n- 0 — errors\n:::").single())
        }
    }

    @Test fun treeDedentsToTheRightParent() {
        val tree = markdownBlocks(":::tree\n- src/\n  - ui/\n    - A.kt — view\n  - B.kt # main\n- README  docs\n:::").single()
        assertEquals(MdBlock.Tree(listOf(
            MdNode("src/", null, listOf(MdNode("ui/", null, listOf(MdNode("A.kt", "view", emptyList()))),
                MdNode("B.kt", "main", emptyList()))), MdNode("README", "docs", emptyList()),
        )), tree)
    }

    @Test fun boxDrawingAndMixedTreesKeepEveryLineAndIndent() {
        for (body in listOf("src/\n├── ui/\n│   └── A.kt\n└── Main.kt", "- src/\n  Main.kt\n- README")) {
            assertEquals(MdBlock.Code("", body), markdownBlocks(":::tree\n$body\n:::").single())
        }
    }

    @Test fun childFencesStayInsideTheirContainers() {
        fun panels(parent: String, child: String) = markdownBlocks(
            "::::$parent\n:::$child A\nfirst\n:::\n:::$child[B]\n# second\n:::\n::::\nafter",
        )
        val heading = listOf(MdBlock.Heading(1, "second"))
        val after = MdBlock.Paragraph("after")
        assertEquals(listOf(MdBlock.Tabs(listOf(MdBlock.Tab("A", prose("first")), MdBlock.Tab("B", heading))), after), panels("tabs", "tab"))
        assertEquals(listOf(MdBlock.Columns(listOf(MdBlock.Column("A", prose("first")), MdBlock.Column("B", heading))), after), panels("columns", "column"))
        assertEquals(listOf(MdBlock.Cards(listOf(MdBlock.Card("A", prose("first")), MdBlock.Card("B", heading))), after), panels("cards", "card"))
    }

    @Test fun gridFallbackGroupsBodies() {
        val cards = MdBlock.Cards(listOf(MdBlock.Card("A", prose("first")), MdBlock.Card("B", prose("second"))))
        assertEquals(cards, markdownBlocks(":::grid\n## A\nfirst\n## B\nsecond\n:::").single())
        assertEquals(cards, markdownBlocks(":::cards\n- A\n  first\n- B\n  second\n:::").single())
    }

    @Test fun foldsSupportSummaryAndStreaming() {
        val closed = MdBlock.Details("Why", prose("because"))
        assertEquals(closed, markdownBlocks(":::details Why\nbecause\n:::").single())
        assertEquals(closed, markdownBlocks(":::fold[Why]\nbecause").single())
        assertEquals(closed, markdownBlocks("<details><summary>Why</summary>because</details>").single())
        assertEquals(closed.copy(open = true), markdownBlocks("<details open>\n<summary>Why</summary>\n\nbecause\n</details>").single())
    }

    @Test fun alertsKeepQuotedMarkdownWithoutConsumingFollowingProse() {
        for (kind in listOf("note", "tip", "important", "warning", "caution", "insight")) {
            assertEquals(MdBlock.Callout(kind, "Title", prose("text")), markdownBlocks(":::$kind[Title]\ntext\n:::").single())
            assertEquals(listOf(MdBlock.Callout(kind, "", listOf(MdBlock.Paragraph("text"), MdBlock.Code("sh", "ls"))), MdBlock.Paragraph("after")),
                markdownBlocks("> [!${kind.uppercase()}]\n> text\n>\n> ```sh\n> ls\n> ```\nafter"))
        }
    }

    @Test fun exactCloseTakesPrecedenceOverShorterChildAndLongerCloseCanRecover() {
        val expected = listOf(MdBlock.Tabs(listOf(MdBlock.Tab("one", prose("body")))), MdBlock.Paragraph("after"))
        assertEquals(expected, markdownBlocks("::::tabs\n:::tab one\nbody\n::::\nafter"))
        assertEquals(MdBlock.Callout("tip", "", prose("body")), markdownBlocks(":::tip\nbody\n::::").single())
    }

    @Test fun streamingNeverSettlesInsideNestedFencesOrLiteralExamples() {
        val prefix = "ready\n\n"
        val open = prefix + "::::tabs\n:::tab A\n<details open><summary>Nested</summary>\n\n```\n</details>\n::::\n\n```\n\n"
        val partial = open + "</details>\n\n:::\n\n"
        for (end in prefix.length..partial.length) assertEquals(prefix.length, frozenCut(partial.take(end)))
        val finished = partial + "::::\n\n"
        assertEquals(finished.length, frozenCut(finished + "tail", prefix.length))
        assertEquals(0, frozenCut("<details>\n<summary>x</summary>\n\ntext\n\n"))
        assertEquals(0, frozenCut(":::warning\n\ntext\n\n"))
    }
}
