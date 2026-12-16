package io.github.erikfrish.herdline.service

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.erikfrish.herdline.HerdlineApp
import io.github.erikfrish.herdline.R
import io.github.erikfrish.herdline.data.AppLanguages
import io.github.erikfrish.herdline.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Optional system surface for launchers without promoted notifications. Never starts a connection. */
class AgentTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = (application as HerdlineApp).scope.launch {
            ConnectionService.tileSummary.collect { summary ->
                val tile = qsTile ?: return@collect
                val local = AppLanguages.localized(this@AgentTileService)
                val card = summary?.let { AgentSummaryNotification(local, it) }
                tile.label = local.getString(R.string.app_name)
                tile.subtitle = card?.title ?: local.getString(R.string.agents)
                tile.contentDescription = "${tile.label}, ${tile.subtitle}"
                tile.icon = Icon.createWithResource(this@AgentTileService, card?.icon ?: R.drawable.ic_session_crook)
                tile.state = if (summary?.available == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse((application as HerdlineApp).notifications.openAgents())
        } else {
            startActivityAndCollapse(MainActivity.agentsIntent(this))
        }
    }
}
