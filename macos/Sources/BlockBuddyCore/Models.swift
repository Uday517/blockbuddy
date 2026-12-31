import Foundation

public enum TargetType: String, Codable, Sendable, CaseIterable {
    case app = "APP"
    case domain = "DOMAIN"
}

public struct BlockSchedule: Identifiable, Codable, Equatable, Sendable {
    public let id: String
    public var name: String
    /// Minutes since midnight, 0...1439 (e.g. 08:00 = 480)
    public var startMinuteOfDay: Int
    /// Minutes since midnight, 0...1439 (e.g. 23:00 = 1380). Supports overnight when end < start.
    public var endMinuteOfDay: Int
    /// ISO-8601 DayOfWeek values: 1 = Monday ... 7 = Sunday
    public var daysOfWeek: Set<Int>
    /// macOS bundle identifiers (e.g., "com.hnc.Discord", "com.spotify.client")
    public var blockedBundleIds: Set<String>
    /// Normalized root domains (e.g., "x.com", "youtube.com", "reddit.com")
    public var blockedDomains: Set<String>
    public var enabled: Bool

    public init(
        id: String = UUID().uuidString,
        name: String,
        startMinuteOfDay: Int,
        endMinuteOfDay: Int,
        daysOfWeek: Set<Int> = Set(1...7),
        blockedBundleIds: Set<String> = [],
        blockedDomains: Set<String> = [],
        enabled: Bool = true
    ) {
        self.id = id
        self.name = name
        self.startMinuteOfDay = max(0, min(1439, startMinuteOfDay))
        self.endMinuteOfDay = max(0, min(1439, endMinuteOfDay))
        self.daysOfWeek = daysOfWeek
        self.blockedBundleIds = blockedBundleIds
        self.blockedDomains = blockedDomains
        self.enabled = enabled
    }

    public func formatWindow() -> String {
        let sh = startMinuteOfDay / 60
        let sm = startMinuteOfDay % 60
        let eh = endMinuteOfDay / 60
        let em = endMinuteOfDay % 60
        return String(format: "%02d:%02d – %02d:%02d", sh, sm, eh, em)
    }
}

public struct FocusTimer: Identifiable, Codable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let createdAtEpochMs: Int64
    public let endEpochMs: Int64
    public let blockedBundleIds: Set<String>
    public let blockedDomains: Set<String>

    public init(
        id: String = UUID().uuidString,
        name: String,
        createdAtEpochMs: Int64,
        endEpochMs: Int64,
        blockedBundleIds: Set<String> = [],
        blockedDomains: Set<String> = []
    ) {
        self.id = id
        self.name = name
        self.createdAtEpochMs = createdAtEpochMs
        self.endEpochMs = endEpochMs
        self.blockedBundleIds = blockedBundleIds
        self.blockedDomains = blockedDomains
    }
}

public struct UnlockGrant: Identifiable, Codable, Equatable, Sendable {
    public let id: String
    public let target: String
    public let targetType: TargetType
    public let grantedBy: String
    public let reason: String
    public let grantedAtEpochMs: Int64
    public let expiresAtEpochMs: Int64

    public init(
        id: String = UUID().uuidString,
        target: String,
        targetType: TargetType,
        grantedBy: String,
        reason: String,
        grantedAtEpochMs: Int64,
        expiresAtEpochMs: Int64
    ) {
        self.id = id
        self.target = target
        self.targetType = targetType
        self.grantedBy = grantedBy
        self.reason = reason
        self.grantedAtEpochMs = grantedAtEpochMs
        self.expiresAtEpochMs = expiresAtEpochMs
    }
}

public struct MuseAuditEntry: Identifiable, Codable, Equatable, Sendable {
    public let id: String
    public let timestampMs: Int64
    public let target: String
    public let targetType: TargetType
    public let approved: Bool
    public let source: String
    public let reason: String
    public let durationMinutes: Int

    public init(
        id: String = UUID().uuidString,
        timestampMs: Int64,
        target: String,
        targetType: TargetType,
        approved: Bool,
        source: String,
        reason: String,
        durationMinutes: Int
    ) {
        self.id = id
        self.timestampMs = timestampMs
        self.target = target
        self.targetType = targetType
        self.approved = approved
        self.source = source
        self.reason = reason
        self.durationMinutes = durationMinutes
    }
}

public struct MuseConfig: Codable, Equatable, Sendable {
    public var sharedSecretHex: String
    public var useLocalLlm: Bool
    public var localLlmEndpoint: String
    public var localLlmModel: String
    /// Optional URL for Muse Web (or any web AI chat) opened for BB-XXXX challenge unlocks
    public var museWebUrl: String
    public var maxUnlockMinutes: Int
    public var dailyUnlockLimit: Int
    public var antiTamperArmed: Bool
    public var localApiEnabled: Bool
    public var hostsShieldEnabled: Bool
    public var discreetMode: Bool

