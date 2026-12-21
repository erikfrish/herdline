package io.github.erikfrish.herdline.data

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SettingsResetTest {
    // Every field off its default, so a restore that misses or overreaches shows.
    private val changed = Settings(
        themeMode = ThemeMode.Dark,
        appTheme = "nord",
        darkScheme = "dracula",
        lightScheme = "solarized-light",
        font = "custom:mine",
        fontSize = 18f,
        vibrateOnBell = false,
        keepScreenOn = true,
        uiScale = 1.2f,
        density = Density.Compact,
        accent = 3,
        codeHighlight = CodeHighlight.Classic,
        extraKeys = listOf("esc"),
        showExtraKeys = false,
        leaveHerdrConfig = true,
        drawerLayout = DrawerLayout.Cards,
        drawerOrder = DrawerOrder.LastActivity,
        drawerShow = DrawerShow.Working,
        hideShells = true,
        hideIdleDone = true,
        hostViews = mapOf("n1" to DrawerView(layout = DrawerLayout.Rails)),
        composerMenu = listOf("larger_editor", "insert"),
        headerGestures = false,
        tabSwipeGestures = true,
        drawerPinned = true,
        haptics = false,
        showTabStrip = true,
        terminalSuggestions = true,
        notifyAttention = false,
        notifyDone = false,
        notifyConnection = false,
        liveActivity = false,
        notificationFields = listOf("host"),
        lockDetail = LockDetail.Full,
        iconVariant = IconVariant.Mono,
    )

    private val fields: Map<String, (Settings) -> Any?> = mapOf(
        "themeMode" to { it.themeMode },
        "appTheme" to { it.appTheme },
        "darkScheme" to { it.darkScheme },
        "lightScheme" to { it.lightScheme },
        "font" to { it.font },
        "fontSize" to { it.fontSize },
        "vibrateOnBell" to { it.vibrateOnBell },
        "keepScreenOn" to { it.keepScreenOn },
        "uiScale" to { it.uiScale },
        "density" to { it.density },
        "accent" to { it.accent },
        "codeHighlight" to { it.codeHighlight },
        "extraKeys" to { it.extraKeys },
        "showExtraKeys" to { it.showExtraKeys },
        "leaveHerdrConfig" to { it.leaveHerdrConfig },
        "drawerLayout" to { it.drawerLayout },
        "drawerOrder" to { it.drawerOrder },
        "drawerShow" to { it.drawerShow },
        "hideShells" to { it.hideShells },
        "hideIdleDone" to { it.hideIdleDone },
        "hostViews" to { it.hostViews },
        "composerMenu" to { it.composerMenu },
        "headerGestures" to { it.headerGestures },
        "tabSwipeGestures" to { it.tabSwipeGestures },
        "drawerPinned" to { it.drawerPinned },
        "haptics" to { it.haptics },
        "showTabStrip" to { it.showTabStrip },
        "terminalSuggestions" to { it.terminalSuggestions },
        "notifyAttention" to { it.notifyAttention },
        "notifyDone" to { it.notifyDone },
        "notifyConnection" to { it.notifyConnection },
        "liveActivity" to { it.liveActivity },
        "notificationFields" to { it.notificationFields },
        "lockDetail" to { it.lockDetail },
        "iconVariant" to { it.iconVariant },
    )

    // What each section page promises its confirmation restores.
    private val scopes = mapOf(
        ResetScope.Appearance to setOf("themeMode", "appTheme", "uiScale", "density", "accent", "codeHighlight", "iconVariant"),
        ResetScope.Terminal to setOf("font", "fontSize", "darkScheme", "lightScheme", "terminalSuggestions", "vibrateOnBell", "keepScreenOn", "extraKeys", "showExtraKeys", "leaveHerdrConfig"),
        ResetScope.Layout to setOf("drawerLayout", "drawerOrder", "drawerShow", "hideShells", "hideIdleDone", "hostViews", "composerMenu", "headerGestures", "tabSwipeGestures", "drawerPinned", "haptics", "showTabStrip"),
        ResetScope.Notifications to setOf("notifyAttention", "notifyDone", "notifyConnection", "liveActivity", "notificationFields", "lockDetail"),
    )

    @Test
    fun everySettingBelongsToExactlyOneSectionReset() {
        // A new setting must be placed in a section, or no page can restore it.
        val declared = Settings::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(declared, fields.keys)
        assertEquals(fields.keys, scopes.values.flatten().toSet())
        assertEquals(fields.size, scopes.values.sumOf { it.size })
        for ((name, of) in fields) assertNotEquals(name, of(Settings()), of(changed))
    }

    @Test
    fun undoTerminalRestoresExtraKeysButKeepsSubsequentAppearanceChanges() {
        val scope = ResetScope.Terminal
        val restored = changed.restored(scope).copy(themeMode = ThemeMode.System)
        assertEquals(changed.copy(themeMode = ThemeMode.System), restored.withScopeOf(changed, scope))
    }

    @Test
    fun aSectionResetRestoresItsOwnFieldsAndKeepsEveryOther() {
        val defaults = Settings()
        for ((scope, names) in scopes) {
            val restored = changed.restored(scope)
            for ((name, of) in fields) {
                val expected = if (name in names) of(defaults) else of(changed)
                assertEquals("$scope › $name", expected, of(restored))
            }
        }
    }
}
