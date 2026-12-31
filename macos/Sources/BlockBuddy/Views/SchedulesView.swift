import AppKit
import SwiftUI
import BlockBuddyCore

final class ScheduleFormModel: ObservableObject {
    @Published var name: String = "Deep Work"
    @Published var startHour: Int = 8
    @Published var startMinute: Int = 0
    @Published var endHour: Int = 23
    @Published var endMinute: Int = 0
    @Published var selectedDays: Set<Int> = Set(1...7)
    @Published var selectedBundles: Set<String> = []
    @Published var selectedDomains: Set<String> = ["x.com", "youtube.com", "reddit.com", "instagram.com"]
    @Published var customDomain: String = ""
    @Published var showAppPicker: Bool = false
}

struct SchedulesView: View {
    @ObservedObject var coordinator: AppCoordinator
    @ObservedObject var store: BlockPolicyStore
    @StateObject private var form = ScheduleFormModel()

    private let quickDomains = ["x.com", "youtube.com", "reddit.com", "instagram.com", "tiktok.com", "twitch.tv", "facebook.com", "netflix.com"]
    private let dayLabels = [(1, "M"), (2, "T"), (3, "W"), (4, "T"), (5, "F"), (6, "S"), (7, "S")]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Create Tamper-Locked Schedule")
                        .font(.title3.bold())

                    HStack(spacing: 8) {
                        Button("Workday (09:00–18:00)") {
                            form.name = "Workday"; form.startHour = 9; form.startMinute = 0; form.endHour = 18; form.endMinute = 0; form.selectedDays = Set(1...5)
                        }
                        Button("All-Day (08:00–23:00)") {
                            form.name = "Deep Focus"; form.startHour = 8; form.startMinute = 0; form.endHour = 23; form.endMinute = 0; form.selectedDays = Set(1...7)
                        }
                        Button("Sleep Guard (22:00–06:00)") {
                            form.name = "Sleep Guard"; form.startHour = 22; form.startMinute = 0; form.endHour = 6; form.endMinute = 0; form.selectedDays = Set(1...7)
                        }
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    HStack(spacing: 12) {
                        TextField("Schedule name", text: $form.name)
                            .textFieldStyle(.roundedBorder)

                        Stepper("Start: \(String(format: "%02d:%02d", form.startHour, form.startMinute))", value: $form.startHour, in: 0...23)
                        Stepper("End: \(String(format: "%02d:%02d", form.endHour, form.endMinute))", value: $form.endHour, in: 0...23)
                    }

                    HStack(spacing: 6) {
                        ForEach(dayLabels, id: \.0) { day, label in
                            let active = form.selectedDays.contains(day)
                            Button(label) {
                                if active { form.selectedDays.remove(day) } else { form.selectedDays.insert(day) }
                            }
                            .buttonStyle(.bordered)
                            .tint(active ? .accentColor : .secondary)
                        }
                        Spacer()
                        Button("Pick macOS Apps (\(form.selectedBundles.count))") {
                            form.showAppPicker = true
                        }
                        .buttonStyle(.bordered)
                    }

                    FlowChips(items: quickDomains, selected: $form.selectedDomains)

                    HStack {
                        TextField("Add custom domain (e.g. news.ycombinator.com)", text: $form.customDomain)
                            .textFieldStyle(.roundedBorder)
                            .onSubmit { addCustomDomain() }
                        Button("Add") { addCustomDomain() }
                            .buttonStyle(.bordered)
                    }

                    HStack {
                        Spacer()
                        Button("Save Schedule") {
                            let sched = BlockSchedule(
                                name: form.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Focus Schedule" : form.name,
                                startMinuteOfDay: form.startHour * 60 + form.startMinute,
                                endMinuteOfDay: form.endHour * 60 + form.endMinute,
                                daysOfWeek: form.selectedDays.isEmpty ? Set(1...7) : form.selectedDays,
                                blockedBundleIds: form.selectedBundles,
                                blockedDomains: form.selectedDomains,
                                enabled: true
                            )
                            store.addSchedule(sched)
                            coordinator.showToast("Schedule \"\(sched.name)\" saved.")
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(form.selectedBundles.isEmpty && form.selectedDomains.isEmpty)
                    }
                }
                .padding(16)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))

                Text("Configured Schedules")
                    .font(.headline)

                if store.snapshot.schedules.isEmpty {
                    Text("No schedules yet. Create one above to lock distracting apps and sites automatically.")
                        .foregroundStyle(.secondary)
                        .padding(.vertical, 8)
                } else {
                    ForEach(store.snapshot.schedules) { sched in
                        let locked = store.isScheduleLocked(sched)
                        HStack(spacing: 12) {
                            Image(systemName: locked ? "lock.fill" : "calendar.badge.clock")
                                .foregroundStyle(locked ? .indigo : .secondary)
                                .font(.title3)

                            VStack(alignment: .leading, spacing: 3) {
                                HStack(spacing: 8) {
                                    Text(sched.name).font(.headline)
                                    Text(sched.formatWindow())
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                    if locked {
                                        Text("ACTIVE • TAMPER-LOCKED")
                                            .font(.caption2.bold())
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(Color.indigo.opacity(0.2), in: Capsule())
                                            .foregroundStyle(.indigo)
                                    }
                                }
                                Text("\(sched.blockedBundleIds.count) app(s) • \(sched.blockedDomains.count) site(s): \(sched.blockedDomains.sorted().prefix(4).joined(separator: ", "))")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()

                            Toggle("", isOn: Binding(
                                get: { sched.enabled },
                                set: { enabled in
                                    if !store.toggleSchedule(id: sched.id, enabled: enabled) {
                                        coordinator.showToast("Tamper-locked: active schedules cannot be disabled.")
                                    }
                                }
                            ))
                            .labelsHidden()
                            .disabled(locked)

                            Button(role: .destructive) {
                                if !store.deleteSchedule(id: sched.id) {
                                    coordinator.showToast("Tamper-locked: active schedules cannot be deleted.")
                                }
                            } label: {
                                Image(systemName: "trash")
                            }
                            .buttonStyle(.borderless)
                            .disabled(locked)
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

    private func addCustomDomain() {
        let host = store.rust.extractHost(form.customDomain)
        if !host.isEmpty && host.contains(".") {
            form.selectedDomains.insert(host)
            form.customDomain = ""
        }
    }
}

struct FlowChips: View {
    let items: [String]
    @Binding var selected: Set<String>

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 115), spacing: 8)], spacing: 8) {
            ForEach(items, id: \.self) { domain in
                let isSelected = selected.contains(domain)
                Button {
                    if isSelected { selected.remove(domain) } else { selected.insert(domain) }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: isSelected ? "checkmark.circle.fill" : "plus.circle")
                        Text(domain).lineLimit(1)
                    }
                    .font(.caption)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 5)
                    .padding(.horizontal, 8)
                    .background(isSelected ? Color.accentColor.opacity(0.2) : Color.primary.opacity(0.06), in: Capsule())
                }
                .buttonStyle(.plain)
            }
        }
    }
}

