package io.github.erikfrish.herdline.data

import io.github.erikfrish.herdline.ui.theme.AppPalettes
import io.github.erikfrish.herdline.ui.theme.palette
import io.github.erikfrish.herdline.ui.theme.terminalScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The stored theme and terminal schemes. */
class SettingsStoreTest {
    private fun store(vararg saved: kotlin.Pair<String, Any>) = SettingsStore(MemoryPrefs().apply { values.putAll(saved) })

    @Test
    fun aThemeAndSchemesSurviveARestart() {
        val prefs = MemoryPrefs()
        SettingsStore(prefs).update { it.copy(appTheme = "gruvbox", darkScheme = "dracula", lightScheme = Settings.MATCH_THEME) }
        val reloaded = SettingsStore(prefs).settings.value
        assertEquals("gruvbox", reloaded.appTheme)
        assertEquals("dracula", reloaded.darkScheme)
        assertEquals(Settings.MATCH_THEME, reloaded.lightScheme)
    }

    @Test
    fun aChosenSchemeStaysUnderAnyTheme() {
        val settings = store("dark_scheme" to "dracula", "light_scheme" to "solarized-light").settings.value
        assertEquals("dracula", settings.copy(appTheme = "catppuccin").terminalScheme(true).id)
        assertEquals("solarized-light", settings.copy(appTheme = "catppuccin").terminalScheme(false).id)
    }

    @Test
    fun aFreshInstallGetsHerdlineEverywhere() {
        val settings = store().settings.value
        assertEquals(Settings(), settings)
        assertEquals("herdline-dark", settings.terminalScheme(true).id)
        assertEquals("herdline-light", settings.terminalScheme(false).id)
    }

    @Test
    fun anUnknownThemeLooksLikeHerdlineAndIsKept() {
        // A theme from a newer build, after a downgrade: shown as Herdline, not overwritten.
        val prefs = MemoryPrefs().apply { values["app_theme"] = "from-the-future" }
        val store = SettingsStore(prefs)
        assertSame(AppPalettes.Herdline, store.settings.value.palette)
        store.update { it.copy(fontSize = 16f) }
        assertEquals("from-the-future", prefs.values["app_theme"])
    }

    @Test
    fun anUnknownSchemeShowsTheThemesOwn() {
        val settings = store("app_theme" to "everforest", "dark_scheme" to "removed", "light_scheme" to "removed").settings.value
        assertEquals("everforest-dark", settings.terminalScheme(true).id)
        assertEquals("everforest-light", settings.terminalScheme(false).id)
    }

    @Test
    fun keysOfRemovedSettingsAreIgnored() {
        val prefs = MemoryPrefs().apply {
            values["home_variant"] = "Board"
            values["layout_mode"] = "Wide"
            values["tabs_view"] = "Rails"
            values["show_tab_strip"] = true
        }
        val store = SettingsStore(prefs)
        assertEquals(true, store.settings.value.showTabStrip)
        store.update { it.copy(accent = 2) }
        assertEquals(2, SettingsStore(prefs).settings.value.accent)
    }

    @Test
    fun savedOmpReadsAsPrism() {
        val prefs = MemoryPrefs().apply { values["code_highlight"] = "Omp" }
        assertEquals(CodeHighlight.Prism, SettingsStore(prefs).settings.value.codeHighlight)
    }

    @Test
    fun codeHighlightPersistsAndResets() {
        val prefs = MemoryPrefs()
        val store = SettingsStore(prefs)
        assertEquals(CodeHighlight.Accent, store.settings.value.codeHighlight)
        store.update { it.copy(codeHighlight = CodeHighlight.Classic) }
        assertEquals(CodeHighlight.Classic, SettingsStore(prefs).settings.value.codeHighlight)
        assertEquals(CodeHighlight.Accent, store.settings.value.restored(ResetScope.Appearance).codeHighlight)
    }

    @Test
    fun anOldDefaultExtraKeyRowTakesTheNewDefaultAndACustomOneKeepsItsKeys() {
        // The sixteen-key default, 0.6.22's flat fourteen, the 7 × 2 grid and the 10 × 2 grid: each is the default again, written back once.
        for (old in listOf(
            "esc,tab,ctrl,alt,left,down,up,right,pipe,dash,slash,tilde,home,end,pgup,pgdn",
            "esc,tab,ctrl,left,down,up,right,alt,enter,backspace,pipe,slash,home,end",
            "tab,esc,home,up,end,slash,backspace,ctrl,alt,left,down,right,pipe,enter",
            "esc,shift,alt,tilde,home,end,pgup,up,pgdn,backspace,tab,ctrl,slash,dash,image,pipe,left,down,right,enter",
        )) {
            val prefs = MemoryPrefs().apply { values["extra_keys"] = old }
            assertEquals(old, Settings().extraKeys, SettingsStore(prefs).settings.value.extraKeys)
            assertEquals(old, Settings().extraKeys.joinToString(","), prefs.values["extra_keys"])
        }
        // A row the user changed keeps its order and contents, and gains only the keyboard key the old builds lacked.
        for (custom in listOf("pgup,pgdn,esc", "tab,esc,ctrl,left,down,up,right,alt,enter,backspace,pipe,slash,home,end")) {
            val customPrefs = MemoryPrefs().apply { values["extra_keys"] = custom }
            assertEquals("$custom,keyboard".split(","), SettingsStore(customPrefs).settings.value.extraKeys)
            assertEquals("$custom,keyboard", customPrefs.values["extra_keys"])
        }
    }

