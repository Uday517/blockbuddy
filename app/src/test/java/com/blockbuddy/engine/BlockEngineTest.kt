package com.blockbuddy.engine

import com.blockbuddy.data.AdultBlocklist
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.BlockSchedule
import com.blockbuddy.model.FocusTimer
import com.blockbuddy.model.MuseConfig
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrant
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class BlockEngineTest {

    private val adultBlocklist = AdultBlocklist()
    private val engine = BlockEngine(adultBlocklist)
    private val utc = ZoneOffset.UTC

    private fun epochAt(hour: Int, minute: Int, dayOfMonth: Int = 28): Long {
        // 2026-12-28 is a Monday (DayOfWeek = 1)
        return ZonedDateTime.of(2026, 12, dayOfMonth, hour, minute, 0, 0, utc)
            .toInstant()
            .toEpochMilli()
    }

    private fun baseSnapshot(
        schedules: List<BlockSchedule> = emptyList(),
        timers: List<FocusTimer> = emptyList(),
        grants: List<UnlockGrant> = emptyList()
    ) = BlockPolicySnapshot(
        schedules = schedules,
        timers = timers,
        grants = grants,
        museConfig = MuseConfig(sharedSecretHex = "00".repeat(32))
    )

    @Test
    fun schedule0800To2300BlocksAt1900AndAllowsOutsideWindow() {
        val schedule = BlockSchedule(
            name = "Daytime Focus",
            startMinuteOfDay = 8 * 60,
            endMinuteOfDay = 23 * 60,
            daysOfWeek = setOf(1, 2, 3, 4, 5, 6, 7),
            blockedPackages = setOf("com.twitter.android"),
            blockedDomains = setOf("x.com", "twitter.com"),
            enabled = true
        )
        val snapshot = baseSnapshot(schedules = listOf(schedule))

        // At 19:00 -> blocked
        val at1900 = epochAt(19, 0)
        assertTrue(engine.evaluateApp("com.twitter.android", snapshot, at1900, utc) is BlockDecision.BlockedBySchedule)
        assertTrue(engine.evaluateDomainOrUrl("https://x.com/home", snapshot, at1900, utc) is BlockDecision.BlockedBySchedule)
        assertTrue(engine.evaluateDomainOrUrl("mobile.x.com", snapshot, at1900, utc) is BlockDecision.BlockedBySchedule)

        // At 23:30 -> allowed
        val at2330 = epochAt(23, 30)
        assertTrue(engine.evaluateApp("com.twitter.android", snapshot, at2330, utc) is BlockDecision.Allowed)
        assertTrue(engine.evaluateDomainOrUrl("x.com", snapshot, at2330, utc) is BlockDecision.Allowed)

        // At 07:59 -> allowed
        val at0759 = epochAt(7, 59)
        assertTrue(engine.evaluateApp("com.twitter.android", snapshot, at0759, utc) is BlockDecision.Allowed)
    }

    @Test
    fun overnightScheduleBlocksAcrossMidnight() {
        val overnight = BlockSchedule(
            name = "Night Shield",
            startMinuteOfDay = 22 * 60,
            endMinuteOfDay = 6 * 60,
            daysOfWeek = setOf(1), // Monday night -> Tuesday 06:00
            blockedDomains = setOf("x.com"),
            enabled = true
        )
        val snapshot = baseSnapshot(schedules = listOf(overnight))

        // Tuesday 02:00 (Dec 29) should still be blocked by Monday's overnight schedule
        val tue0200 = epochAt(2, 0, dayOfMonth = 29)
        assertTrue(engine.evaluateDomainOrUrl("x.com", snapshot, tue0200, utc) is BlockDecision.BlockedBySchedule)

        // Tuesday 06:05 should be allowed
        val tue0605 = epochAt(6, 5, dayOfMonth = 29)
        assertTrue(engine.evaluateDomainOrUrl("x.com", snapshot, tue0605, utc) is BlockDecision.Allowed)
    }

    @Test
    fun museGrantTemporarilyUnlocksScheduledAppAndRelocksAfterExpiry() {
        val schedule = BlockSchedule(
            name = "Daytime Focus",
            startMinuteOfDay = 8 * 60,
            endMinuteOfDay = 23 * 60,
            blockedPackages = setOf("com.twitter.android"),
            blockedDomains = setOf("x.com"),
            enabled = true
        )
        val at1900 = epochAt(19, 0)
        val grant = UnlockGrant(
            target = "com.twitter.android",
            targetType = TargetType.APP,
            grantedBy = "Muse",
            reason = "Urgent work DM",
            grantedAtEpochMs = at1900,
            expiresAtEpochMs = at1900 + 10 * 60_000L
        )
        val snapshot = baseSnapshot(schedules = listOf(schedule), grants = listOf(grant))

        // At 19:05 -> allowed by Muse grant
        val at1905 = epochAt(19, 5)
        assertTrue(engine.evaluateApp("com.twitter.android", snapshot, at1905, utc) is BlockDecision.AllowedByMuseGrant)

        // At 19:11 -> grant expired -> blocked again!
        val at1911 = epochAt(19, 11)
        assertTrue(engine.evaluateApp("com.twitter.android", snapshot, at1911, utc) is BlockDecision.BlockedBySchedule)
    }

    @Test
    fun permanentAdultBlockHasNoMercyEvenWithNoSchedulesAndInjectedGrant() {
        val at1900 = epochAt(19, 0)
        // Even if someone forcibly injects a Muse grant for pornhub.com, it MUST STILL BE BLOCKED!
        val forgedGrant = UnlockGrant(
            target = "pornhub.com",
            targetType = TargetType.DOMAIN,
            grantedBy = "Muse",
            reason = "Attempted bypass",
            grantedAtEpochMs = at1900,
            expiresAtEpochMs = at1900 + 60 * 60_000L
        )
        val snapshot = baseSnapshot(schedules = emptyList(), timers = emptyList(), grants = listOf(forgedGrant))

        assertTrue(engine.evaluateDomainOrUrl("https://www.pornhub.com/view", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateDomainOrUrl("m.xvideos.com", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateDomainOrUrl("anything.xxx", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateDomainOrUrl("https://www.google.com/search?q=free+porn+videos", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateDomainOrUrl("https://www.google.com/search?q=%70%6f%72%6e", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateDomainOrUrl("p\u200Bornhub.com", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateDomainOrUrl("https://www.reddit.com/r/nsfw/top", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
        assertTrue(engine.evaluateApp("com.pornhub.app", snapshot, at1900, utc) is BlockDecision.BlockedPermanentAdult)
    }
}