final class AppPickerSearchModel: ObservableObject {
    @Published var search: String = ""
}

struct MacAppPickerSheet: View {
    let apps: [SystemShieldService.InstalledMacApp]
    @Binding var selectedBundles: Set<String>
    @Environment(\.dismiss) private var dismiss
    @StateObject private var searchModel = AppPickerSearchModel()

    private var filtered: [SystemShieldService.InstalledMacApp] {
        if searchModel.search.isEmpty { return apps }
        return apps.filter {
            $0.name.localizedCaseInsensitiveContains(searchModel.search) || $0.id.localizedCaseInsensitiveContains(searchModel.search)
        }
    }

    var body: some View {
        VStack(spacing: 12) {
            HStack {
                Text("Select macOS Apps to Block").font(.headline)
                Spacer()
                Button("Done") { dismiss() }.buttonStyle(.borderedProminent)
            }
            TextField("Search installed apps...", text: $searchModel.search)
                .textFieldStyle(.roundedBorder)

            List(filtered) { app in
                let isSelected = selectedBundles.contains(app.id)
                HStack(spacing: 10) {
                    Image(nsImage: NSWorkspace.shared.icon(forFile: app.path))
                        .resizable()
                        .frame(width: 24, height: 24)
                    VStack(alignment: .leading) {
                        Text(app.name).font(.body)
                        Text(app.id).font(.caption2).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(isSelected ? Color.accentColor : Color.secondary)
                }
                .contentShape(Rectangle())
                .onTapGesture {
                    if isSelected { selectedBundles.remove(app.id) } else { selectedBundles.insert(app.id) }
                }
            }
        }
        .padding(16)
        .frame(width: 460, height: 500)
    }
}
