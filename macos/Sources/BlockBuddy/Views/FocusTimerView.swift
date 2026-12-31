import SwiftUI
import BlockBuddyCore

final class FocusTimerFormModel: ObservableObject {
    @Published var timerName: String = "Deep Work Sprint"
    @Published var minutes: Int = 45
    @Published var selectedBundles: Set<String> = []
    @Published var selectedDomains: Set<String> = ["x.com", "youtube.com", "reddit.com"]
    @Published var showAppPicker: Bool = false
}

struct FocusTimerView: View {
    @ObservedObject var coordinator: AppCoordinator
    @ObservedObject var store: BlockPolicyStore
    @StateObject private var form = FocusTimerFormModel()

    private let presets = [15, 25, 45, 60, 90, 120]
    private let quickDomains = ["x.com", "youtube.com", "reddit.com", "instagram.com", "tiktok.com", "twitch.tv"]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                VStack(alignment: .leading, spacing: 12) {
                    Text("Start Tamper-Locked Focus Timer")
                        .font(.title3.bold())
                    Text("Once started, a Focus Timer cannot be cancelled or shortened. Only Muse can grant a short temporary exception.")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    TextField("Session label", text: $form.timerName)
                        .textFieldStyle(.roundedBorder)

                    HStack(spacing: 8) {
                        ForEach(presets, id: \.self) { m in
                            Button("\(m)m") { form.minutes = m }
                                .buttonStyle(.bordered)
                                .tint(form.minutes == m ? .accentColor : .secondary)
                        }
                        Stepper("\(form.minutes) min", value: $form.minutes, in: 1...480)
                    }

                    FlowChips(items: quickDomains, selected: $form.selectedDomains)

                    HStack {
                        Button("Pick macOS Apps (\(form.selectedBundles.count))") {
                            form.showAppPicker = true
                        }
                        .buttonStyle(.bordered)

                        Spacer()

                        Button("Lock In for \(form.minutes) min") {
                            let timer = store.startFocusTimer(
                                name: form.timerName,
                                durationMinutes: form.minutes,
                                blockedBundleIds: form.selectedBundles,
                                blockedDomains: form.selectedDomains
                            )
                            coordinator.showToast("Focus Timer \"\(timer.name)\" locked until \(AppCoordinator.formatTime(epochMs: timer.endEpochMs)).")
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(form.selectedBundles.isEmpty && form.selectedDomains.isEmpty)
                    }
                }
                .padding(16)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))

                let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
                let running = store.snapshot.timers.filter { $0.endEpochMs > nowMs }

                Text("Active Focus Timers")
                    .font(.headline)

                if running.isEmpty {
                    Text("No active timers. Start one above for instant tamper-locked deep focus.")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(running) { t in
                        let minsLeft = max(1, Int((t.endEpochMs - nowMs) / 60_000))
                        HStack {
                            Image(systemName: "timer")
                                .font(.title2)
                                .foregroundStyle(.indigo)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(t.name).font(.headline)
                                Text("\(t.blockedBundleIds.count) app(s) • \(t.blockedDomains.count) site(s) • Ends \(AppCoordinator.formatTime(epochMs: t.endEpochMs))")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text("\(minsLeft)m left")
                                .font(.callout.bold().monospacedDigit())
                                .padding(.horizontal, 10)
                                .padding(.vertical, 4)
                                .background(Color.indigo.opacity(0.18), in: Capsule())
                        }
                        .padding(14)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                    }
                }
            }
            .padding(20)
        }
        .sheet(isPresented: $form.showAppPicker) {
            MacAppPickerSheet(apps: coordinator.installedApps, selectedBundles: $form.selectedBundles)
        }
    }
}
