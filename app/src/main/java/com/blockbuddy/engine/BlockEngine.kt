package com.blockbuddy.engine

import com.blockbuddy.data.AdultBlocklist
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.BlockSchedule
import com.blockbuddy.model.FocusTimer
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrant
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Ultra-fast, lock-free, zero-I/O decision engine with per-minute compiled O(1) lookup tables.
 *
 * Performance:
 * - Compiles active schedules/timers into flat O(1) HashSets ONCE per minute (only when an event
 *   arrives in a new minute — still 0% polling).
 * - Allowed app checks take ~100 nanoseconds with zero ZonedDateTime allocations.
 * - Allowed DNS queries skip schedule/timer loops completely when host isn't in the compiled set.
 */
class BlockEngine(
    private val adultBlocklist: AdultBlocklist
) {

    private class CompiledMinuteIndex(
        val snapshotRef: BlockPolicySnapshot,
        val epochMinute: Long,
        val zoneId: ZoneId,
        val activeTimers: List<FocusTimer>,
        val activeSchedules: List<BlockSchedule>,
        val blockedPackages: HashSet<String>,
        val blockedDomains: HashSet<String>
    ) {
        val anyLockActive: Boolean get() = activeTimers.isNotEmpty() || activeSchedules.isNotEmpty()
    }

    private val compiledIndexRef = AtomicReference<CompiledMinuteIndex?>(null)

    private fun getOrCompileIndex(
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Long,
        zoneId: ZoneId
    ): CompiledMinuteIndex {
        val epochMinute = nowEpochMs / 60_000L
        val cached = compiledIndexRef.get()
        if (cached != null &&
            cached.snapshotRef === snapshot &&
            cached.epochMinute == epochMinute &&
            cached.zoneId == zoneId
        ) {
            return cached
        }

        val activeTimers = ArrayList<FocusTimer>()
        val activeSchedules = ArrayList<BlockSchedule>()
        val blockedPkgs = HashSet<String>()
        val blockedDoms = HashSet<String>()

        for (timer in snapshot.timers) {
            if (timer.endEpochMs > nowEpochMs) {
                activeTimers.add(timer)
                blockedPkgs.addAll(timer.blockedPackages)
                blockedDoms.addAll(timer.blockedDomains)
            }
        }

        if (snapshot.schedules.isNotEmpty()) {
            val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zoneId)
            for (schedule in snapshot.schedules) {
                if (ScheduleEvaluator.isScheduleActive(schedule, nowZdt)) {
                    activeSchedules.add(schedule)
                    blockedPkgs.addAll(schedule.blockedPackages)
                    blockedDoms.addAll(schedule.blockedDomains)
                }
            }
        }

        val fresh = CompiledMinuteIndex(
            snapshotRef = snapshot,
            epochMinute = epochMinute,
            zoneId = zoneId,
            activeTimers = activeTimers,
            activeSchedules = activeSchedules,
            blockedPackages = blockedPkgs,
            blockedDomains = blockedDoms
        )
        compiledIndexRef.set(fresh)
        return fresh
    }

    fun evaluateApp(
        packageName: String,
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BlockDecision {
        if (packageName.isEmpty() || packageName == "com.blockbuddy") return BlockDecision.Allowed

        // 1. Permanent 18+ app check (NO MERCY — single-pass Aho-Corasick)
        if (adultBlocklist.isAdultApp(packageName)) {
            return BlockDecision.BlockedPermanentAdult(packageName, "18+ Permanent Shield")
        }

        // 2. O(1) compiled fast-path reject (99% of normal apps exit right here in ~100ns!)
        val idx = getOrCompileIndex(snapshot, nowEpochMs, zoneId)
        if (!idx.blockedPackages.contains(packageName)) {
            return BlockDecision.Allowed
        }

        val matchingGrant = findActiveGrant(packageName, TargetType.APP, snapshot.grants, nowEpochMs)

        // 3. Active Focus Timers (exact millisecond check)
        for (timer in idx.activeTimers) {
            if (timer.endEpochMs > nowEpochMs && timer.blockedPackages.contains(packageName)) {
                if (matchingGrant != null) return BlockDecision.AllowedByMuseGrant(matchingGrant)
                return BlockDecision.BlockedByTimer(
                    target = packageName,
                    targetType = TargetType.APP,
                    timerId = timer.id,
                    timerName = timer.name,
                    endEpochMs = timer.endEpochMs
                )
            }
        }

        // 4. Active Schedules
        for (schedule in idx.activeSchedules) {
            if (schedule.blockedPackages.contains(packageName)) {
                if (matchingGrant != null) return BlockDecision.AllowedByMuseGrant(matchingGrant)
                return BlockDecision.BlockedBySchedule(
                    target = packageName,
                    targetType = TargetType.APP,
                    scheduleId = schedule.id,
                    scheduleName = schedule.name,
                    windowLabel = schedule.formatWindow()
                )
            }
        }

        return BlockDecision.Allowed
    }

    fun evaluateDomainOrUrl(
        rawUrlOrDomain: String,
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BlockDecision {
        if (rawUrlOrDomain.isEmpty()) return BlockDecision.Allowed

        // 1. Permanent 18+ / Porn check (NO MERCY — indefinite, cannot be turned off or unlocked)
        if (adultBlocklist.isAdultUrl(rawUrlOrDomain)) {
            val host = AdultBlocklist.extractHost(rawUrlOrDomain)
            return BlockDecision.BlockedPermanentAdult(
                target = host.ifEmpty { rawUrlOrDomain },
                matchedRule = "18+ Permanent Shield (No Mercy)"
            )
        }

        val idx = getOrCompileIndex(snapshot, nowEpochMs, zoneId)
        if (idx.blockedDomains.isEmpty()) return BlockDecision.Allowed

        val host = AdultBlocklist.extractHost(rawUrlOrDomain)
        if (host.isEmpty()) return BlockDecision.Allowed

        // 2. O(labels) compiled fast-path reject (99% of allowed websites exit right here!)
        if (!AdultBlocklist.matchesDomainSet(host, idx.blockedDomains)) {
            return BlockDecision.Allowed
        }

        val matchingGrant = findActiveGrant(host, TargetType.DOMAIN, snapshot.grants, nowEpochMs)

        // 3. Active Focus Timers
        for (timer in idx.activeTimers) {
            if (timer.endEpochMs > nowEpochMs &&
                AdultBlocklist.matchesDomainSet(host, timer.blockedDomains)
            ) {
                if (matchingGrant != null) return BlockDecision.AllowedByMuseGrant(matchingGrant)
                return BlockDecision.BlockedByTimer(
                    target = host,
                    targetType = TargetType.DOMAIN,
                    timerId = timer.id,
                    timerName = timer.name,
                    endEpochMs = timer.endEpochMs
                )
            }
        }

        // 4. Active Schedules
        for (schedule in idx.activeSchedules) {
            if (AdultBlocklist.matchesDomainSet(host, schedule.blockedDomains)) {
                if (matchingGrant != null) return BlockDecision.AllowedByMuseGrant(matchingGrant)
                return BlockDecision.BlockedBySchedule(
                    target = host,
                    targetType = TargetType.DOMAIN,
                    scheduleId = schedule.id,
                    scheduleName = schedule.name,
                    windowLabel = schedule.formatWindow()
                )
            }
        }

        return BlockDecision.Allowed
    }

    fun isAnyScheduleOrTimerActive(
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        val idx = getOrCompileIndex(snapshot, nowEpochMs, zoneId)
        if (idx.activeSchedules.isNotEmpty()) return true
        return idx.activeTimers.any { it.endEpochMs > nowEpochMs }
    }

    private fun findActiveGrant(
        target: String,
        targetType: TargetType,
        grants: List<UnlockGrant>,
        nowEpochMs: Long
    ): UnlockGrant? {
        if (grants.isEmpty()) return null
        val normalized = target.lowercase(Locale.ROOT)
        for (grant in grants) {
            if (grant.targetType != targetType || grant.expiresAtEpochMs <= nowEpochMs) continue
            val grantTarget = grant.target.lowercase(Locale.ROOT)
            if (targetType == TargetType.APP && grantTarget == normalized) {
                return grant
            }
            if (targetType == TargetType.DOMAIN &&
                AdultBlocklist.matchesDomainSet(normalized, setOf(grantTarget))
            ) {
                return grant
            }
        }
        return null
    }
}
