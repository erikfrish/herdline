package io.github.erikfrish.herdline.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import io.github.erikfrish.herdline.core.ChatDialog
import io.github.erikfrish.herdline.core.ChatFormAnswer
import io.github.erikfrish.herdline.core.Verdict
import io.github.erikfrish.herdline.ui.theme.HerdlineTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.platform.app.InstrumentationRegistry

/** OMP's `<booldeck>` in Chat: swipes and buttons answer each card, Undo takes one back, the last one sends. */
class ChatDeckTest {
    @get:Rule val compose = createComposeRule()

    private fun card(name: String, text: String) = """{"name":"$name","yes":"Делать","no":"Нет","blocks":[{"kind":"text","heading":false,"spans":[{"text":"$text"}]}]}"""
    private val dialog = ChatDialog.parse(JSONObject("""{"dialogId":"deck","kind":"ask","title":"","submittable":true,
        "form":{"sections":[],"fields":[],"hidden":[],"cards":[${card("a", "Alpha?")},${card("b", "Beta?")},${card("c", "Gamma?")},${card("d", "Delta?")}]}}"""))

    @Before fun forgetProgress() {
        InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("deck_progress", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun anUnconfirmedDeckCannotBeUndoneOrSentAgain() {
        var calls = 0
        var error by mutableStateOf<String?>(null)
        compose.setContent {
            HerdlineTheme(dark = false) {
                ChatFormCard(dialog, chatColors(Color(0xFF57C6BC)), false, error, { _, _ ->
                    calls++
                    error = FORM_UNCONFIRMED
                })
            }
        }
        repeat(4) {
            compose.onNodeWithTag("deck:yes").performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithTag("deck:unconfirmed").assertExists()
        compose.onNodeWithTag("deck:undo").assertDoesNotExist()
        compose.onNodeWithTag("deck:resend").assertDoesNotExist()
        assertEquals(1, calls)
    }

    @Test fun aDeckLeftHalfwayPicksUpAtTheSameCardWhenItComesBack() {
        var shown by mutableStateOf(true)
        compose.setContent {
            HerdlineTheme(dark = true) {
                if (shown) ChatFormCard(dialog, chatColors(Color(0xFF57C6BC)), false, null, { _, _ -> })
            }
        }
        fling(600f, 0f)
        fling(0f, -600f)
        // Away (another tab) and back: the two answers and the position stay.
        shown = false
        compose.waitForIdle()
        shown = true
        compose.waitForIdle()
        compose.onNodeWithText("Gamma?").assertExists()
        compose.onNodeWithContentDescription("2 of 4 answered").assertExists()
    }

    @Test fun swipesAndButtonsAnswerEachCardAndTheLastSendsOmpsData() {
        var sent: Pair<JSONObject, String>? = null
        compose.setContent {
            HerdlineTheme(dark = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ChatFormCard(dialog, chatColors(Color(0xFF57C6BC)), false, null, { answer, summary -> sent = answer to summary })
                }
            }
        }
        compose.onNodeWithText("Alpha?").assertExists()
        compose.onNodeWithTag("deck:undo").assertIsNotEnabled()
        fling(600f, 0f)
        compose.waitForIdle()
        compose.onNodeWithText("Beta?").assertExists()
        // Undo brings Alpha back; then it goes left instead.
        compose.onNodeWithTag("deck:undo").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Alpha?").assertExists()
        fling(-600f, 0f)
        compose.onNodeWithContentDescription("1 of 4 answered").assertExists()
        fling(0f, -600f)
        compose.onNodeWithContentDescription("2 of 4 answered").assertExists()
        compose.onNodeWithTag("deck:yes").performClick()
        compose.waitForIdle()
        assertNull(sent)
        compose.onNodeWithTag("deck:no").performClick()
        compose.waitForIdle()
        val (answer, summary) = sent!!
        assertEquals("""{"data":{"a":false,"c":true,"d":false}}""", answer.toString())
        assertEquals("✓ 1 Делать · 2 Нет · 1 skipped", summary)
        // The deck folds to its summary, which opens to each card's answer.
        compose.onNodeWithTag("deck:summary").performClick()
        compose.onNodeWithContentDescription("Beta?: Skipped").assertExists()
    }

    /** A drag of ([dx], [dy]) px from the card's centre, let go at the end. */
    private fun fling(dx: Float, dy: Float) {
        compose.onNodeWithTag("deck:card").performTouchInput { swipe(center, center + Offset(dx, dy), durationMillis = 300) }
        compose.waitForIdle()
    }

    @Test fun aFinishedDeckInTheTranscriptShowsItsSummaryAndOpensToTheAnswers() {
        compose.setContent {
            HerdlineTheme(dark = true) {
                ChatFormAnswers(
                    listOf(
                        ChatFormAnswer("a", "Alpha?", "Fix", verdict = Verdict.Yes),
                        ChatFormAnswer("b", "Beta?", "", verdict = Verdict.Skip),
                        ChatFormAnswer("c", "Gamma?", "Ignore", verdict = Verdict.No),
                    ),
                    timedOut = false,
                    colors = chatColors(Color(0xFF57C6BC)),
                )
            }
        }
        compose.onNodeWithText("✓ 1 Fix · 1 Ignore · 1 skipped").assertExists()
        compose.onNodeWithTag("deck:summary").performClick()
        compose.onNodeWithContentDescription("Gamma?: Ignore").assertExists()
    }
}
