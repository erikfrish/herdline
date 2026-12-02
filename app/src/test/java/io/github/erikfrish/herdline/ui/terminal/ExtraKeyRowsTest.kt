package io.github.erikfrish.herdline.ui.terminal

import io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.PREVIOUS_DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.MemoryPrefs
import io.github.erikfrish.herdline.data.SettingsStore
import io.github.erikfrish.herdline.ui.session.extraKeyRowCount
import io.github.erikfrish.herdline.ui.settings.movedUp
import io.github.erikfrish.herdline.ui.settings.toggled
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The panel's row split (HG-EXK): `ExtraKeysRow` feeds every composition
 * through [extraKeyRows], so how many keys land in each of the two rows — and
 * that the fuller row leads — is the layout the user sees. A custom set of
 * many keys must stay two rows, never a hidden third.
 */
class ExtraKeyRowsTest {

    @Test
    fun manyKeysStayTwoRowsAndUnevenSplitsLeadFull() {
        val all = extraKeysFrom(AllExtraKeys.keys.toList())
        // Every key the app has, then one fewer for an odd count: two rows,
        // every key kept once in saved order, the fuller row first.
        for (keys in listOf(all, all.dropLast(1), all.take(5))) {
            val rows = extraKeyRows(keys)
            assertEquals(2, rows.size)
            assertEquals(keys, rows.flatten())
            assertEquals(listOf((keys.size + 1) / 2, keys.size / 2), rows.map { it.size })
        }
    }

    @Test
    fun theDefaultKeepsUpAboveDownEvenWhereOneRowWouldBeUsed() {
        val keys = extraKeysFrom(DEFAULT_EXTRA_KEY_IDS)
        val two = listOf(keys.take(10), keys.drop(10))
        // Every case, QF-6's landscape typing under 480 dp included: the two rows,
        // with Up (column 8) directly above Down, Left and Right either side.
        for ((landscape, ime, height) in listOf(Triple(true, true, 411), Triple(true, false, 411), Triple(false, true, 400), Triple(true, true, 480))) {
            assertEquals(two, extraKeyRows(keys, extraKeyRowCount(landscape, ime, height)))
        }
        assertEquals(extraKeysFrom(listOf("esc", "shift", "alt", "tilde", "home", "end", "pgup", "up", "pgdn", "backspace")), two[0])
        assertEquals(extraKeysFrom(listOf("tab", "ctrl", "slash", "dash", "image", "pipe", "left", "down", "right", "enter")), two[1])
    }

    @Test
    fun aLandscapePhoneTypingStillFlattensASetWithNoStackedArrows() {
        // The 0.6.22 default, arrows in one run: QF-6's one row, saved order kept.
        val keys = extraKeysFrom(PREVIOUS_DEFAULT_EXTRA_KEY_IDS)
        assertEquals(listOf(keys), extraKeyRows(keys, extraKeyRowCount(landscape = true, imeVisible = true, windowHeightDp = 411)))
    }

    @Test
    fun tenCapsFitA360DpPhoneWholeAndOnlyNarrowerScrolls() {
        // KEY-LAYOUT R1: 360 dp keeps all ten caps of a row on screen; the gap tightens instead.
        for (panel in listOf(360f, 411f, 640f)) {
            val row = capLayout(panel, 10)
            assertTrue("$panel: $row", !row.scrolls && row.width >= MIN_CAP)
            assertTrue("$panel: $row", 10 * row.width + 9 * row.gap + 12f <= panel + 0.01f)
        }
        // Roomy screens keep the 5 dp gap; only 360 dp needs the tight one.
        assertEquals(5f, capLayout(411f, 10).gap, 0f)
        assertEquals(2f, capLayout(360f, 10).gap, 0f)
        // Too narrow even with a 2 dp gap: the row scrolls, its caps never under the minimum.
        val narrow = capLayout(330f, 10)
        assertTrue("$narrow", narrow.scrolls && narrow.width >= MIN_CAP)
    }

    @Test
    fun tenCapsDrawnInWholePixelsStayInsideTheRowAtEveryDensity() {
        // 1080 px at 2.625 px/dp, a 1048 px row: caps rounded up on their own would run past it.
        for (density in listOf(2f, 2.625f, 2.75f, 3f, 3.5f)) {
            for (px in 700..1600 step 7) {
                val room = px - 2 * kotlin.math.round(6f * density).toInt()
                val row = snapped(capLayout(px / density, 10), density, room, 10)
                if (row.scrolls) continue
                val cap = kotlin.math.round(row.width * density).toInt()
                val gap = kotlin.math.round(row.gap * density).toInt()
                assertTrue("$density $px: $cap $gap", 10 * cap + 9 * gap <= room)
                assertTrue("$density $px: $cap", cap >= kotlin.math.floor(MIN_CAP * density + 0.001f).toInt())
            }
        }
        val qa = snapped(capLayout(1080 / 2.625f, 10), 2.625f, 1048, 10)
        assertEquals(93, kotlin.math.round(qa.width * 2.625f).toInt())
    }

