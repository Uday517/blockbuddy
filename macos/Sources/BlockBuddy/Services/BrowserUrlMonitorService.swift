import AppKit
import ApplicationServices
import Foundation
import BlockBuddyCore

/// Ultra-low-battery Browser URL & Muse Web Verdict Monitor.
///
/// Key energy guarantee:
/// - **Completely dormant (0% CPU)** whenever a non-browser app is frontmost.
/// - Only active while a supported browser is frontmost, using lightweight Accessibility (`AXUIElement`)
///   + AppleScript fallback to inspect the active tab URL and redirect/close blocked sites.
/// - When a Muse Web challenge (`BB-XXXX`) is pending, watches the Muse browser tab for
///   `MUSE_GRANTED BB-XXXX FOR <N> MIN` and auto-unlocks immediately!
final class BrowserUrlMonitorService {
    private let store: BlockPolicyStore
    private let onBlockedUrl: (BlockDecision, String) -> Void
    private let onMuseWebVerdictDetected: (PendingMuseChallenge, Int) -> Void

    private var activeBrowser: NSRunningApplication?
    private var watchTimer: Timer?
    private var lastCheckedUrl: String = ""
    private var lastBlockTimestamp: TimeInterval = 0

    init(
        store: BlockPolicyStore,
        onBlockedUrl: @escaping (BlockDecision, String) -> Void,
        onMuseWebVerdictDetected: @escaping (PendingMuseChallenge, Int) -> Void
    ) {
        self.store = store
        self.onBlockedUrl = onBlockedUrl
        self.onMuseWebVerdictDetected = onMuseWebVerdictDetected
    }

    static func hasAccessibilityPermission(prompt: Bool = false) -> Bool {
        let key = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
        let options = [key: prompt] as CFDictionary
        return AXIsProcessTrustedWithOptions(options)
    }

    func browserBecameActive(_ app: NSRunningApplication) {
        activeBrowser = app
        lastCheckedUrl = ""
        startLightweightActiveWatch()
        inspectActiveBrowser()
    }

    func nonBrowserBecameActive() {
        activeBrowser = nil
        watchTimer?.invalidate()
        watchTimer = nil
    }

    func stop() {
        nonBrowserBecameActive()
    }

    private func startLightweightActiveWatch() {
        watchTimer?.invalidate()
        // Only ticks while a browser is actively focused (~1.2s cadence, negligible CPU; 0% when not in browser)
        watchTimer = Timer.scheduledTimer(withTimeInterval: 1.2, repeats: true) { [weak self] _ in
            self?.inspectActiveBrowser()
        }
    }

    private func inspectActiveBrowser() {
        guard let browser = activeBrowser,
              !browser.isTerminated,
              let bundleId = browser.bundleIdentifier?.lowercased()
        else {
            nonBrowserBecameActive()
            return
        }

        // 1. Check active tab URL via AXUIElement first (fast, no AppleEvents dialog), then AppleScript fallback
        let urlString = readUrlViaAccessibility(pid: browser.processIdentifier)
            ?? readUrlViaAppleScript(bundleId: bundleId)
            ?? ""

        // 2. If a Muse Web challenge is pending, scan browser text for `MUSE_GRANTED BB-XXXX FOR N MIN`
        if let challenge = store.pendingChallenge {
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            if challenge.expiresAtEpochMs <= nowMs {
                store.clearPendingChallenge()
            } else if Self.hasAccessibilityPermission(prompt: false) {
                let text = readVisibleBrowserText(pid: browser.processIdentifier, maxNodes: 90)
                if let mins = store.rust.extractVerdictMinutes(
                    text: text,
                    expectedCode: challenge.code,
                    maxMinutes: store.currentSnapshot().museConfig.maxUnlockMinutes
                ) {
                    onMuseWebVerdictDetected(challenge, mins)
                    return
                }
            }
        }

        guard !urlString.isEmpty else { return }

        // Allow configured Muse Web URL while a challenge is pending so user can chat with Muse Web
        let museWebHost = store.rust.extractHost(store.currentSnapshot().museConfig.museWebUrl)
        let currentHost = store.rust.extractHost(urlString)
        if !museWebHost.isEmpty && currentHost == museWebHost && store.pendingChallenge != nil {
            return
        }

        // Skip re-evaluating identical allowed URLs
        if urlString == lastCheckedUrl { return }

        let snap = store.currentSnapshot()
        let decision = store.engine.evaluateDomainOrUrl(urlString, snapshot: snap)
        if decision.isBlocked {
            let now = Date().timeIntervalSince1970
            guard now - lastBlockTimestamp > 1.0 else { return }
            lastBlockTimestamp = now
            lastCheckedUrl = ""

            store.recordBlockEvent(decision: decision)
            neutralizeBlockedTab(bundleId: bundleId, browser: browser)
            onBlockedUrl(decision, currentHost.isEmpty ? urlString : currentHost)
        } else {
            lastCheckedUrl = urlString
        }
    }

    /// Reads the browser address bar via macOS Accessibility (`AXUIElement`).
    private func readUrlViaAccessibility(pid: pid_t) -> String? {
        guard Self.hasAccessibilityPermission(prompt: false) else { return nil }
        let appEl = AXUIElementCreateApplication(pid)
        var winRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(appEl, kAXFocusedWindowAttribute as CFString, &winRef) == .success,
              let win = winRef
        else { return nil }

        return findUrlInElement(win as! AXUIElement, depth: 0)
    }

