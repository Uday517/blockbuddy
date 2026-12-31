import Foundation
import BlockBuddyCore

func expect(_ condition: Bool, _ message: String) {
    if !condition {
        fputs("FAIL: \(message)\n", stderr)
        exit(1)
    }
}

let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("bb_selftest_\(UUID().uuidString).json")
defer { try? FileManager.default.removeItem(at: tmp) }

let store = BlockPolicyStore(storageURL: tmp)

// 1. Safe Browsing via Rust FFI + hard-reject on Muse unlock
expect(store.rust.safeBrowsingDomainCount >= 250, "Expected >= 250 embedded Safe Browsing domains")
let adultDecision = store.engine.evaluateDomainOrUrl("https://m.pornhub.com/watch", snapshot: store.currentSnapshot())
if case .blockedPermanentSafeBrowsing = adultDecision {} else {
    expect(false, "Expected permanent Safe Browsing block, got \(adultDecision)")
}

let adultUnlock = store.grantMuseUnlock(
    target: "pornhub.com",
    targetType: .domain,
    durationMinutes: 5,
    grantedBy: "Muse",
    reason: "Should fail"
)
if case .rejected(let reason, _) = adultUnlock {
    expect(reason == .permanentSafeBrowsingBlock, "Expected permanentSafeBrowsingBlock rejection")
} else {
    expect(false, "Safe Browsing target must never be unlockable")
}

// 2. Schedule, Tamper-Lock & Muse Challenge-Verdict via Rust FFI
let sched = BlockSchedule(
    name: "All-Day Focus",
    startMinuteOfDay: 0,
    endMinuteOfDay: 0,
    daysOfWeek: Set(1...7),
    blockedBundleIds: ["com.hnc.discord"],
    blockedDomains: ["x.com"],
    enabled: true
)
store.addSchedule(sched)
expect(!store.toggleSchedule(id: sched.id, enabled: false), "Active schedule must be tamper-locked from disabling")
expect(!store.deleteSchedule(id: sched.id), "Active schedule must be tamper-locked from deletion")

expect(store.engine.evaluateDomainOrUrl("https://mobile.x.com/home", snapshot: store.currentSnapshot()).isBlocked, "x.com must be blocked")
expect(store.engine.evaluateApp(bundleId: "com.hnc.Discord", snapshot: store.currentSnapshot()).isBlocked, "Discord must be blocked")

let ch = store.createPendingChallenge(target: "x.com", targetType: .domain, lockContext: "All-Day Focus")
let prompt = store.rust.buildPromptForMuse(target: "x.com", lockContext: "All-Day Focus", challengeCode: ch.code, maxMinutes: 30)
expect(store.rust.extractVerdictMinutes(text: prompt, expectedCode: ch.code, maxMinutes: 30) == nil, "Prompt must never self-match")
let verdict = "Approved.\nMUSE_GRANTED \(ch.code) FOR 10 MIN"
expect(store.rust.extractVerdictMinutes(text: verdict, expectedCode: ch.code, maxMinutes: 30) == 10, "Valid verdict must return 10 min")

let granted = store.grantMuseUnlock(target: "x.com", targetType: .domain, durationMinutes: 10, grantedBy: "Muse", reason: "Client DM")
if case .granted = granted {
    expect(!store.engine.evaluateDomainOrUrl("https://x.com/messages", snapshot: store.currentSnapshot()).isBlocked, "x.com should be unlocked during Muse grant")
} else {
    expect(false, "Expected Muse grant to succeed")
}

// 3. HMAC-SHA256 sign/verify + replay protection via Rust FFI
let secret = store.rust.generateSecretHex(bytes: 32)
expect(secret.count == 64, "Secret must be 64 hex chars")
let nowSec: Int64 = 1_750_000_000
let sig = store.rust.sign(secretHex: secret, target: "x.com", durationMinutes: 10, timestampSec: nowSec, nonce: "mac_nonce_01")
expect(store.rust.verify(secretHex: secret, target: "x.com", durationMinutes: 10, timestampSec: nowSec, nonce: "mac_nonce_01", signatureHex: sig, nowEpochSec: nowSec + 3) == .valid, "Valid signature must pass")
expect(store.rust.verify(secretHex: secret, target: "x.com", durationMinutes: 10, timestampSec: nowSec, nonce: "mac_nonce_01", signatureHex: sig, nowEpochSec: nowSec + 4) == .replayedNonce, "Replayed nonce must fail")

// 4. Hosts merge via Rust FFI
let mergedHosts = store.rust.mergeHosts(existingHosts: "127.0.0.1 localhost\n", extraDomains: ["x.com"], includeSafeBrowsing: true)
expect(mergedHosts.contains("0.0.0.0 x.com"), "Hosts merge must include x.com")
expect(mergedHosts.contains("0.0.0.0 pornhub.com"), "Hosts merge must include Safe Browsing domains")

print("✅ All Swift <-> Rust FFI integration tests passed! (\(store.rust.safeBrowsingDomainCount) Safe Browsing domains loaded)")
