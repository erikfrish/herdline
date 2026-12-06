package io.github.erikfrish.herdline.ui.chat

import io.github.erikfrish.herdline.core.AskDialog
import io.github.erikfrish.herdline.core.FormBlock
import io.github.erikfrish.herdline.core.FormField
import io.github.erikfrish.herdline.core.OmpAsk
import io.github.erikfrish.herdline.core.OmpReply
import io.github.erikfrish.herdline.core.formFieldError
import io.github.erikfrish.herdline.ui.chat.tsp.nativeRefusal
import io.github.erikfrish.herdline.ui.chat.tsp.oneTap
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OMP's waiting dialogs as the host lists them for a plain OMP (`omp-ask-dialogs.json` is the host's own
 * output for these forms: herdline-dialogs.ts over OMP's parser), read and answered as Chat does.
 */
class InteractiveInputsTest {
    private val dialogs: List<AskDialog> = (OmpAsk.dialogs(
        checkNotNull(javaClass.classLoader?.getResourceAsStream("omp-ask-dialogs.json")).readBytes().decodeToString(),
    ) as OmpReply.Ok).value

    private fun dialog(id: String) = dialogs.single { it.id == id }

    @Test
    fun aFormIsReadAsOmpParsedItWithItsDiagramPictureAndDeadline() {
        val one = dialog("d1")
        val form = checkNotNull(one.native?.form)
        assertEquals(30000L, one.timeout)
        // The nameless text input submits nothing in OMP, so it is no field here either.
        assertEquals(listOf("go"), form.fields.map { it.name })
        assertEquals(listOf("token" to "t1"), form.hidden)
        val blocks = form.sections.single().blocks
        assertEquals(FormBlock.Mermaid("flowchart LR\n  a --> b"), blocks[1])
        assertEquals("Bar", (blocks[2] as FormBlock.Svg).alt)
        assertEquals(listOf("go"), blocks.filterIsInstance<FormBlock.Field>().map { it.field.name })
    }

    @Test
    fun aSnapshotForAnotherDialogIsNotTrusted() {
        assertNull(dialog("d4").native)
    }

    @Test
    fun aOneChoiceFormIsAnsweredByThePickWithItsHiddenValues() {
        val form = checkNotNull(dialog("d1").native?.form)
        val go = checkNotNull(instantChoice(form))
        assertEquals("go", go.name)
        val picked = initialAnswers(form).with(go, ChoiceDraft(listOf("no")))
        val body = JSONObject().put("data", formData(form, picked))
        val sent = OmpAsk.nativeAnswers(body).getJSONObject(0).getJSONObject("answer").getJSONObject("data")
        assertEquals(mapOf("token" to "t1", "go" to "no"), sent.keys().asSequence().associateWith(sent::get))
        // Several fields, or a choice of many, keep their Submit.
        assertNull(instantChoice(checkNotNull(dialog("d2").native?.form)))
    }

    @Test
    fun localChecksAgreeWithOmpsFieldError() {
        val form = checkNotNull(dialog("d2").native?.form)
        val field = { name: String -> form.fields.single { it.name == name } }
        assertEquals("Required", formFieldError(field("when"), ""))
        assertNull(formFieldError(field("when"), "2026-12-24"))
        assertEquals("Must match v[0-9]+", formFieldError(field("tag"), "x1"))
        assertNull(formFieldError(field("tag"), "v12"))
        // OMP takes any `user@host`; a stricter check here would block answers OMP accepts.
        assertNull(formFieldError(field("mail"), "a@b"))
        assertEquals("Enter an email address", formFieldError(field("mail"), "nobody"))
        assertTrue(dialog("d2").native!!.raw.optBoolean("declinable"))
    }

    @Test
    fun anApprovalOffersOmpsAnswersInItsOrder() {
        val prompt = checkNotNull(approvalPrompt(checkNotNull(dialog("d3").native)))
        assertTrue(prompt.answerable)
        assertEquals("Allow tool: bash", prompt.title)
        assertEquals("rm -rf build/", prompt.details)
        assertEquals(
            listOf("once", "session", "folder:false", "folder:true", "deny"),
            prompt.choices.map { (it.answer as? JSONObject)?.let { g -> "${g.getString("grant")}:${g.getBoolean("always")}" } ?: it.answer },
        )
        assertEquals("""{"approval":"session"}""", approvalAnswer(ApprovalChoice.Session).toString())
    }

