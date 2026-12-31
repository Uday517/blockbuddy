import Foundation
import Network

/// Zero-dependency, 0% idle-CPU local HTTP/JSON bridge bound STRICTLY to `127.0.0.1:48271`.
/// 100% protocol-compatible with BlockBuddy Android:
/// - `GET  /v1/status`
/// - `POST /v1/unlock` (HMAC-SHA256 verified via Rust `blockbuddy-core`)
/// - `POST /v1/lock`   (HMAC-SHA256 verified via Rust `blockbuddy-core`)
public final class LocalMuseHttpServer: @unchecked Sendable {
    public static let defaultPort: UInt16 = 48271

    private let store: BlockPolicyStore
    private let port: UInt16
    private let queue = DispatchQueue(label: "com.blockbuddy.museHttp", qos: .utility)
    private var listener: NWListener?
    public private(set) var isRunning = false
    public var onUnlockGranted: ((UnlockGrant) -> Void)?

    public init(store: BlockPolicyStore, port: UInt16 = LocalMuseHttpServer.defaultPort) {
        self.store = store
        self.port = port
    }

    public func start() {
        guard !isRunning else { return }
        do {
            let params = NWParameters.tcp
            params.requiredLocalEndpoint = NWEndpoint.hostPort(
                host: .ipv4(.loopback),
                port: NWEndpoint.Port(rawValue: port)!
            )
            let nwListener = try NWListener(using: params)
            nwListener.newConnectionHandler = { [weak self] connection in
                self?.handle(connection: connection)
            }
            nwListener.stateUpdateHandler = { [weak self] state in
                if case .ready = state {
                    self?.isRunning = true
                } else if case .failed = state {
                    self?.isRunning = false
                }
            }
            nwListener.start(queue: queue)
            self.listener = nwListener
            self.isRunning = true
        } catch {
            self.isRunning = false
        }
    }

    public func stop() {
        listener?.cancel()
        listener = nil
        isRunning = false
    }

