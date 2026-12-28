package com.blockbuddy.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/**
 * Automatically restarts the local DNS-only VPN shield on device boot if VPN consent was already granted.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            if (VpnService.prepare(context) == null) {
                BlockBuddyVpnService.start(context)
            }
        }
    }
}
