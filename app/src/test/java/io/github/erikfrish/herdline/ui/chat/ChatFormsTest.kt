package io.github.erikfrish.herdline.ui.chat

import androidx.compose.runtime.saveable.SaverScope
import io.github.erikfrish.herdline.core.ChatForm
import io.github.erikfrish.herdline.core.FormField
import io.github.erikfrish.herdline.core.FormCondition
import io.github.erikfrish.herdline.core.FormOption
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFormsTest {
    private fun option(value: String, checked: Boolean = false, disabled: Boolean = false) = FormOption(value, emptyList(), checked, disabled)

    private val radio = FormField.Choice("pick", emptyList(), required = false, multi = false, select = false, other = true,
        options = listOf(option("a"), option("b", checked = true)))
    private val checks = FormField.Choice("tags", emptyList(), required = false, multi = true, select = false, other = true,
        options = listOf(option("x", checked = true), option("y"), option("z", checked = true, disabled = true)))
    private fun text(name: String, type: String, value: String = "") =
        FormField.Text(name, emptyList(), required = false, type = type, multiline = false, value = value, placeholder = "",
            min = null, max = null, pattern = null, minLength = null, maxLength = null, rows = 1)
    private val count = text("count", "number", "3")
    private val secret = text("token", "password")
    private val form = ChatForm(emptyList(), listOf(radio, checks, count, secret), listOf("mode" to "plan"))

    @Test
    fun `defaults submit OMP's shape with hidden values and typed numbers`() {
        val data = formData(form, initialAnswers(form))
        assertEquals("plan", data.getString("mode"))
        assertEquals("b", data.getString("pick"))
        // The checked but disabled option is never sent.
        assertEquals(listOf("x"), data.getJSONArray("tags").strings())
        assertEquals(3.0, data.get("count") as Double, 0.0)
        assertEquals("", data.getString("token"))
    }

    @Test
    fun `an empty array field keeps its empty array and an unanswered radio is left out`() {
        val answers = initialAnswers(form).with(radio, ChoiceDraft(emptyList())).with(checks, ChoiceDraft(emptyList()))
        val data = formData(form, answers)
        assertFalse(data.has("pick"))
        assertEquals(0, data.getJSONArray("tags").length())
    }

    @Test
    fun `Other replaces the radio choice and joins the checked values`() {
        val answers = initialAnswers(form)
            .with(radio, ChoiceDraft(emptyList(), otherOn = true, otherText = " mine "))
            .with(checks, ChoiceDraft(listOf("x", "y"), otherOn = true, otherText = "w"))
        val data = formData(form, answers)
        assertEquals("mine", data.getString("pick"))
        assertEquals(listOf("x", "y", "w"), data.getJSONArray("tags").strings())
    }

    @Test
    fun `saved state never holds a password and restores it blank`() {
        val saver = answersSaver(secretFields(form))
        val answers = initialAnswers(form).with(secret, "hunter2").with(count, "7")
        val saved = with(saver) { SaverScope { true }.save(answers) }!!
        assertFalse(saved.contains("hunter2"))
        assertFalse(saved.contains("token"))
        val restored = saver.restore(saved)!!
        assertEquals("", restored.text(secret))
        assertEquals("7", restored.text(count))
        assertTrue(restored.choice(checks).selected == listOf("x"))
    }

    @Test
    fun `a field hidden by its condition is neither checked nor sent`() {
        val needed = FormField.Text("why", emptyList(), required = true, type = "text", multiline = false, value = "", placeholder = "",
            min = null, max = null, pattern = null, minLength = null, maxLength = null, rows = 1,
            conditions = listOf(FormCondition("pick", true, "a")))
        val gated = ChatForm(emptyList(), listOf(radio, needed), emptyList())
        val onB = initialAnswers(gated)
        assertFalse(formData(gated, onB).has("why"))
        assertTrue(formErrors(gated, onB).isEmpty())
        val onA = onB.with(radio, ChoiceDraft(listOf("a")))
        assertEquals(setOf("why"), formErrors(gated, onA).keys)
        assertEquals("", formData(gated, onA).getString("why"))
    }

    @Test
    fun `an intro sits above the first question and is never a step of its own`() {
        // QA 0.6.190 f3: "Pick a store" was step 1 with only Next; the options came on step 2.
        val choice = """{"kind":"choice","name":"store","label":[],"required":true,"multi":false,"select":false,"other":false,"options":[{"value":"redis","label":[{"text":"Redis"}],"checked":false,"disabled":false}]}"""
        val intro = """{"title":[],"blocks":[{"kind":"text","heading":false,"spans":[{"text":"Pick a store"}]}]}"""
        val question = """{"title":[{"text":"Session store"}],"blocks":[{"kind":"field","field":$choice}]}"""
        val outro = """{"title":[],"blocks":[{"kind":"text","heading":false,"spans":[{"text":"Thanks"}]}]}"""
        val form = ChatForm.parse(org.json.JSONObject("""{"sections":[$intro,$question,$outro],"fields":[$choice],"hidden":[]}"""))
        val steps = stepSections(form.sections)
        assertEquals(1, steps.size)
        assertEquals("Session store", io.github.erikfrish.herdline.core.formText(steps.single().title))
        assertEquals(
            listOf("Pick a store", "store", "Thanks"),
            steps.single().blocks.map {
                when (it) {
                    is io.github.erikfrish.herdline.core.FormBlock.Text -> io.github.erikfrish.herdline.core.formText(it.spans)
                    is io.github.erikfrish.herdline.core.FormBlock.Field -> it.field.name
                    else -> "?"
                }
            },
        )
    }

    @Test
    fun `the answered card says the chosen labels and typed text, never a password`() {
        val answers = initialAnswers(form)
            .with(checks, ChoiceDraft(listOf("x", "y"), otherOn = true, otherText = " w "))
            .with(secret, "hunter2")
        val summary = answerSummary(form, answers)
        assertEquals("b; x, y, w; 3; ••••", summary)
        assertFalse(summary.contains("hunter2"))
        // An Other left empty, an unanswered radio and blank text say nothing.
        val bare = initialAnswers(form).with(radio, ChoiceDraft(emptyList(), otherOn = true, otherText = " "))
            .with(checks, ChoiceDraft(emptyList())).with(count, " ")
        assertEquals("", answerSummary(form, bare))
    }

    @Test
    fun `an ask quoting a command is split at its colon and a destructive one is flagged`() {
        assertEquals(CommandAsk("The agent wants to run", "rm -rf build/"), commandAsk("The agent wants to run: rm -rf build/"))
        assertEquals(null, commandAsk("Pick a store: redis or postgres"))
        assertEquals(null, commandAsk(null))
        for (command in listOf("rm -rf build/", "rm -f a.txt", "git push --force origin main", "git push -f", "git reset --hard HEAD~1",
            "git clean -fdx", "psql -c 'DROP TABLE users'", "mkfs.ext4 /dev/sdb1", "dd if=/dev/zero of=/dev/sda", "sudo apt install x", "echo > /dev/sda")) {
            assertTrue(command, destructiveCommand(command))
        }
        for (command in listOf("rm a.txt", "git push origin main", "git reset HEAD", "ls -la", "cargo test", "grep -rf patterns .", "echo hi > out.txt")) {
            assertFalse(command, destructiveCommand(command))
        }
    }

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}
