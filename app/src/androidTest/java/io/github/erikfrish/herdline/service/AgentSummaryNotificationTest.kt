package io.github.erikfrish.herdline.service

import android.app.Notification
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.platform.app.InstrumentationRegistry
import io.github.erikfrish.herdline.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AgentSummaryNotificationTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val context = target.createConfigurationContext(android.content.res.Configuration().apply { setLocale(Locale.ENGLISH) })

    private fun render(summary: AgentSummary): Notification {
        val card = AgentSummaryNotification(context, summary)
        fun face() = NotificationCompat.Builder(context, "agent-summary-test")
            .setOngoing(true).setRequestPromotedOngoing(summary.available)
        return card.build(face().setPublicVersion(card.build(face())))
    }

    private fun checkCard(summary: AgentSummary, title: String, chip: String, icon: Int): String {
        val built = render(summary)
        val detail = built.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertFalse("the header already names the app", detail.contains("Herdline") || title.contains("Herdline"))
        for (face in listOf(built, requireNotNull(built.publicVersion))) {
            assertEquals(title, face.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(detail, face.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
            assertEquals(icon, face.smallIcon.resId)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                assertEquals(chip, face.shortCriticalText)
                assertEquals(summary.available, face.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
            }
        }
        return detail
    }

    @Test fun waitingWinsAndDoneIsCountedOnlyOnce() {
        val summary = AgentSummary(3, 2, 3, 43, 0, 1, 0)
        val detail = checkCard(summary, "2 agents need you", "2·3", R.drawable.ic_crook_waiting)
        assertTrue(detail.endsWith("3 working · 46 at rest"))
    }

    @Test fun chipIsBoundedButTitleIsExact() {
        val summary = AgentSummary(1, 0, 5, 43, 0, 1, 0)
        assertEquals("48 at rest", checkCard(summary, "1 agent working", "1 run", R.drawable.ic_working))
        checkCard(summary.copy(working = 123), "123 agents working", "99+ run", R.drawable.ic_working)
    }

    @Test fun missingDataNeverLooksQuiet() {
        val summary = AgentSummary(0, 0, 5, 43, 0, 1, 0)
        checkCard(summary, "All quiet", "48 ok", R.drawable.ic_crook_quiet)
        checkCard(summary.copy(unknown = 1), "Partial agent status", "?", R.drawable.ic_session_crook)
        val partial = checkCard(summary.copy(unavailable = 1, waiting = 1), "Partial agent status", "?", R.drawable.ic_session_crook)
        assertTrue(partial.contains("1 session unavailable · 1 agent needs you"))
        checkCard(AgentSummary(0, 0, 0, 0, 0, 0, 2), "Connection lost", "×", R.drawable.ic_disconnected)
    }
}
