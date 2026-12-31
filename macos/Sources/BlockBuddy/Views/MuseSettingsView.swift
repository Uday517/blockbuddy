import AppKit
import SwiftUI
import BlockBuddyCore

final class MuseSettingsFormModel: ObservableObject {
    @Published var llmTestResult: String = ""
    @Published var isTestingLlm: Bool = false
}

struct MuseSettingsView: View {
    @ObservedObject var coordinator: AppCoordinator
    @ObservedObject var store: BlockPolicyStore
    @StateObject private var form = MuseSettingsFormModel()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                // 1. Muse Web / Phone Challenge (No Local Muse App Needed)
                VStack(alignment: .leading, spacing: 10) {
                    Label("Muse Web / Phone Challenge (Zero Local App Required)", systemImage: "sparkles")
                        .font(.headline)
                    Text("Since Muse has no native macOS app, BlockBuddy generates single-use BB-XXXX challenge prompts you can paste into Muse on your phone (via Universal Clipboard) or open in a Muse browser tab. If you set your Muse Web URL below, BlockBuddy also auto-reads `MUSE_GRANTED BB-XXXX FOR N MIN` directly from the browser tab.")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    TextField("Optional Muse Web URL (e.g. https://chatgpt.com or your Muse web URL)", text: Binding(
                        get: { store.snapshot.museConfig.museWebUrl },
                        set: { val in _ = store.updateMuseConfig { $0.museWebUrl = val } }
                    ))
                    .textFieldStyle(.roundedBorder)
                }
                .padding(16)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))

                // 2. Built-in Socratic AI + Local LLM (Ollama / LM Studio)
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Label("Built-in Local Muse AI & Optional Local LLM", systemImage: "cpu")
                            .font(.headline)
                        Spacer()
                        Toggle("Use Local LLM (127.0.0.1)", isOn: Binding(
                            get: { store.snapshot.museConfig.useLocalLlm },
                            set: { val in _ = store.updateMuseConfig { $0.useLocalLlm = val } }
                        ))
                        .toggleStyle(.switch)
                    }

                    Text("Offline Socratic Muse engine runs inside the Rust core with anti-jailbreak detection and 60–90s denial cooldowns. Optionally connect Ollama / LM Studio on localhost.")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    if store.snapshot.museConfig.useLocalLlm {
                        HStack(spacing: 10) {
                            TextField("Endpoint (127.0.0.1 only)", text: Binding(
                                get: { store.snapshot.museConfig.localLlmEndpoint },
                                set: { val in _ = store.updateMuseConfig { $0.localLlmEndpoint = val } }
                            ))
                            .textFieldStyle(.roundedBorder)

                            TextField("Model (e.g. llama3.2)", text: Binding(
                                get: { store.snapshot.museConfig.localLlmModel },
                                set: { val in _ = store.updateMuseConfig { $0.localLlmModel = val } }
                            ))
                            .textFieldStyle(.roundedBorder)
                            .frame(width: 150)

                            Button(form.isTestingLlm ? "Testing..." : "Test") {
                                form.isTestingLlm = true
                                let endpoint = store.snapshot.museConfig.localLlmEndpoint
                                Task {
                                    let (_, msg) = await coordinator.gatekeeper.testLocalLlmConnection(endpoint: endpoint)
                                    await MainActor.run {
                                        form.llmTestResult = msg
                                        form.isTestingLlm = false
                                    }
                                }
                            }
                            .buttonStyle(.bordered)
                        }
                        if !form.llmTestResult.isEmpty {
                            Text(form.llmTestResult).font(.caption).foregroundStyle(.secondary)
                        }
                    }

                    HStack(spacing: 24) {
                        Stepper("Max unlock: \(store.snapshot.museConfig.maxUnlockMinutes) min", value: Binding(
                            get: { store.snapshot.museConfig.maxUnlockMinutes },
                            set: { val in _ = store.updateMuseConfig { $0.maxUnlockMinutes = val } }
                        ), in: 1...60)

                        Stepper("Daily limit: \(store.snapshot.museConfig.dailyUnlockLimit)/day", value: Binding(
                            get: { store.snapshot.museConfig.dailyUnlockLimit },
                            set: { val in _ = store.updateMuseConfig { $0.dailyUnlockLimit = val } }
                        ), in: 1...20)
                    }
                }
                .padding(16)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))

                // 3. Local HTTP Bridge (127.0.0.1:48271) & HMAC Shared Secret
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Label("Local HTTP/JSON Bridge (127.0.0.1:48271)", systemImage: "network")
                            .font(.headline)
                        Spacer()
                        Text(coordinator.httpServer.isRunning ? "LISTENING" : "STOPPED")
                            .font(.caption2.bold())
                            .padding(.horizontal, 8)
                            .padding(.vertical, 2)
                            .background((coordinator.httpServer.isRunning ? Color.green : Color.secondary).opacity(0.2), in: Capsule())
                            .foregroundStyle(coordinator.httpServer.isRunning ? .green : .secondary)
                    }

                    Text("100% protocol-compatible with Android: `GET /v1/status`, `POST /v1/unlock`, `POST /v1/lock`, plus `blockbuddy://muse/unlock` deep links signed via Rust HMAC-SHA256.")
                        .font(.caption)
                        .foregroundStyle(.secondary)

                    HStack {
                        Text(store.snapshot.museConfig.sharedSecretHex)
                            .font(.system(.caption, design: .monospaced))
                            .lineLimit(1)
                            .truncationMode(.middle)
                            .padding(8)
                            .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 8))

                        Button("Copy Secret") {
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(store.snapshot.museConfig.sharedSecretHex, forType: .string)
                            coordinator.showToast("Shared secret copied.")
                        }
                        .buttonStyle(.bordered)

                        Button("Rotate") {
                            _ = store.rotateSharedSecret()
                            coordinator.showToast("Rotated HMAC-SHA256 shared secret.")
                        }
                        .buttonStyle(.bordered)
                    }
                }
                .padding(16)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))

                // 4. Muse Audit Log
                Text("Muse Audit Log")
                    .font(.headline)

                if store.auditLog.isEmpty {
                    Text("No Muse unlock requests recorded yet.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(store.auditLog.prefix(20)) { entry in
                        HStack {
                            Image(systemName: entry.approved ? "checkmark.circle.fill" : "xmark.circle.fill")
                                .foregroundStyle(entry.approved ? .green : .red)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(entry.target) • \(entry.approved ? "+\(entry.durationMinutes)m" : "Denied")")
                                    .font(.subheadline.bold())
                                Text("\(entry.source): \(entry.reason)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)
                            }
                            Spacer()
                            Text(AppCoordinator.formatTime(epochMs: entry.timestampMs))
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                        .padding(10)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
                    }
                }
            }
            .padding(20)
        }
    }
}
