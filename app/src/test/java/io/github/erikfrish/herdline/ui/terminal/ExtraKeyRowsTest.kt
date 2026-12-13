package io.github.erikfrish.herdline.ui.terminal

import io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.EXTRA_KEYS_LAYOUT
import io.github.erikfrish.herdline.data.GRID_DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.LEGACY_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.MemoryPrefs
import io.github.erikfrish.herdline.data.PREVIOUS_DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.SettingsStore
import io.github.erikfrish.herdline.data.TEN_BY_TWO_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.migratedExtraKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The key panel's layout: how many keys a line holds at each phone width, which
 * keys sit on which page, and that the saved key list from every earlier build
 * lands in the paged panel with all of its keys still reachable.
 */
class ExtraKeyRowsTest {

    private fun ids(pages: KeyPages) = pages.map { page -> page.map { line -> line.map { key -> AllExtraKeys.entries.first { it.value == key }.key } } }

    @Test
    fun talkBackLockActionTogglesTheLockWithoutTheDoubleTap() {
        val ctrl = android.view.KeyEvent.META_CTRL_ON
        val locked = lockToggle(0, 0, ctrl)
        assertEquals(ctrl, locked.latched)
        assertEquals(ctrl, locked.locked)
        val released = lockToggle(locked.latched, locked.locked, ctrl)
        assertEquals(0, released.latched)
        assertEquals(0, released.locked)
        // Another modifier's lock is untouched.
        val alt = android.view.KeyEvent.META_ALT_ON
        assertEquals(alt, lockToggle(ctrl or alt, ctrl or alt, ctrl).locked)
    }

    @Test
    fun aPhoneLineHoldsSevenOrEightCapsOfAtLeast44dp() {
        // Common portrait widths: 360 and 393 fit 7, 411 and up fit 8, never more than 8 on two lines.
        assertEquals(7, keyColumns(360f, 2))
        assertEquals(7, keyColumns(393f, 2))
        assertEquals(8, keyColumns(411f, 2))
        assertEquals(8, keyColumns(480f, 2))
        assertEquals(8, keyColumns(840f, 2))
        for (panel in listOf(360f, 393f, 411f, 450f, 600f)) {
            val columns = keyColumns(panel, 2)
            val caps = capLayout(panel, columns)
            assertTrue("$panel: $caps", caps.width >= MIN_CAP_DP - 0.01f && caps.width <= MAX_CAP_DP)
            assertTrue("$panel: $caps", caps.gap in 4f..6f)
            // The line, less the 8 dp margins, always fits the panel.
            assertTrue("$panel: $caps", columns * caps.width + (columns - 1) * caps.gap + 2 * OUTER_MARGIN_DP <= panel + 0.01f)
        }
        // A narrow window keeps at least five columns, where caps go under 44 dp rather than vanish.
        assertEquals(MIN_COLUMNS, keyColumns(200f, 2))
        // A landscape phone typing: one line of up to 12.
        assertEquals(12, keyColumns(900f, 1))
        assertEquals(9, keyColumns(450f, 1))
    }

    @Test
    fun theGapIsSixDpWhereCapsStay44AndFourDpOtherwise() {
        assertEquals(6f, capLayout(411f, 8).gap, 0f)
        assertEquals(6f, capLayout(360f, 7).gap, 0f)
        assertEquals(44f, capLayout(360f, 7).width, 0.01f)
        // 400 dp: eight caps need the 4 dp gap to stay 44 dp.
        assertEquals(4f, capLayout(400f, 8).gap, 0f)
        assertTrue(capLayout(400f, 8).width >= 44f)
    }

    @Test
    fun theDefaultPlacesThePrimaryKeysOnPageOneWithUpAboveDown() {
        val keys = extraKeysFrom(DEFAULT_EXTRA_KEY_IDS)
        val eight = ids(extraKeyPages(keys, 8, 2))
        assertEquals(
            listOf(
                listOf(
                    listOf("esc", "tab", "ctrl", "alt", "shift", "up", "backspace", "keyboard"),
                    listOf("slash", "dash", "pipe", "tilde", "left", "down", "right", "enter"),
                ),
                listOf(listOf("home", "end", "pgup", "pgdn", "del", "underscore", "backtick", "image")),
            ),
            eight,
        )
        for (columns in listOf(7, 8)) {
            val page = ids(extraKeyPages(keys, columns, 2))[0]
            assertEquals("$columns", page[0].indexOf("up"), page[1].indexOf("down"))
            assertEquals("$columns", page[1].indexOf("down") - 1, page[1].indexOf("left"))
            assertEquals("$columns", page[1].indexOf("down") + 1, page[1].indexOf("right"))
        }
    }

    @Test
    fun everyKeyIsOnExactlyOnePageAtEveryWidthForTheDefaultAndACustomSet() {
        val every = extraKeysFrom(AllExtraKeys.keys.toList())
        val custom = extraKeysFrom(listOf("pgup", "esc", "image", "del", "ctrl"))
        for (keys in listOf(extraKeysFrom(DEFAULT_EXTRA_KEY_IDS), every, custom)) {
            for (lines in 1..2) {
                for (columns in MIN_COLUMNS..FLAT_COLUMNS) {
                    val pages = extraKeyPages(keys, columns, lines)
                    assertEquals("$columns×$lines", keys.sortedBy { it.label }, pages.flatten().flatten().sortedBy { it.label })
                    assertTrue("$columns×$lines", pages.all { it.size in 1..lines } && pages.flatten().all { it.size in 1..columns })
                }
            }
        }
    }