    public init(
        sharedSecretHex: String,
        useLocalLlm: Bool = false,
        localLlmEndpoint: String = "http://127.0.0.1:11434/v1/chat/completions",
        localLlmModel: String = "llama3.2",
        museWebUrl: String = "",
        maxUnlockMinutes: Int = 30,
        dailyUnlockLimit: Int = 5,
        antiTamperArmed: Bool = false,
        localApiEnabled: Bool = true,
        hostsShieldEnabled: Bool = false,
        discreetMode: Bool = false
    ) {
        self.sharedSecretHex = sharedSecretHex
        self.useLocalLlm = useLocalLlm
        self.localLlmEndpoint = localLlmEndpoint
        self.localLlmModel = localLlmModel
        self.museWebUrl = museWebUrl
        self.maxUnlockMinutes = maxUnlockMinutes
        self.dailyUnlockLimit = dailyUnlockLimit
        self.antiTamperArmed = antiTamperArmed
        self.localApiEnabled = localApiEnabled
        self.hostsShieldEnabled = hostsShieldEnabled
        self.discreetMode = discreetMode
    }
}

public struct PendingMuseChallenge: Codable, Equatable, Sendable {
    public let code: String
    public let target: String
    public let targetType: TargetType
    public let lockContext: String
    public let createdAtEpochMs: Int64
    public let expiresAtEpochMs: Int64

    public init(
        code: String,
        target: String,
        targetType: TargetType,
        lockContext: String,
        createdAtEpochMs: Int64,
        expiresAtEpochMs: Int64
    ) {
        self.code = code
        self.target = target
        self.targetType = targetType
        self.lockContext = lockContext
        self.createdAtEpochMs = createdAtEpochMs
        self.expiresAtEpochMs = expiresAtEpochMs
    }
}

public struct BlockStats: Codable, Equatable, Sendable {
    public var appsBlocked: Int
    public var sitesBlocked: Int
    public var safeBrowsingBlocked: Int
    public var museUnlocksGranted: Int
    public var museRequestsDenied: Int

    public init(
        appsBlocked: Int = 0,
        sitesBlocked: Int = 0,
        safeBrowsingBlocked: Int = 0,
        museUnlocksGranted: Int = 0,
        museRequestsDenied: Int = 0
    ) {
        self.appsBlocked = appsBlocked
        self.sitesBlocked = sitesBlocked
        self.safeBrowsingBlocked = safeBrowsingBlocked
        self.museUnlocksGranted = museUnlocksGranted
        self.museRequestsDenied = museRequestsDenied
    }
}

public struct BlockPolicySnapshot: Codable, Equatable, Sendable {
    public let schedules: [BlockSchedule]
    public let timers: [FocusTimer]
    public let grants: [UnlockGrant]
    public let museConfig: MuseConfig

    public init(
        schedules: [BlockSchedule] = [],
        timers: [FocusTimer] = [],
        grants: [UnlockGrant] = [],
        museConfig: MuseConfig
    ) {
        self.schedules = schedules
        self.timers = timers
        self.grants = grants
        self.museConfig = museConfig
    }
}

public enum BlockDecision: Equatable, Sendable {
    case allowed
    case allowedByMuseGrant(UnlockGrant)
    case blockedPermanentSafeBrowsing(target: String, matchedRule: String)
    case blockedBySchedule(
        target: String,
        targetType: TargetType,
        scheduleId: String,
        scheduleName: String,
        windowLabel: String
    )
    case blockedByTimer(
        target: String,
        targetType: TargetType,
        timerId: String,
        timerName: String,
        endEpochMs: Int64
    )

    public var isBlocked: Bool {
        switch self {
        case .allowed, .allowedByMuseGrant: return false
        case .blockedPermanentSafeBrowsing, .blockedBySchedule, .blockedByTimer: return true
        }
    }
}

public enum UnlockRejectionReason: String, Codable, Sendable {
    case permanentSafeBrowsingBlock = "PERMANENT_ADULT_BLOCK"
    case invalidSignature = "INVALID_SIGNATURE"
    case expiredTimestamp = "EXPIRED_TIMESTAMP"
    case replayedNonce = "REPLAYED_NONCE"
    case dailyLimitReached = "DAILY_LIMIT_REACHED"
    case invalidDuration = "INVALID_DURATION"
    case invalidChallenge = "INVALID_CHALLENGE"
}

public enum UnlockGrantResult: Equatable, Sendable {
    case granted(UnlockGrant)
    case rejected(reason: UnlockRejectionReason, message: String)
}