    @Test
    fun oneQuestionOnePickAnswersAtOnceButNeverAnApprovalOrText() {
        val reply = """{"ok":true,"dialogs":[
            {"id":"s","questions":[{"id":"q","question":"Branch?","options":[{"label":"main"},{"label":"dev"}]}]},
            {"id":"t","questions":[{"id":"q","question":"Key?","options":[],"text":"password","other":true}]},
            {"id":"m","questions":[{"id":"q","question":"Tags?","options":[{"label":"a"},{"label":"b"}],"multi":true}]},
            {"id":"a","questions":[{"id":"q","question":"Allow?","description":"The agent wants to run: rm -rf build","options":[{"label":"Allow"},{"label":"Deny"}]}]},
            {"id":"two","questions":[{"id":"q","question":"A?","options":[{"label":"x"}]},{"id":"r","question":"B?","options":[{"label":"y"}]}]}]}"""
        val read = (OmpAsk.dialogs(reply) as OmpReply.Ok).value.associateBy { it.id }
        assertEquals(mapOf("s" to true, "t" to false, "m" to false, "a" to false, "two" to false), read.mapValues { oneTap(it.value) })
        assertEquals("password", read.getValue("t").questions.single().text)
    }

    @Test
    fun theHostsRefusalsReadAsTheFormCardsResults() {
        assertEquals(FORM_NOT_OPEN, nativeRefusal("gone"))
        assertEquals(FORM_INVALID, nativeRefusal("bad_answer"))
        assertEquals("uncertain", nativeRefusal("uncertain"))
    }

    @Test
    fun aPickedDayOrTimeIsTheTextHtmlSubmits() {
        val date = FormField.Text("d", emptyList(), false, "date", false, "", "", null, null, null, null, null, 1)
        assertEquals("date", pickerType(date))
        assertNull(pickerType(date.copy(type = "text")))
        assertEquals("2026-12-24", isoDate(checkNotNull(dateMillis("2026-12-24"))))
        assertNull(dateMillis("tomorrow"))
        assertEquals(9 to 30, timeOf("2026-12-24T09:30")!!.let { it.hour to it.minute })
        assertEquals("2026-12-24T09:05", dateTimeValue("2026-12-24", 9, 5))
    }

    @Test
    fun anSvgKeepsItsProportionsAndAnSvgPictureIsDecoded() {
        assertEquals(0.5f, svgAspect("""<svg viewBox="0 0 20 10"><rect/></svg>"""))
        assertEquals(2f, svgAspect("""<svg width="10px" height="20"></svg>"""))
        assertNull(svgAspect("<svg><rect/></svg>"))
        val markup = """<svg viewBox="0 0 1 1"></svg>"""
        val base64 = java.util.Base64.getEncoder().encodeToString(markup.toByteArray())
        assertEquals(markup, svgDataMarkup("data:image/svg+xml;base64,$base64"))
        assertEquals(markup, svgDataMarkup("data:image/svg+xml," + java.net.URLEncoder.encode(markup, "UTF-8").replace("+", "%20")))
        assertNull(svgDataMarkup("data:image/png;base64,AA"))
        // The page draws it with nothing fetched.
        assertTrue(svgPage(markup).contains("default-src 'none'"))
    }

    @Test
    fun theDiagramLinkCarriesItsSourceInTheFragmentOnly() {
        val url = mermaidViewUrl("flowchart LR\n  a --> b")
        assertTrue(url.startsWith("https://mermaid.live/view#base64:"))
        val state = JSONObject(String(java.util.Base64.getUrlDecoder().decode(url.substringAfter("#base64:"))))
        assertEquals("flowchart LR\n  a --> b", state.getString("code"))
        assertNotNull(state.optString("mermaid"))
    }

    @Test
    fun onlyAnOptionalSelectThatOpenedEmptyOffersNoAnswer() {
        val option = { value: String, checked: Boolean -> io.github.erikfrish.herdline.core.FormOption(value, emptyList(), checked, false) }
        // OMP's single select: optional, but it opens on a pick and always submits one.
        val omp = FormField.Choice("region", emptyList(), false, multi = false, select = true, other = false, options = listOf(option("eu", false), option("us", true)))
        assertEquals(false, clearableSelect(omp))
        assertEquals(false, clearableSelect(omp.copy(required = true, options = listOf(option("eu", false)))))
        assertEquals(true, clearableSelect(omp.copy(options = listOf(option("eu", false), option("us", false)))))
    }
}
