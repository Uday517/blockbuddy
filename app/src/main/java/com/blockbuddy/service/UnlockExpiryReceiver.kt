package com.blockbuddy.service

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.R
import com.blockbuddy.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single-shot AlarmManager receiver that fires ONLY when a temporary Muse unlock grant expires.
 * Immediately prunes the expired grant, clears the live countdown notification, and asks
 * the AccessibilityService to re-check the foreground app.
 */
class UnlockExpiryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val grantId = intent?.getStringExtra(EXTRA_GRANT_ID)
        if (!grantId.isNullOrEmpty()) {
            cancelCountdownNotification(context, grantId)
        }
        BlockBuddyApp.instance.policyStore.pruneExpired()
        BlockBuddyAccessibilityService.getInstance()?.recheckForegroundApp()
    }

    companion object {
        private const val EXTRA_GRANT_ID = "grant_id"
        private const val CHANNEL_ID = "blockbuddy_muse_unlock"

        fun scheduleExpiry(
            context: Context,
            grantId: String,
            expiresAtEpochMs: Long,
            target: String? = null
        ) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, UnlockExpiryReceiver::class.java).apply {
                putExtra(EXTRA_GRANT_ID, grantId)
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

            showCountdownNotification(context, grantId, expiresAtEpochMs, target)
        }

        private fun showCountdownNotification(
            context: Context,
            grantId: String,
            expiresAtEpochMs: Long,
            target: String?
        ) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "Muse Temporary Unlocks",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(channel)
                }

                val displayTarget = resolveLabel(context, target)
                val expiryClock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(expiresAtEpochMs))
                val openAppIntent = PendingIntent.getActivity(
                    context,
                    grantId.hashCode(),
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )

                val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_shield)
                    .setContentTitle("Muse Unlock: $displayTarget")
                    .setContentText("Auto-relocks at $expiryClock")
                    .setWhen(expiresAtEpochMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setSilent(true)
                    .setOngoing(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setContentIntent(openAppIntent)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    builder.setChronometerCountDown(true)
                }

                nm.notify(grantId.hashCode(), builder.build())
            }
        }

        private fun cancelCountdownNotification(context: Context, grantId: String) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(grantId.hashCode())
            }
        }

        private fun resolveLabel(context: Context, target: String?): String {
            if (target.isNullOrBlank()) return "Temporary Access"
            if (target.equals(com.blockbuddy.data.BlockPolicyStore.ANTI_TAMPER_DISARM_TARGET, ignoreCase = true)) {
                return "Anti-Tamper Disarm"
            }
            return runCatching {
                val info = context.packageManager.getApplicationInfo(target, 0)
                context.packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(target)
        }
    }
}
