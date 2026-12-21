/* Part of Bellterm, Copyright (c) 2026 Terry Wang, Apache-2.0. Modified for Herdline, 2026: Herdline identity and app changes. */
package io.github.erikfrish.herdline.data

import android.content.Context
import android.content.SharedPreferences
import io.github.erikfrish.herdline.data.DEFAULT_EXTRA_KEY_IDS
import io.github.erikfrish.herdline.data.EXTRA_KEYS_LAYOUT
import io.github.erikfrish.herdline.data.migratedExtraKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

enum class ThemeMode { System, Light, Dark }

/** How tightly rows, keys and the header are packed. */
enum class Density { Comfortable, Compact }

/** Colours of inline code, headings and fenced code in chat: follow the accent, the classic editor hues, or Prism's own. Saved by lower-case name; the former "omp" reads as Prism. */
enum class CodeHighlight { Accent, Classic, Prism }

/** What a locked screen shows. Saved by name. */
enum class LockDetail {
    Hidden,
    NamesOnly,
    Full,
    ;

    /** Whether this level may name hosts, nodes and agents. */
    val showsNames: Boolean get() = this == NamesOnly || this == Full
}

/** Launcher icon variants, each an activity alias. [DEFAULT_ICON_VARIANT] is the one the manifest enables. */
enum class IconVariant { Default, Mono, Contrast, Ember, Signal, Pasture, Meadow, Dusk }

/** The black-and-white crook; its alias is the only launcher entry the manifest enables. */
val DEFAULT_ICON_VARIANT = IconVariant.Contrast

/** How the drawer lists tabs: tree, dense rows, cards with a pane map, sideways rails, one flat list across hosts, or an inbox of attention, recent, working and archived sessions. */
enum class DrawerLayout { List, Compact, Cards, Rails, All, Inbox }

/** The drawer's order: Herdr's workspaces and tabs, or each tab's last state change (docs/ordering.md). */
enum class DrawerOrder { Workspace, LastActivity }

/** Which tabs the drawer shows; Ready is every agent tab that is idle or done. */
enum class DrawerShow { All, NeedsYou, Working, Ready }

/** The five choices behind the drawer's View: how its tabs are laid out, in what order and which of them show. */
data class DrawerView(
    val layout: DrawerLayout = DrawerLayout.List,
    val order: DrawerOrder = DrawerOrder.Workspace,
    val show: DrawerShow = DrawerShow.All,
    val hideShells: Boolean = false,
    val hideIdleDone: Boolean = false,
) {
    /** Some tab may be left out: the list then drops empty workspaces and the New tab rows. */
    val narrowing: Boolean get() = show != DrawerShow.All || hideShells || hideIdleDone
    val isDefault: Boolean get() = this == DrawerView()
}

/** A settings page that can go back to its defaults on its own. */
enum class ResetScope { Appearance, Terminal, Layout, Notifications }

