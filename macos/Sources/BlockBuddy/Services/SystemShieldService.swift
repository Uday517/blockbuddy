import AppKit
import Foundation
import BlockBuddyCore

/// Manages macOS system-level defenses:
/// 1. `/etc/hosts` Shield (Safe Browsing + active schedule/timer domains via Rust `bb_hosts_merge`) + DNS cache flush.
/// 2. User `LaunchAgent` (`~/Library/LaunchAgents/com.blockbuddy.macos.plist`) with `KeepAlive = true` for login auto-start & anti-tamper persistence.
/// 3. Installed macOS app discovery (`/Applications` + `/System/Applications`).
final class SystemShieldService {
    struct InstalledMacApp: Identifiable, Hashable {
        let id: String // bundle identifier
        let name: String
        let path: String
    }

    static let launchAgentURL: URL = {
        FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/LaunchAgents/com.blockbuddy.macos.plist")
    }()

    static func isLaunchAgentInstalled() -> Bool {
        FileManager.default.fileExists(atPath: launchAgentURL.path)
    }

    static func installLaunchAgent(keepAlive: Bool) -> (Bool, String) {
        let execPath = Bundle.main.executablePath ?? CommandLine.arguments[0]
        let plist = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>Label</key>
            <string>com.blockbuddy.macos</string>
            <key>ProgramArguments</key>
            <array>
                <string>\(execPath)</string>
            </array>
            <key>RunAtLoad</key>
            <true/>
            <key>KeepAlive</key>
            <\(keepAlive ? "true" : "false")/>
            <key>ProcessType</key>
            <string>Interactive</string>
        </dict>
        </plist>
        """
        do {
            try FileManager.default.createDirectory(
                at: launchAgentURL.deletingLastPathComponent(),
                withIntermediateDirectories: true
            )
            try plist.write(to: launchAgentURL, atomically: true, encoding: .utf8)
            return (true, "Login LaunchAgent installed (\(keepAlive ? "KeepAlive armed" : "RunAtLoad")).")
        } catch {
            return (false, "Failed to install LaunchAgent: \(error.localizedDescription)")
        }
    }

    static func removeLaunchAgent() -> (Bool, String) {
        do {
            if FileManager.default.fileExists(atPath: launchAgentURL.path) {
                try FileManager.default.removeItem(at: launchAgentURL)
            }
            return (true, "Login LaunchAgent removed.")
        } catch {
            return (false, "Failed to remove LaunchAgent: \(error.localizedDescription)")
        }
    }

    /// Applies the Rust-generated `/etc/hosts` shield (Safe Browsing + active blocked domains)
    /// using macOS native administrator authorization prompt (`osascript`), then flushes mDNSResponder.
    static func syncHostsShield(store: BlockPolicyStore, includeSafeBrowsing: Bool = true) -> (Bool, String) {
        let existing = (try? String(contentsOfFile: "/etc/hosts", encoding: .utf8)) ?? "127.0.0.1 localhost\n::1 localhost\n"
        let activeDomains = Array(store.engine.activeBlockedDomains(snapshot: store.currentSnapshot()))
        let merged = store.rust.mergeHosts(
            existingHosts: existing,
            extraDomains: activeDomains,
            includeSafeBrowsing: includeSafeBrowsing
        )

        let tmpURL = FileManager.default.temporaryDirectory.appendingPathComponent("blockbuddy_hosts_\(UUID().uuidString)")
        do {
            try merged.write(to: tmpURL, atomically: true, encoding: .utf8)
        } catch {
            return (false, "Could not stage hosts file: \(error.localizedDescription)")
        }
        defer { try? FileManager.default.removeItem(at: tmpURL) }

        let shellCmd = "cp '\(tmpURL.path)' /etc/hosts && chmod 644 /etc/hosts && dscacheutil -flushcache && killall -HUP mDNSResponder"
        let appleScript = "do shell script \"\(shellCmd)\" with administrator privileges"
        guard let script = NSAppleScript(source: appleScript) else {
            return (false, "Could not initialize admin authorization script.")
        }
        var err: NSDictionary?
        script.executeAndReturnError(&err)
        if let err {
            let msg = err[NSAppleScript.errorMessage] as? String ?? "Administrator permission declined."
            return (false, msg)
        }
        let totalCount = (includeSafeBrowsing ? store.rust.safeBrowsingDomainCount : 0) + activeDomains.count
        return (true, "System /etc/hosts shield synced (\(totalCount) domains blocked + DNS cache flushed).")
    }

    static func openAccessibilitySettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }

    static func discoverInstalledApps() -> [InstalledMacApp] {
        let fm = FileManager.default
        let roots = [
            URL(fileURLWithPath: "/Applications"),
            URL(fileURLWithPath: "/System/Applications"),
            fm.homeDirectoryForCurrentUser.appendingPathComponent("Applications")
        ]

        var seen = Set<String>()
        var apps: [InstalledMacApp] = []

        for root in roots {
            guard let items = try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]) else {
                continue
            }
            for item in items where item.pathExtension == "app" {
                guard let bundle = Bundle(url: item),
                      let bundleId = bundle.bundleIdentifier?.lowercased(),
                      bundleId != BlockEngine.selfBundleId,
                      !seen.contains(bundleId)
                else { continue }

                let name = (bundle.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String)
                    ?? (bundle.object(forInfoDictionaryKey: "CFBundleName") as? String)
                    ?? item.deletingPathExtension().lastPathComponent

                seen.insert(bundleId)
                apps.append(InstalledMacApp(id: bundleId, name: name, path: item.path))
            }
        }

        return apps.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }
}
