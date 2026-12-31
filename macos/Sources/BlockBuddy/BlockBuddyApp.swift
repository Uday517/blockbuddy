import AppKit
import SwiftUI
import BlockBuddyCore

enum DashboardTab: String, CaseIterable, Identifiable {
    case shield = "Shield"
    case schedules = "Schedules"
    case timer = "Focus Timer"
    case muse = "Muse AI"

    var id: String { rawValue }

    var icon: String {
        switch self {
        case .shield: return "checkmark.shield.fill"
        case .schedules: return "calendar.badge.clock"
        case .timer: return "timer"
        case .muse: return "sparkles"
        }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    var onOpenURL: ((URL) -> Void)?

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        // Stay alive in the macOS Menu Bar with near-0% CPU when main window is closed
        false
    }

    func application(_ application: NSApplication, open urls: [URL]) {
        for url in urls {
            onOpenURL?(url)
        }
    }
}

@main
struct BlockBuddyMacApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var coordinator = AppCoordinator()

    var body: some Scene {
        Window("BlockBuddy", id: "main-dashboard") {
            MainDashboardView(coordinator: coordinator, store: coordinator.store)
                .frame(minWidth: 780, minHeight: 560)
                .onAppear {
                    appDelegate.onOpenURL = { url in
                        coordinator.handleDeepLink(url)
                    }
                }
                .onOpenURL { url in
                    coordinator.handleDeepLink(url)
                }
        }
        .windowStyle(.automatic)

        MenuBarExtra {
            MenuBarContentView(coordinator: coordinator, store: coordinator.store)
        } label: {
            let active = coordinator.store.engine.isAnyScheduleOrTimerActive(snapshot: coordinator.store.snapshot)
            Image(systemName: active ? "lock.shield.fill" : "shield.lefthalf.filled")
        }
    }
}

final class DashboardSelectionModel: ObservableObject {
    @Published var selectedTab: DashboardTab = .shield
}

struct MainDashboardView: View {
    @ObservedObject var coordinator: AppCoordinator
    @ObservedObject var store: BlockPolicyStore
    @StateObject private var nav = DashboardSelectionModel()

    var body: some View {
        ZStack(alignment: .bottom) {
            NavigationSplitView {
                List(DashboardTab.allCases, selection: $nav.selectedTab) { tab in
                    Label(tab.rawValue, systemImage: tab.icon)
                        .tag(tab)
                }
                .navigationSplitViewColumnWidth(min: 170, ideal: 190)
                .listStyle(.sidebar)
            } detail: {
                switch nav.selectedTab {
                case .shield:
                    ShieldView(coordinator: coordinator, store: store)
                case .schedules:
                    SchedulesView(coordinator: coordinator, store: store)
                case .timer:
                    FocusTimerView(coordinator: coordinator, store: store)
                case .muse:
                    MuseSettingsView(coordinator: coordinator, store: store)
                }
            }

            if let toast = coordinator.statusToast {
                Text(toast)
                    .font(.callout.weight(.medium))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(.ultraThickMaterial, in: Capsule())
                    .shadow(radius: 6)
                    .padding(.bottom, 14)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
    }
}

struct MenuBarContentView: View {
    @ObservedObject var coordinator: AppCoordinator
    @ObservedObject var store: BlockPolicyStore
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        let active = store.engine.isAnyScheduleOrTimerActive(snapshot: store.snapshot)
        Text("BlockBuddy • \(active ? "Focus Lock Active" : "Safe Browsing 24/7")")
            .font(.headline)
        Text(String(format: "Rust Core • %.1f MB RAM • 0%% idle CPU", coordinator.memoryFootprintMB))
            .font(.caption)

        Divider()

        Button("Quick 25m Focus Lock (X, YouTube, Reddit)") {
            _ = store.startFocusTimer(
                name: "Quick 25m Sprint",
                durationMinutes: 25,
                blockedBundleIds: [],
                blockedDomains: ["x.com", "youtube.com", "reddit.com"]
            )
        }

        Button("Sync /etc/hosts Shield") {
            coordinator.syncHostsShield()
        }

        Divider()

        Button("Open BlockBuddy Dashboard") {
            NSApp.activate(ignoringOtherApps: true)
            openWindow(id: "main-dashboard")
        }

        Button("Quit BlockBuddy") {
            if store.snapshot.museConfig.antiTamperArmed && active {
                coordinator.showToast("Anti-Tamper is armed during an active lock.")
            } else {
                NSApp.terminate(nil)
            }
        }
    }
}
