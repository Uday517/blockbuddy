package com.blockbuddy.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.model.TargetType
import com.blockbuddy.ui.BlockOverlayActivity
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * 100% Event-driven, zero-polling AccessibilityService.
 *
 * Battery guarantees:
 * - Zero background loops, zero Handler.postDelayed polling, zero wake locks.
 * - Ignores TYPE_WINDOW_CONTENT_CHANGED for all non-browser apps (0ms overhead).
 * - Uses AtomicReference policy snapshot (0 disk I/O on hot path).
 * - Debounces browser URL bar inspection (250ms) to avoid redundant scans during page loads.
 */
class BlockBuddyAccessibilityService : AccessibilityService() {

    @Volatile
    private var currentForegroundPackage: String = ""

    private var lastBrowserScanElapsedMs: Long = 0L
    private var lastBlockedOverlayElapsedMs: Long = 0L
    private var lastInspectedUrl: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
    }

    override fun onDestroy() {
        instanceRef = WeakReference(null)
        super.onDestroy()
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
            currentForegroundPackage = pkg
            lastInspectedUrl = ""
            checkAppAndAntiTamper(pkg)
            if (BrowserUrlExtractor.isBrowserPackage(pkg)) {
                inspectBrowserUrl(pkg, force = true)
            }
            return
        }

        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // Fast-path exit for all non-browser apps (and Settings when anti-tamper is armed)
            if (BrowserUrlExtractor.isBrowserPackage(pkg)) {
                inspectBrowserUrl(pkg, force = false)
            } else if (pkg == SETTINGS_PACKAGE) {
                checkSettingsAntiTamper()
            }
        }
    }

    /**
     * Called by [UnlockExpiryReceiver] the exact moment a temporary Muse unlock expires.
     */
    fun recheckForegroundApp() {
        val pkg = currentForegroundPackage
        if (pkg.isNotEmpty() && pkg != packageName) {
            checkAppAndAntiTamper(pkg)
            if (BrowserUrlExtractor.isBrowserPackage(pkg)) {
                inspectBrowserUrl(pkg, force = true)
            }
        }
    }

    private fun checkAppAndAntiTamper(pkg: String) {
        val app = BlockBuddyApp.instance
        val snapshot = app.policyStore.currentSnapshot()

        val decision = app.blockEngine.evaluateApp(pkg, snapshot)
        if (decision !is BlockDecision.Allowed && decision !is BlockDecision.AllowedByMuseGrant) {
            enforceBlock(decision, isBrowser = false)
            return
        }

        if (pkg == SETTINGS_PACKAGE) {
            checkSettingsAntiTamper()
        }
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
        val decision = app.blockEngine.evaluateDomainOrUrl(
            rawUrlOrDomain = extractedUrl,
            snapshot = app.policyStore.currentSnapshot()
        )

        if (decision !is BlockDecision.Allowed && decision !is BlockDecision.AllowedByMuseGrant) {
            enforceBlock(decision, isBrowser = true)
        }
    }

    private fun checkSettingsAntiTamper() {
        val app = BlockBuddyApp.instance
        val snapshot = app.policyStore.currentSnapshot()
        if (!snapshot.museConfig.antiTamperArmed) return

        val root = rootInActiveWindow ?: return
        val visibleText = collectShallowText(root, maxNodes = 40).lowercase(Locale.ROOT)
        if (visibleText.isEmpty()) return

        val touchesBlockBuddy = visibleText.contains("blockbuddy") ||
            visibleText.contains("blockbuddy shield") ||
            visibleText.contains("blockbuddy dns")

        val isDangerousScreen =
            (touchesBlockBuddy && (
                visibleText.contains("force stop") ||
                    visibleText.contains("uninstall") ||
                    visibleText.contains("deactivate") ||
                    visibleText.contains("use blockbuddy") ||
                    visibleText.contains("stop") ||
                    visibleText.contains("disconnect")
                )) ||
                visibleText.contains("private dns")

        if (isDangerousScreen) {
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

        if (isBrowser) {
            // Step back away from the blocked URL so returning to browser doesn't re-open it
            performGlobalAction(GLOBAL_ACTION_BACK)
        } else {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }

        val intent = Intent(this, BlockOverlayActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            when (decision) {
                is BlockDecision.BlockedPermanentAdult -> {
                    putExtra(BlockOverlayActivity.EXTRA_TARGET, decision.target)
                    putExtra(BlockOverlayActivity.EXTRA_TARGET_TYPE, TargetType.DOMAIN.name)
                    putExtra(BlockOverlayActivity.EXTRA_IS_PERMANENT_ADULT, true)
                    putExtra(BlockOverlayActivity.EXTRA_REASON_TITLE, "18+ Permanent Shield")
                    putExtra(
                        BlockOverlayActivity.EXTRA_REASON_DETAIL,
                        "Adult / 18+ content is permanently blocked indefinitely. No schedules, no toggles, and no AI unlocks."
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
        startActivity(intent)
    }

    companion object {
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val BROWSER_SCAN_DEBOUNCE_MS = 250L
        private const val OVERLAY_COOLDOWN_MS = 600L

        @Volatile
        private var instanceRef: WeakReference<BlockBuddyAccessibilityService?> = WeakReference(null)

        fun getInstance(): BlockBuddyAccessibilityService? = instanceRef.get()
        fun isServiceRunning(): Boolean = instanceRef.get() != null
    }
}
