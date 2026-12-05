package io.github.erikfrish.herdline.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerSettleTest {
    @Test fun aSlowReleaseSettlesByDistanceAndAFlingByDirection() {
        assertFalse(drawerSettlesOpen(0.3f, 0f))
        assertTrue(drawerSettlesOpen(0.6f, 0f))
        assertTrue(drawerSettlesOpen(0.1f, DRAWER_FLING_DP))
        assertFalse(drawerSettlesOpen(0.9f, -DRAWER_FLING_DP))
    }
}
