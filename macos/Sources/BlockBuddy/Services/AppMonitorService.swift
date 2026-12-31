import AppKit
import Foundation
import BlockBuddyCore

/// 100% event-driven, ZERO-polling macOS App Blocker + Anti-Tamper Guard.
/// Subscribes to `NSWorkspace.didActivateApplicationNotification` and `didLaunchApplicationNotification`.
/// Idle CPU: 0.0%.
final class AppMonitorService {
    private let store: BlockPolicyStore
    private let onBlocked: (BlockDecision, String) -> Void
    private let onBrowserActivated: (NSRunningApplication) -> Void
    private let onNonBrowserActivated: () -> Void

    private var observers: [NSObjectProtocol] = []
    private var relockTimer: Timer?

    /// Known macOS browser bundle IDs (dynamically matched + explicit profiles)
    static let browserBundleIds: Set<String> = [
        "com.apple.safari",
        "com.apple.safaritechnologypreview",
        "com.google.chrome",
        "com.google.chrome.beta",
        "com.google.chrome.canary",
        "company.thebrowser.browser", // Arc
        "com.brave.browser",
        "com.microsoft.edgemac",
        "com.vivaldi.vivaldi",
        "com.operasoftware.opera",
        "com.operasoftware.operagx",
        "org.mozilla.firefox",
        "app.zen-browser.zen",
        "com.kagi.kagimacos", // Orion
        "com.duckduckgo.macos.browser"
    ]

    /// System apps blocked when Anti-Tamper is armed during an active lock
    private static let antiTamperBundleIds: Set<String> = [
        "com.apple.activitymonitor",
        "com.apple.systempreferences",
        "com.apple.systemsettings"
    ]

    init(
        store: BlockPolicyStore,
        onBlocked: @escaping (BlockDecision, String) -> Void,
        onBrowserActivated: @escaping (NSRunningApplication) -> Void,
        onNonBrowserActivated: @escaping () -> Void
    ) {
        self.store = store
        self.onBlocked = onBlocked
        self.onBrowserActivated = onBrowserActivated
        self.onNonBrowserActivated = onNonBrowserActivated
    }

    func start() {
        guard observers.isEmpty else { return }
        let nc = NSWorkspace.shared.notificationCenter

        let actObs = nc.addObserver(
            forName: NSWorkspace.didActivateApplicationNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            guard let app = note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication else { return }
            self?.handleApplicationEvent(app)
        }

        let launchObs = nc.addObserver(
            forName: NSWorkspace.didLaunchApplicationNotification,
            object: nil,
            queue: .main
        ) { [weak self] note in
            guard let app = note.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication else { return }
            self?.handleApplicationEvent(app)
        }

        observers = [actObs, launchObs]

        // Evaluate currently frontmost app immediately on startup
        if let front = NSWorkspace.shared.frontmostApplication {
            handleApplicationEvent(front)
        }
    }

    func stop() {
        let nc = NSWorkspace.shared.notificationCenter
        observers.forEach { nc.removeObserver($0) }
        observers.removeAll()
        relockTimer?.invalidate()
        relockTimer = nil
    }

    /// Schedules a single-shot timer for the earliest expiring Muse grant (zero polling when no grant is active).
    func scheduleNextGrantExpiryReCheck() {
        relockTimer?.invalidate()
        relockTimer = nil
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        guard let soonest = store.currentSnapshot().grants
            .filter({ $0.expiresAtEpochMs > nowMs })
            .map(\.expiresAtEpochMs)
            .min()
        else { return }

        let delay = max(0.5, Double(soonest - nowMs) / 1000.0 + 0.3)
        relockTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
            guard let self else { return }
            self.store.pruneExpiredTimersAndGrants()
            if let front = NSWorkspace.shared.frontmostApplication {
                self.handleApplicationEvent(front)
            }
            self.scheduleNextGrantExpiryReCheck()
        }
    }

    private func handleApplicationEvent(_ app: NSRunningApplication) {
        guard let bundleId = app.bundleIdentifier?.lowercased(), !bundleId.isEmpty else { return }
        if bundleId == BlockEngine.selfBundleId || app.processIdentifier == ProcessInfo.processInfo.processIdentifier {
            return
        }

        let snap = store.currentSnapshot()
        let appName = app.localizedName ?? bundleId

        // 1. Anti-Tamper Guard: protect Activity Monitor & System Settings during active locks
        if snap.museConfig.antiTamperArmed,
           Self.antiTamperBundleIds.contains(bundleId),
           store.engine.isAnyScheduleOrTimerActive(snapshot: snap)
        {
            app.hide()
            if bundleId == "com.apple.activitymonitor" {
                app.terminate()
            }
            let decision = BlockDecision.blockedBySchedule(
                target: appName,
                targetType: .app,
                scheduleId: "anti-tamper",
                scheduleName: "Anti-Tamper Settings Guard",
                windowLabel: "Active Lock"
            )
            onBlocked(decision, appName)
            return
        }

        // 2. Core Rust-backed policy evaluation
        let decision = store.engine.evaluateApp(bundleId: bundleId, appName: appName, snapshot: snap)
        if decision.isBlocked {
            store.recordBlockEvent(decision: decision)
            app.hide()
            app.terminate()
            onBlocked(decision, appName)
            return
        }

        // 3. Notify browser monitor only when a browser is frontmost (0% overhead for non-browsers!)
        if Self.browserBundleIds.contains(bundleId) {
            onBrowserActivated(app)
        } else {
            onNonBrowserActivated()
        }
    }
}
