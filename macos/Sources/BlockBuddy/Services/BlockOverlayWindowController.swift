import AppKit
import SwiftUI
import BlockBuddyCore

/// Floating macOS Block Overlay Panel with built-in Muse AI Gatekeeper + Muse Web/Phone Challenge (`BB-XXXX`).
final class BlockOverlayWindowController {
    private var panel: NSPanel?
    private let store: BlockPolicyStore
    private let gatekeeper: MuseGatekeeperService
    private let onUnlockGranted: (UnlockGrant) -> Void

    init(
        store: BlockPolicyStore,
        gatekeeper: MuseGatekeeperService,
        onUnlockGranted: @escaping (UnlockGrant) -> Void
    ) {
        self.store = store
        self.gatekeeper = gatekeeper
        self.onUnlockGranted = onUnlockGranted
    }

    func show(decision: BlockDecision, displayTarget: String) {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            self.panel?.close()

            let view = BlockOverlayView(
                decision: decision,
                displayTarget: displayTarget,
                store: self.store,
                gatekeeper: self.gatekeeper,
                onDismiss: { [weak self] in
                    self?.panel?.close()
                    self?.panel = nil
                },
                onUnlockGranted: { [weak self] grant in
                    self?.panel?.close()
                    self?.panel = nil
                    self?.onUnlockGranted(grant)
                }
            )

            let hosting = NSHostingView(rootView: view)
            let p = NSPanel(
                contentRect: NSRect(x: 0, y: 0, width: 540, height: 580),
                styleMask: [.titled, .closable, .fullSizeContentView, .nonactivatingPanel],
                backing: .buffered,
                defer: false
            )
            p.titleVisibility = .hidden
            p.titlebarAppearsTransparent = true
            p.isFloatingPanel = true
            p.level = .floating
            p.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
            p.contentView = hosting
            p.center()
            p.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            self.panel = p
        }
    }

    func close() {
        DispatchQueue.main.async { [weak self] in
            self?.panel?.close()
            self?.panel = nil
        }
    }
}

private enum OverlayUnlockTab: String, CaseIterable {
    case builtInMuse = "Built-in Muse AI"
    case webOrPhoneMuse = "Muse Web / Phone"
}

private final class BlockOverlayStateModel: ObservableObject {
    @Published var selectedTab: OverlayUnlockTab = .builtInMuse
    @Published var messages: [MuseChatMessage] = []
    @Published var draftInput: String = ""
    @Published var isThinking: Bool = false
    @Published var cooldownRemaining: Int = 0
    @Published var statusBanner: String?
    @Published var activeChallenge: PendingMuseChallenge?
    @Published var pastedVerdict: String = ""
}

private struct BlockOverlayView: View {
    let decision: BlockDecision
    let displayTarget: String
    @ObservedObject var store: BlockPolicyStore
    let gatekeeper: MuseGatekeeperService
    let onDismiss: () -> Void
    let onUnlockGranted: (UnlockGrant) -> Void

    @StateObject private var vm = BlockOverlayStateModel()

    private var isPermanentSafeBrowsing: Bool {
        if case .blockedPermanentSafeBrowsing = decision { return true }
        return false
    }

    private var targetType: TargetType {
        switch decision {
        case .blockedBySchedule(_, let t, _, _, _), .blockedByTimer(_, let t, _, _, _): return t
        default: return .domain
        }
    }

    private var rawTarget: String {
        switch decision {
        case .blockedPermanentSafeBrowsing(let t, _): return t
        case .blockedBySchedule(let t, _, _, _, _): return t
        case .blockedByTimer(let t, _, _, _, _): return t
        default: return displayTarget
        }
    }

    private var lockContextLabel: String {
        switch decision {
        case .blockedPermanentSafeBrowsing(_, let rule): return rule
        case .blockedBySchedule(_, _, _, let name, let window): return "\(name) (\(window))"
        case .blockedByTimer(_, _, _, let name, let endMs):
            let minsLeft = max(1, Int((endMs - Int64(Date().timeIntervalSince1970 * 1000)) / 60_000))
            return "\(name) (\(minsLeft)m left)"
        default: return "Active Lock"
        }
    }

