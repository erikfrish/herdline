package io.github.erikfrish.herdline.ui.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.core.Connection
import io.github.erikfrish.herdline.service.HerdrEcho

/** The part of [SessionBanners] that outlives a connection: it lives as long as the screen. */
internal class BannersKept(orientation: Int) {
    // Herdr's notifications and the host's problems, as the top banner (BN-1), one shown at a time.
    var queue by mutableStateOf(BannerQueue())

    // Why Chat is off for the pane's program (N1): shown on a Chat tap, dropped on ✕, Open Terminal, or a pane, tab or program change.
    var harnessCard by mutableStateOf<HarnessCardKey?>(null)
    var noteCount by mutableLongStateOf(0L)

    // When each pane-less banner arrived, by its id: a pane notification just after it shows it was Herdr's echo.
    val bareBanners = HashMap<Long, Long>()

    // The orientation the banner shown arrived in.
    var orientation by mutableIntStateOf(orientation)
}

/**
 * What the session says over its content on its own: the agent banners (BN-1), the harness card (N1) and
 * Chat's compact hint with a hookless OMP's probe line. One per connection ([rememberSessionBanners]);
 * [kept] holds what the screen keeps across reconnects.
 */
internal class SessionBanners(private val kept: BannersKept) {
    var queue by kept::queue
        private set
    var harnessCard by kept::harnessCard
        private set

    // A herdr-core agent pane Chat cannot read yet: a compact hint, the reason and the way to a Chat session.
    // Shown only on a Chat tap; per connection, so a reconnect never brings it back.
    var chatHint by mutableStateOf<String?>(null)

    // For a hookless OMP pane, the hint's own line: checking, or why no session is proved (ProbeOutcome).
    var probeHint by mutableStateOf<Pair<String, Int>?>(null)
        private set

    // The pane a Chat tap is identifying now: one read at a time.
    var probing by mutableStateOf<String?>(null)
        private set

    /** A problem of the host's, as a banner. */
    fun problem(text: String) {
        queue = queue.add(AgentNote(text, null, NoteKind.Problem, null, ++kept.noteCount))
    }

    /** A notification for a pane arrived at [now]: every pane-less banner before it is either its echo or past its window. */
    fun paneNoted(now: Long) {
        kept.bareBanners.forEach { (id, at) -> if (HerdrEcho.follows(at, now)) queue = queue.dismiss(id) }
        kept.bareBanners.clear()
    }

    /** A notification shown as a banner, arrived at [now]. */
    fun note(title: String, location: String?, kind: NoteKind, pane: String?, now: Long) {
        val id = ++kept.noteCount
        queue = queue.add(AgentNote(title = title, location = location, kind = kind, pane = pane, id = id))
        if (pane == null) kept.bareBanners[id] = now
    }

    fun dismiss(id: Long) {
        queue = queue.dismiss(id)
    }

    /** What is left of the queue with [viewedPane] on screen (see [BannerQueue.settle]). */
    fun settle(viewedPane: String?, blocked: Set<String>?, chatPane: String?) {
        queue = queue.settle(viewedPane, blocked, chatPane)
    }

    /** Rotating closes the banner shown; it doesn't come back (BN-1 §4). */
    fun rotated(orientation: Int) {
        if (orientation != kept.orientation) {
            kept.orientation = orientation
            queue.shown?.let { queue = queue.dismiss(it.id) }
        }
    }

    /** The core restarted: the card and the hint were for panes that may be others now. */
    fun coreRestarted() {
        harnessCard = null
        chatHint = null
    }

    /** Herdr's program name only, never the pane's own label; a repeat tap sets the same card. */
    fun showHarnessCard(pane: String?, program: String?) {
        harnessCard = HarnessCardKey(pane, program)
    }

    fun closeHarnessCard() {
        harnessCard = null
    }

    /** The card goes once the pane shown or its program is another than the one it is for. */
    fun keepHarnessCard(focusedPane: String?, program: String?) {
        if (harnessCard != null && harnessCard != HarnessCardKey(focusedPane, program)) harnessCard = null
    }

    /** The hint goes on a pane change, or once the view says Chat reads the pane ([reason] null). */
    fun keepChatHint(focusedPane: String?, reason: String?) {
        if (chatHint != focusedPane || reason == null) chatHint = null
    }

    /** A Chat tap on hookless [pane]: the hint says it checks. True when no other read runs, so this one starts. */
    fun probeStarts(pane: String): Boolean {
        chatHint = pane
        probeHint = pane to R.string.chat_probe_checking
        if (probing != null) return false
        probing = pane
        return true
    }

    /** The host proved [pane]'s session: the hint and its line go. */
    fun probeBound(pane: String) {
        if (chatHint == pane) chatHint = null
        probeHint = null
    }

    /** No session proved for [pane]: its hint, while it shows, says why ([res]). */
    fun probeRefused(pane: String, res: Int) {
        if (chatHint == pane) probeHint = pane to res
    }

    fun probeDone() {
        probing = null
    }
}

/** One per connection, sharing the screen's [BannersKept], which starts in [orientation]. */
@Composable
internal fun rememberSessionBanners(connection: Connection, orientation: Int): SessionBanners {
    val kept = remember { BannersKept(orientation) }
    return remember(connection) { SessionBanners(kept) }
}
