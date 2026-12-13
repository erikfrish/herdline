package io.github.erikfrish.herdline.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertAll
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.ChatFormAnswer
import io.github.erikfrish.herdline.core.ChatAnswerOption
import io.github.erikfrish.herdline.core.visibleDialogs
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.File

/** One visible question, one explicit answer; non-submittable snapshots never offer Submit. */
class ChatFormInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anOuterQuestionSubmitsOtherAndHiddenValuesWhileItsChildIsHidden() {
        val choice = """{"kind":"choice","name":"store","label":[],"required":true,"multi":false,"select":false,"other":true,"options":[{"value":"sqlite","label":[{"text":"SQLite"}],"checked":true,"disabled":false},{"value":"redis","label":[{"text":"Redis"}],"checked":false,"disabled":false}]}"""
        val form = """{"sections":[{"title":[{"text":"Store"}],"blocks":[{"kind":"field","field":$choice}]}],"fields":[$choice],"hidden":[["mode","private"]]}"""
        val outer = ChatDialog.parse(JSONObject("""{"dialogId":"outer","kind":"ask","title":"Database","submittable":true,"form":$form}"""))
        val child = ChatDialog.parse(JSONObject("""{"dialogId":"child","parentId":"outer","kind":"formDialog","submittable":true,"title":"Duplicate question","form":$form}"""))
        var current by mutableStateOf(listOf(outer, child))
        var answer: JSONObject? = null
        compose.setContent {
            HerdlineTheme(dark = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    visibleDialogs(current).forEach { dialog ->
                        ChatFormCard(dialog, chatColors(Color(0xFF57C6BC)), false, null, { submitted, _ -> answer = submitted })
                    }
                }
            }
        }
        compose.onNodeWithText("Database").assertIsDisplayed()
        compose.onNodeWithText("Store").assertIsDisplayed()
        compose.onNodeWithText("store").assertDoesNotExist()
        compose.onNodeWithText("Duplicate question").assertDoesNotExist()
        compose.runOnIdle { assertNull(answer) }
        compose.onNodeWithText("Other").performClick()
        compose.onNodeWithTag("chat:form:other").performTextReplacement("mongo")
        compose.onNodeWithTag("chat:form:submit").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("mongo", answer!!.getJSONObject("data").getString("store"))
            assertEquals("private", answer!!.getJSONObject("data").getString("mode"))
            current = listOf(ChatDialog.parse(JSONObject(outer.raw.toString()).put("submittable", false)))
        }
        compose.onNodeWithTag("chat:form:submit").assertDoesNotExist()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val image = requireNotNull(UiDevice.getInstance(instrumentation).takeScreenshot())
        val target = File(instrumentation.targetContext.getExternalFilesDir(null), "e2e/forms-read-only.png")
        target.parentFile!!.mkdirs()
        target.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun anEmptyTextFieldIsNamedByItsQuestionForAccessibility() {
        // QA 0.6.189: the ask form's text fields had no name in the accessibility tree.
        val text = """{"kind":"text","name":"title","label":[{"text":"Release title"}],"required":true,"type":"text","multiline":false,"value":"","placeholder":"","rows":1}"""
        val form = """{"sections":[{"title":[],"blocks":[{"kind":"field","field":$text}]}],"fields":[$text],"hidden":[]}"""
        val ask = ChatDialog.parse(JSONObject("""{"dialogId":"a","kind":"ask","title":"Name it","submittable":true,"form":$form}"""))
        compose.setContent {
            HerdlineTheme(dark = true) { ChatFormCard(ask, chatColors(Color(0xFF57C6BC)), false, null, { _, _ -> }) }
        }
        compose.onNodeWithTag("chat:form:input:title").assertContentDescriptionEquals("Release title")
    }

    @Test fun recordedChoicesShowTheirSelectionOnceAndKeepOtherText() {
        val answers = listOf(
            ChatFormAnswer("checks", "Checks", "Lint", listOf(ChatAnswerOption("Lint", true), ChatAnswerOption("Tests", false))),
            ChatFormAnswer("tone", "Tone", "Blue", listOf(ChatAnswerOption("Red", false), ChatAnswerOption("Blue", true))),
            ChatFormAnswer("colour", "Colour", "Other: custom", listOf(ChatAnswerOption("Green", false), ChatAnswerOption("Other", true))),
        )
        compose.setContent {
            HerdlineTheme(dark = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatFormAnswers(answers, false, chatColors(Color(0xFF00696A)))
                }
            }
        }
        compose.onAllNodesWithText("Lint", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("Blue", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Tests", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Red", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Other: custom", useUnmergedTree = true).assertExists()
    }

    @Test fun aBlockedCardSaysWhyAndNeverClaimsToBeSending() {
        val choice = """{"kind":"choice","name":"store","label":[],"required":true,"multi":false,"select":false,"other":false,"options":[{"value":"sqlite","label":[{"text":"SQLite"}],"checked":true,"disabled":false}]}"""
        val form = """{"sections":[{"title":[{"text":"Store"}],"blocks":[{"kind":"field","field":$choice}]}],"fields":[$choice]}"""
        val asked = ChatDialog.parse(JSONObject("""{"dialogId":"q","kind":"ask","title":"Database","submittable":true,"form":$form}"""))
        val cancellable = ChatDialog.parse(JSONObject("""{"dialogId":"c","kind":"ask","title":"Plan","submittable":true,"cancellable":true,"form":$form}"""))
        compose.setContent {
            HerdlineTheme(dark = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatFormCard(asked, chatColors(Color(0xFF57C6BC)), submitting = false, submitError = null, onSubmit = { _, _ -> }, blocked = "Offline · answer when back")
                    ChatFormCard(cancellable, chatColors(Color(0xFF57C6BC)), submitting = false, submitError = null, onSubmit = { _, _ -> }, onCancel = {}, blocked = "Offline · answer when back")
                }
            }
        }
        compose.onAllNodesWithText("Sending answers…").assertCountEquals(0)
        compose.onAllNodesWithText("Answering…").assertCountEquals(0)
        compose.onAllNodesWithTag("chat:form:blocked").assertCountEquals(2)
        compose.onAllNodesWithTag("chat:form:submit").assertAll(isNotEnabled())
        compose.onNodeWithTag("chat:form:decline").assertIsNotEnabled()
    }

    private fun approval(id: String, wire: Boolean = true) = ChatDialog.parse(JSONObject(
        """{"dialogId":"$id","kind":"approve","source":"ui","submittable":true,"title":"Allow tool: bash","message":"Allow tool: bash\nCommand: ls -la",
           "options":["once","session","deny"],"grants":[{"scope":"folder","label":"Approve Directory: ~/src","alwaysLabel":"Always Approve Directory: ~/src"}]${if (wire) ",\"approvalWire\":1" else ""}}""",
    ))

    @Test fun everyApprovalButtonSendsItsOwnAnswerAndSettlesAtOnce() {
        val expected = listOf(
            "once" to "once", "session" to "session", "deny" to "deny",
            "grant:folder" to """{"grant":"folder","always":false}""", "always:folder" to """{"grant":"folder","always":true}""",
        )
        var round by mutableStateOf(0)
        var sent: JSONObject? = null
        var submitting by mutableStateOf(false)
        compose.setContent {
            HerdlineTheme(dark = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatFormCard(approval("a$round"), chatColors(Color(0xFF57C6BC)), submitting, null, { answer, _ -> sent = answer; submitting = true })
                }
            }
        }
        expected.forEachIndexed { at, (tag, want) ->
            compose.runOnIdle { round = at; submitting = false; sent = null }
            compose.onNodeWithText("Command: ls -la").assertIsDisplayed()
            compose.onNodeWithTag("chat:approval:$tag").performScrollTo().performClick()
            compose.onNodeWithTag("chat:approval:pending").assertIsDisplayed()
            compose.onNodeWithTag("chat:approval:settled").assertDoesNotExist()
            compose.onNodeWithTag("chat:approval").assertDoesNotExist()
            compose.runOnIdle { assertEquals(want, sent!!.get("approval").toString()) }
        }
    }

    @Test fun aRefusedApprovalComesBackWithItsReasonAndAnUntakenTapComesBackSilently() {
        var submitting by mutableStateOf(false)
        var error by mutableStateOf<String?>(null)
        var taken = true
        compose.setContent {
            HerdlineTheme(dark = false) {
                ChatFormCard(approval("a1"), chatColors(Color(0xFF00696A)), submitting, error, { _, _ -> if (taken) submitting = true })
            }
        }
        compose.onNodeWithTag("chat:approval:once").performClick()
        compose.onNodeWithTag("chat:approval:pending").assertIsDisplayed()
        compose.onNodeWithTag("chat:approval:settled").assertDoesNotExist()
        compose.runOnIdle { submitting = false; error = "invalid" }
        compose.onNodeWithTag("chat:approval").assertIsDisplayed()
        compose.onNodeWithTag("chat:form:result").assertIsDisplayed()
        // The screen never takes this tap up (another answer on its way): nothing went, so the choices come back.
        compose.runOnIdle { error = null; taken = false }
        compose.onNodeWithTag("chat:approval:deny").performClick()
        compose.waitUntil(2_000) { compose.onAllNodesWithTag("chat:approval").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat:approval:pending").assertDoesNotExist()
    }

    @Test fun anUnconfirmedApprovalIsNeverResentAndPointsToTerminal() {
        var sent = 0
        var terminal = 0
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatFormCard(approval("u1"), chatColors(Color(0xFF57C6BC)), false, FORM_UNCONFIRMED, { _, _ -> sent++ }, onTerminal = { terminal++ })
            }
        }
        compose.onNodeWithTag("chat:form:result").assertIsDisplayed()
        compose.onNodeWithTag("chat:approval:once").assertDoesNotExist()
        compose.onNodeWithTag("chat:approval:deny").assertDoesNotExist()
        compose.onNodeWithTag("chat:approval:terminal").performClick()
        compose.runOnIdle { assertEquals(1, terminal); assertEquals(0, sent) }
    }

    @Test fun aConfirmedApprovalShowsTheHostsWord() {
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatFormCard(approval("c1"), chatColors(Color(0xFF57C6BC)), false, null, { _, _ -> }, settled = DialogSettled.Approval(true, "Allow tool: bash"))
            }
        }
        compose.onNodeWithTag("chat:approval:settled").assertIsDisplayed()
        compose.onNodeWithText("Approved · Allow tool: bash").assertIsDisplayed()
    }

    @Test fun anAgentOnAnOlderIntegrationIsSentToTerminalNotToARefusedAnswer() {
        var terminal = 0
        var sent = 0
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatFormCard(approval("old", wire = false), chatColors(Color(0xFF57C6BC)), false, null, { _, _ -> sent++ }, onTerminal = { terminal++ })
            }
        }
        compose.onNodeWithText("Command: ls -la").assertIsDisplayed()
        compose.onNodeWithTag("chat:approval:outdated").assertIsDisplayed()
        compose.onNodeWithTag("chat:approval:once").assertDoesNotExist()
        compose.onNodeWithTag("chat:approval:deny").assertDoesNotExist()
        compose.onNodeWithTag("chat:approval:terminal").performClick()
        compose.runOnIdle { assertEquals(1, terminal); assertEquals(0, sent) }
    }

    @Test fun aLiveRowLeavesAtOnceSoItIsNeverDrawnOverTheRowsThatTakeItsPlace() {
        var shown by mutableStateOf(true)
        compose.setContent {
            HerdlineTheme(dark = false) {
                androidx.compose.foundation.lazy.LazyColumn(reverseLayout = true) {
                    if (shown) item(key = "card") { LiveGap { androidx.compose.material3.Text("Denied · Allow tool: bash", Modifier.testTag("live")) } }
                    item(key = "tool") { androidx.compose.material3.Text("bash echo deny-me") }
                }
            }
        }
        compose.onNodeWithTag("live").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { shown = false }
        // One frame on: a fade-out would still draw it where the tool row glides in.
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("live").assertDoesNotExist()
    }
}