    @Test
    fun theGridAndTheKeysBesideItDrawnInWholePixelsStayInsideTheRow() {
        for (density in listOf(2f, 2.625f, 3f)) {
            for (px in 1000..2600 step 11) {
                val layout = besideLayout(px / density, 3) ?: continue
                val room = px - 2 * kotlin.math.round(6f * density).toInt() - kotlin.math.round(8f * density).toInt()
                val row = snapped(layout, density, room, 12, gaps = 10)
                val cap = kotlin.math.round(row.width * density).toInt()
                val gap = kotlin.math.round(row.gap * density).toInt()
                assertTrue("$density $px: $cap $gap", 12 * cap + 10 * gap <= room)
            }
        }
    }

    @Test
    fun aScrollingRowEndsOnHalfACapAndNeverShrinksATarget() {
        // 640 dp landscape and a 457 dp split, less the 6 dp padding a side; 5 dp gaps.
        for (viewport in listOf(628f, 445f)) {
            val width = scrollingCapWidth(viewport, 5f)
            // Whole caps and gaps, then exactly half a cap at the edge.
            val whole = kotlin.math.round((viewport - width / 2) / (width + 5f)).toInt()
            assertTrue("$viewport: $width", width >= MIN_CAP && whole >= 1)
            assertEquals("$viewport", width / 2, viewport - whole * (width + 5f), 0.01f)
        }
        // Not room for one cap and half the next: the plain minimum, no cue.
        assertEquals(MIN_CAP, scrollingCapWidth(40f, 5f), 0f)
    }

    @Test
    fun keysAddedToTheDefaultSitApartAndTheGridKeepsItsRelations() {
        // "Enable another key" from the default appends it: the grid stays 10 × 2, typing in landscape too.
        val ids = toggled(toggled(DEFAULT_EXTRA_KEY_IDS, "del"), "underscore")
        assertTrue(isDefaultBased(ids))
        val grid = listOf(extraKeysFrom(DEFAULT_EXTRA_KEY_IDS).take(10), extraKeysFrom(DEFAULT_EXTRA_KEY_IDS).drop(10))
        for (rowsOf in listOf(1, 2)) {
            assertEquals(KeyPanel(grid, extraKeysFrom(listOf("del", "underscore"))), extraKeyPanel(extraKeysFrom(ids), rowsOf))
        }
        // The default itself is default-based with nothing apart.
        assertEquals(KeyPanel(grid, emptyList()), extraKeyPanel(extraKeysFrom(DEFAULT_EXTRA_KEY_IDS)))
    }

    @Test
    fun anyChangeInsideTheFirstTwentyIsTheUsersOwnOrder() {
        val added = DEFAULT_EXTRA_KEY_IDS + "del"
        for (ids in listOf(
            movedUp(added, "ctrl"), // a default key moved
            movedUp(added, "del"), // an extra moved into the first 20
            toggled(added, "esc"), // a default key removed
        )) {
            assertFalse("$ids", isDefaultBased(ids))
            val keys = extraKeysFrom(ids)
            // Saved order, today's split, nothing drawn apart.
            assertEquals(KeyPanel(extraKeyRows(keys), emptyList()), extraKeyPanel(keys))
        }
    }

    @Test
    fun everyAddedKeyShowsWithoutScrollingBesideOrWrappedAbove() {
        // Beside iff (10 + c) × 32 + (9 + c − 1) × 2 + 8 + 12 ≤ panel, c = ceil(n / 2).
        val all = DEFAULT_EXTRA_KEY_IDS + AllExtraKeys.keys.filter { it !in DEFAULT_EXTRA_KEY_IDS }
        val extras = extraKeyPanel(extraKeysFrom(all)).extras
        assertEquals(3, extras.size) // every key the app has: the most a default-based set can add
        // Portrait 360 and 411, a split-screen half at 450, landscape 566 and 890.
        for (panel in listOf(360f, 411f, 450f, 566f, 890f)) {
            for (n in 1..extras.size) {
                val c = (n + 1) / 2
                val fits = (10 + c) * 32 + (9 + c - 1) * 2 + 8 + 12 <= panel
                val beside = besideLayout(panel, n)
                assertEquals("$panel dp, $n extras", fits, beside != null)
                if (beside != null) {
                    assertTrue("$beside", beside.width >= MIN_CAP && !beside.scrolls)
                } else {
                    // Above: one row on the grid's unscrolled caps.
                    val grid = capLayout(panel, 10)
                    val rows = extraRowsAbove(extras.take(n))
                    assertTrue("$panel dp: $grid", !grid.scrolls && grid.width >= MIN_CAP)
                    assertTrue("$panel dp, $n extras: $rows", rows.size == 1)
                    assertEquals(extras.take(n), rows.flatten())
                }
            }
        }
        assertNull(besideLayout(420f, 3))
        assertNotNull(besideLayout(424f, 3))
    }

    @Test
    fun aSavedSetIsNeverRewrittenToFitALayout() {
        // Default plus extras, and a moved default key: loaded byte for byte, whatever the panel draws.
        for (saved in listOf((DEFAULT_EXTRA_KEY_IDS + "del").joinToString(","), movedUp(DEFAULT_EXTRA_KEY_IDS + "del", "ctrl").joinToString(","))) {
            val prefs = MemoryPrefs().apply { values["extra_keys"] = saved }
            val ids = SettingsStore(prefs).settings.value.extraKeys
            extraKeyPanel(extraKeysFrom(ids))
            assertEquals(saved.split(","), ids)
            assertEquals(saved, prefs.values["extra_keys"])
        }
    }
}
