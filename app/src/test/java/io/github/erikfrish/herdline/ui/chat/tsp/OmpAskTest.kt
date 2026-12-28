package io.github.erikfrish.herdline.ui.chat.tsp

import io.github.erikfrish.herdline.core.AskDialog
import io.github.erikfrish.herdline.core.AskDraft
import io.github.erikfrish.herdline.core.AskProblem
import io.github.erikfrish.herdline.core.AskRefusal
import io.github.erikfrish.herdline.core.OmpAsk
import io.github.erikfrish.herdline.core.OmpReply
import io.github.erikfrish.herdline.core.OmpControl
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OmpAskTest {
    private val reply = """{"ok":true,"dialogs":[{"id":"d1","at":1700,"questions":[
        {"id":"q1","question":"Colour?","header":"Pick","options":[{"label":"Red","description":"warm"},{"label":"Green"},{"label":"Blue"}],"recommended":"Green","required":true,"other":true},
        {"id":"q2","question":"Which toppings?","options":[{"label":"A"},{"label":"B"},{"label":"C"}],"multi":true,"recommended":[0,2]},
        {"id":"q3","question":"Your name?","options":[],"text":"text","required":true},
        {"question":"no id","options":[]}]},{"questions":[]}]}"""

    private val dialog: AskDialog = ((OmpAsk.dialogs(reply)) as OmpReply.Ok).value.single()

    @Test
    fun dialogsParse() {
        assertEquals("d1", dialog.id)
        assertEquals(1700L, dialog.at)
        assertEquals(listOf("q1", "q2", "q3"), dialog.questions.map { it.id })
        val q1 = dialog.questions[0]
        assertEquals("Pick", q1.header)
        assertEquals(listOf("Red", "Green", "Blue"), q1.options.map { it.label })
        assertEquals("warm", q1.options[0].description)
        assertNull(q1.options[1].description)
        assertEquals(setOf("Green"), q1.recommended)
        assertTrue(q1.required && q1.other && !q1.multi)
        assertEquals(setOf("A", "C"), dialog.questions[1].recommended)
        assertTrue(dialog.questions[1].multi)
        assertTrue(dialog.questions[2].isText)
        assertEquals("text", dialog.questions[2].text)
    }

    @Test
    fun aFormsStartingAnswerIsWhatSubmitSendsUntouched() {
        val form = """{"ok":true,"dialogs":[{"id":"f","questions":[
            {"id":"store","question":"Store","options":[{"label":"SQLite"},{"label":"Redis"}],"other":true,"recommended":0,"initial":{"selected":["SQLite","Gone"]}},
            {"id":"ttl","question":"Days","options":[],"text":"number","other":true,"initial":{"selected":[],"text":"30"}}]}]}"""
        val d = ((OmpAsk.dialogs(form)) as OmpReply.Ok).value.single()
        assertEquals(listOf("SQLite"), d.questions[0].initial.selected)
        assertEquals("30", d.questions[1].initial.text)
        val sent = OmpAsk.answers(d, emptyMap())!!
        assertEquals("SQLite", sent.getJSONObject(0).getJSONArray("selected").getString(0))
        assertEquals("30", sent.getJSONObject(1).getString("other"))
    }

    @Test
    fun refusalsAndEmpty() {
        assertEquals(OmpReply.Refused("unsupported"), OmpAsk.dialogs("""{"ok":false,"reason":"unsupported"}"""))
        assertEquals(emptyList<AskDialog>(), (OmpAsk.dialogs("""{"ok":true,"dialogs":[]}""") as OmpReply.Ok).value)
        assertEquals(OmpReply.Refused("bad_answer"), OmpAsk.dialogs("""{"ok":true}"""))
    }

    @Test
    fun singleChoicePicksOneAndOtherReplacesIt() {
        val q = dialog.questions[0]
        var d = OmpAsk.toggle(q, AskDraft(), "Red")
        d = OmpAsk.toggle(q, d, "Blue")
        assertEquals(listOf("Blue"), d.selected)
        d = OmpAsk.toggleOther(q, d)
        assertTrue(d.otherOn)
        assertEquals(emptyList<String>(), d.selected)
        d = OmpAsk.toggle(q, d, "Green")
        assertFalse(d.otherOn)
        assertEquals(listOf("Green"), d.selected)
    }

    @Test
    fun multiChoiceTogglesAndKeepsOther() {
        val q = dialog.questions[1]
        var d = OmpAsk.toggle(q, AskDraft(), "C")
        d = OmpAsk.toggle(q, d, "A")
        assertEquals(listOf("C", "A"), d.selected)
        d = OmpAsk.toggle(q, d, "C")
        assertEquals(listOf("A"), d.selected)
        d = OmpAsk.toggleOther(q, d)
        assertTrue(d.otherOn && d.selected == listOf("A"))
    }

    @Test
    fun requiredQuestionsBlockSending() {
        val q1 = dialog.questions[0]
        val q3 = dialog.questions[2]
        assertEquals(AskProblem.Required, OmpAsk.problem(q1, AskDraft()))
        assertNull(OmpAsk.problem(dialog.questions[1], AskDraft()))
        assertEquals(AskProblem.Required, OmpAsk.problem(q3, AskDraft(text = "  ")))
        assertEquals(AskProblem.TypeAnswer, OmpAsk.problem(q1, AskDraft(otherOn = true)))
        assertNull(OmpAsk.problem(q1, AskDraft(otherOn = true, other = "teal")))
        assertFalse(OmpAsk.ready(dialog, mapOf("q1" to AskDraft(selected = listOf("Red")))))
        assertNull(OmpAsk.answers(dialog, emptyMap()))
    }

    @Test
    fun answersCarryLabelsInOptionOrderOtherTextAndNote() {
        val drafts = mapOf(
            "q1" to AskDraft(otherOn = true, other = " teal ", note = "  bright "),
            "q2" to AskDraft(selected = listOf("C", "A")),
            "q3" to AskDraft(text = " Ada "),
        )
        assertTrue(OmpAsk.ready(dialog, drafts))
        val a = OmpAsk.answers(dialog, drafts)!!
        assertEquals(3, a.length())
        a.getJSONObject(0).let {
            assertEquals("q1", it.getString("id"))
            assertEquals(0, it.getJSONArray("selected").length())
            assertEquals("teal", it.getString("other"))
            assertEquals("bright", it.getString("note"))
        }
        a.getJSONObject(1).let {
            assertEquals(listOf("A", "C"), (0 until it.getJSONArray("selected").length()).map { i -> it.getJSONArray("selected").getString(i) })
            assertFalse(it.has("other"))
            assertFalse(it.has("note"))
        }
        a.getJSONObject(2).let {
            assertEquals(0, it.getJSONArray("selected").length())
            assertEquals("Ada", it.getString("other"))
        }
    }

    @Test
    fun refusalsReadShort() {
        assertEquals(AskRefusal.Gone, OmpAsk.refusal("gone"))
        assertEquals(AskRefusal.BadAnswer, OmpAsk.refusal("bad_answer"))
        assertEquals(AskRefusal.Uncertain, OmpAsk.refusal("uncertain"))
        assertFalse(OmpAsk.canSubmit(ready = true, sending = false, uncertain = true))
        assertTrue(OmpAsk.canSubmit(ready = true, sending = false, uncertain = false))
        assertFalse(OmpAsk.canSubmit(ready = true, sending = true, uncertain = false))
        assertEquals(AskRefusal.Other, OmpAsk.refusal("x"))
    }

    @Test
    fun stepsAddReviewOnlyForSeveralQuestions() {
        assertEquals(1, OmpAsk.steps(1))
        assertEquals(4, OmpAsk.steps(3))
        assertTrue(OmpAsk.isReview(3, 3))
        assertFalse(OmpAsk.isReview(3, 2))
        assertFalse(OmpAsk.isReview(1, 1))
    }

    @Test
    fun nextIsBlockedByTheCurrentQuestionOnly() {
        val drafts = mapOf<String, AskDraft>()
        assertEquals(AskProblem.Required, OmpAsk.stepProblem(dialog, drafts, 0))
        assertNull(OmpAsk.stepProblem(dialog, drafts, 1))
        assertNull(OmpAsk.stepProblem(dialog, drafts, 3))
    }

    @Test
    fun summaryKeepsOptionOrderAndOwnAnswer() {
        val q1 = dialog.questions[0]
        assertEquals("Red, mine", OmpAsk.summary(q1, AskDraft(selected = listOf("Red"), otherOn = true, other = " mine ")))
        assertEquals("", OmpAsk.summary(q1, AskDraft()))
        assertEquals("Ann", OmpAsk.summary(dialog.questions[2], AskDraft(text = " Ann ")))
        assertEquals("A, C", OmpAsk.summary(dialog.questions[1], AskDraft(selected = listOf("C", "A"))))
    }

    @Test
    fun aFormQuestionsDescriptionIsKeptAndAnAskToolQuestionHasNone() {
        val form = """{"ok":true,"dialogs":[{"id":"f","questions":[
            {"id":"a","question":"Where to?","description":"Setup\nsecond line","options":[],"text":"text"},
            {"id":"b","question":"B?","description":"","options":[{"label":"x"}]}]}]}"""
        val qs = ((OmpAsk.dialogs(form)) as OmpReply.Ok).value.single().questions
        assertEquals("Setup\nsecond line", qs[0].description)
        assertNull(qs[1].description)
        assertNull(dialog.questions[0].description)
    }

    @Test
    fun cancelIsOfferedOnlyWhenTheExtensionListsItsCapAndGoesOutAsItsOwnOp() = runBlocking {
        val sent = mutableListOf<Pair<String, Map<String, Any>>>()
        fun control(caps: String, cancel: String = """{"ok":true}""") = OmpControl(
            send = { op, extra ->
                sent += op to extra
                when (op) {
                    "dialogs" -> """{"ok":true,"dialogs":[]}"""
                    "caps" -> """{"ok":true,"caps":$caps}"""
                    else -> cancel
                }
            },
        )
        val without = control("""["ask_dialogs","ask_answer"]""")
        without.refreshDialogs()
        assertFalse(without.canCancelAsk.value)
        sent.clear()
        val with = control("""["ask_dialogs","ask_answer","ask_cancel"]""", """{"ok":false,"reason":"gone"}""")
        assertFalse(with.canCancelAsk.value)
        with.refreshDialogs()
        with.refreshDialogs()
        assertTrue(with.canCancelAsk.value)
        // Caps are read once.
        assertEquals(1, sent.count { it.first == "caps" })
        assertEquals("gone", with.cancelAsk("d1"))
        assertEquals("cancel" to mapOf<String, Any>("dialog" to "d1"), sent.last())
        with.reset()
        assertFalse(with.canCancelAsk.value)
    }

    @Test
    fun asksRefusedBeforeTheEndpointWasUpAreReadAgainAfterARecheck() = runBlocking {
        var up = false
        val control = OmpControl(send = { op, _ ->
            when {
                !up -> """{"ok":false,"reason":"unsupported"}"""
                op == "dialogs" -> """{"ok":true,"dialogs":[]}"""
                else -> """{"ok":true,"caps":[]}"""
            }
        })
        control.refreshDialogs()
        assertEquals(false, control.asksSupported.value)
        up = true
        control.refreshDialogs()
        assertEquals("a known refusal is not asked in a loop", false, control.asksSupported.value)
        control.recheckAsks()
        control.refreshDialogs()
        assertEquals(true, control.asksSupported.value)
    }

    @Test
    fun aRefusalStillOnItsWayDuringTheRecheckDoesNotStick() = runBlocking {
        val late = kotlinx.coroutines.CompletableDeferred<String>()
        var reads = 0
        val control = OmpControl(send = { op, _ ->
            when {
                op != "dialogs" -> """{"ok":true,"caps":[]}"""
                reads++ == 0 -> late.await()
                else -> """{"ok":true,"dialogs":[]}"""
            }
        })
        val first = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { control.refreshDialogs() }
        val recheck = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { control.recheckAsks() }
        late.complete("""{"ok":false,"reason":"unsupported"}""")
        first.join()
        recheck.join()
        control.refreshDialogs()
        assertEquals(true, control.asksSupported.value)
    }

    private val approval: AskDialog = ((OmpAsk.dialogs("""{"ok":true,"dialogs":[{"id":"a1","questions":[
        {"id":"approve","question":"Approve this command?","description":"The agent wants to run: rm -rf build/","options":[{"label":"Allow once"},{"label":"Deny"}],"other":true,"recommended":0,"initial":{"selected":["Allow once"]}}]}]}""")) as OmpReply.Ok).value.single()

    @Test
    fun anApprovalStartsWithNoChoiceAndSubmitWaitsForOne() {
        // The host checked "Allow once"; the phone does not take that as an answer.
        assertEquals(listOf("Allow once"), approval.questions[0].initial.selected)
        val fresh = withoutApprovalDefaults(approval)
        assertTrue(fresh.questions[0].initial.selected.isEmpty())
        assertFalse(OmpAsk.ready(fresh, emptyMap()))
        assertNull(OmpAsk.answers(fresh, emptyMap()))
        val q = fresh.questions[0]
        assertTrue(OmpAsk.ready(fresh, mapOf(q.id to OmpAsk.toggle(q, AskDraft(), "Allow once"))))
    }

    @Test
    fun denyIsTheOptionThatRefusesAndAQuestionnaireKeepsItsDefaults() {
        assertEquals("Deny", denyOption(approval.questions[0]))
        assertNull(denyOption(dialog.questions[0]))
        assertFalse(isApproval(dialog.questions[0]))
        // Nothing but approvals is rewritten.
        assertEquals(dialog, withoutApprovalDefaults(dialog))
    }
}