    @Test
    fun notificationContentKeepsItsOrderAcrossRestartAndReset() {
        val prefs = MemoryPrefs()
        val store = SettingsStore(prefs)
        store.update { it.copy(notificationFields = listOf("host", "state", "host", "unknown", "counts"), lockDetail = LockDetail.Full) }
        val reloaded = SettingsStore(prefs)
        assertEquals(listOf("host", "counts"), reloaded.settings.value.notificationFields)
        reloaded.update { it.copy(notificationFields = NotificationFields.DEFAULT) }
        assertEquals(LockDetail.Full, reloaded.settings.value.lockDetail)
    }

    @Test
    fun fieldsSavedBeforeTheirRemovalAreTolerated() {
        val prefs = MemoryPrefs().apply { values["notification_fields"] = "state,agent,tab,elapsed,counts" }
        assertEquals(listOf("counts"), SettingsStore(prefs).settings.value.notificationFields)
    }

    @Test
    fun tabStripAndTabSwipeGesturesDefaultOffAndPersist() {
        val prefs = MemoryPrefs()
        val fresh = SettingsStore(prefs)
        assertEquals(false, fresh.settings.value.showTabStrip)
        assertEquals(false, fresh.settings.value.tabSwipeGestures)
        fresh.update { it.copy(showTabStrip = true, tabSwipeGestures = true) }
        val reloaded = SettingsStore(prefs)
        assertEquals(true, reloaded.settings.value.showTabStrip)
        assertEquals(true, reloaded.settings.value.tabSwipeGestures)
        reloaded.restore(ResetScope.Layout)
        assertEquals(false, reloaded.settings.value.showTabStrip)
        assertEquals(false, reloaded.settings.value.tabSwipeGestures)
    }

    @Test
    fun headerSwipesStayOffAfterARestartUntilTheLayoutIsRestored() {
        val prefs = MemoryPrefs()
        val store = SettingsStore(prefs)
        store.update { it.copy(headerGestures = false, drawerPinned = true) }
        assertEquals(true, SettingsStore(prefs).settings.value.drawerPinned)
        assertEquals(false, SettingsStore(prefs).settings.value.headerGestures)
        // A reset of another page leaves the choice alone; the Layout page's own reset brings the toggle back.
        val reloaded = SettingsStore(prefs)
        reloaded.restore(ResetScope.Notifications)
        assertEquals(false, reloaded.settings.value.headerGestures)
        reloaded.restore(ResetScope.Layout)
        assertEquals(true, reloaded.settings.value.headerGestures)
        assertEquals(false, reloaded.settings.value.drawerPinned)
    }

    @Test
    fun aHostsOwnViewSurvivesARestartAndGoesWithTheHost() {
        val prefs = MemoryPrefs()
        val own = DrawerView(DrawerLayout.Cards, DrawerOrder.LastActivity, DrawerShow.Working, hideShells = true)
        SettingsStore(prefs).update { it.copy(hostViews = mapOf("n1" to own, "n2" to DrawerView(layout = DrawerLayout.Rails))) }
        val reloaded = SettingsStore(prefs)
        assertEquals(mapOf("n1" to own, "n2" to DrawerView(layout = DrawerLayout.Rails)), reloaded.settings.value.hostViews)
        reloaded.forgetHost("n1")
        assertEquals(setOf("n2"), SettingsStore(prefs).settings.value.hostViews.keys)
    }

    @Test
    fun aHostViewFromANewerBuildKeepsWhatItCanRead() {
        // A layout this build does not know is the default layout; the host keeps its other choices.
        val saved = """{"n1":{"layout":"Galaxy","order":"LastActivity","show":"Ready","hideShells":true,"hideIdleDone":false}}"""
        assertEquals(
            mapOf("n1" to DrawerView(DrawerLayout.List, DrawerOrder.LastActivity, DrawerShow.Ready, hideShells = true)),
            store("drawer_host_views" to saved).settings.value.hostViews,
        )
        assertEquals(emptyMap<String, DrawerView>(), store("drawer_host_views" to "not json").settings.value.hostViews)
    }
}
