package com.blockbuddy.data

import android.content.Context
import android.content.SharedPreferences
import com.blockbuddy.engine.BlockEngine
import com.blockbuddy.engine.ScheduleEvaluator
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.BlockSchedule
import com.blockbuddy.model.FocusTimer
import com.blockbuddy.model.MuseAuditEntry
import com.blockbuddy.model.MuseConfig
import com.blockbuddy.model.PendingMuseChallenge
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrant
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.model.UnlockRejectionReason
import com.blockbuddy.security.MuseCrypto
import com.blockbuddy.service.MuseAppVerdictParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Fully local, thread-safe policy store backed by SharedPreferences + JSON.
 *
 * Exposes an [AtomicReference]-backed [currentSnapshot] so hot-path services
 * (AccessibilityService & DNS VPN) read policy with ZERO disk I/O and ZERO locks.
 */
class BlockPolicyStore(
    context: Context,
    private val adultBlocklist: AdultBlocklist
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val snapshotRef = AtomicReference<BlockPolicySnapshot>()
    private val pendingChallengeRef = AtomicReference<PendingMuseChallenge?>(null)
    private val _snapshotFlow = MutableStateFlow(loadInitialSnapshot())
    val snapshotFlow: StateFlow<BlockPolicySnapshot> = _snapshotFlow.asStateFlow()

    private val _auditLogFlow = MutableStateFlow(loadAuditLog())
    val auditLogFlow: StateFlow<List<MuseAuditEntry>> = _auditLogFlow.asStateFlow()

    init {
        snapshotRef.set(_snapshotFlow.value)
    }

    fun currentSnapshot(): BlockPolicySnapshot = snapshotRef.get()

    fun createMuseChallenge(
        target: String,
        targetType: TargetType,
        nowEpochMs: Long = System.currentTimeMillis()
    ): PendingMuseChallenge {
        val challenge = PendingMuseChallenge(
            code = MuseAppVerdictParser.generateChallengeCode(),
            target = target,
            targetType = targetType,
            createdAtEpochMs = nowEpochMs,
            expiresAtEpochMs = nowEpochMs + 5 * 60_000L // 5-minute single-use window
        )
        pendingChallengeRef.set(challenge)
        return challenge
    }

    fun getActiveChallenge(nowEpochMs: Long = System.currentTimeMillis()): PendingMuseChallenge? {
        val c = pendingChallengeRef.get() ?: return null
        if (c.expiresAtEpochMs <= nowEpochMs) {
            pendingChallengeRef.compareAndSet(c, null)
            return null
        }
        return c
    }

    @Synchronized
    fun consumeMuseChallenge(
        expectedCode: String,
        durationMinutes: Int,
        source: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): UnlockGrantResult? {
        val active = getActiveChallenge(nowEpochMs) ?: return null
        if (!active.code.equals(expectedCode, ignoreCase = true)) return null
        // Clear immediately so it can NEVER be reused
        pendingChallengeRef.set(null)
        return grantMuseUnlock(
            target = active.target,
            targetType = active.targetType,
            durationMinutes = durationMinutes,
            grantedBy = source,
            reason = "Approved inside Muse app (challenge ${active.code})",
            nowEpochMs = nowEpochMs
        )
    }

    @Synchronized
    fun addSchedule(schedule: BlockSchedule) {
        val current = currentSnapshot()
        val normalized = schedule.copy(
            blockedDomains = schedule.blockedDomains
                .map { AdultBlocklist.extractHost(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        )
        val updated = current.copy(schedules = current.schedules + normalized)
        persistSnapshot(updated)
    }

    /**
     * Updates a schedule ONLY if it is not currently active (tamper-proof while running).
     * Returns false if blocked because the schedule is currently enforcing.
     */
    @Synchronized
    fun updateSchedule(schedule: BlockSchedule, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        val current = currentSnapshot()
        val existing = current.schedules.find { it.id == schedule.id } ?: return false
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), ZoneId.systemDefault())
        if (ScheduleEvaluator.isScheduleActive(existing, nowZdt)) {
            return false
        }
        val normalized = schedule.copy(
            blockedDomains = schedule.blockedDomains
                .map { AdultBlocklist.extractHost(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        )
        val updated = current.copy(
            schedules = current.schedules.map { if (it.id == schedule.id) normalized else it }
        )
        persistSnapshot(updated)
        return true
    }

    /**
     * Deletes a schedule ONLY if it is not currently active.
     */
    @Synchronized
    fun deleteSchedule(scheduleId: String, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        val current = currentSnapshot()
        val existing = current.schedules.find { it.id == scheduleId } ?: return false
        val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowEpochMs), ZoneId.systemDefault())
        if (ScheduleEvaluator.isScheduleActive(existing, nowZdt)) {
            return false
        }
        val updated = current.copy(
            schedules = current.schedules.filterNot { it.id == scheduleId }
        )
        persistSnapshot(updated)
        return true
    }

    @Synchronized
    fun startFocusTimer(
        name: String,
        durationMinutes: Int,
        blockedPackages: Set<String>,
        blockedDomains: Set<String>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): FocusTimer {
        val clampedMinutes = durationMinutes.coerceIn(1, 24 * 60)
        val timer = FocusTimer(
            name = name.ifBlank { "Focus Lock (${clampedMinutes}m)" },
            createdAtEpochMs = nowEpochMs,
            endEpochMs = nowEpochMs + clampedMinutes * 60_000L,
            blockedPackages = blockedPackages,
            blockedDomains = blockedDomains
                .map { AdultBlocklist.extractHost(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        )
        val current = currentSnapshot()
        val activeTimers = current.timers.filter { it.endEpochMs > nowEpochMs }
        persistSnapshot(current.copy(timers = activeTimers + timer))
        return timer
    }

    @Synchronized
    fun pruneExpired(nowEpochMs: Long = System.currentTimeMillis()) {
        val current = currentSnapshot()
        val validTimers = current.timers.filter { it.endEpochMs > nowEpochMs }
        val validGrants = current.grants.filter { it.expiresAtEpochMs > nowEpochMs }
        if (validTimers.size != current.timers.size || validGrants.size != current.grants.size) {
            persistSnapshot(current.copy(timers = validTimers, grants = validGrants))
        }
    }

    /**
     * Issues a temporary Muse unlock grant for a scheduled/timer-blocked app or website.
     * NEVER grants unlocks for 18+/adult content under any circumstance.
     */
    @Synchronized
    fun grantMuseUnlock(
        target: String,
        targetType: TargetType,
        durationMinutes: Int,
        grantedBy: String,
        reason: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): UnlockGrantResult {
        val normalizedTarget = if (targetType == TargetType.DOMAIN) {
            AdultBlocklist.extractHost(target)
        } else {
            target.trim()
        }

        // HARD RULE: Absolutely no mercy for 18+ / porn
        val isAdult = when (targetType) {
            TargetType.DOMAIN -> adultBlocklist.isAdultUrl(normalizedTarget) || adultBlocklist.isAdultDomain(normalizedTarget)
            TargetType.APP -> adultBlocklist.isAdultApp(normalizedTarget)
        }
        if (isAdult) {
            recordAudit(
                MuseAuditEntry(
                    timestampMs = nowEpochMs,
                    target = normalizedTarget,
                    targetType = targetType,
                    approved = false,
                    source = grantedBy,
                    reason = "REJECTED: Permanent 18+ shield cannot be unlocked",
                    durationMinutes = 0
                )
            )
            return UnlockGrantResult.Rejected(
                UnlockRejectionReason.PERMANENT_ADULT_BLOCK,
                "18+ / adult content is permanently blocked with no exceptions."
            )
        }

        val config = currentSnapshot().museConfig
        if (durationMinutes !in 1..config.maxUnlockMinutes) {
            return UnlockGrantResult.Rejected(
                UnlockRejectionReason.INVALID_DURATION,
                "Duration must be between 1 and ${config.maxUnlockMinutes} minutes."
            )
        }

        // Enforce daily unlock budget
        val todayStartMs = LocalDate.now(ZoneId.systemDefault())
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val approvalsToday = _auditLogFlow.value.count { it.approved && it.timestampMs >= todayStartMs }
        if (approvalsToday >= config.dailyUnlockLimit) {
            recordAudit(
                MuseAuditEntry(
                    timestampMs = nowEpochMs,
                    target = normalizedTarget,
                    targetType = targetType,
                    approved = false,
                    source = grantedBy,
                    reason = "REJECTED: Daily Muse unlock budget (${config.dailyUnlockLimit}) reached",
                    durationMinutes = 0
                )
            )
            return UnlockGrantResult.Rejected(
                UnlockRejectionReason.DAILY_LIMIT_REACHED,
                "Daily unlock limit (${config.dailyUnlockLimit}) reached. Stay focused until your schedule ends."
            )
        }

        val grant = UnlockGrant(
            target = normalizedTarget,
            targetType = targetType,
            grantedBy = grantedBy,
            reason = reason.take(240),
            grantedAtEpochMs = nowEpochMs,
            expiresAtEpochMs = nowEpochMs + durationMinutes * 60_000L
        )

        val current = currentSnapshot()
        val cleanedGrants = current.grants.filter {
            it.expiresAtEpochMs > nowEpochMs &&
                !(it.targetType == targetType && it.target.equals(normalizedTarget, ignoreCase = true))
        }
        persistSnapshot(current.copy(grants = cleanedGrants + grant))

        recordAudit(
            MuseAuditEntry(
                timestampMs = nowEpochMs,
                target = normalizedTarget,
                targetType = targetType,
                approved = true,
                source = grantedBy,
                reason = reason.take(240),
                durationMinutes = durationMinutes
            )
        )
        return UnlockGrantResult.Granted(grant)
    }

    fun remainingDailyUnlocks(nowEpochMs: Long = System.currentTimeMillis()): Int {
        val config = currentSnapshot().museConfig
        val todayStartMs = LocalDate.now(ZoneId.systemDefault())
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val approvalsToday = _auditLogFlow.value.count { it.approved && it.timestampMs >= todayStartMs }
        return (config.dailyUnlockLimit - approvalsToday).coerceAtLeast(0)
    }

    fun isAntiTamperTemporarilyDisarmed(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        return currentSnapshot().grants.any {
            it.expiresAtEpochMs > nowEpochMs &&
                it.target.equals(ANTI_TAMPER_DISARM_TARGET, ignoreCase = true)
        }
    }

    @Synchronized
    fun updateMuseConfig(
        transform: (MuseConfig) -> MuseConfig,
        blockEngine: BlockEngine,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Boolean {
        val current = currentSnapshot()
        val updatedConfig = transform(current.museConfig)
        // Once Anti-Tamper is armed, ONLY Muse can disarm it (via a temporary Muse disarm grant).
        if (current.museConfig.antiTamperArmed && !updatedConfig.antiTamperArmed &&
            !isAntiTamperTemporarilyDisarmed(nowEpochMs)
        ) {
            return false
        }
        persistSnapshot(current.copy(museConfig = updatedConfig))
        return true
    }

    @Synchronized
    fun rotateMuseSecret(): String {
        val newSecret = MuseCrypto.generateSecretHex()
        val current = currentSnapshot()
        persistSnapshot(current.copy(museConfig = current.museConfig.copy(sharedSecretHex = newSecret)))
        return newSecret
    }

    @Synchronized
    fun recordAudit(entry: MuseAuditEntry) {
        val updated = (listOf(entry) + _auditLogFlow.value).take(MAX_AUDIT_ENTRIES)
        _auditLogFlow.value = updated
        val arr = JSONArray()
        updated.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("ts", e.timestampMs)
                    put("target", e.target)
                    put("type", e.targetType.name)
                    put("approved", e.approved)
                    put("source", e.source)
                    put("reason", e.reason)
                    put("dur", e.durationMinutes)
                }
            )
        }
        prefs.edit().putString(KEY_AUDIT_LOG, arr.toString()).apply()
    }

    private fun persistSnapshot(snapshot: BlockPolicySnapshot) {
        snapshotRef.set(snapshot)
        _snapshotFlow.value = snapshot

        val root = JSONObject().apply {
            put("schedules", JSONArray().apply {
                snapshot.schedules.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id)
                        put("name", s.name)
                        put("start", s.startMinuteOfDay)
                        put("end", s.endMinuteOfDay)
                        put("days", JSONArray(s.daysOfWeek.toList()))
                        put("pkgs", JSONArray(s.blockedPackages.toList()))
                        put("domains", JSONArray(s.blockedDomains.toList()))
                        put("enabled", s.enabled)
                    })
                }
            })
            put("timers", JSONArray().apply {
                snapshot.timers.forEach { t ->
                    put(JSONObject().apply {
                        put("id", t.id)
                        put("name", t.name)
                        put("created", t.createdAtEpochMs)
                        put("end", t.endEpochMs)
                        put("pkgs", JSONArray(t.blockedPackages.toList()))
                        put("domains", JSONArray(t.blockedDomains.toList()))
                    })
                }
            })
            put("grants", JSONArray().apply {
                snapshot.grants.forEach { g ->
                    put(JSONObject().apply {
                        put("id", g.id)
                        put("target", g.target)
                        put("type", g.targetType.name)
                        put("by", g.grantedBy)
                        put("reason", g.reason)
                        put("grantedAt", g.grantedAtEpochMs)
                        put("expiresAt", g.expiresAtEpochMs)
                    })
                }
            })
            put("muse", JSONObject().apply {
                val m = snapshot.museConfig
                put("secret", m.sharedSecretHex)
                put("trustedPkgs", JSONArray(m.trustedAssistantPackages.toList()))
                put("useLocalLlm", m.useLocalLlm)
                put("llmEndpoint", m.localLlmEndpoint)
                put("llmModel", m.localLlmModel)
                put("maxUnlockMin", m.maxUnlockMinutes)
                put("dailyLimit", m.dailyUnlockLimit)
                put("antiTamper", m.antiTamperArmed)
                put("localApi", m.localApiEnabled)
                put("museAppPkg", m.museAppPackage)
                put("vpnBypass", JSONArray(m.vpnBypassPackages.toList()))
                put("discreetMode", m.discreetMode)
            })
        }

        prefs.edit().putString(KEY_POLICY_JSON, root.toString()).apply()
    }

    private fun loadInitialSnapshot(): BlockPolicySnapshot {
        val raw = prefs.getString(KEY_POLICY_JSON, null)
        if (raw.isNullOrBlank()) {
            val defaultSnapshot = createDefaultSnapshot()
            // Persist immediately so the generated Muse secret stays stable across restarts
            persistInitial(defaultSnapshot)
            return defaultSnapshot
        }
        return try {
            parseSnapshot(JSONObject(raw))
        } catch (_: Exception) {
            createDefaultSnapshot()
        }
    }

    private fun persistInitial(snapshot: BlockPolicySnapshot) {
        snapshotRef.set(snapshot)
        // Save without touching _snapshotFlow (not yet constructed)
        val root = JSONObject().apply {
            put("schedules", JSONArray().apply {
                snapshot.schedules.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id)
                        put("name", s.name)
                        put("start", s.startMinuteOfDay)
                        put("end", s.endMinuteOfDay)
                        put("days", JSONArray(s.daysOfWeek.toList()))
                        put("pkgs", JSONArray(s.blockedPackages.toList()))
                        put("domains", JSONArray(s.blockedDomains.toList()))
                        put("enabled", s.enabled)
                    })
                }
            })
            put("timers", JSONArray())
            put("grants", JSONArray())
            put("muse", JSONObject().apply {
                val m = snapshot.museConfig
                put("secret", m.sharedSecretHex)
                put("trustedPkgs", JSONArray(m.trustedAssistantPackages.toList()))
                put("useLocalLlm", m.useLocalLlm)
                put("llmEndpoint", m.localLlmEndpoint)
                put("llmModel", m.localLlmModel)
                put("maxUnlockMin", m.maxUnlockMinutes)
                put("dailyLimit", m.dailyUnlockLimit)
                put("antiTamper", m.antiTamperArmed)
            })
        }
        prefs.edit().putString(KEY_POLICY_JSON, root.toString()).apply()
    }

    private fun createDefaultSnapshot(): BlockPolicySnapshot {
        val defaultSchedule = BlockSchedule(
            name = "Daytime Focus (08:00 – 23:00)",
            startMinuteOfDay = 8 * 60,
            endMinuteOfDay = 23 * 60,
            daysOfWeek = setOf(1, 2, 3, 4, 5, 6, 7),
            blockedPackages = setOf(
                "com.twitter.android",
                "com.instagram.android",
                "com.reddit.frontpage",
                "com.zhiliaoapp.musically"
            ),
            blockedDomains = setOf(
                "x.com",
                "twitter.com",
                "instagram.com",
                "reddit.com",
                "tiktok.com",
                "facebook.com",
                "threads.net"
            ),
            enabled = false
        )
        return BlockPolicySnapshot(
            schedules = listOf(defaultSchedule),
            timers = emptyList(),
            grants = emptyList(),
            museConfig = MuseConfig(sharedSecretHex = MuseCrypto.generateSecretHex())
        )
    }

    private fun parseSnapshot(root: JSONObject): BlockPolicySnapshot {
        val schedules = mutableListOf<BlockSchedule>()
        val sArr = root.optJSONArray("schedules") ?: JSONArray()
        for (i in 0 until sArr.length()) {
            val o = sArr.getJSONObject(i)
            schedules.add(
                BlockSchedule(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    startMinuteOfDay = o.getInt("start"),
                    endMinuteOfDay = o.getInt("end"),
                    daysOfWeek = o.optJSONArray("days").toIntSet(),
                    blockedPackages = o.optJSONArray("pkgs").toStringSet(),
                    blockedDomains = o.optJSONArray("domains").toStringSet(),
                    enabled = o.optBoolean("enabled", true)
                )
            )
        }

        val timers = mutableListOf<FocusTimer>()
        val tArr = root.optJSONArray("timers") ?: JSONArray()
        for (i in 0 until tArr.length()) {
            val o = tArr.getJSONObject(i)
            timers.add(
                FocusTimer(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    createdAtEpochMs = o.getLong("created"),
                    endEpochMs = o.getLong("end"),
                    blockedPackages = o.optJSONArray("pkgs").toStringSet(),
                    blockedDomains = o.optJSONArray("domains").toStringSet()
                )
            )
        }

        val grants = mutableListOf<UnlockGrant>()
        val gArr = root.optJSONArray("grants") ?: JSONArray()
        for (i in 0 until gArr.length()) {
            val o = gArr.getJSONObject(i)
            grants.add(
                UnlockGrant(
                    id = o.getString("id"),
                    target = o.getString("target"),
                    targetType = TargetType.valueOf(o.getString("type")),
                    grantedBy = o.getString("by"),
                    reason = o.optString("reason", ""),
                    grantedAtEpochMs = o.getLong("grantedAt"),
                    expiresAtEpochMs = o.getLong("expiresAt")
                )
            )
        }

        val mObj = root.optJSONObject("muse")
        val museConfig = if (mObj != null) {
            MuseConfig(
                sharedSecretHex = mObj.optString("secret").ifBlank { MuseCrypto.generateSecretHex() },
                trustedAssistantPackages = mObj.optJSONArray("trustedPkgs").toStringSet(),
                useLocalLlm = mObj.optBoolean("useLocalLlm", false),
                localLlmEndpoint = mObj.optString("llmEndpoint", "http://127.0.0.1:11434/v1/chat/completions"),
                localLlmModel = mObj.optString("llmModel", "llama3.2"),
                maxUnlockMinutes = mObj.optInt("maxUnlockMin", 30),
                dailyUnlockLimit = mObj.optInt("dailyLimit", 5),
                antiTamperArmed = mObj.optBoolean("antiTamper", false),
                localApiEnabled = mObj.optBoolean("localApi", true),
                museAppPackage = mObj.optString("museAppPkg", ""),
                vpnBypassPackages = mObj.optJSONArray("vpnBypass").toStringSet(),
                discreetMode = mObj.optBoolean("discreetMode", false)
            )
        } else {
            MuseConfig(sharedSecretHex = MuseCrypto.generateSecretHex())
        }

        return BlockPolicySnapshot(
            schedules = schedules,
            timers = timers,
            grants = grants,
            museConfig = museConfig
        )
    }

    private fun loadAuditLog(): List<MuseAuditEntry> {
        val raw = prefs.getString(KEY_AUDIT_LOG, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<MuseAuditEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    MuseAuditEntry(
                        timestampMs = o.getLong("ts"),
                        target = o.getString("target"),
                        targetType = TargetType.valueOf(o.getString("type")),
                        approved = o.getBoolean("approved"),
                        source = o.getString("source"),
                        reason = o.optString("reason", ""),
                        durationMinutes = o.optInt("dur", 0)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun JSONArray?.toIntSet(): Set<Int> {
        if (this == null) return emptySet()
        val set = LinkedHashSet<Int>(length())
        for (i in 0 until length()) set.add(getInt(i))
        return set
    }

    private fun JSONArray?.toStringSet(): Set<String> {
        if (this == null) return emptySet()
        val set = LinkedHashSet<String>(length())
        for (i in 0 until length()) {
            val v = getString(i).trim().lowercase(Locale.ROOT)
            if (v.isNotEmpty()) set.add(v)
        }
        return set
    }

    companion object {
        private const val PREFS_NAME = "blockbuddy_policy_v1"
        private const val KEY_POLICY_JSON = "policy_json"
        private const val KEY_AUDIT_LOG = "muse_audit_log"
        private const val MAX_AUDIT_ENTRIES = 100
        const val ANTI_TAMPER_DISARM_TARGET = "__anti_tamper_disarm__"
    }
}
