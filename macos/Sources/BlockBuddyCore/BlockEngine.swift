import Foundation

/// Thread-safe, per-minute compiled decision engine backed by the Rust `blockbuddy-core`.
public final class BlockEngine: @unchecked Sendable {
    private struct CompiledMinuteIndex {
        let snapshot: BlockPolicySnapshot
        let epochMinute: Int64
        let timeZoneIdentifier: String
        let activeTimers: [FocusTimer]
        let activeSchedules: [BlockSchedule]
        let blockedBundleIds: Set<String>
        let blockedDomains: Set<String>
    }

    public static let selfBundleId = "com.blockbuddy.macos"

    private let rust: RustCore
    private let lock = NSLock()
    private var compiledIndex: CompiledMinuteIndex?

    public init(rust: RustCore = .shared) {
        self.rust = rust
    }

    private func getOrCompileIndex(
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Int64,
        calendar: Calendar
    ) -> CompiledMinuteIndex {
        let epochMinute = nowEpochMs / 60_000
        let tzId = calendar.timeZone.identifier

        lock.lock()
        if let cached = compiledIndex,
           cached.epochMinute == epochMinute,
           cached.timeZoneIdentifier == tzId,
           cached.snapshot == snapshot
        {
            lock.unlock()
            return cached
        }
        lock.unlock()

        var activeTimers: [FocusTimer] = []
        var activeSchedules: [BlockSchedule] = []
        var blockedBundles = Set<String>()
        var blockedDomains = Set<String>()

        for timer in snapshot.timers where timer.endEpochMs > nowEpochMs {
            activeTimers.append(timer)
            blockedBundles.formUnion(timer.blockedBundleIds.map { $0.lowercased() })
            blockedDomains.formUnion(timer.blockedDomains.map { $0.lowercased() })
        }

        if !snapshot.schedules.isEmpty {
            let nowDate = Date(timeIntervalSince1970: Double(nowEpochMs) / 1000.0)
            for schedule in snapshot.schedules where rust.isScheduleActive(schedule, at: nowDate, calendar: calendar) {
                activeSchedules.append(schedule)
                blockedBundles.formUnion(schedule.blockedBundleIds.map { $0.lowercased() })
                blockedDomains.formUnion(schedule.blockedDomains.map { $0.lowercased() })
            }
        }

        let fresh = CompiledMinuteIndex(
            snapshot: snapshot,
            epochMinute: epochMinute,
            timeZoneIdentifier: tzId,
            activeTimers: activeTimers,
            activeSchedules: activeSchedules,
            blockedBundleIds: blockedBundles,
            blockedDomains: blockedDomains
        )
        lock.lock()
        compiledIndex = fresh
        lock.unlock()
        return fresh
    }

