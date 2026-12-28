package com.blockbuddy.security

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

class BlockBuddyDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return "BlockBuddy permanent 18+ shield and active focus schedules are protected. Disabling Device Admin removes uninstall protection."
    }
}
