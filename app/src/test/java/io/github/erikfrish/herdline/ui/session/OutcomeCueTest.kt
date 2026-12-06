package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.IngressSend
import io.github.erikfrish.herdline.core.REASON_UNSUPPORTED
import io.github.erikfrish.herdline.ui.chat.dialogCue
import io.github.erikfrish.herdline.ui.components.Haptic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sent only after something was accepted, Failed on a refusal, and silence for doubt. */
class OutcomeCueTest {
    @Test
    fun anEndpointSendFeelsItsAnswerNeverItsDoubt() {
        assertEquals(Haptic.Sent, ingressCue(IngressSend.Accepted("r1", "queued", null), typed = false))
        assertEquals(Haptic.Failed, ingressCue(IngressSend.Refused("busy"), typed = false))
        assertNull("doubt is no outcome", ingressCue(IngressSend.Uncertain("r1"), typed = false))
        assertNull(ingressCue(IngressSend.Absent, typed = false))
    }

    @Test
    fun aSendHandedToThePaneLeavesItsFeelToThatDelivery() {
        assertNull(ingressCue(IngressSend.Refused(REASON_UNSUPPORTED), typed = true))
    }

    @Test
    fun anAnswerToAQuestionOrApprovalFeelsTheHostsWord() {
        assertEquals(Haptic.Sent, dialogCue("submitted"))
        assertEquals(Haptic.Sent, dialogCue("cancelled"))
        assertEquals(Haptic.Failed, dialogCue("not_open"))
        assertEquals(Haptic.Failed, dialogCue("invalid"))
        assertNull("no answer: it may still have gone", dialogCue(null))
    }
}
