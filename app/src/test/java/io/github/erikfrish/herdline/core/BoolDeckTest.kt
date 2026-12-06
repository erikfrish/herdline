package io.github.erikfrish.herdline.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoolDeckTest {
    /** OMP 19.4's `form` snapshot of a `<booldeck yes="Fix" no="Ignore">` with a Mermaid card and a picture card. */
    private val snapshot = """{"sections":[{"title":[],"fieldset":false,"blocks":[{"kind":"text","heading":false,"spans":[{"text":"Which findings should I fix?"}]}]}],
        "fields":[],"hidden":[],"defaults":{},"questions":{},
        "cards":[
          {"name":"n_plus_one","yes":"Fix","no":"Ignore","blocks":[{"kind":"mermaid","source":"flowchart LR\n  orders --> q1"},{"kind":"text","heading":false,"spans":[{"text":"N+1 queries in "},{"text":"/orders","style":"code"}]}]},
          {"name":"stale_badge","yes":"Fix","no":"Later","blocks":[{"kind":"image","src":"shots/badge.png","alt":"Badge after logout"}]},
          {"name":"bare","yes":"","no":"","blocks":[]}
        ]}"""

    private val cards = ChatForm.parse(JSONObject(snapshot)).cards

    @Test
    fun snapshotCardsKeepTheirBlocksSidesAndOmpsQuestion() {
        assertEquals(listOf("n_plus_one", "stale_badge", "bare"), cards.map { it.name })
        assertEquals(FormBlock.Mermaid("flowchart LR\n  orders --> q1"), cards[0].blocks[0])
        assertEquals("N+1 queries in /orders", cards[0].question)
        // No text: the picture's alt asks; nothing at all: the name, with OMP's default sides.
        assertEquals("Badge after logout", cards[1].question)
        assertEquals("Later", cards[1].no)
        assertEquals("bare", cards[2].question)
        assertEquals("Yes" to "No", cards[2].yes to cards[2].no)
        // A form without a deck has no cards.
        assertTrue(ChatForm.parse(JSONObject("""{"sections":[],"fields":[],"hidden":[]}""")).cards.isEmpty())
    }

    @Test
    fun swipesMapToOmpsDataWithSkippedCardsLeftOutAndUndoTakesTheLastBack() {
        var v = BoolDeck.swipe(emptyList(), cards.size, Verdict.Yes)
        v = BoolDeck.swipe(v, cards.size, Verdict.Skip)
        v = BoolDeck.undo(v)
        v = BoolDeck.swipe(v, cards.size, Verdict.No)
        v = BoolDeck.swipe(v, cards.size, Verdict.Skip)
        // Past the last card nothing more is taken.
        assertEquals(v, BoolDeck.swipe(v, cards.size, Verdict.Yes))
        val data = BoolDeck.data(cards, v)
        assertEquals(2, data.length())
        assertEquals(true, data.get("n_plus_one"))
        assertEquals(false, data.get("stale_badge"))
        assertEquals(emptyList<Verdict>(), BoolDeck.undo(emptyList()))
    }

    @Test
    fun savedProgressComesBackWithoutTheLastCardAndOnlyForTheSameCards() {
        assertEquals("01", BoolDeck.restore("01", 3))
        // A deck left whole goes again with its last swipe; a damaged record is nothing.
        assertEquals("01", BoolDeck.restore("012", 3))
        assertEquals("", BoolDeck.restore("0x", 3))
        val other = cards.map { it.copy(no = "Nope") }
        assertTrue(BoolDeck.progressKey("d1", cards) != BoolDeck.progressKey("d1", other))
        assertEquals(BoolDeck.progressKey("d1", cards), BoolDeck.progressKey("d1", cards.toList()))
    }

    @Test
    fun interceptedDeckAnswersNameEachSideAndPickNothingForASkip() {
        val answers = BoolDeck.answers(cards, listOf(Verdict.No, Verdict.Yes, Verdict.Skip))
        assertEquals(
            """[{"id":"n_plus_one","selected":["Ignore"]},{"id":"stale_badge","selected":["Fix"]},{"id":"bare","selected":[]}]""",
            answers.toString(),
        )
    }

    @Test
    fun releaseDecidesBySideAndUpwardsElseSpringsBack() {
        val t = 100f
        assertEquals(Verdict.Yes, BoolDeck.verdictFor(120f, 10f, 0f, 0f, t))
        assertEquals(Verdict.No, BoolDeck.verdictFor(-120f, -40f, 0f, 0f, t))
        assertEquals(Verdict.Skip, BoolDeck.verdictFor(20f, -130f, 0f, 0f, t))
        assertNull(BoolDeck.verdictFor(60f, 0f, 0f, 0f, t))
        assertNull(BoolDeck.verdictFor(0f, 200f, 0f, 0f, t))
        // A short flick counts.
        assertEquals(Verdict.Yes, BoolDeck.verdictFor(40f, 0f, 1500f, 0f, t))
    }

    @Test
    fun summaryCountsEachSideByItsLabelAndLeavesOutEmptyOnes() {
        val count = { n: Int, side: String -> "$n $side" }
        val skipped = { n: Int -> "$n skipped" }
        val tally = BoolDeck.tally(List(9) { Verdict.Yes } + List(2) { Verdict.No } + Verdict.Skip)
        assertEquals(DeckTally(9, 2, 1), tally)
        assertEquals("✓ 9 Делать · 2 Нет · 1 skipped", BoolDeck.summary(tally, "Делать", "Нет", count, skipped))
        assertEquals("✓ 3 Fix", BoolDeck.summary(DeckTally(3, 0, 0), "Fix", "Ignore", count, skipped))
        assertEquals("✓ 0 skipped", BoolDeck.summary(DeckTally(0, 0, 0), "Fix", "Ignore", count, skipped))
    }

    @Test
    fun aFinishedDecksTranscriptAnswersGetTheirVerdictsFromTheResultData() {
        val answers = listOf(
            ChatFormAnswer("n_plus_one", "N+1 queries", "Fix"),
            ChatFormAnswer("stale_badge", "Badge lags", "Later"),
            ChatFormAnswer("bare", "bare", ""),
        )
        val text = "User answers:\n{\n  \"n_plus_one\": true,\n  \"stale_badge\": false\n}\nOption notes:\n- x"
        assertEquals(listOf(Verdict.Yes, Verdict.No, Verdict.Skip), BoolDeck.withVerdicts(answers, text).map { it.verdict })
        // An ordinary form's result is left as it came.
        val form = listOf(ChatFormAnswer("db", "Database?", "SQLite"))
        assertEquals(form, BoolDeck.withVerdicts(form, "User answers:\n{\"db\": \"sqlite\"}"))
        assertEquals(answers, BoolDeck.withVerdicts(answers, "Ask tool was cancelled by the user"))
    }

    @Test
    fun aPlainOmpsCardQuestionsMakeTheDialogADeck() {
        val text = """{"ok":true,"dialogs":[{"id":"d1","at":1,"questions":[
            {"id":"a","question":"A?","options":[{"label":"Fix"},{"label":"Ignore"}],"card":{"yes":"Fix","no":"Ignore","intro":["Which?"],"blocks":[{"kind":"text","heading":false,"spans":[{"text":"A?"}]}]}},
            {"id":"b","question":"B?","options":[{"label":"Fix"},{"label":"Ignore"}],"card":{"yes":"Fix","no":"Ignore","blocks":[{"kind":"image","src":"data:x","alt":"B pic"}]}}
          ]},{"id":"d2","questions":[{"id":"q","question":"Q?","options":[{"label":"x"}]}]}]}"""
        val dialogs = (OmpAsk.dialogs(text) as OmpReply.Ok).value
        val deck = dialogs[0].deck!!
        assertEquals(listOf("a", "b"), deck.map { it.name })
        assertEquals("B pic", deck[1].question)
        assertEquals(listOf("Which?"), dialogs[0].questions[0].cardIntro)
        assertNull(dialogs[1].deck)
    }
}
