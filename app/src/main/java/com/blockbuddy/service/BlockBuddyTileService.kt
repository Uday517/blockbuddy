package com.blockbuddy.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.ui.MainActivity

/**
 * Android Quick Settings Tile showing live BlockBuddy Fortress status right in the shade.
 * Zero background overhead — Android only invokes onStartListening() when the user pulls down QS.
 */
class BlockBuddyTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val app = BlockBuddyApp.instance
        val snap = app.policyStore.currentSnapshot()
        val anyLock = app.blockEngine.isAnyScheduleOrTimerActive(snap)
        val vpnOn = BlockBuddyVpnService.isRunning.get()
        val accOn = BlockBuddyAccessibilityService.isServiceRunning()

        tile.state = if (vpnOn && accOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "BlockBuddy"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !vpnOn || !accOn -> "Setup Needed"
                anyLock -> "Locked • Muse Only"
                else -> "18+ Shield Active"
            }
        }
        tile.updateTile()
    }
}
