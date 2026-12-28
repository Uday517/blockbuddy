package com.blockbuddy.model

import java.util.UUID

enum class TargetType {
    APP,
    DOMAIN
}

data class BlockSchedule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** Minutes since midnight, 0..1439 (e.g., 8:00 AM = 480) */
    val startMinuteOfDay: Int,
    /** Minutes since midnight, 0..1439 (e.g., 11:00 PM = 1380). Supports overnight when end < start. */
    val endMinuteOfDay: Int,
    /** ISO-8601 DayOfWeek values: 1 = Monday .. 7 = Sunday */
    val daysOfWeek: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7),
    val blockedPackages: Set<String> = emptySet(),
    val blockedDomains: Set<String> = emptySet(),
    val enabled: Boolean = true
) {
    fun formatWindow(): String {
        val sh = startMinuteOfDay / 60
        val sm = startMinuteOfDay % 60
        val eh = endMinuteOfDay / 60
        val em = endMinuteOfDay % 60
        return String.format("%02d:%02d – %02d:%02d", sh, sm, eh, em)
    }
}

data class FocusTimer(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val createdAtEpochMs: Long,
    val endEpochMs: Long,
    val blockedPackages: Set<String> = emptySet(),
    val blockedDomains: Set<String> = emptySet()
)

data class UnlockGrant(
    val id: String = UUID.randomUUID().toString(),
    val target: String,
    val targetType: TargetType,
    val grantedBy: String,
    val reason: String,
    val grantedAtEpochMs: Long,
    val expiresAtEpochMs: Long
)

data class MuseAuditEntry(
    val timestampMs: Long,
    val target: String,
    val targetType: TargetType,
    val approved: Boolean,
    val source: String,
    val reason: String,
    val durationMinutes: Int
)

data class MuseConfig(
    val sharedSecretHex: String,
    val trustedAssistantPackages: Set<String> = emptySet(),
    val useLocalLlm: Boolean = false,
    val localLlmEndpoint: String = "http://127.0.0.1:11434/v1/chat/completions",
    val localLlmModel: String = "llama3.2",
    val maxUnlockMinutes: Int = 30,
    val dailyUnlockLimit: Int = 5,
    val antiTamperArmed: Boolean = false,
    val localApiEnabled: Boolean = true,
    val museAppPackage: String = "",
    val vpnBypassPackages: Set<String> = emptySet(),
    val discreetMode: Boolean = false
)

data class PendingMuseChallenge(
    val code: String,
    val target: String,
    val targetType: TargetType,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long
)

data class BlockPolicySnapshot(
    val schedules: List<BlockSchedule> = emptyList(),
    val timers: List<FocusTimer> = emptyList(),
    val grants: List<UnlockGrant> = emptyList(),
    val museConfig: MuseConfig
)

sealed class BlockDecision {
    data object Allowed : BlockDecision()

    data class AllowedByMuseGrant(
        val grant: UnlockGrant
    ) : BlockDecision()

    data class BlockedPermanentAdult(
        val target: String,
        val matchedRule: String
    ) : BlockDecision()

    data class BlockedBySchedule(
        val target: String,
        val targetType: TargetType,
        val scheduleId: String,
        val scheduleName: String,
        val windowLabel: String
    ) : BlockDecision()

    data class BlockedByTimer(
        val target: String,
        val targetType: TargetType,
        val timerId: String,
        val timerName: String,
        val endEpochMs: Long
    ) : BlockDecision()
}

enum class UnlockRejectionReason {
    PERMANENT_ADULT_BLOCK,
    INVALID_SIGNATURE,
    EXPIRED_TIMESTAMP,
    REPLAYED_NONCE,
    UNTRUSTED_CALLER,
    DAILY_LIMIT_REACHED,
    INVALID_DURATION
}

sealed class UnlockGrantResult {
    data class Granted(val grant: UnlockGrant) : UnlockGrantResult()
    data class Rejected(val reason: UnlockRejectionReason, val message: String) : UnlockGrantResult()
}