    var body: some View {
        VStack(spacing: 16) {
            // Header
            VStack(spacing: 8) {
                Image(systemName: isPermanentSafeBrowsing ? "hand.raised.shield.fill" : "lock.shield.fill")
                    .font(.system(size: 40))
                    .foregroundStyle(isPermanentSafeBrowsing ? .red : .indigo)

                Text(isPermanentSafeBrowsing ? "Safe Browsing Shield" : "Blocked by BlockBuddy")
                    .font(.title2.bold())

                Text(displayTarget)
                    .font(.headline)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .background(Color.primary.opacity(0.08), in: Capsule())

                Text(lockContextLabel)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            .padding(.top, 12)

            if isPermanentSafeBrowsing {
                VStack(spacing: 12) {
                    Text("Always-On Content Safety Protection is active 24/7.")
                        .font(.body.weight(.medium))
                        .multilineTextAlignment(.center)
                    Text("This target cannot be unlocked, scheduled off, or bypassed — even with Muse.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .padding()
                .frame(maxWidth: .infinity)
                .background(Color.red.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))

                Spacer()
                Button("Back to Focus", action: onDismiss)
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
            } else {
                Picker("", selection: $vm.selectedTab) {
                    ForEach(OverlayUnlockTab.allCases, id: \.self) { tab in
                        Text(tab.rawValue).tag(tab)
                    }
                }
                .pickerStyle(.segmented)

                if vm.selectedTab == .builtInMuse {
                    builtInMuseView
                } else {
                    webOrPhoneChallengeView
                }

                if let banner = vm.statusBanner {
                    Text(banner)
                        .font(.caption)
                        .foregroundStyle(.orange)
                        .multilineTextAlignment(.center)
                }

                HStack {
                    Text("Daily Muse unlocks left: \(store.remainingDailyUnlocks())")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button("Stay Focused", action: onDismiss)
                        .buttonStyle(.bordered)
                }
            }
        }
        .padding(20)
        .frame(width: 540, height: 580)
        .onAppear {
            if vm.messages.isEmpty {
                vm.messages = [MuseChatMessage(isUser: false, text: gatekeeper.openingPrompt(target: displayTarget, lockContext: lockContextLabel))]
            }
        }
    }

    private var builtInMuseView: some View {
        VStack(spacing: 10) {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    ForEach(vm.messages) { msg in
                        HStack {
                            if msg.isUser { Spacer(minLength: 40) }
                            Text(msg.text)
                                .font(.callout)
                                .padding(10)
                                .background(
                                    msg.isUser ? Color.accentColor.opacity(0.2) : Color.primary.opacity(0.07),
                                    in: RoundedRectangle(cornerRadius: 10)
                                )
                            if !msg.isUser { Spacer(minLength: 40) }
                        }
                    }
                }
                .padding(.vertical, 4)
            }
            .frame(maxHeight: .infinity)

            HStack(spacing: 8) {
                TextField(
                    vm.cooldownRemaining > 0 ? "Cooldown: wait \(vm.cooldownRemaining)s..." : "Explain why this urgently can't wait...",
                    text: $vm.draftInput
                )
                .textFieldStyle(.roundedBorder)
                .disabled(vm.isThinking || vm.cooldownRemaining > 0)
                .onSubmit { sendToMuse() }

                Button(vm.isThinking ? "..." : "Ask Muse") {
                    sendToMuse()
                }
                .buttonStyle(.borderedProminent)
                .disabled(vm.draftInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || vm.isThinking || vm.cooldownRemaining > 0)
            }
        }
    }

    private var webOrPhoneChallengeView: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("No local Muse app needed: generate a one-time challenge code, send it to Muse on your phone or in a browser tab, and paste Muse's verdict (or let BlockBuddy auto-read the browser tab).")
                .font(.caption)
                .foregroundStyle(.secondary)

            HStack {
                Button("1. Generate & Copy Prompt") {
                    let ch = store.createPendingChallenge(target: rawTarget, targetType: targetType, lockContext: lockContextLabel)
                    vm.activeChallenge = ch
                    let prompt = store.rust.buildPromptForMuse(
                        target: displayTarget,
                        lockContext: lockContextLabel,
                        challengeCode: ch.code,
                        maxMinutes: store.currentSnapshot().museConfig.maxUnlockMinutes
                    )
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(prompt, forType: .string)
                    vm.statusBanner = "Copied prompt with code \(ch.code) to clipboard (synced via Universal Clipboard if enabled)."
                }
                .buttonStyle(.borderedProminent)

                if !store.currentSnapshot().museConfig.museWebUrl.isEmpty {
                    Button("Open Muse Web") {
                        if let url = URL(string: store.currentSnapshot().museConfig.museWebUrl) {
                            NSWorkspace.shared.open(url)
                        }
                    }
                    .buttonStyle(.bordered)
                }
            }

