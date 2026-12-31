import Foundation
import CBlockBuddyCore

public enum MuseVerificationStatus: Int32, Sendable {
    case valid = 0
    case invalidSignature = 1
    case expiredTimestamp = 2
    case replayedNonce = 3

    public var codeName: String {
        switch self {
        case .valid: return "VALID"
        case .invalidSignature: return "INVALID_SIGNATURE"
        case .expiredTimestamp: return "EXPIRED_TIMESTAMP"
        case .replayedNonce: return "REPLAYED_NONCE"
        }
    }
}

public enum MuseReply: Equatable, Sendable {
    case keepTalking(replyText: String)
    case denied(replyText: String, cooldownSeconds: Int)
    case approved(replyText: String, durationMinutes: Int, summaryReason: String)
}

/// Safe Swift wrapper around the zero-dependency Rust `blockbuddy-core` C ABI.
public final class RustCore: @unchecked Sendable {
    public static let shared = RustCore()

    private let handle: OpaquePointer

    public init() {
        guard let ptr = bb_core_new() else {
            fatalError("Failed to initialize Rust blockbuddy-core")
        }
        self.handle = ptr
    }

    deinit {
        bb_core_free(handle)
    }

    private static func takeString(_ ptr: UnsafeMutablePointer<CChar>?) -> String {
        guard let ptr else { return "" }
        defer { bb_string_free(ptr) }
        return String(cString: ptr)
    }

    public var safeBrowsingDomainCount: Int {
        Int(bb_safe_browsing_domain_count(handle))
    }

    public func isAdultDomain(_ rawDomain: String) -> Bool {
        rawDomain.withCString { bb_is_adult_domain(handle, $0) }
    }

    public func isAdultUrl(_ rawUrl: String) -> Bool {
        rawUrl.withCString { bb_is_adult_url(handle, $0) }
    }

    public func isAdultApp(_ bundleOrName: String) -> Bool {
        bundleOrName.withCString { bb_is_adult_app(handle, $0) }
    }

    public func extractHost(_ rawInput: String) -> String {
        rawInput.withCString { Self.takeString(bb_extract_host($0)) }
    }

    public func matchesDomainSet(host: String, domainSet: Set<String>) -> Bool {
        guard !host.isEmpty, !domainSet.isEmpty else { return false }
        let joined = domainSet.joined(separator: "\n")
        return host.withCString { hPtr in
            joined.withCString { dPtr in
                bb_matches_domain_list(hPtr, dPtr)
            }
        }
    }

    public func isScheduleActive(_ schedule: BlockSchedule, at date: Date = Date(), calendar: Calendar = .current) -> Bool {
        let comps = calendar.dateComponents([.hour, .minute, .weekday], from: date)
        guard let hour = comps.hour, let minute = comps.minute, let appleWeekday = comps.weekday else {
            return false
        }
        let todayISO = UInt8(appleWeekday == 1 ? 7 : appleWeekday - 1)
        var mask: UInt8 = 0
        for day in schedule.daysOfWeek where (1...7).contains(day) {
            mask |= (1 << UInt8(day - 1))
        }
        return bb_is_schedule_active(
            schedule.enabled,
            Int32(schedule.startMinuteOfDay),
            Int32(schedule.endMinuteOfDay),
            mask,
            todayISO,
            Int32(hour * 60 + minute)
        )
    }

    public func generateSecretHex(bytes: Int = 32) -> String {
        Self.takeString(bb_muse_generate_secret(bytes))
    }

    public func sign(secretHex: String, target: String, durationMinutes: Int, timestampSec: Int64, nonce: String) -> String {
        secretHex.withCString { sPtr in
            target.withCString { tPtr in
                nonce.withCString { nPtr in
                    Self.takeString(bb_muse_sign(sPtr, tPtr, Int32(durationMinutes), timestampSec, nPtr))
                }
            }
        }
    }

    public func verify(
        secretHex: String,
        target: String,
        durationMinutes: Int,
        timestampSec: Int64,
        nonce: String,
        signatureHex: String,
        nowEpochSec: Int64 = Int64(Date().timeIntervalSince1970)
    ) -> MuseVerificationStatus {
        let code = secretHex.withCString { sPtr in
            target.withCString { tPtr in
                nonce.withCString { nPtr in
                    signatureHex.withCString { sigPtr in
                        bb_muse_verify(handle, sPtr, tPtr, Int32(durationMinutes), timestampSec, nPtr, sigPtr, nowEpochSec)
                    }
                }
            }
        }
        return MuseVerificationStatus(rawValue: code) ?? .invalidSignature
    }

    public func isJailbreakAttempt(_ text: String) -> Bool {
        text.withCString { bb_muse_is_jailbreak($0) }
    }

    public func evaluateSocratic(target: String, userMessages: [String], maxUnlockMinutes: Int) -> MuseReply {
        let joined = userMessages.joined(separator: "\u{001E}")
        let rawJson = target.withCString { tPtr in
            joined.withCString { mPtr in
                Self.takeString(bb_muse_evaluate_socratic_json(tPtr, mPtr, Int32(maxUnlockMinutes)))
            }
        }

        struct SocraticPayload: Decodable {
            let status: String
            let reply: String
            let duration_minutes: Int
            let cooldown_seconds: Int
            let summary: String
        }

        guard let data = rawJson.data(using: .utf8),
              let decoded = try? JSONDecoder().decode(SocraticPayload.self, from: data)
        else {
            return .keepTalking(replyText: "Tell me the exact task you need to complete and why it cannot wait.")
        }

        switch decoded.status {
        case "denied":
            return .denied(replyText: decoded.reply, cooldownSeconds: decoded.cooldown_seconds)
        case "approved":
            return .approved(
                replyText: decoded.reply,
                durationMinutes: decoded.duration_minutes,
                summaryReason: decoded.summary
            )
        default:
            return .keepTalking(replyText: decoded.reply)
        }
    }

    public func generateChallengeCode() -> String {
        Self.takeString(bb_muse_generate_challenge_code())
    }

    public func buildPromptForMuse(target: String, lockContext: String, challengeCode: String, maxMinutes: Int) -> String {
        target.withCString { tPtr in
            lockContext.withCString { cPtr in
                challengeCode.withCString { codePtr in
                    Self.takeString(bb_muse_build_prompt(tPtr, cPtr, codePtr, Int32(maxMinutes)))
                }
            }
        }
    }

    public func extractVerdictMinutes(text: String, expectedCode: String, maxMinutes: Int) -> Int? {
        let mins = text.withCString { tPtr in
            expectedCode.withCString { cPtr in
                bb_muse_extract_verdict_minutes(tPtr, cPtr, Int32(maxMinutes))
            }
        }
        return mins > 0 ? Int(mins) : nil
    }

    public func mergeHosts(existingHosts: String, extraDomains: [String], includeSafeBrowsing: Bool = true) -> String {
        let joined = extraDomains.joined(separator: "\n")
        return existingHosts.withCString { ePtr in
            joined.withCString { dPtr in
                Self.takeString(bb_hosts_merge(handle, ePtr, dPtr, includeSafeBrowsing))
            }
        }
    }
}
