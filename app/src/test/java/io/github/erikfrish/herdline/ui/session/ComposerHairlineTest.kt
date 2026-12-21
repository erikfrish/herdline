package io.github.erikfrish.herdline.ui.session

import io.github.erikfrish.herdline.core.OmpContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerHairlineTest {
    @Test
    fun reportedPercentWinsAndTokenCountsFillInWhenMissing() {
        assertEquals(0.7f, contextHairlineFraction(OmpContext(1, 4, 70.0)))
        assertEquals(0.25f, contextHairlineFraction(OmpContext(1, 4, null)))
    }

    @Test
    fun usageCannotDrawOutsideTheTrack() {
        assertEquals(0f, contextHairlineFraction(OmpContext(null, null, -3.0)))
        assertEquals(1f, contextHairlineFraction(OmpContext(110, 100, null)))
    }

    @Test
    fun unknownUsageIsDistinctFromAnEmptyWindow() {
        assertNull(contextHairlineFraction(null))
        assertNull(contextHairlineFraction(OmpContext(null, 100, null)))
        assertNull(contextHairlineFraction(OmpContext(20, 0, null)))
        assertNull(contextHairlineFraction(OmpContext(null, null, Double.NaN)))
        assertEquals(0f, contextHairlineFraction(OmpContext(0, 100, null)))
    }

    @Test
    fun warningStartsAtSeventyPercentAndErrorAtEightyEight() {
        assertEquals(HairlineTone.Accent, contextHairlineTone(0.699f))
        assertEquals(HairlineTone.Warning, contextHairlineTone(0.70f))
        assertEquals(HairlineTone.Warning, contextHairlineTone(0.879f))
        assertEquals(HairlineTone.Error, contextHairlineTone(0.88f))
    }
}
