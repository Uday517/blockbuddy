package com.blockbuddy.service

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.R
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.ui.BlockOverlayActivity
import com.blockbuddy.ui.MainActivity
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * 100% Event-driven, zero-polling AccessibilityService.
 *
 * Enhancements:
 * - Multi-window / split-screen aware (checks both event package and active window root package).
 * - Zero overhead on non-browser content changes (immediate fast-path return).
 * - Watches the user's linked Muse app ONLY when a single-use unlock challenge is active (0% idle cost).
 * - Hardened Anti-Tamper Settings Guard: blocks Force Stop, Uninstall, Clear Data,
 *   Accessibility disable, Device Admin disable, VPN disconnect, Private DNS, Date & Time clock
 *   tampering, and browser internal flags (chrome://flags, about:config).
 * - Records real-time stats to StatsTracker with zero disk I/O.
 */
class BlockBuddyAccessibilityService : AccessibilityService() {

    @Volatile
    private var currentForegroundPackage: String = ""

    private var lastBrowserScanElapsedMs: Long = 0L
    private var lastMuseScanElapsedMs: Long = 0L
    private var lastBlockedOverlayElapsedMs: Long = 0L
    private var lastInspectedUrl: String = ""
    private var packageInstallReceiver: BroadcastReceiver? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        promoteToSilentForeground()
        PrivateDnsGuardian.startMonitoring(this)
        BrowserUrlExtractor.refreshInstalledBrowsers(this)
        registerPackageInstallReceiver()
    }

    override fun onDestroy() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        unregisterPackageInstallReceiver()
        PrivateDnsGuardian.stopMonitoring(this)
        instanceRef = WeakReference(null)
        super.onDestroy()
    }

    /**
     * Promotes this AccessibilityService to a silent, zero-CPU foreground service so OEM
     * Recents killers (like Xiaomi HyperOS SwipeUpClean) cannot kill the shield when the user
     * swipes the app away — without needing any VPN or showing a VPN status bar icon.
     */
    private fun promoteToSilentForeground() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    SHIELD_CHANNEL_ID,
                    "BlockBuddy Shield",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
            val launchIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE
            )
            val notification: Notification = NotificationCompat.Builder(this, SHIELD_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_shield)
                .setContentTitle("Focus Shield Active")
                .setContentText("Event-driven • 0% polling • Swipe-safe")
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setContentIntent(launchIntent)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    SHIELD_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(SHIELD_NOTIFICATION_ID, notification)
            }
        }
    }

    private fun registerPackageInstallReceiver() {
        if (packageInstallReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                BrowserUrlExtractor.refreshInstalledBrowsers(context)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        packageInstallReceiver = receiver
    }

    private fun unregisterPackageInstallReceiver() {
        packageInstallReceiver?.let {
            runCatching { unregisterReceiver(it) }
        }
        packageInstallReceiver = null
    }

    override fun onInterrupt() {
        // Required override; no-op
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return

        val eventType = event.eventType

        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (isNotificationOrOverlayEvent(event)) return

            val decision = checkAppAndAntiTamper(pkg, event)
            if (decision) return

            if (pkg != currentForegroundPackage) {
                // Reset cooldown on app switch so reopening a blocked app immediately blocks instantly
                lastBlockedOverlayElapsedMs = 0L
                currentForegroundPackage = pkg
                lastInspectedUrl = ""
            }

            // Only perform split-screen rootInActiveWindow Binder IPC when a lock is actually active
            val app = BlockBuddyApp.instance
            if (app.blockEngine.isAnyScheduleOrTimerActive(app.policyStore.currentSnapshot())) {
                val rootPkg = rootInActiveWindow?.packageName?.toString()
                if (!rootPkg.isNullOrEmpty() && rootPkg != pkg && rootPkg != packageName) {
                    checkAppAndAntiTamper(rootPkg, event = null)
                }
            }

            if (BrowserUrlExtractor.isBrowserPackage(pkg)) {
                inspectBrowserUrl(pkg, force = true)
            } else {
                checkMuseAppVerdictIfPending(pkg)
            }
            return
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // Fast O(1) ~100ns app check closes Recents/gesture-resume bypass where
            // OEMs (e.g. HyperOS/MIUI) skip emitting TYPE_WINDOW_STATE_CHANGED.
            val app = BlockBuddyApp.instance
            val decision = app.blockEngine.evaluateApp(pkg, app.policyStore.currentSnapshot())
            if (decision !is BlockDecision.Allowed && decision !is BlockDecision.AllowedByMuseGrant) {
                // Only block if this package is actually the foreground application window
                // (never interrupt the user for floating/heads-up notifications or toasts).
                if (!isForegroundApplicationWindow(event, pkg)) return
                if (pkg != currentForegroundPackage) {
                    lastBlockedOverlayElapsedMs = 0L
                    currentForegroundPackage = pkg
                    lastInspectedUrl = ""
                }
                if (decision is BlockDecision.BlockedPermanentAdult) {
                    app.statsTracker.recordAdultBlocked()
                } else {
                    app.statsTracker.recordAppBlocked()
                }
                enforceBlock(decision, isBrowser = false)
                return
            }

            if (pkg != currentForegroundPackage && !isNotificationOrOverlayEvent(event)) {
                lastBlockedOverlayElapsedMs = 0L
                currentForegroundPackage = pkg
                lastInspectedUrl = ""
            }

            if (BrowserUrlExtractor.isBrowserPackage(pkg)) {
                inspectBrowserUrl(pkg, force = false)
            } else if (pkg == SETTINGS_PACKAGE || pkg == PACKAGE_INSTALLER) {
                checkSettingsAntiTamper()
            } else {
                checkMuseAppVerdictIfPending(pkg)
            }
        }
    }

    fun recheckForegroundApp() {
        val pkg = rootInActiveWindow?.packageName?.toString()
            ?.takeIf { it.isNotEmpty() && it != packageName }
            ?: currentForegroundPackage
        if (pkg.isNotEmpty() && pkg != packageName) {
            checkAppAndAntiTamper(pkg, event = null)
            if (BrowserUrlExtractor.isBrowserPackage(pkg)) {
                inspectBrowserUrl(pkg, force = true)
            }
        }
    }

    private fun checkAppAndAntiTamper(pkg: String, event: AccessibilityEvent?): Boolean {
        val app = BlockBuddyApp.instance
        val snapshot = app.policyStore.currentSnapshot()

        val decision = app.blockEngine.evaluateApp(pkg, snapshot)
        if (decision !is BlockDecision.Allowed && decision !is BlockDecision.AllowedByMuseGrant) {
            // Verify this blocked app is actually the active foreground app window,
            // NOT a floating/heads-up notification or toast from a blocked app.
            if (!isForegroundApplicationWindow(event, pkg)) return false

            if (pkg != currentForegroundPackage) {
                lastBlockedOverlayElapsedMs = 0L
                currentForegroundPackage = pkg
                lastInspectedUrl = ""
            }
            if (decision is BlockDecision.BlockedPermanentAdult) {
                app.statsTracker.recordAdultBlocked()
            } else {
                app.statsTracker.recordAppBlocked()
            }
            enforceBlock(decision, isBrowser = false)
            return true
        }

        if (pkg == SETTINGS_PACKAGE || pkg == PACKAGE_INSTALLER) {
            checkSettingsAntiTamper()
        }
        return false
    }

    private fun isNotificationOrOverlayEvent(event: AccessibilityEvent): Boolean {
        val cls = event.className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        return cls.contains("notification") || cls.contains("toast")
    }

    /**
     * Returns true ONLY if [pkg] is the actual active foreground application window.
     * Filters out floating/heads-up notifications, toasts, and system overlays from blocked apps
     * so notifications never interrupt the user with a full-screen block banner.
     *
     * Note: Only called after O(1) evaluateApp() already says Blocked (0 overhead for allowed apps).
     */
    private fun isForegroundApplicationWindow(event: AccessibilityEvent?, pkg: String): Boolean {
        if (event != null) {
            if (isNotificationOrOverlayEvent(event)) return false
            val winType = runCatching { event.source?.window?.type }.getOrNull()
            if (winType != null && winType != AccessibilityWindowInfo.TYPE_APPLICATION) {
                return false
            }
        }
        val activeRootPkg = rootInActiveWindow?.packageName?.toString()
        if (!activeRootPkg.isNullOrEmpty() && activeRootPkg != pkg) {
            return false
        }
        return true
    }

    private fun inspectBrowserUrl(pkg: String, force: Boolean) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!force && nowElapsed - lastBrowserScanElapsedMs < BROWSER_SCAN_DEBOUNCE_MS) {
            return
        }
        lastBrowserScanElapsedMs = nowElapsed

        val root = rootInActiveWindow ?: return
        val extractedUrl = BrowserUrlExtractor.extractUrl(root, pkg) ?: return
        if (!force && extractedUrl == lastInspectedUrl) return
        lastInspectedUrl = extractedUrl

        val app = BlockBuddyApp.instance
        val snapshot = app.policyStore.currentSnapshot()

        // Block browser internal config/DoH-bypass pages when Anti-Tamper is armed
        val lowerUrl = extractedUrl.lowercase(Locale.ROOT)
        if (snapshot.museConfig.antiTamperArmed &&
            (lowerUrl.startsWith("chrome://flags") || lowerUrl.startsWith("about:config") ||
                lowerUrl.startsWith("chrome://net-internals") || lowerUrl.startsWith("brave://flags"))
        ) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return
        }

        val decision = app.blockEngine.evaluateDomainOrUrl(
            rawUrlOrDomain = extractedUrl,
            snapshot = snapshot
        )

        if (decision !is BlockDecision.Allowed && decision !is BlockDecision.AllowedByMuseGrant) {
            if (decision is BlockDecision.BlockedPermanentAdult) {
                app.statsTracker.recordAdultBlocked()
            } else {
                app.statsTracker.recordSiteBlocked()
            }
            enforceBlock(decision, isBrowser = true)
        }
    }

    private fun checkSettingsAntiTamper() {
        val app = BlockBuddyApp.instance
        val snapshot = app.policyStore.currentSnapshot()
        if (!snapshot.museConfig.antiTamperArmed) return
        if (app.policyStore.isAntiTamperTemporarilyDisarmed()) return

        val root = rootInActiveWindow ?: return
        val visibleText = collectShallowText(root, maxNodes = 48).lowercase(Locale.ROOT)
        if (visibleText.isEmpty()) return

        val touchesBlockBuddy = visibleText.contains("blockbuddy") ||
            visibleText.contains("blockbuddy shield") ||
            visibleText.contains("blockbuddy dns") ||
            visibleText.contains("system guard")

        val isTamperAttempt =
            (touchesBlockBuddy && (
                visibleText.contains("force stop") ||
                    visibleText.contains("uninstall") ||
                    visibleText.contains("deactivate") ||
                    visibleText.contains("device admin") ||
                    visibleText.contains("clear storage") ||
                    visibleText.contains("clear data") ||
                    visibleText.contains("use blockbuddy") ||
                    visibleText.contains("disconnect") ||
                    visibleText.contains("forget vpn") ||
                    visibleText.contains("delete vpn")
                )) ||
                visibleText.contains("private dns") ||
                (visibleText.contains("set time automatically") && visibleText.contains("date")) ||
                (visibleText.contains("set time") && visibleText.contains("time zone"))

        if (isTamperAttempt) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    private fun collectShallowText(root: AccessibilityNodeInfo, maxNodes: Int): String {
        val sb = StringBuilder(256)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty() && count < maxNodes) {
            val node = queue.removeFirst()
            count++
            node.text?.let {
                if (it.isNotBlank()) sb.append(it).append(' ')
            }
            node.contentDescription?.let {
                if (it.isNotBlank()) sb.append(it).append(' ')
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return sb.toString()
    }

    private fun enforceBlock(decision: BlockDecision, isBrowser: Boolean) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastBlockedOverlayElapsedMs < OVERLAY_COOLDOWN_MS) return
        lastBlockedOverlayElapsedMs = nowElapsed

        val intent = Intent(this, BlockOverlayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
            when (decision) {
                is BlockDecision.BlockedPermanentAdult -> {
                    putExtra(BlockOverlayActivity.EXTRA_TARGET, decision.target)
                    putExtra(BlockOverlayActivity.EXTRA_TARGET_TYPE, TargetType.DOMAIN.name)
                    putExtra(BlockOverlayActivity.EXTRA_IS_PERMANENT_ADULT, true)
                    putExtra(BlockOverlayActivity.EXTRA_REASON_TITLE, "Safe Browsing Shield")
                    putExtra(
                        BlockOverlayActivity.EXTRA_REASON_DETAIL,
                        "Restricted content is permanently blocked indefinitely. No schedules, no toggles, and no AI unlocks."
                    )
                }
                is BlockDecision.BlockedBySchedule -> {
                    putExtra(BlockOverlayActivity.EXTRA_TARGET, decision.target)
                    putExtra(BlockOverlayActivity.EXTRA_TARGET_TYPE, decision.targetType.name)
                    putExtra(BlockOverlayActivity.EXTRA_IS_PERMANENT_ADULT, false)
                    putExtra(BlockOverlayActivity.EXTRA_REASON_TITLE, decision.scheduleName)
                    putExtra(
                        BlockOverlayActivity.EXTRA_REASON_DETAIL,
                        "Blocked during active schedule (${decision.windowLabel}). Convince Muse to trigger a temporary unlock."
                    )
                }
                is BlockDecision.BlockedByTimer -> {
                    putExtra(BlockOverlayActivity.EXTRA_TARGET, decision.target)
                    putExtra(BlockOverlayActivity.EXTRA_TARGET_TYPE, decision.targetType.name)
                    putExtra(BlockOverlayActivity.EXTRA_IS_PERMANENT_ADULT, false)
                    putExtra(BlockOverlayActivity.EXTRA_REASON_TITLE, decision.timerName)
                    val minsLeft = ((decision.endEpochMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1)
                    putExtra(
                        BlockOverlayActivity.EXTRA_REASON_DETAIL,
                        "Focus timer active (${minsLeft}m remaining). Convince Muse to trigger a temporary unlock."
                    )
                }
                else -> return
            }
        }
        // If Display-Over-Other-Apps is granted, startActivity bypasses Android's 5s Home-button
        // BAL delay and snaps the shield over the app in <30ms. Otherwise, kick the blocked app
        // to Home immediately (<20ms) so the user cannot interact with it while the banner opens.
        val canDrawOverlays = Settings.canDrawOverlays(this)
        if (!canDrawOverlays && !isBrowser) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
        startActivity(intent)
        if (isBrowser) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    /**
     * Watches the user's linked Muse app ONLY when a single-use challenge is active.
     * Skips EditText input fields so the user cannot self-type the approval token.
     */
    private fun checkMuseAppVerdictIfPending(pkg: String) {
        val app = BlockBuddyApp.instance
        val challenge = app.policyStore.getActiveChallenge() ?: return
        val museConfig = app.policyStore.currentSnapshot().museConfig
        val linkedMusePkg = museConfig.museAppPackage
        if (linkedMusePkg.isBlank() || pkg != linkedMusePkg) return

        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed - lastMuseScanElapsedMs < 350L) return
        lastMuseScanElapsedMs = nowElapsed

        val root = rootInActiveWindow ?: return
        val nonInputTexts = collectNonEditableTexts(root, maxNodes = 500)
        val approvedMins = MuseAppVerdictParser.extractApprovedMinutes(
            screenTextNodes = nonInputTexts,
            expectedCode = challenge.code,
            maxMinutes = museConfig.maxUnlockMinutes
        ) ?: return

        val res = app.policyStore.consumeMuseChallenge(
            expectedCode = challenge.code,
            durationMinutes = approvedMins,
            source = "Muse App ($linkedMusePkg)"
        )

        if (res is UnlockGrantResult.Granted) {
            UnlockExpiryReceiver.scheduleExpiry(this, res.grant.id, res.grant.expiresAtEpochMs, res.grant.target)
            Toast.makeText(
                this,
                "Muse unlocked ${res.grant.target} for ${approvedMins}m!",
                Toast.LENGTH_LONG
            ).show()
            if (res.grant.targetType == TargetType.APP &&
                !res.grant.target.equals(com.blockbuddy.data.BlockPolicyStore.ANTI_TAMPER_DISARM_TARGET, ignoreCase = true)
            ) {
                packageManager.getLaunchIntentForPackage(res.grant.target)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launch)
                }
            }
        }
    }

    private fun collectNonEditableTexts(root: AccessibilityNodeInfo, maxNodes: Int): List<String> {
        val result = ArrayList<String>(64)
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < maxNodes) {
            val node = stack.removeLast()
            visited++
            val cls = node.className?.toString().orEmpty()
            val isInputField = node.isEditable || cls.endsWith("EditText")
            if (!isInputField) {
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { result.add(it) }
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { desc ->
                    if (result.lastOrNull() != desc) result.add(desc)
                }
            }
            // Push children left-to-right so LIFO stack visits bottom-most (newest) chat messages first
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
        }
        result.reverse()
        return result
    }

    companion object {
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val PACKAGE_INSTALLER = "com.google.android.packageinstaller"
        private const val BROWSER_SCAN_DEBOUNCE_MS = 250L
        private const val OVERLAY_COOLDOWN_MS = 600L
        private const val SHIELD_CHANNEL_ID = "blockbuddy_focus_shield"
        private const val SHIELD_NOTIFICATION_ID = 1002

        @Volatile
        private var instanceRef: WeakReference<BlockBuddyAccessibilityService?> = WeakReference(null)

        fun getInstance(): BlockBuddyAccessibilityService? = instanceRef.get()
        fun isServiceRunning(): Boolean = instanceRef.get() != null
    }
}
