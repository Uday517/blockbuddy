import AppKit
import Combine
import Foundation
import BlockBuddyCore

/// Central runtime coordinator wiring the Rust-backed `BlockPolicyStore` to all macOS native services.
final class AppCoordinator: ObservableObject {
    let store: BlockPolicyStore
    let gatekeeper: MuseGatekeeperService
    let httpServer: LocalMuseHttpServer

    private var appMonitor: AppMonitorService!
    private var browserMonitor: BrowserUrlMonitorService!
    private var overlayController: BlockOverlayWindowController!

    @Published var accessibilityGranted: Bool = false
    @Published var launchAgentInstalled: Bool = false
    @Published var installedApps: [SystemShieldService.InstalledMacApp] = []
    @Published var statusToast: String?
    @Published var memoryFootprintMB: Double = 0.0

    init() {
        self.store = BlockPolicyStore()
        self.gatekeeper = MuseGatekeeperService(rust: store.rust)
        self.httpServer = LocalMuseHttpServer(store: store)

        self.overlayController = BlockOverlayWindowController(
            store: store,
            gatekeeper: gatekeeper,
            onUnlockGranted: { [weak self] grant in
                self?.handleUnlockGranted(grant)
            }
        )

        self.browserMonitor = BrowserUrlMonitorService(
            store: store,
            onBlockedUrl: { [weak self] decision, target in
                self?.overlayController.show(decision: decision, displayTarget: target)
            },
            onMuseWebVerdictDetected: { [weak self] challenge, mins in
                guard let self else { return }
                let res = self.store.grantMuseUnlock(
                    target: challenge.target,
                    targetType: challenge.targetType,
                    durationMinutes: mins,
                    grantedBy: "Muse Web Auto-Verdict (\(challenge.code))",
                    reason: "Auto-detected from Muse browser tab"
                )
                if case .granted(let grant) = res {
                    self.overlayController.close()
                    self.handleUnlockGranted(grant)
                }
            }
        )

        self.appMonitor = AppMonitorService(
            store: store,
            onBlocked: { [weak self] decision, appName in
                self?.overlayController.show(decision: decision, displayTarget: appName)
            },
            onBrowserActivated: { [weak self] browser in
                self?.browserMonitor.browserBecameActive(browser)
            },
            onNonBrowserActivated: { [weak self] in
                self?.browserMonitor.nonBrowserBecameActive()
            }
        )

        self.httpServer.onUnlockGranted = { [weak self] grant in
            self?.handleUnlockGranted(grant)
        }

        startServices()
        refreshSystemHealth()
    }

    func startServices() {
        appMonitor.start()
        appMonitor.scheduleNextGrantExpiryReCheck()
        if store.currentSnapshot().museConfig.localApiEnabled {
            httpServer.start()
        }
    }

    func refreshSystemHealth() {
        accessibilityGranted = BrowserUrlMonitorService.hasAccessibilityPermission(prompt: false)
        launchAgentInstalled = SystemShieldService.isLaunchAgentInstalled()
        memoryFootprintMB = Self.currentResidentMemoryMB()
        DispatchQueue.global(qos: .utility).async { [weak self] in
            let apps = SystemShieldService.discoverInstalledApps()
            DispatchQueue.main.async {
                self?.installedApps = apps
            }
        }
    }

    func requestAccessibilityPermission() {
        _ = BrowserUrlMonitorService.hasAccessibilityPermission(prompt: true)
        SystemShieldService.openAccessibilitySettings()
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) { [weak self] in
            self?.refreshSystemHealth()
        }
    }

    func syncHostsShield() {
        let (ok, msg) = SystemShieldService.syncHostsShield(store: store, includeSafeBrowsing: true)
        if ok {
            _ = store.updateMuseConfig { $0.hostsShieldEnabled = true }
        }
        showToast(msg)
    }

    func toggleLaunchAgent() {
        if launchAgentInstalled {
            if store.currentSnapshot().museConfig.antiTamperArmed &&
                store.engine.isAnyScheduleOrTimerActive(snapshot: store.currentSnapshot())
            {
                showToast("Blocked by Anti-Tamper while an active lock is running.")
                return
            }
            let (_, msg) = SystemShieldService.removeLaunchAgent()
            showToast(msg)
        } else {
            let keepAlive = store.currentSnapshot().museConfig.antiTamperArmed
            let (_, msg) = SystemShieldService.installLaunchAgent(keepAlive: keepAlive)
            showToast(msg)
        }
        refreshSystemHealth()
    }

    /// Handles `blockbuddy://muse/unlock?target=...&type=DOMAIN&duration=10&ts=...&nonce=...&sig=...&reason=...`
    func handleDeepLink(_ url: URL) {
        guard url.scheme?.lowercased() == "blockbuddy",
              url.host?.lowercased() == "muse",
              url.path.lowercased().contains("unlock"),
              let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let items = comps.queryItems
        else { return }

        func param(_ name: String) -> String {
            items.first(where: { $0.name == name })?.value ?? ""
        }

        let target = param("target")
        let duration = Int(param("duration")) ?? 0
        let ts = Int64(param("ts")) ?? 0
        let nonce = param("nonce")
        let sig = param("sig")
        let reason = param("reason").isEmpty ? "Approved via blockbuddy:// deep link" : param("reason")
        let type: TargetType = param("type").uppercased() == "APP" ? .app : .domain

        let secret = store.currentSnapshot().museConfig.sharedSecretHex
        let status = store.rust.verify(
            secretHex: secret,
            target: target,
            durationMinutes: duration,
            timestampSec: ts,
            nonce: nonce,
            signatureHex: sig
        )

        guard status == .valid else {
            showToast("Deep-link unlock rejected: \(status.codeName)")
            return
        }

        let res = store.grantMuseUnlock(
            target: target,
            targetType: type,
            durationMinutes: duration,
            grantedBy: "Muse Deep Link",
            reason: reason
        )
        switch res {
        case .granted(let grant):
            handleUnlockGranted(grant)
        case .rejected(_, let msg):
            showToast(msg)
        }
    }

    func showToast(_ message: String) {
        DispatchQueue.main.async { [weak self] in
            self?.statusToast = message
            DispatchQueue.main.asyncAfter(deadline: .now() + 4.5) {
                if self?.statusToast == message {
                    self?.statusToast = nil
                }
            }
        }
    }

    private func handleUnlockGranted(_ grant: UnlockGrant) {
        appMonitor.scheduleNextGrantExpiryReCheck()
        showToast("Muse unlocked \(grant.target) until \(Self.formatTime(epochMs: grant.expiresAtEpochMs)).")
    }

    static func formatTime(epochMs: Int64) -> String {
        let df = DateFormatter()
        df.timeStyle = .short
        return df.string(from: Date(timeIntervalSince1970: Double(epochMs) / 1000.0))
    }

    /// Reads actual process physical footprint (`phys_footprint`) from Mach kernel.
    static func currentResidentMemoryMB() -> Double {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size) / 4
        let kerr: kern_return_t = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: 1) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        guard kerr == KERN_SUCCESS else { return 0 }
        return Double(info.phys_footprint) / (1024.0 * 1024.0)
    }
}
