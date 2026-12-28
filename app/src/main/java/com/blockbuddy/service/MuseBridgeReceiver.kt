package com.blockbuddy.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.model.UnlockRejectionReason
import com.blockbuddy.security.MuseCrypto
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fully local IPC bridge for external AI assistants (such as Muse, Termux agents, or Tasker+AI).
 *
 * Action: `com.blockbuddy.action.MUSE_UNLOCK`
 * Required extras:
 *  - `target` (String): Android package name (e.g. "com.twitter.android") or domain (e.g. "x.com")
 *  - `target_type` (String): "APP" or "DOMAIN" (auto-detected if omitted)
 *  - `duration_minutes` (Int): 1..maxUnlockMinutes
 *  - `timestamp` (Long): Unix epoch seconds (must be within ±120s)
 *  - `nonce` (String): Unique single-use string (>= 6 chars)
 *  - `signature` (String): HMAC-SHA256 hex of "$target|$duration_minutes|$timestamp|$nonce" using Muse shared secret
 * Optional extras:
 *  - `reason` (String): Why Muse was convinced
 *  - `assistant_name` (String): Defaults to "Muse"
 *  - `launch_after` (Boolean): If true and target is an APP, launches the app immediately after unlocking
 */
class MuseBridgeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val app = BlockBuddyApp.instance
        val store = app.policyStore

        when (action) {
            ACTION_MUSE_UNLOCK -> handleUnlockRequest(context, intent, app)
            ACTION_MUSE_STATUS -> handleStatusRequest(context, app)
        }
    }

    private fun handleUnlockRequest(context: Context, intent: Intent, app: BlockBuddyApp) {
        val target = intent.getStringExtra(EXTRA_TARGET)?.trim().orEmpty()
        val durationMinutes = intent.getIntExtra(EXTRA_DURATION_MINUTES, 0)
        val timestampSec = intent.getLongExtra(EXTRA_TIMESTAMP, 0L)
        val nonce = intent.getStringExtra(EXTRA_NONCE)?.trim().orEmpty()
        val signature = intent.getStringExtra(EXTRA_SIGNATURE)?.trim().orEmpty()
        val reason = intent.getStringExtra(EXTRA_REASON)?.trim().orEmpty().ifBlank { "Approved by Muse" }
        val assistantName = intent.getStringExtra(EXTRA_ASSISTANT_NAME)?.trim().orEmpty().ifBlank { "Muse" }
        val launchAfter = intent.getBooleanExtra(EXTRA_LAUNCH_AFTER, true)

        val targetType = when (intent.getStringExtra(EXTRA_TARGET_TYPE)?.uppercase()) {
            "APP" -> TargetType.APP
            "DOMAIN" -> TargetType.DOMAIN
            else -> if (target.contains('.') && !target.startsWith("com.") && !target.startsWith("org.") && !target.startsWith("net.")) {
                TargetType.DOMAIN
            } else if (context.packageManager.getLaunchIntentForPackage(target) != null) {
                TargetType.APP
            } else {
                TargetType.DOMAIN
            }
        }

        val config = app.policyStore.currentSnapshot().museConfig

        // Optional trusted package enforcement if configured
        val callerPkg = intent.getStringExtra(EXTRA_CALLER_PACKAGE)
        if (config.trustedAssistantPackages.isNotEmpty() &&
            (callerPkg == null || !config.trustedAssistantPackages.contains(callerPkg))
        ) {
            sendResult(context, false, UnlockRejectionReason.UNTRUSTED_CALLER.name, "Caller package not in trusted Muse list", target)
            return
        }

        // Verify HMAC-SHA256 signature + timestamp + nonce
        when (MuseCrypto.verify(config.sharedSecretHex, target, durationMinutes, timestampSec, nonce, signature)) {
            MuseCrypto.VerificationStatus.EXPIRED_TIMESTAMP -> {
                sendResult(context, false, UnlockRejectionReason.EXPIRED_TIMESTAMP.name, "Timestamp outside ±120s window", target)
                return
            }
            MuseCrypto.VerificationStatus.REPLAYED_NONCE -> {
                sendResult(context, false, UnlockRejectionReason.REPLAYED_NONCE.name, "Nonce already used", target)
                return
            }
            MuseCrypto.VerificationStatus.INVALID_SIGNATURE -> {
                sendResult(context, false, UnlockRejectionReason.INVALID_SIGNATURE.name, "Invalid Muse HMAC-SHA256 signature", target)
                return
            }
            MuseCrypto.VerificationStatus.VALID -> Unit
        }

        when (val result = app.policyStore.grantMuseUnlock(
            target = target,
            targetType = targetType,
            durationMinutes = durationMinutes,
            grantedBy = "$assistantName (External IPC)",
            reason = reason
        )) {
            is UnlockGrantResult.Granted -> {
                UnlockExpiryReceiver.scheduleExpiry(context, result.grant.id, result.grant.expiresAtEpochMs)
                sendResult(
                    context = context,
                    approved = true,
                    code = "GRANTED",
                    message = "Unlocked $target for $durationMinutes minutes",
                    target = target,
                    expiresAtMs = result.grant.expiresAtEpochMs
                )
                if (launchAfter && targetType == TargetType.APP) {
                    context.packageManager.getLaunchIntentForPackage(target)?.let { launch ->
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                    }
                }
            }
            is UnlockGrantResult.Rejected -> {
                sendResult(context, false, result.reason.name, result.message, target)
            }
        }
    }

    private fun handleStatusRequest(context: Context, app: BlockBuddyApp) {
        val snapshot = app.policyStore.currentSnapshot()
        val now = System.currentTimeMillis()
        val payload = JSONObject().apply {
            put("permanent_18_plus_active", true)
            put("any_lock_active", app.blockEngine.isAnyScheduleOrTimerActive(snapshot, now))
            put("active_grants", JSONArray().apply {
                snapshot.grants.filter { it.expiresAtEpochMs > now }.forEach { g ->
                    put(JSONObject().apply {
                        put("target", g.target)
                        put("type", g.targetType.name)
                        put("expires_at_ms", g.expiresAtEpochMs)
                    })
                }
            })
        }
        val reply = Intent(ACTION_MUSE_STATUS_RESULT).apply {
            putExtra("status_json", payload.toString())
        }
        context.sendBroadcast(reply)
    }

    private fun sendResult(
        context: Context,
        approved: Boolean,
        code: String,
        message: String,
        target: String,
        expiresAtMs: Long = 0L
    ) {
        val reply = Intent(ACTION_MUSE_UNLOCK_RESULT).apply {
            putExtra("approved", approved)
            putExtra("code", code)
            putExtra("message", message)
            putExtra("target", target)
            putExtra("expires_at_ms", expiresAtMs)
        }
        context.sendBroadcast(reply)
    }

    companion object {
        const val ACTION_MUSE_UNLOCK = "com.blockbuddy.action.MUSE_UNLOCK"
        const val ACTION_MUSE_UNLOCK_RESULT = "com.blockbuddy.action.MUSE_UNLOCK_RESULT"
        const val ACTION_MUSE_STATUS = "com.blockbuddy.action.MUSE_STATUS"
        const val ACTION_MUSE_STATUS_RESULT = "com.blockbuddy.action.MUSE_STATUS_RESULT"

        const val EXTRA_TARGET = "target"
        const val EXTRA_TARGET_TYPE = "target_type"
        const val EXTRA_DURATION_MINUTES = "duration_minutes"
        const val EXTRA_TIMESTAMP = "timestamp"
        const val EXTRA_NONCE = "nonce"
        const val EXTRA_SIGNATURE = "signature"
        const val EXTRA_REASON = "reason"
        const val EXTRA_ASSISTANT_NAME = "assistant_name"
        const val EXTRA_LAUNCH_AFTER = "launch_after"
        const val EXTRA_CALLER_PACKAGE = "caller_package"
    }
}
