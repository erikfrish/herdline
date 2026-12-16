package io.github.erikfrish.herdline.ui.places

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.drawableRes
import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.MainActivity

/**
 * Launcher shortcuts the user pins by hand from a host's or workspace's menu. A shortcut names a host by its saved id and
 * a workspace by its Herdr id and name: never an address, user, key or password, and nothing is ever suggested or pinned
 * on its own. The target may be gone when the shortcut is used, so [pickSpace] falls back and [staleShortcutIds] retires it.
 */
internal data class ShortcutLink(val spaceId: String?, val spaceLabel: String?) {
    companion object {
        const val ACTION = "io.github.erikfrish.herdline.OPEN_SHORTCUT"
        const val EXTRA_SPACE = "shortcut_space"
        const val EXTRA_SPACE_LABEL = "shortcut_space_label"

        /** The link a launching [intent] carries; null for a launch that is not a shortcut. */
        fun read(intent: Intent): ShortcutLink? =
            if (intent.action == ACTION) {
                ShortcutLink(intent.getStringExtra(EXTRA_SPACE)?.takeIf { it.isNotEmpty() }, intent.getStringExtra(EXTRA_SPACE_LABEL))
            } else {
                null
            }
    }
}

private const val ID_PREFIX = "herdline."

internal fun hostShortcutId(nodeId: String) = "${ID_PREFIX}host.$nodeId"

internal fun spaceShortcutId(nodeId: String, spaceId: String) = "${ID_PREFIX}space.$nodeId.$spaceId"

/** The pinned shortcut ids whose host is no longer saved. */
internal fun staleShortcutIds(pinned: Collection<String>, nodeIds: Set<String>): List<String> = pinned.filter { id ->
    val rest = id.removePrefix(ID_PREFIX).takeIf { it != id } ?: return@filter false
    val node = when {
        rest.startsWith("host.") -> rest.removePrefix("host.")
        rest.startsWith("space.") -> rest.removePrefix("space.").substringBefore('.')
        else -> return@filter false
    }
    node !in nodeIds
}

/** The workspace a shortcut means: by its id, else the one workspace with the saved name; null when neither is there. */
internal fun pickSpace(spaces: List<PlaceSpace>, id: String?, label: String?): PlaceSpace? =
    spaces.firstOrNull { it.id == id } ?: label?.takeIf { it.isNotBlank() }?.let { name -> spaces.filter { it.label == name }.singleOrNull() }

/** The tab and pane that opening [space] shows: the focused tab, else the first with a pane. */
internal fun spaceEntry(space: PlaceSpace): Pair<PlaceTab, PlacePane>? {
    val tab = (space.tabs.firstOrNull { it.focused && it.entry != null } ?: space.tabs.firstOrNull { it.entry != null }) ?: return null
    return tab to tab.entry!!
}

internal fun canPinShortcut(context: Context): Boolean = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

/** Asks the launcher to pin [node] (or, with [space], that workspace of it); the system asks the user to confirm. */
internal fun requestShortcut(context: Context, node: Node, space: PlaceSpace?): Boolean {
    val intent = MainActivity.intent(context, node.id, null)
        .setAction(ShortcutLink.ACTION)
        .apply {
            if (space != null) putExtra(ShortcutLink.EXTRA_SPACE, space.id).putExtra(ShortcutLink.EXTRA_SPACE_LABEL, space.label)
        }
    // Node.title falls back to the SSH address. Never export that fallback to the launcher.
    val hostLabel = node.name.ifBlank { context.getString(R.string.app_name) }
    val label = space?.label?.ifBlank { null } ?: hostLabel
    val variant = (context.applicationContext as HerdlineApp).settings.settings.value.iconVariant
    val info = ShortcutInfoCompat.Builder(context, if (space == null) hostShortcutId(node.id) else spaceShortcutId(node.id, space.id))
        .setShortLabel(label)
        .setLongLabel(if (space == null) label else context.getString(R.string.shortcut_long_label, label, hostLabel))
        .setIcon(IconCompat.createWithResource(context, variant.drawableRes))
        .setIntent(intent)
        .build()
    return ShortcutManagerCompat.requestPinShortcut(context, info, null)
}

/** Disables pinned shortcuts whose host was deleted, so the launcher shows them greyed out with a reason. */
internal fun retireStaleShortcuts(context: Context, nodeIds: Set<String>) {
    val pinned = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED).map { it.id }
    val stale = staleShortcutIds(pinned, nodeIds)
    if (stale.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, stale, context.getString(R.string.shortcut_host_gone))
}