/** App preferences, observed by the UI and applied live. */
data class Settings(
    val themeMode: ThemeMode = ThemeMode.System,
    /** An AppPalettes id; an unknown one shows Herdline. */
    val appTheme: String = "herdline",
    /** A TerminalSchemes id, or "" to wear the app theme's own dark scheme. */
    val darkScheme: String = MATCH_THEME,
    /** A TerminalSchemes id, or "" to wear the app theme's own light scheme. */
    val lightScheme: String = MATCH_THEME,
    val font: String = "jetbrains-mono",
    val fontSize: Float = 13f,
    val vibrateOnBell: Boolean = true,
    val keepScreenOn: Boolean = false,
    /** Size of the app's own interface, independent of the terminal [fontSize]. */
    val uiScale: Float = 1f,
    val density: Density = Density.Comfortable,
    /** 0 follows each node's colour; otherwise 1 + an index into NodeColors. */
    val accent: Int = 0,
    val codeHighlight: CodeHighlight = CodeHighlight.Accent,
    val extraKeys: List<String> = DEFAULT_EXTRA_KEY_IDS,
    val showExtraKeys: Boolean = true,
    /** Never edit a host's Herdr config.toml; a missing setting is shown to add by hand instead. */
    val leaveHerdrConfig: Boolean = false,
    val drawerLayout: DrawerLayout = DrawerLayout.List,
    val drawerOrder: DrawerOrder = DrawerOrder.Workspace,
    val drawerShow: DrawerShow = DrawerShow.All,
    /** Hide tabs without an agent from the drawer; a tab that needs you never hides. */
    val hideShells: Boolean = false,
    /** Hide tabs whose agents are all idle or done from the drawer; a tab that needs you never hides. */
    val hideIdleDone: Boolean = false,
    /** A host's own drawer view by node id; a host not here wears the view above. */
    val hostViews: Map<String, DrawerView> = emptyMap(),
    /** Shown + menu entries in their order; see [ComposerMenu] for what always stays. */
    val composerMenu: List<String> = ComposerMenu.DEFAULT,
    /** Legacy preference kept for settings compatibility; title vertical swipes are off by default. */
    val headerGestures: Boolean = false,
    /** Horizontal swipes across Chat, Terminal or the title row to switch between tabs. Off by default. */
    val tabSwipeGestures: Boolean = false,
    val drawerPinned: Boolean = false,
    /** Ticks and buzzes on taps, sends, answers and swipes; the terminal bell has its own [vibrateOnBell]. */
    val haptics: Boolean = true,
    /** The row of tabs under the session header; the header's title and swipes switch tabs without it. */
    val showTabStrip: Boolean = false,
    /** Keyboard suggestions while typing straight into the terminal. */
    val terminalSuggestions: Boolean = false,
    val notifyAttention: Boolean = true,
    val notifyDone: Boolean = true,
    val notifyConnection: Boolean = true,
    /** The foreground card as a live update with every connected agent's counts (Now Bar); never names. */
    val liveActivity: Boolean = true,
    /** Attached card fields (host, counts); privacy still caps them. */
    val notificationFields: List<String> = NotificationFields.DEFAULT,
    val lockDetail: LockDetail = LockDetail.Hidden,
    val iconVariant: IconVariant = DEFAULT_ICON_VARIANT,
) {
    /**
     * These settings with the fields of [scope] back at their defaults and
     * every other field kept. The scopes together cover every field, so the
     * global reset is all of them at once.
     */
    fun restored(scope: ResetScope): Settings = withScopeOf(Settings(), scope)

    /**
     * These settings with the fields of [scope] taken from [source] and every
     * other field kept. [restored] takes them from the defaults; an undo takes
     * them from what the page held before, leaving later changes elsewhere alone.
     */
    fun withScopeOf(source: Settings, scope: ResetScope): Settings = when (scope) {
        ResetScope.Appearance -> copy(
            themeMode = source.themeMode,
            appTheme = source.appTheme,
            uiScale = source.uiScale,
            density = source.density,
            accent = source.accent,
            codeHighlight = source.codeHighlight,
            iconVariant = source.iconVariant,
        )
        ResetScope.Terminal -> copy(
            font = source.font,
            fontSize = source.fontSize,
            darkScheme = source.darkScheme,
            lightScheme = source.lightScheme,
            terminalSuggestions = source.terminalSuggestions,
            vibrateOnBell = source.vibrateOnBell,
            keepScreenOn = source.keepScreenOn,
            extraKeys = source.extraKeys,
            showExtraKeys = source.showExtraKeys,
            leaveHerdrConfig = source.leaveHerdrConfig,
        )
        ResetScope.Layout -> copy(
            drawerLayout = source.drawerLayout,
            drawerOrder = source.drawerOrder,
            drawerShow = source.drawerShow,
            hideShells = source.hideShells,
            hideIdleDone = source.hideIdleDone,
            hostViews = source.hostViews,
            composerMenu = source.composerMenu,
            headerGestures = source.headerGestures,
            tabSwipeGestures = source.tabSwipeGestures,
            drawerPinned = source.drawerPinned,
            haptics = source.haptics,
            showTabStrip = source.showTabStrip,
        )
        ResetScope.Notifications -> copy(
            notifyAttention = source.notifyAttention,
            notifyDone = source.notifyDone,
            notifyConnection = source.notifyConnection,
            liveActivity = source.liveActivity,
            notificationFields = source.notificationFields,
            lockDetail = source.lockDetail,
        )
    }

    companion object {
        val UI_SCALES = 0.85f..1.3f

        /** The terminal scheme sentinel that follows the app theme. */
        const val MATCH_THEME = ""
    }
}