    private func findUrlInElement(_ element: AXUIElement, depth: Int) -> String? {
        guard depth < 6 else { return nil }

        var roleRef: CFTypeRef?
        AXUIElementCopyAttributeValue(element, kAXRoleAttribute as CFString, &roleRef)
        let role = roleRef as? String ?? ""

        if role == (kAXTextFieldRole as String) || role == (kAXComboBoxRole as String) {
            var valRef: CFTypeRef?
            if AXUIElementCopyAttributeValue(element, kAXValueAttribute as CFString, &valRef) == .success,
               let text = valRef as? String,
               looksLikeUrlOrDomain(text)
            {
                return text
            }
        }

        var childrenRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, kAXChildrenAttribute as CFString, &childrenRef) == .success,
              let children = childrenRef as? [AXUIElement]
        else { return nil }

        for child in children.prefix(24) {
            if let found = findUrlInElement(child, depth: depth + 1) {
                return found
            }
        }
        return nil
    }

    /// Collects visible static text from the focused browser window to detect Muse Web approval verdicts.
    private func readVisibleBrowserText(pid: pid_t, maxNodes: Int) -> String {
        let appEl = AXUIElementCreateApplication(pid)
        var winRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(appEl, kAXFocusedWindowAttribute as CFString, &winRef) == .success,
              let win = winRef
        else { return "" }

        var chunks: [String] = []
        var visited = 0
        collectTextNodes(win as! AXUIElement, depth: 0, maxNodes: maxNodes, visited: &visited, out: &chunks)
        return chunks.joined(separator: "\n")
    }

    private func collectTextNodes(_ el: AXUIElement, depth: Int, maxNodes: Int, visited: inout Int, out: inout [String]) {
        guard depth < 10, visited < maxNodes else { return }
        visited += 1

        var roleRef: CFTypeRef?
        AXUIElementCopyAttributeValue(el, kAXRoleAttribute as CFString, &roleRef)
        let role = roleRef as? String ?? ""

        if role == (kAXStaticTextRole as String) || role == (kAXTextAreaRole as String) {
            var valRef: CFTypeRef?
            if AXUIElementCopyAttributeValue(el, kAXValueAttribute as CFString, &valRef) == .success,
               let s = valRef as? String, !s.isEmpty
            {
                out.append(s)
            }
        }

        var childrenRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(el, kAXChildrenAttribute as CFString, &childrenRef) == .success,
              let children = childrenRef as? [AXUIElement]
        else { return }

        for child in children {
            if visited >= maxNodes { break }
            collectTextNodes(child, depth: depth + 1, maxNodes: maxNodes, visited: &visited, out: &out)
        }
    }

    private func looksLikeUrlOrDomain(_ s: String) -> Bool {
        let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 4, !trimmed.contains(" ") else { return false }
        return trimmed.contains("://") || trimmed.contains(".")
    }

    private func readUrlViaAppleScript(bundleId: String) -> String? {
        let scriptSource: String?
        switch bundleId {
        case "com.apple.safari", "com.apple.safaritechnologypreview":
            scriptSource = "tell application id \"\(bundleId)\" to if (count of windows) > 0 then return URL of current tab of front window"
        case "com.google.chrome", "com.google.chrome.beta", "com.google.chrome.canary",
             "com.brave.browser", "com.microsoft.edgemac", "com.vivaldi.vivaldi", "com.operasoftware.opera":
            scriptSource = "tell application id \"\(bundleId)\" to if (count of windows) > 0 then return URL of active tab of front window"
        case "company.thebrowser.browser":
            scriptSource = "tell application \"Arc\" to if (count of windows) > 0 then return URL of active tab of front window"
        default:
            scriptSource = nil
        }

        guard let source = scriptSource, let script = NSAppleScript(source: source) else { return nil }
        var err: NSDictionary?
        let result = script.executeAndReturnError(&err)
        return err == nil ? result.stringValue : nil
    }

    /// Redirects the blocked tab to `about:blank` (or closes/hides if scripting isn't granted).
    private func neutralizeBlockedTab(bundleId: String, browser: NSRunningApplication) {
        let scriptSource: String?
        switch bundleId {
        case "com.apple.safari", "com.apple.safaritechnologypreview":
            scriptSource = "tell application id \"\(bundleId)\" to if (count of windows) > 0 then set URL of current tab of front window to \"about:blank\""
        case "com.google.chrome", "com.google.chrome.beta", "com.google.chrome.canary",
             "com.brave.browser", "com.microsoft.edgemac", "com.vivaldi.vivaldi", "com.operasoftware.opera":
            scriptSource = "tell application id \"\(bundleId)\" to if (count of windows) > 0 then set URL of active tab of front window to \"about:blank\""
        case "company.thebrowser.browser":
            scriptSource = "tell application \"Arc\" to if (count of windows) > 0 then close active tab of front window"
        default:
            scriptSource = nil
        }

        if let source = scriptSource, let script = NSAppleScript(source: source) {
            var err: NSDictionary?
            script.executeAndReturnError(&err)
            if err == nil { return }
        }
        browser.hide()
    }
}