            if let ch = vm.activeChallenge ?? store.pendingChallenge {
                HStack {
                    Text("Active Challenge Code:")
                        .font(.caption.bold())
                    Text(ch.code)
                        .font(.system(.callout, design: .monospaced).bold())
                        .padding(.horizontal, 8)
                        .padding(.vertical, 2)
                        .background(Color.indigo.opacity(0.18), in: RoundedRectangle(cornerRadius: 6))
                    Spacer()
                }
            }

            Text("2. Paste Muse's reply containing `MUSE_GRANTED BB-XXXX FOR N MIN`:")
                .font(.caption.weight(.medium))

            TextEditor(text: $vm.pastedVerdict)
                .font(.system(.caption, design: .monospaced))
                .frame(height: 110)
                .overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.primary.opacity(0.15)))

            HStack {
                Button("Verify Verdict & Unlock") {
                    verifyPastedVerdict()
                }
                .buttonStyle(.borderedProminent)
                .disabled((vm.activeChallenge ?? store.pendingChallenge) == nil || vm.pastedVerdict.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                Spacer()
            }
            Spacer()
        }
    }

    private func sendToMuse() {
        let text = vm.draftInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !vm.isThinking, vm.cooldownRemaining == 0 else { return }
        vm.draftInput = ""
        vm.messages.append(MuseChatMessage(isUser: true, text: text))
        vm.isThinking = true
        vm.statusBanner = nil

        let currentHistory = vm.messages
        let config = store.currentSnapshot().museConfig

        Task {
            let reply = await gatekeeper.evaluate(
                target: displayTarget,
                lockContext: lockContextLabel,
                history: currentHistory,
                config: config
            )
            await MainActor.run {
                vm.isThinking = false
                switch reply {
                case .keepTalking(let txt):
                    vm.messages.append(MuseChatMessage(isUser: false, text: txt))
                case .denied(let txt, let cooldown):
                    vm.messages.append(MuseChatMessage(isUser: false, text: txt))
                    store.recordMuseDenial(target: rawTarget, targetType: targetType, source: "Built-in Muse", reason: text)
                    startCooldown(seconds: cooldown)
                case .approved(let txt, let mins, let summary):
                    vm.messages.append(MuseChatMessage(isUser: false, text: txt))
                    let res = store.grantMuseUnlock(
                        target: rawTarget,
                        targetType: targetType,
                        durationMinutes: mins,
                        grantedBy: config.useLocalLlm ? "Local Muse LLM" : "Built-in Muse",
                        reason: summary
                    )
                    switch res {
                    case .granted(let grant):
                        onUnlockGranted(grant)
                    case .rejected(_, let msg):
                        vm.statusBanner = msg
                    }
                }
            }
        }
    }

    private func verifyPastedVerdict() {
        guard let ch = vm.activeChallenge ?? store.pendingChallenge else { return }
        let maxMins = store.currentSnapshot().museConfig.maxUnlockMinutes
        guard let mins = store.rust.extractVerdictMinutes(text: vm.pastedVerdict, expectedCode: ch.code, maxMinutes: maxMins) else {
            vm.statusBanner = "No valid verdict found for code \(ch.code). Expected: MUSE_GRANTED \(ch.code) FOR <1-\(maxMins)> MIN"
            return
        }
        let res = store.grantMuseUnlock(
            target: ch.target,
            targetType: ch.targetType,
            durationMinutes: mins,
            grantedBy: "Muse Challenge (\(ch.code))",
            reason: "Approved via Muse verdict"
        )
        switch res {
        case .granted(let grant):
            onUnlockGranted(grant)
        case .rejected(_, let msg):
            vm.statusBanner = msg
        }
    }

    private func startCooldown(seconds: Int) {
        vm.cooldownRemaining = seconds
        Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { timer in
            if vm.cooldownRemaining > 0 {
                vm.cooldownRemaining -= 1
            } else {
                timer.invalidate()
            }
        }
    }
}