class SettingsStore internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("settings", Context.MODE_PRIVATE))

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings

    private inline fun <reified E : Enum<E>> enumOf(key: String, default: E): E =
        prefs.getString(key, null)?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default

    private fun load(): Settings {
        val d = Settings()
        return Settings(
            themeMode = enumOf("theme_mode", d.themeMode),
            appTheme = prefs.getString("app_theme", null) ?: d.appTheme,
            darkScheme = prefs.getString("dark_scheme", null) ?: d.darkScheme,
            lightScheme = prefs.getString("light_scheme", null) ?: d.lightScheme,
            font = prefs.getString("font", null) ?: d.font,
            fontSize = prefs.getFloat("font_size", d.fontSize),
            vibrateOnBell = prefs.getBoolean("vibrate_on_bell", d.vibrateOnBell),
            keepScreenOn = prefs.getBoolean("keep_screen_on", d.keepScreenOn),
            uiScale = prefs.getFloat("ui_scale", d.uiScale).coerceIn(Settings.UI_SCALES),
            density = enumOf("density", d.density),
            accent = prefs.getInt("accent", d.accent),
            codeHighlight = prefs.getString("code_highlight", null)?.let { saved ->
                if (saved.equals("omp", true)) CodeHighlight.Prism else CodeHighlight.entries.firstOrNull { it.name.equals(saved, true) }
            } ?: d.codeHighlight,
            extraKeys = ids("extra_keys")?.let { saved ->
                // A row saved before the paged panel is read once for it (migratedExtraKeys): an old default takes today's
                // default, any other row is the user's and keeps every key; written back with the layout version, so this runs once.
                if (prefs.getInt("extra_keys_layout", 0) < EXTRA_KEYS_LAYOUT) {
                    migratedExtraKeys(saved).also {
                        prefs.edit().putString("extra_keys", it.joinToString(",")).putInt("extra_keys_layout", EXTRA_KEYS_LAYOUT).apply()
                    }
                } else saved
            } ?: d.extraKeys,
            showExtraKeys = prefs.getBoolean("show_extra_keys", d.showExtraKeys),
            leaveHerdrConfig = prefs.getBoolean("leave_herdr_config", d.leaveHerdrConfig),
            drawerLayout = enumOf("drawer_layout", d.drawerLayout),
            drawerOrder = enumOf("drawer_order", d.drawerOrder),
            drawerShow = enumOf("drawer_show", d.drawerShow),
            hideShells = prefs.getBoolean("hide_shells", d.hideShells),
            hideIdleDone = prefs.getBoolean("hide_idle_done", d.hideIdleDone),
            hostViews = decodeHostViews(prefs.getString("drawer_host_views", null)),
            composerMenu = ComposerMenu.repaired(savedControls(ids("composer_menu"), ids("composer_menu_known"), ComposerMenu.DEFAULT)),
            headerGestures = prefs.getBoolean("header_gestures", d.headerGestures),
            tabSwipeGestures = prefs.getBoolean("tab_swipe_gestures", d.tabSwipeGestures),
            drawerPinned = prefs.getBoolean("drawer_pinned", d.drawerPinned),
            haptics = prefs.getBoolean("haptics", d.haptics),
            showTabStrip = prefs.getBoolean("show_tab_strip", d.showTabStrip),
            terminalSuggestions = prefs.getBoolean("terminal_suggestions", d.terminalSuggestions),
            notifyAttention = prefs.getBoolean("notify_attention", d.notifyAttention),
            notifyDone = prefs.getBoolean("notify_done", d.notifyDone),
            notifyConnection = prefs.getBoolean("notify_connection", d.notifyConnection),
            liveActivity = prefs.getBoolean("live_activity", d.liveActivity),
            notificationFields = ids("notification_fields")?.let(NotificationFields::normalized) ?: d.notificationFields,
            lockDetail = enumOf("lock_detail", d.lockDetail),
            iconVariant = enumOf("icon_variant", d.iconVariant),
        )
    }

    /** A saved id list; an empty string is an empty list, a missing key null. */
    private fun ids(key: String): List<String>? = prefs.getString(key, null)?.split(',')?.filter { it.isNotEmpty() }

    fun update(change: (Settings) -> Settings) {
        // Insert without Enter keeps its route whatever the caller wrote (parent Q-2).
        val next = change(_settings.value).let { it.copy(composerMenu = ComposerMenu.repaired(it.composerMenu), notificationFields = NotificationFields.normalized(it.notificationFields)) }
        prefs.edit()
            .putString("theme_mode", next.themeMode.name)
            .putString("app_theme", next.appTheme)
            .putString("dark_scheme", next.darkScheme)
            .putString("light_scheme", next.lightScheme)
            .putString("font", next.font)
            .putFloat("font_size", next.fontSize)
            .putBoolean("vibrate_on_bell", next.vibrateOnBell)
            .putBoolean("keep_screen_on", next.keepScreenOn)
            .putFloat("ui_scale", next.uiScale.coerceIn(Settings.UI_SCALES))
            .putString("density", next.density.name)
            .putInt("accent", next.accent)
            .putString("code_highlight", next.codeHighlight.name.lowercase())
            .putString("extra_keys", next.extraKeys.joinToString(","))
            .putInt("extra_keys_layout", EXTRA_KEYS_LAYOUT)
            .putBoolean("show_extra_keys", next.showExtraKeys)
            .putBoolean("leave_herdr_config", next.leaveHerdrConfig)
            .putString("drawer_layout", next.drawerLayout.name)
            .putString("drawer_order", next.drawerOrder.name)
            .putString("drawer_show", next.drawerShow.name)
            .putBoolean("hide_shells", next.hideShells)
            .putBoolean("hide_idle_done", next.hideIdleDone)
            .putString("drawer_host_views", encodeHostViews(next.hostViews))
            .putString("composer_menu", next.composerMenu.joinToString(","))
            .putString("composer_menu_known", ComposerMenu.DEFAULT.joinToString(","))
            .putBoolean("terminal_suggestions", next.terminalSuggestions)
            .putBoolean("header_gestures", next.headerGestures)
            .putBoolean("tab_swipe_gestures", next.tabSwipeGestures)
            .putBoolean("drawer_pinned", next.drawerPinned)
            .putBoolean("haptics", next.haptics)
            .putBoolean("show_tab_strip", next.showTabStrip)
            .putBoolean("notify_attention", next.notifyAttention)
            .putBoolean("notify_done", next.notifyDone)
            .putBoolean("notify_connection", next.notifyConnection)
            .putBoolean("live_activity", next.liveActivity)
            .putString("notification_fields", next.notificationFields.joinToString(","))
            .putString("lock_detail", next.lockDetail.name)
            .putString("icon_variant", next.iconVariant.name)
            .apply()
        _settings.value = next
    }

    /**
     * Back to the defaults for everything on the settings screen. The
     * terminal font and colour schemes are reset too; downloaded fonts stay.
     */
    fun reset() = update { Settings() }

    /** Back to the defaults for one settings page only; see [Settings.restored]. */
    fun restore(scope: ResetScope) = update { it.restored(scope) }

    /** Puts one page back as it was in [before], the settings read before [restore]; other pages keep their later changes. */
    fun undoRestore(scope: ResetScope, before: Settings) = update { it.withScopeOf(before, scope) }

    /** A removed host's choices go with it. */
    fun forgetHost(nodeId: String) {
        if (nodeId in _settings.value.hostViews) update { it.copy(hostViews = it.hostViews - nodeId) }
    }

    /** The terminal size last laid out, so a new connection starts close to it. */
    var lastGrid: IntArray
        get() = intArrayOf(prefs.getInt("cols", 80), prefs.getInt("rows", 24), prefs.getInt("cw", 0), prefs.getInt("ch", 0))
        set(value) {
            prefs.edit().putInt("cols", value[0]).putInt("rows", value[1]).putInt("cw", value[2]).putInt("ch", value[3]).apply()
        }
}

/** The per-host views as one JSON object, node id to its view's choices by name. */
internal fun encodeHostViews(views: Map<String, DrawerView>): String = JSONObject().apply {
    for ((id, v) in views) {
        put(id, JSONObject().put("layout", v.layout.name).put("order", v.order.name).put("show", v.show.name)
            .put("hideShells", v.hideShells).put("hideIdleDone", v.hideIdleDone))
    }
}.toString()

/** What [encodeHostViews] wrote; a choice this build does not know is its default, unreadable text no host views. */
internal fun decodeHostViews(text: String?): Map<String, DrawerView> {
    val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
    val d = DrawerView()
    return buildMap {
        for (id in json.keys()) {
            val v = json.optJSONObject(id) ?: continue
            put(id, DrawerView(
                layout = named(v.optString("layout"), d.layout),
                order = named(v.optString("order"), d.order),
                show = named(v.optString("show"), d.show),
                hideShells = v.optBoolean("hideShells", d.hideShells),
                hideIdleDone = v.optBoolean("hideIdleDone", d.hideIdleDone),
            ))
        }
    }
}

private inline fun <reified E : Enum<E>> named(name: String, default: E): E = enumValues<E>().firstOrNull { it.name == name } ?: default