    public func evaluateApp(
        bundleId: String,
        appName: String = "",
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> BlockDecision {
        let normalized = bundleId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normalized.isEmpty, normalized != Self.selfBundleId else {
            return .allowed
        }

        if rust.isAdultApp(normalized) || rust.isAdultApp(appName) {
            return .blockedPermanentSafeBrowsing(target: bundleId, matchedRule: "Always-On Safe Browsing Shield")
        }

        let idx = getOrCompileIndex(snapshot: snapshot, nowEpochMs: nowEpochMs, calendar: calendar)
        guard idx.blockedBundleIds.contains(normalized) else {
            return .allowed
        }

        let matchingGrant = findActiveGrant(target: normalized, targetType: .app, grants: snapshot.grants, nowEpochMs: nowEpochMs)

        for timer in idx.activeTimers where timer.endEpochMs > nowEpochMs {
            if timer.blockedBundleIds.contains(where: { $0.lowercased() == normalized }) {
                if let grant = matchingGrant { return .allowedByMuseGrant(grant) }
                return .blockedByTimer(
                    target: bundleId,
                    targetType: .app,
                    timerId: timer.id,
                    timerName: timer.name,
                    endEpochMs: timer.endEpochMs
                )
            }
        }

        for schedule in idx.activeSchedules {
            if schedule.blockedBundleIds.contains(where: { $0.lowercased() == normalized }) {
                if let grant = matchingGrant { return .allowedByMuseGrant(grant) }
                return .blockedBySchedule(
                    target: bundleId,
                    targetType: .app,
                    scheduleId: schedule.id,
                    scheduleName: schedule.name,
                    windowLabel: schedule.formatWindow()
                )
            }
        }

        return .allowed
    }

    public func evaluateDomainOrUrl(
        _ rawUrlOrDomain: String,
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> BlockDecision {
        guard !rawUrlOrDomain.isEmpty else { return .allowed }

        if rust.isAdultUrl(rawUrlOrDomain) {
            let host = rust.extractHost(rawUrlOrDomain)
            return .blockedPermanentSafeBrowsing(
                target: host.isEmpty ? rawUrlOrDomain : host,
                matchedRule: "Always-On Safe Browsing Shield"
            )
        }

        let idx = getOrCompileIndex(snapshot: snapshot, nowEpochMs: nowEpochMs, calendar: calendar)
        guard !idx.blockedDomains.isEmpty else { return .allowed }

        let host = rust.extractHost(rawUrlOrDomain)
        guard !host.isEmpty else { return .allowed }

        guard rust.matchesDomainSet(host: host, domainSet: idx.blockedDomains) else {
            return .allowed
        }

        let matchingGrant = findActiveGrant(target: host, targetType: .domain, grants: snapshot.grants, nowEpochMs: nowEpochMs)

        for timer in idx.activeTimers where timer.endEpochMs > nowEpochMs {
            let timerDomains = Set(timer.blockedDomains.map { $0.lowercased() })
            if rust.matchesDomainSet(host: host, domainSet: timerDomains) {
                if let grant = matchingGrant { return .allowedByMuseGrant(grant) }
                return .blockedByTimer(
                    target: host,
                    targetType: .domain,
                    timerId: timer.id,
                    timerName: timer.name,
                    endEpochMs: timer.endEpochMs
                )
            }
        }

        for schedule in idx.activeSchedules {
            let schedDomains = Set(schedule.blockedDomains.map { $0.lowercased() })
            if rust.matchesDomainSet(host: host, domainSet: schedDomains) {
                if let grant = matchingGrant { return .allowedByMuseGrant(grant) }
                return .blockedBySchedule(
                    target: host,
                    targetType: .domain,
                    scheduleId: schedule.id,
                    scheduleName: schedule.name,
                    windowLabel: schedule.formatWindow()
                )
            }
        }

        return .allowed
    }

    public func isAnyScheduleOrTimerActive(
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> Bool {
        let idx = getOrCompileIndex(snapshot: snapshot, nowEpochMs: nowEpochMs, calendar: calendar)
        if !idx.activeSchedules.isEmpty { return true }
        return idx.activeTimers.contains { $0.endEpochMs > nowEpochMs }
    }

    public func activeBlockedDomains(
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> Set<String> {
        let idx = getOrCompileIndex(snapshot: snapshot, nowEpochMs: nowEpochMs, calendar: calendar)
        return idx.blockedDomains.filter { domain in
            findActiveGrant(target: domain, targetType: .domain, grants: snapshot.grants, nowEpochMs: nowEpochMs) == nil
        }
    }

    private func findActiveGrant(
        target: String,
        targetType: TargetType,
        grants: [UnlockGrant],
        nowEpochMs: Int64
    ) -> UnlockGrant? {
        guard !grants.isEmpty else { return nil }
        let normalized = target.lowercased()
        for grant in grants where grant.targetType == targetType && grant.expiresAtEpochMs > nowEpochMs {
            let grantTarget = grant.target.lowercased()
            if targetType == .app && grantTarget == normalized {
                return grant
            }
            if targetType == .domain && rust.matchesDomainSet(host: normalized, domainSet: [grantTarget]) {
                return grant
            }
        }
        return nil
    }
}
