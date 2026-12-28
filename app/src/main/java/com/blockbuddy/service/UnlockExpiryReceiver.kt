package com.blockbuddy.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.blockbuddy.BlockBuddyApp

/**
 * Single-shot AlarmManager receiver that fires ONLY when a temporary Muse unlock grant expires.
 * Immediately prunes the expired grant and asks the AccessibilityService to re-check the foreground app.
 */
class UnlockExpiryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        BlockBuddyApp.instance.policyStore.pruneExpired()
        BlockBuddyAccessibilityService.getInstance()?.recheckForegroundApp()
    }

    companion object {
        fun scheduleExpiry(context: Context, grantId: String, expiresAtEpochMs: Long) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, UnlockExpiryReceiver::class.java).apply {
                putExtra("grant_id", grantId)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                grantId.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        expiresAtEpochMs + 500L,
                        pendingIntent
                    )
                } else {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        expiresAtEpochMs + 500L,
                        pendingIntent
                    )
                }
            } catch (_: SecurityException) {
                alarmManager.set(AlarmManager.RTC_WAKEUP, expiresAtEpochMs + 500L, pendingIntent)
            }
        }
    }
}
