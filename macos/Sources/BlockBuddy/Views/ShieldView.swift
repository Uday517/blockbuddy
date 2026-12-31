import SwiftUI
import BlockBuddyCore

struct ShieldView: View {
    @ObservedObject var coordinator: AppCoordinator
    @ObservedObject var store: BlockPolicyStore

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                // Hero Status Card
                HStack(spacing: 16) {
                    Image(systemName: "checkmark.shield.fill")
                        .font(.system(size: 42))
                        .foregroundStyle(.green)

                    VStack(alignment: .leading, spacing: 4) {
                        HStack(spacing: 8) {
                            Text("Always-On Safe Browsing Shield")
                                .font(.title3.bold())
                            Text("24/7 LOCKED")
                                .font(.caption2.bold())
                                .padding(.horizontal, 8)
                                .padding(.vertical, 2)
                                .background(Color.green.opacity(0.2), in: Capsule())
                                .foregroundStyle(.green)
                        }
                        Text("Powered by zero-dependency Rust core (`blockbuddy-core`): \(store.rust.safeBrowsingDomainCount) curated domains + Aho-Corasick O(n) URL & query inspection. Cannot be toggled off or unlocked.")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                .padding(16)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))

                // Live Stats + Resource Footprint
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                    StatCard(title: "Apps Blocked", value: "\(store.stats.appsBlocked)", icon: "app.badge.checkmark", tint: .indigo)
                    StatCard(title: "Sites Blocked", value: "\(store.stats.sitesBlocked)", icon: "globe.badge.chevron.backward", tint: .blue)
                    StatCard(title: "Safe Browsing", value: "\(store.stats.safeBrowsingBlocked)", icon: "hand.raised.shield.fill", tint: .red)
                    StatCard(
                        title: "Memory (RAM)",
                        value: String(format: "%.1f MB", coordinator.memoryFootprintMB),
                        icon: "memorychip",
                        tint: .green
                    )
                }

                // macOS Protection Layers
                Text("macOS Protection Layers")
                    .font(.headline)

                VStack(spacing: 10) {
                    PermissionRow(
                        title: "App & Browser URL Shield (Accessibility)",
                        subtitle: coordinator.accessibilityGranted
                            ? "Active — event-driven NSWorkspace app monitor + browser address-bar & Muse tab watcher."
                            : "Grant Accessibility permission in System Settings to block distraction websites across Safari, Chrome, Arc, Brave, Firefox, and Edge.",
                        isReady: coordinator.accessibilityGranted,
                        actionTitle: coordinator.accessibilityGranted ? "Refresh" : "Grant Permission"
                    ) {
                        if coordinator.accessibilityGranted {
                            coordinator.refreshSystemHealth()
                        } else {
                            coordinator.requestAccessibilityPermission()
                        }
                    }

                    PermissionRow(
                        title: "System /etc/hosts Shield (All Browsers + Zero Battery)",
                        subtitle: store.snapshot.museConfig.hostsShieldEnabled
                            ? "Synced — OS-level IPv4/IPv6 domain blocking with mDNSResponder flush."
                            : "Writes Rust-generated Safe Browsing + active schedule domains into /etc/hosts for kernel-speed blocking.",
                        isReady: store.snapshot.museConfig.hostsShieldEnabled,
                        actionTitle: "Sync /etc/hosts"
                    ) {
                        coordinator.syncHostsShield()
                    }

                    PermissionRow(
                        title: "Auto-Start & KeepAlive (LaunchAgent)",
                        subtitle: coordinator.launchAgentInstalled
                            ? "Installed at ~/Library/LaunchAgents/com.blockbuddy.macos.plist."
                            : "Automatically launches BlockBuddy at login and restarts it if closed while Anti-Tamper is armed.",
                        isReady: coordinator.launchAgentInstalled,
                        actionTitle: coordinator.launchAgentInstalled ? "Remove" : "Install"
                    ) {
                        coordinator.toggleLaunchAgent()
                    }
                }

                // Anti-Tamper Settings Guard
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Anti-Tamper Guard")
                            .font(.headline)
                        Text("Blocks Activity Monitor, System Settings tampering, and disarming while a schedule or focus timer is actively enforcing.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Toggle("", isOn: Binding(
                        get: { store.snapshot.museConfig.antiTamperArmed },
                        set: { newVal in
                            let ok = store.updateMuseConfig { $0.antiTamperArmed = newVal }
                            if !ok {
                                coordinator.showToast("Cannot disarm Anti-Tamper while an active lock is running.")
                            } else if coordinator.launchAgentInstalled {
                                _ = SystemShieldService.installLaunchAgent(keepAlive: newVal)
                            }
                        }
                    ))
                    .labelsHidden()
                    .toggleStyle(.switch)
                }
                .padding(14)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))

                // Active Muse Unlocks
                let activeGrants = store.snapshot.grants.filter { $0.expiresAtEpochMs > Int64(Date().timeIntervalSince1970 * 1000) }
                if !activeGrants.isEmpty {
                    Text("Active Muse Unlocks")
                        .font(.headline)
                    ForEach(activeGrants) { grant in
                        HStack {
                            Image(systemName: "key.fill")
                                .foregroundStyle(.orange)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(grant.target).font(.body.bold())
                                Text("\(grant.grantedBy) — \(grant.reason)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text("Ends \(AppCoordinator.formatTime(epochMs: grant.expiresAtEpochMs))")
                                .font(.caption.monospacedDigit())
                                .padding(.horizontal, 8)
                                .padding(.vertical, 4)
                                .background(Color.orange.opacity(0.15), in: Capsule())
                        }
                        .padding(12)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
                    }
                }
            }
            .padding(20)
        }
        .onAppear { coordinator.refreshSystemHealth() }
    }
}

private struct StatCard: View {
    let title: String
    let value: String
    let icon: String
    let tint: Color

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Image(systemName: icon)
                .foregroundStyle(tint)
                .font(.title3)
            Text(value)
                .font(.title2.bold().monospacedDigit())
            Text(title)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(14)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
    }
}

private struct PermissionRow: View {
    let title: String
    let subtitle: String
    let isReady: Bool
    let actionTitle: String
    let action: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: isReady ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                .font(.title2)
                .foregroundStyle(isReady ? .green : .orange)

            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.subheadline.bold())
                Text(subtitle).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            Button(actionTitle, action: action)
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
        }
        .padding(12)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
    }
}