    @Test
    fun aCustomSetKeepsItsOrderLineAfterLineAndTheFirstKeysStayOnPageOne() {
        val keys = extraKeysFrom(listOf("tab", "esc", "home", "up", "end", "slash", "backspace", "ctrl", "alt", "left", "down", "right", "pipe", "enter", "del"))
        assertEquals(
            listOf(
                listOf(listOf("tab", "esc", "home", "up", "end", "slash", "backspace", "ctrl"), listOf("alt", "left", "down", "right", "pipe", "enter", "del")),
            ),
            ids(extraKeyPages(keys, 8, 2)),
        )
        // The default's order with one key moved is the user's own order, not the hand-placed table.
        val moved = extraKeysFrom(DEFAULT_EXTRA_KEY_IDS).let { listOf(it[1], it[0]) + it.drop(2) }
        assertFalse(isDefaultKeySet(moved))
        assertEquals(moved.chunked(8).chunked(2), extraKeyPages(moved, 8, 2))
        assertTrue(isDefaultKeySet(extraKeysFrom(DEFAULT_EXTRA_KEY_IDS)))
    }

    @Test
    fun noKeysMeansNoPages() {
        assertTrue(extraKeyPages(emptyList(), 8, 2).isEmpty())
    }

    @Test
    fun stickyModifiersAreMetaKeysAndShiftIsLabelledWithTheArrow() {
        val modifiers = AllExtraKeys.values.filterIsInstance<ExtraKey.Modifier>().map { it.label }
        assertEquals(listOf("Ctrl", "Alt", "⇧"), modifiers)
    }

    @Test
    fun everyEarlierDefaultMigratesToTheNewOneAndACustomSetKeepsAllItsKeys() {
        for (old in listOf(LEGACY_EXTRA_KEY_IDS, PREVIOUS_DEFAULT_EXTRA_KEY_IDS, GRID_DEFAULT_EXTRA_KEY_IDS, TEN_BY_TWO_EXTRA_KEY_IDS, TEN_BY_TWO_EXTRA_KEY_IDS + "del")) {
            val migrated = migratedExtraKeys(old)
            assertEquals(DEFAULT_EXTRA_KEY_IDS, migrated)
            // Nothing the old default had is lost.
            assertTrue(migrated.containsAll(old))
        }
        // A custom set (a reordered default included) is kept in order, plus the keyboard key it never had.
        val custom = listOf("pgup", "pgdn", "esc")
        assertEquals(custom + "keyboard", migratedExtraKeys(custom))
        val reordered = TEN_BY_TWO_EXTRA_KEY_IDS.reversed()
        assertEquals(reordered + "keyboard", migratedExtraKeys(reordered))
        // Already holding the key, or empty (all keys off): untouched.
        assertEquals(listOf("keyboard", "esc"), migratedExtraKeys(listOf("keyboard", "esc")))
        assertEquals(emptyList<String>(), migratedExtraKeys(emptyList()))
    }

    @Test
    fun theSavedListIsMigratedOnceAndThenNeverRewritten() {
        val prefs = MemoryPrefs().apply { values["extra_keys"] = TEN_BY_TWO_EXTRA_KEY_IDS.joinToString(",") }
        assertEquals(DEFAULT_EXTRA_KEY_IDS, SettingsStore(prefs).settings.value.extraKeys)
        assertEquals(DEFAULT_EXTRA_KEY_IDS.joinToString(","), prefs.values["extra_keys"])
        assertEquals(EXTRA_KEYS_LAYOUT, prefs.values["extra_keys_layout"])

        // After the migration a user's choice of removing the keyboard key sticks.
        val without = DEFAULT_EXTRA_KEY_IDS - "keyboard"
        SettingsStore(prefs).update { it.copy(extraKeys = without) }
        assertEquals(without, SettingsStore(prefs).settings.value.extraKeys)
        assertEquals(without.joinToString(","), prefs.values["extra_keys"])

        // A custom list from an older build gains the key once, in the same load that stamps the version.
        val old = MemoryPrefs().apply { values["extra_keys"] = "pgup,pgdn,esc" }
        assertEquals(listOf("pgup", "pgdn", "esc", "keyboard"), SettingsStore(old).settings.value.extraKeys)
        assertEquals("pgup,pgdn,esc,keyboard", old.values["extra_keys"])
        assertEquals(listOf("pgup", "pgdn", "esc", "keyboard"), SettingsStore(old).settings.value.extraKeys)
    }

    @Test
    fun noSavedListTakesTheDefaultAndUnknownIdsAreSkipped() {
        assertEquals(DEFAULT_EXTRA_KEY_IDS, SettingsStore(MemoryPrefs()).settings.value.extraKeys)
        assertEquals(extraKeysFrom(listOf("esc", "tab")), extraKeysFrom(listOf("esc", "nope", "tab")))
    }
}
