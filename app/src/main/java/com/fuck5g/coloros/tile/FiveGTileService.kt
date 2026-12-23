package com.fuck5g.coloros.tile

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.fuck5g.coloros.R
import com.fuck5g.coloros.core.FiveGController
import java.util.concurrent.Executors

/**
 * Quick Settings Tile displayed in ColorOS 16/17 dropdown control center.
 * Allows real-time 5G toggling without opening Settings or Developer Options.
 */
class FiveGTileService : TileService() {

    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var isToggling = false

    override fun onStartListening() {
        super.onStartListening()
        if (!isToggling) {
            refreshTileAsync()
        }
    }

    override fun onClick() {
        super.onClick()
        if (isToggling) return
        val tile = qsTile ?: return
        isToggling = true

        val visualActive = tile.state == Tile.STATE_ACTIVE
        applyTileState(tile, !visualActive, subtitleOverride = getString(R.string.tile_switching))

        executor.execute {
            try {
                // Always query the real telephony state before toggling to avoid stale UI state
                val current = FiveGController.query5GState(applicationContext)
                val targetEnable = if (current.success) !current.enabled else !visualActive
                val result = FiveGController.set5GEnabled(applicationContext, targetEnable)

                // Re-query after a brief settle if needed so tile reflects ground truth
                val confirmed = if (result.success) {
                    val verify = FiveGController.query5GState(applicationContext)
                    if (verify.success) verify.enabled else result.enabled
                } else {
                    current.enabled
                }

                mainExecutor.execute {
                    val currentTile = qsTile ?: return@execute
                    if (result.success) {
                        applyTileState(currentTile, confirmed)
                    } else {
                        applyTileState(currentTile, confirmed)
                        Toast.makeText(
                            applicationContext,
                            result.error ?: getString(R.string.tile_toggle_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } finally {
                isToggling = false
            }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshTileAsync() {
        executor.execute {
            if (isToggling) return@execute
            val state = FiveGController.query5GState(applicationContext)
            mainExecutor.execute {
                if (isToggling) return@execute
                val tile = qsTile ?: return@execute
                if (state.success) {
                    applyTileState(tile, state.enabled)
                } else {
                    tile.state = Tile.STATE_INACTIVE
                    tile.label = getString(R.string.tile_label_5g)
                    tile.icon = Icon.createWithResource(this, R.drawable.ic_5g_tile)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        tile.subtitle = getString(R.string.tile_unavailable)
                    }
                    tile.updateTile()
                }
            }
        }
    }

    private fun applyTileState(
        tile: Tile,
        enabled5G: Boolean,
        subtitleOverride: String? = null
    ) {
        tile.state = if (enabled5G) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label_5g)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_5g_tile)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitleOverride ?: if (enabled5G) {
                getString(R.string.tile_status_on)
            } else {
                getString(R.string.tile_status_off)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, FiveGTileService::class.java)
                )
            }
        }
    }
}
