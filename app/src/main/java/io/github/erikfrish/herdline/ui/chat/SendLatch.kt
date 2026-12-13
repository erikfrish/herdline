package io.github.erikfrish.herdline.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos

/**
 * Closes a card to input from the tap that sends an answer, not from the frame the host-side
 * `submitting` flag reaches it: nothing can be picked, edited or sent twice in between. It opens
 * again once a send that went out has ended (refused or failed); one the screen never took up
 * (`submitting` never came) opens it two frames on.
 */
@Stable
internal class SendLatch {
    var held by mutableStateOf(false)
        private set

    fun fire() {
        held = true
    }

    fun release() {
        held = false
    }
}

@Composable
internal fun rememberSendLatch(key: Any?, submitting: Boolean): SendLatch {
    val latch = remember(key) { SendLatch() }
    val now by rememberUpdatedState(submitting)
    LaunchedEffect(latch.held, submitting) {
        if (!latch.held || submitting) return@LaunchedEffect
        // The send starts in the tap itself; two frames on, one that went out is submitting.
        withFrameNanos {}
        withFrameNanos {}
        if (!now) latch.release()
    }
    return latch
}