    private func handle(connection: NWConnection) {
        connection.start(queue: queue)
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, _, _ in
            defer { connection.cancel() }
            guard let self, let data, let raw = String(data: data, encoding: .utf8) else { return }
            let (status, jsonObj) = self.routeRawHttp(raw)
            let response = self.formatHttpResponse(statusCode: status, jsonObject: jsonObj)
            connection.send(content: response, completion: .contentProcessed { _ in
                connection.cancel()
            })
        }
    }

    private func routeRawHttp(_ raw: String) -> (Int, [String: Any]) {
        let parts = raw.components(separatedBy: "\r\n\r\n")
        let headerLines = (parts.first ?? "").components(separatedBy: "\r\n")
        let body = parts.count > 1 ? parts.dropFirst().joined(separator: "\r\n\r\n") : ""

        guard let requestLine = headerLines.first?.split(separator: " "), requestLine.count >= 2 else {
            return (400, ["error": "Malformed HTTP request"])
        }
        let method = String(requestLine[0]).uppercased()
        let path = String(requestLine[1]).components(separatedBy: "?").first ?? "/"

        switch (method, path) {
        case ("GET", "/v1/status"):
            return handleStatus()
        case ("POST", "/v1/unlock"):
            return handleUnlock(body: body)
        case ("POST", "/v1/lock"):
            return handleLock(body: body)
        default:
            return (404, ["error": "Not found. Endpoints: GET /v1/status, POST /v1/unlock, POST /v1/lock"])
        }
    }

    private func handleStatus() -> (Int, [String: Any]) {
        let snap = store.currentSnapshot()
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let activeGrants = snap.grants.filter { $0.expiresAtEpochMs > nowMs }.map { g -> [String: Any] in
            [
                "target": g.target,
                "target_type": g.targetType.rawValue,
                "expires_at_ms": g.expiresAtEpochMs,
                "granted_by": g.grantedBy
            ]
        }
        return (200, [
            "app": "BlockBuddy",
            "platform": "macOS (Rust Core)",
            "permanent_safe_browsing_active": true,
            "safe_browsing_domains": store.rust.safeBrowsingDomainCount,
            "any_lock_active": store.engine.isAnyScheduleOrTimerActive(snapshot: snap, nowEpochMs: nowMs),
            "remaining_daily_unlocks": store.remainingDailyUnlocks(nowEpochMs: nowMs),
            "stats": [
                "apps_blocked": store.stats.appsBlocked,
                "sites_blocked": store.stats.sitesBlocked,
                "safe_browsing_blocked": store.stats.safeBrowsingBlocked,
                "muse_unlocks_granted": store.stats.museUnlocksGranted
            ],
            "active_grants": activeGrants
        ])
    }

    private func handleUnlock(body: String) -> (Int, [String: Any]) {
        guard let data = body.data(using: .utf8),
              let req = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else {
            return (400, ["approved": false, "error": "Invalid JSON body"])
        }

        let target = (req["target"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let duration = req["duration_minutes"] as? Int ?? 0
        let ts = (req["timestamp"] as? NSNumber)?.int64Value ?? 0
        let nonce = (req["nonce"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let sig = (req["signature"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let reason = (req["reason"] as? String ?? "Approved by Muse HTTP API").trimmingCharacters(in: .whitespacesAndNewlines)
        let assistant = (req["assistant_name"] as? String ?? "Muse").trimmingCharacters(in: .whitespacesAndNewlines)
        let rawType = (req["target_type"] as? String ?? "DOMAIN").uppercased()
        let targetType: TargetType = rawType == "APP" ? .app : .domain

        let secret = store.currentSnapshot().museConfig.sharedSecretHex
        let status = store.rust.verify(
            secretHex: secret,
            target: target,
            durationMinutes: duration,
            timestampSec: ts,
            nonce: nonce,
            signatureHex: sig
        )
        guard status == .valid else {
            return (403, ["approved": false, "code": status.codeName, "message": "Authentication failed: \(status.codeName)"])
        }

        var grantResult: UnlockGrantResult!
        DispatchQueue.main.sync {
            grantResult = store.grantMuseUnlock(
                target: target,
                targetType: targetType,
                durationMinutes: duration,
                grantedBy: "\(assistant.isEmpty ? "Muse" : assistant) (Local HTTP API)",
                reason: reason
            )
        }

        switch grantResult! {
        case .granted(let grant):
            DispatchQueue.main.async { self.onUnlockGranted?(grant) }
            return (200, [
                "approved": true,
                "code": "GRANTED",
                "grant_id": grant.id,
                "target": grant.target,
                "expires_at_ms": grant.expiresAtEpochMs,
                "message": "Unlocked \(grant.target) for \(duration) minute(s)"
            ])
        case .rejected(let reasonCode, let message):
            return (403, ["approved": false, "code": reasonCode.rawValue, "message": message])
        }
    }

    private func handleLock(body: String) -> (Int, [String: Any]) {
        guard let data = body.data(using: .utf8),
              let req = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else {
            return (400, ["locked": false, "error": "Invalid JSON body"])
        }

        let duration = req["duration_minutes"] as? Int ?? 0
        let ts = (req["timestamp"] as? NSNumber)?.int64Value ?? 0
        let nonce = (req["nonce"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let sig = (req["signature"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let name = (req["name"] as? String ?? "Muse Focus Lock (\(duration)m)").trimmingCharacters(in: .whitespacesAndNewlines)
        let bundleIds = Set((req["blocked_bundle_ids"] as? [String] ?? req["blocked_packages"] as? [String] ?? []).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) })
        let domains = Set((req["blocked_domains"] as? [String] ?? []).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) })

        let secret = store.currentSnapshot().museConfig.sharedSecretHex
        let status = store.rust.verify(
            secretHex: secret,
            target: "lock",
            durationMinutes: duration,
            timestampSec: ts,
            nonce: nonce,
            signatureHex: sig
        )
        guard status == .valid else {
            return (403, ["locked": false, "code": status.codeName])
        }

        var createdTimer: FocusTimer!
        DispatchQueue.main.sync {
            createdTimer = store.startFocusTimer(
                name: name,
                durationMinutes: duration,
                blockedBundleIds: bundleIds,
                blockedDomains: domains
            )
        }
        return (200, [
            "locked": true,
            "timer_id": createdTimer.id,
            "end_epoch_ms": createdTimer.endEpochMs
        ])
    }

    private func formatHttpResponse(statusCode: Int, jsonObject: [String: Any]) -> Data {
        let statusText: String
        switch statusCode {
        case 200: statusText = "OK"
        case 400: statusText = "Bad Request"
        case 403: statusText = "Forbidden"
        case 404: statusText = "Not Found"
        default: statusText = "Error"
        }
        let bodyData = (try? JSONSerialization.data(withJSONObject: jsonObject, options: [])) ?? Data("{}".utf8)
        let header = "HTTP/1.1 \(statusCode) \(statusText)\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: \(bodyData.count)\r\n" +
            "Connection: close\r\n\r\n"
        var out = Data(header.utf8)
        out.append(bodyData)
        return out
    }
}
