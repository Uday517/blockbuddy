package com.blockbuddy.engine

import com.blockbuddy.data.AdultBlocklist
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrant
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Pure, lock-free, zero-I/O decision engine evaluated on every Accessibility or DNS event.
 *
 * Precedence order (strictly enforced):
 * 1. Permanent 18+ / Adult block -> ALWAYS BLOCKED (no schedules, no timers, no Muse unlocks).
 * 2. Active Focus Timers -> BLOCKED unless a valid, unexpired Muse UnlockGrant exists.
 * 3. Active Schedules -> BLOCKED unless a valid, unexpired Muse UnlockGrant exists.
 * 4. Otherwise -> ALLOWED.
 */
class BlockEngine(
    private val adultBlocklist: AdultBlocklist
) {

    fun evaluateApp(
        packageName: String,
        snapshot: BlockPolicySnapshot,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): BlockDecision {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == "com.blockbuddy") return BlockDecision.Allowed

        // 1. Permanent 18+ app check (NO MERCY)
        if (adultBlocklist.isAdultApp(pkg)) {
            return BlockDecision.BlockedPermanentAdult(pkg, "18+ Permanent Shield")
        }

        val matchingGrant = findActiveGrant(pkg, TargetType.APP, snapshot.grants, nowEpochMs)

        // 2. Active Focus Timers
        for (timer in snapshot.timers) {
            if (timer.endEpochMs > nowEpochMs && timer.blockedPackages.contains(pkg)) {
                if (matchingGrant != null) {
                    return BlockDecision.AllowedByMuseGrant(matchingGrant)
                }
                return BlockDecision.BlockedByTimer(
                    target = pkg,
                    targetType = TargetType.APP,
                    timerId = timer.id,
                    timerName = timer.name,
                    endEpochMs = timer.endEpochMs
                )
            }
        }

        // 3. Active Schedules
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zoneId)
        for (schedule in snapshot.schedules) {
            if (schedule.blockedPackages.contains(pkg) &&
                ScheduleEvaluator.isScheduleActive(schedule, nowZdt)
            ) {
                if (matchingGrant != null) {
                    return BlockDecision.AllowedByMuseGrant(matchingGrant)
                }
                return BlockDecision.BlockedBySchedule(
                    target = pkg,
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
        val cleaned = rawUrlOrDomain.trim()
        if (cleaned.isEmpty()) return BlockDecision.Allowed

        val host = AdultBlocklist.extractHost(cleaned)

        // 1. Permanent 18+ / Porn check (NO MERCY — indefinite, cannot be turned off or unlocked)
        if (adultBlocklist.isAdultUrl(cleaned)) {
            return BlockDecision.BlockedPermanentAdult(
                target = host.ifEmpty { cleaned },
                matchedRule = "18+ Permanent Shield (No Mercy)"
            )
        }

        if (host.isEmpty()) return BlockDecision.Allowed

        val matchingGrant = findActiveGrant(host, TargetType.DOMAIN, snapshot.grants, nowEpochMs)

        // 2. Active Focus Timers
        for (timer in snapshot.timers) {
            if (timer.endEpochMs > nowEpochMs &&
                AdultBlocklist.matchesDomainSet(host, timer.blockedDomains)
            ) {
                if (matchingGrant != null) {
                    return BlockDecision.AllowedByMuseGrant(matchingGrant)
                }
                return BlockDecision.BlockedByTimer(
                    target = host,
                    targetType = TargetType.DOMAIN,
                    timerId = timer.id,
                    timerName = timer.name,
                    endEpochMs = timer.endEpochMs
                )
            }
        }

        // 3. Active Schedules
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zoneId)
        for (schedule in snapshot.schedules) {
            if (AdultBlocklist.matchesDomainSet(host, schedule.blockedDomains) &&
                ScheduleEvaluator.isScheduleActive(schedule, nowZdt)
            ) {
                if (matchingGrant != null) {
                    return BlockDecision.AllowedByMuseGrant(matchingGrant)
                }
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
        if (snapshot.timers.any { it.endEpochMs > nowEpochMs }) return true
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), zoneId)
        return snapshot.schedules.any { ScheduleEvaluator.isScheduleActive(it, nowZdt) }
    }

    private fun findActiveGrant(
        target: String,
        targetType: TargetType,
        grants: List<UnlockGrant>,
        nowEpochMs: Long
    ): UnlockGrant? {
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
