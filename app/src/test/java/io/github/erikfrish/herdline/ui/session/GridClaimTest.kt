package io.github.erikfrish.herdline.ui.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridClaimTest {
    @Test
    fun onlyASettledNewGridOnTheSamePaneClaimsIt() {
        val claim = GridClaim()
        // Terminal opened at its grid: nothing to claim, the opening sized it.
        assertFalse(claim.changed("p1", 54, 36))
        // The same grid again (a notice, a re-report) is no change.
        assertFalse(claim.changed("p1", 54, 36))
        // Rotation: a new grid claims, once.
        assertTrue(claim.changed("p1", 120, 10))
        assertFalse(claim.changed("p1", 120, 10))
        // The keyboard: rows alone change.
        assertTrue(claim.changed("p1", 120, 4))
        // Another pane opened at its own grid: only noted.
        assertFalse(claim.changed("p2", 120, 4))
        assertTrue(claim.changed("p2", 54, 36))
        // Terminal left and came back: a new visit starts at the grid it opens with.
        claim.reset()
        assertFalse(claim.changed("p2", 120, 10))
    }
}
