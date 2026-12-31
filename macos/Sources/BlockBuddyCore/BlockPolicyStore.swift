import Foundation
import Combine

/// Persistent, tamper-aware policy & stats store backed by `~/Library/Application Support/BlockBuddy/policy.json`.
public final class BlockPolicyStore: ObservableObject, @unchecked Sendable {
    private struct PersistedState: Codable {
        var schedules: [BlockSchedule]
        var timers: [FocusTimer]
        var grants: [UnlockGrant]
        var museConfig: MuseConfig
        var auditLog: [MuseAuditEntry]
        var stats: BlockStats
    }

    @Published public private(set) var snapshot: BlockPolicySnapshot
    @Published public private(set) var auditLog: [MuseAuditEntry] = []
    @Published public private(set) var stats: BlockStats = BlockStats()
    @Published public private(set) var pendingChallenge: PendingMuseChallenge?

    public let engine: BlockEngine
    public let rust: RustCore
    private let storageURL: URL
    private let queue = DispatchQueue(label: "com.blockbuddy.policyStore", qos: .userInitiated)

    public init(storageURL: URL? = nil, rust: RustCore = .shared) {
        self.rust = rust
        self.engine = BlockEngine(rust: rust)

        if let customURL = storageURL {
            self.storageURL = customURL
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            let dir = appSupport.appendingPathComponent("BlockBuddy", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.storageURL = dir.appendingPathComponent("policy.json")
        }

        if let data = try? Data(contentsOf: self.storageURL),
           let loaded = try? JSONDecoder().decode(PersistedState.self, from: data)
        {
            self.snapshot = BlockPolicySnapshot(
                schedules: loaded.schedules,
                timers: loaded.timers,
                grants: loaded.grants,
                museConfig: loaded.museConfig
            )
            self.auditLog = loaded.auditLog
            self.stats = loaded.stats
        } else {
            let defaultConfig = MuseConfig(sharedSecretHex: rust.generateSecretHex(bytes: 32))
            self.snapshot = BlockPolicySnapshot(museConfig: defaultConfig)
            persistCurrentState()
        }
    }

    public func currentSnapshot() -> BlockPolicySnapshot {
        snapshot
    }

    private func persistCurrentState() {
        let state = PersistedState(
            schedules: snapshot.schedules,
            timers: snapshot.timers,
            grants: snapshot.grants,
            museConfig: snapshot.museConfig,
            auditLog: Array(auditLog.prefix(100)),
            stats: stats
        )
        let url = storageURL
        queue.async {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            if let data = try? encoder.encode(state) {
                try? data.write(to: url, options: .atomic)
            }
        }
    }

    // MARK: - Schedules (Tamper-Locked while Active)

    public func isScheduleLocked(_ schedule: BlockSchedule, now: Date = Date()) -> Bool {
        rust.isScheduleActive(schedule, at: now)
    }

    @discardableResult
    public func addSchedule(_ schedule: BlockSchedule) -> Bool {
        var next = snapshot.schedules
        next.append(schedule)
        snapshot = BlockPolicySnapshot(
            schedules: next,
            timers: snapshot.timers,
            grants: snapshot.grants,
            museConfig: snapshot.museConfig
        )
        persistCurrentState()
        return true
    }

    /// Returns false if the schedule is currently enforcing (tamper-locked).
    @discardableResult
    public func toggleSchedule(id: String, enabled: Bool) -> Bool {
        guard let idx = snapshot.schedules.firstIndex(where: { $0.id == id }) else { return false }
        if !enabled && isScheduleLocked(snapshot.schedules[idx]) {
            return false
        }
        var next = snapshot.schedules
        next[idx].enabled = enabled
        snapshot = BlockPolicySnapshot(
            schedules: next,
            timers: snapshot.timers,
            grants: snapshot.grants,
            museConfig: snapshot.museConfig
        )
        persistCurrentState()
        return true
    }

    /// Returns false if the schedule is currently enforcing (tamper-locked).
    @discardableResult
    public func deleteSchedule(id: String) -> Bool {
        guard let existing = snapshot.schedules.first(where: { $0.id == id }) else { return false }
        if isScheduleLocked(existing) {
            return false
        }
        let next = snapshot.schedules.filter { $0.id != id }
        snapshot = BlockPolicySnapshot(
            schedules: next,
            timers: snapshot.timers,
            grants: snapshot.grants,
            museConfig: snapshot.museConfig
        )
        persistCurrentState()
        return true
    }

    // MARK: - Focus Timers (Tamper-Locked once Running)

    @discardableResult
    public func startFocusTimer(
        name: String,
        durationMinutes: Int,
        blockedBundleIds: Set<String>,
        blockedDomains: Set<String>
    ) -> FocusTimer {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let clamped = max(1, min(720, durationMinutes))
        let timer = FocusTimer(
            name: name.isEmpty ? "Focus Session (\(clamped)m)" : name,
            createdAtEpochMs: nowMs,
            endEpochMs: nowMs + Int64(clamped) * 60_000,
            blockedBundleIds: blockedBundleIds,
            blockedDomains: blockedDomains
        )
        let activeTimers = snapshot.timers.filter { $0.endEpochMs > nowMs } + [timer]
        snapshot = BlockPolicySnapshot(
            schedules: snapshot.schedules,
            timers: activeTimers,
            grants: snapshot.grants,
            museConfig: snapshot.museConfig
        )
        persistCurrentState()
        return timer
    }

    public func pruneExpiredTimersAndGrants(nowEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) {
        let nextTimers = snapshot.timers.filter { $0.endEpochMs > nowEpochMs }
        let nextGrants = snapshot.grants.filter { $0.expiresAtEpochMs > nowEpochMs }
        if nextTimers.count != snapshot.timers.count || nextGrants.count != snapshot.grants.count {
            snapshot = BlockPolicySnapshot(
                schedules: snapshot.schedules,
                timers: nextTimers,
                grants: nextGrants,
                museConfig: snapshot.museConfig
            )
            persistCurrentState()
        }
    }

    // MARK: - Muse Unlocks & Daily Budget

    public func remainingDailyUnlocks(nowEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Int {
        let startOfDayMs = Int64(Calendar.current.startOfDay(for: Date(timeIntervalSince1970: Double(nowEpochMs) / 1000.0)).timeIntervalSince1970 * 1000)
        let usedToday = auditLog.filter { $0.approved && $0.timestampMs >= startOfDayMs }.count
        return max(0, snapshot.museConfig.dailyUnlockLimit - usedToday)
    }

    public func grantMuseUnlock(
        target: String,
        targetType: TargetType,
        durationMinutes: Int,
        grantedBy: String,
        reason: String
    ) -> UnlockGrantResult {
        let cleanTarget = target.trimmingCharacters(in: .whitespacesAndNewlines)
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)

        // Hard-reject any always-on Safe Browsing target!
        if (targetType == .domain && rust.isAdultUrl(cleanTarget)) ||
            (targetType == .app && rust.isAdultApp(cleanTarget))
        {
            recordAudit(target: cleanTarget, targetType: targetType, approved: false, source: grantedBy, reason: "Rejected: Safe Browsing permanent shield", durationMinutes: 0)
            return .rejected(
                reason: .permanentSafeBrowsingBlock,
                message: "Always-On Safe Browsing targets can never be unlocked, even with Muse."
            )
        }

        let maxMins = snapshot.museConfig.maxUnlockMinutes
        guard durationMinutes >= 1 && durationMinutes <= maxMins else {
            return .rejected(
                reason: .invalidDuration,
                message: "Duration must be between 1 and \(maxMins) minutes."
            )
        }

        guard remainingDailyUnlocks(nowEpochMs: nowMs) > 0 else {
            recordAudit(target: cleanTarget, targetType: targetType, approved: false, source: grantedBy, reason: "Daily unlock limit reached", durationMinutes: 0)
            return .rejected(
                reason: .dailyLimitReached,
                message: "Daily Muse unlock budget (\(snapshot.museConfig.dailyUnlockLimit)/day) exhausted."
            )
        }

        let normalizedTarget = targetType == .domain ? rust.extractHost(cleanTarget) : cleanTarget.lowercased()
        let grant = UnlockGrant(
            target: normalizedTarget,
            targetType: targetType,
            grantedBy: grantedBy,
            reason: reason,
            grantedAtEpochMs: nowMs,
            expiresAtEpochMs: nowMs + Int64(durationMinutes) * 60_000
        )

        let activeGrants = snapshot.grants.filter { $0.expiresAtEpochMs > nowMs } + [grant]
        snapshot = BlockPolicySnapshot(
            schedules: snapshot.schedules,
            timers: snapshot.timers,
            grants: activeGrants,
            museConfig: snapshot.museConfig
        )
        stats.museUnlocksGranted += 1
        recordAudit(target: normalizedTarget, targetType: targetType, approved: true, source: grantedBy, reason: reason, durationMinutes: durationMinutes)
        pendingChallenge = nil
        persistCurrentState()
        return .granted(grant)
    }

    public func createPendingChallenge(target: String, targetType: TargetType, lockContext: String) -> PendingMuseChallenge {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let challenge = PendingMuseChallenge(
            code: rust.generateChallengeCode(),
            target: target,
            targetType: targetType,
            lockContext: lockContext,
            createdAtEpochMs: nowMs,
            expiresAtEpochMs: nowMs + 10 * 60_000 // valid for 10 minutes
        )
        pendingChallenge = challenge
        return challenge
    }

    public func clearPendingChallenge() {
        pendingChallenge = nil
    }

    // MARK: - Config & Stats

    public func updateMuseConfig(_ mutate: (inout MuseConfig) -> Void) -> Bool {
        var next = snapshot.museConfig
        let wasArmed = next.antiTamperArmed
        mutate(&next)
        // Tamper lock: cannot disarm anti-tamper while a schedule or focus timer is actively enforcing
        if wasArmed && !next.antiTamperArmed && engine.isAnyScheduleOrTimerActive(snapshot: snapshot) {
            return false
        }
        snapshot = BlockPolicySnapshot(
            schedules: snapshot.schedules,
            timers: snapshot.timers,
            grants: snapshot.grants,
            museConfig: next
        )
        persistCurrentState()
        return true
    }

    public func rotateSharedSecret() -> String {
        let fresh = rust.generateSecretHex(bytes: 32)
        _ = updateMuseConfig { $0.sharedSecretHex = fresh }
        return fresh
    }

    public func recordBlockEvent(decision: BlockDecision) {
        switch decision {
        case .blockedPermanentSafeBrowsing:
            stats.safeBrowsingBlocked += 1
            stats.sitesBlocked += 1
        case .blockedBySchedule(_, let type, _, _, _), .blockedByTimer(_, let type, _, _, _):
            if type == .app { stats.appsBlocked += 1 } else { stats.sitesBlocked += 1 }
        case .allowed, .allowedByMuseGrant:
            return
        }
        persistCurrentState()
    }

    public func recordMuseDenial(target: String, targetType: TargetType, source: String, reason: String) {
        stats.museRequestsDenied += 1
        recordAudit(target: target, targetType: targetType, approved: false, source: source, reason: reason, durationMinutes: 0)
        persistCurrentState()
    }

    private func recordAudit(
        target: String,
        targetType: TargetType,
        approved: Bool,
        source: String,
        reason: String,
        durationMinutes: Int
    ) {
        let entry = MuseAuditEntry(
            timestampMs: Int64(Date().timeIntervalSince1970 * 1000),
            target: target,
            targetType: targetType,
            approved: approved,
            source: source,
            reason: reason,
            durationMinutes: durationMinutes
        )
        auditLog.insert(entry, at: 0)
        if auditLog.count > 100 {
            auditLog = Array(auditLog.prefix(100))
        }
    }
}
