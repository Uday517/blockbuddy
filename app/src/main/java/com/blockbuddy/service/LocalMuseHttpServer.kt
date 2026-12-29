package com.blockbuddy.service

import android.content.Context
import android.content.Intent
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.model.TargetType
import com.blockbuddy.model.UnlockGrantResult
import com.blockbuddy.security.MuseCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-dependency, 0% idle-CPU local HTTP/JSON bridge bound STRICTLY to 127.0.0.1:48271.
 *
 * Allows local AI assistants (Muse, Termux agents, Python/Node scripts, Tasker) to:
 * - GET  /v1/status : Inspect active schedules, timers, grants, stats, and 18+ shield status.
 * - POST /v1/unlock : Trigger an HMAC-SHA256 authenticated temporary unlock (hard-rejects 18+).
 * - POST /v1/lock   : Proactively start an HMAC-SHA256 authenticated Focus Timer.
 */
class LocalMuseHttpServer(
    private val context: Context,
    private val port: Int = DEFAULT_PORT
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    fun isRunning(): Boolean = running.get()

    @Synchronized
    fun start() {
        if (running.get()) return
        try {
            val loopback = InetAddress.getByName("127.0.0.1")
            val ss = ServerSocket(port, 8, loopback)
            serverSocket = ss
            running.set(true)
            acceptThread = Thread({
                while (running.get()) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    handleClient(client)
                }
            }, "BlockBuddy-MuseHTTP").apply {
                isDaemon = true
                start()
            }
        } catch (_: Exception) {
            running.set(false)
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 3000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var prev = 0
            var cur: Int
            var crlfCount = 0
            while (headerBytes.size() < 8192) {
                cur = input.read()
                if (cur == -1) break
                headerBytes.write(cur)
                if (prev == '\r'.code && cur == '\n'.code) {
                    crlfCount++
                    if (crlfCount == 2) break
                } else if (cur != '\r'.code) {
                    crlfCount = 0
                }
                prev = cur
            }

            val headerStr = headerBytes.toString(Charsets.UTF_8.name())
            val lines = headerStr.split("\r\n")
            if (lines.isEmpty()) return

            val requestLine = lines[0].split(" ")
            if (requestLine.size < 2) {
                writeJson(output, 400, JSONObject().put("error", "Malformed request"))
                return
            }

            val method = requestLine[0].uppercase(Locale.ROOT)
            val path = requestLine[1].substringBefore('?')

            var contentLength = 0
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                    contentLength = line.substring(idx + 1).trim().toIntOrNull()?.coerceIn(0, 65536) ?: 0
                }
            }

            val bodyStr = if (contentLength > 0) {
                val bodyBuf = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val r = input.read(bodyBuf, readTotal, contentLength - readTotal)
                    if (r == -1) break
                    readTotal += r
                }
                String(bodyBuf, 0, readTotal, Charsets.UTF_8)
            } else {
                ""
            }

            val (statusCode, responseJson) = route(method, path, bodyStr)
            writeJson(output, statusCode, responseJson)
        } catch (_: Exception) {
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    internal fun route(method: String, path: String, body: String): Pair<Int, JSONObject> {
        val app = BlockBuddyApp.instance
        return when {
            method == "GET" && path == "/v1/status" -> {
                val snap = app.policyStore.currentSnapshot()
                val stats = app.statsTracker.statsFlow.value
                val now = System.currentTimeMillis()
                val json = JSONObject().apply {
                    put("app", "BlockBuddy")
                    put("permanent_18_plus_active", true)
                    put("any_lock_active", app.blockEngine.isAnyScheduleOrTimerActive(snap, now))
                    put("remaining_daily_unlocks", app.policyStore.remainingDailyUnlocks(now))
                    put("stats", JSONObject().apply {
                        put("apps_blocked", stats.appsBlocked)
                        put("sites_blocked", stats.sitesBlocked)
                        put("adult_blocked", stats.adultBlocked)
                        put("dns_cache_hit_percent", stats.dnsCacheHitPercent)
                    })
                    put("active_grants", JSONArray().apply {
                        snap.grants.filter { it.expiresAtEpochMs > now }.forEach { g ->
                            put(JSONObject().apply {
                                put("target", g.target)
                                put("target_type", g.targetType.name)
                                put("expires_at_ms", g.expiresAtEpochMs)
                                put("granted_by", g.grantedBy)
                            })
                        }
                    })
                }
                200 to json
            }

            method == "POST" && path == "/v1/unlock" -> handleUnlock(body, app)
            method == "POST" && path == "/v1/lock" -> handleLock(body, app)
            else -> 404 to JSONObject().put("error", "Not found. Endpoints: GET /v1/status, POST /v1/unlock, POST /v1/lock")
        }
    }

    private fun handleUnlock(body: String, app: BlockBuddyApp): Pair<Int, JSONObject> {
        val req = try {
            JSONObject(body)
        } catch (_: Exception) {
            return 400 to JSONObject().put("approved", false).put("error", "Invalid JSON body")
        }

        val target = req.optString("target").trim()
        val duration = req.optInt("duration_minutes", 0)
        val ts = req.optLong("timestamp", 0L)
        val nonce = req.optString("nonce").trim()
        val sig = req.optString("signature").trim()
        val reason = req.optString("reason", "Approved by Muse HTTP API").trim()
        val assistant = req.optString("assistant_name", "Muse").trim().ifBlank { "Muse" }
        val launchAfter = req.optBoolean("launch_after", true)

        val targetType = when (req.optString("target_type").uppercase(Locale.ROOT)) {
            "APP" -> TargetType.APP
            "DOMAIN" -> TargetType.DOMAIN
            else -> if (context.packageManager.getLaunchIntentForPackage(target) != null) TargetType.APP else TargetType.DOMAIN
        }

        val secret = app.policyStore.currentSnapshot().museConfig.sharedSecretHex
        val status = MuseCrypto.verify(secret, target, duration, ts, nonce, sig)
        if (status != MuseCrypto.VerificationStatus.VALID) {
            return 403 to JSONObject().apply {
                put("approved", false)
                put("code", status.name)
                put("message", "Authentication failed: ${status.name}")
            }
        }

        return when (val result = app.policyStore.grantMuseUnlock(
            target = target,
            targetType = targetType,
            durationMinutes = duration,
            grantedBy = "$assistant (Local HTTP API)",
            reason = reason
        )) {
            is UnlockGrantResult.Granted -> {
                UnlockExpiryReceiver.scheduleExpiry(context, result.grant.id, result.grant.expiresAtEpochMs, result.grant.target)
                if (launchAfter && targetType == TargetType.APP) {
                    context.packageManager.getLaunchIntentForPackage(target)?.let { launch ->
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(launch)
                    }
                }
                200 to JSONObject().apply {
                    put("approved", true)
                    put("code", "GRANTED")
                    put("grant_id", result.grant.id)
                    put("target", result.grant.target)
                    put("expires_at_ms", result.grant.expiresAtEpochMs)
                    put("message", "Unlocked ${result.grant.target} for $duration minute(s)")
                }
            }
            is UnlockGrantResult.Rejected -> {
                403 to JSONObject().apply {
                    put("approved", false)
                    put("code", result.reason.name)
                    put("message", result.message)
                }
            }
        }
    }

    private fun handleLock(body: String, app: BlockBuddyApp): Pair<Int, JSONObject> {
        val req = try {
            JSONObject(body)
        } catch (_: Exception) {
            return 400 to JSONObject().put("locked", false).put("error", "Invalid JSON body")
        }

        val duration = req.optInt("duration_minutes", 0)
        val ts = req.optLong("timestamp", 0L)
        val nonce = req.optString("nonce").trim()
        val sig = req.optString("signature").trim()
        val name = req.optString("name", "Muse Focus Lock (${duration}m)").trim()

        val secret = app.policyStore.currentSnapshot().museConfig.sharedSecretHex
        val status = MuseCrypto.verify(secret, "lock", duration, ts, nonce, sig)
        if (status != MuseCrypto.VerificationStatus.VALID) {
            return 403 to JSONObject().put("locked", false).put("code", status.name)
        }

        val pkgs = mutableSetOf<String>()
        req.optJSONArray("blocked_packages")?.let { arr ->
            for (i in 0 until arr.length()) pkgs.add(arr.getString(i).trim())
        }
        val domains = mutableSetOf<String>()
        req.optJSONArray("blocked_domains")?.let { arr ->
            for (i in 0 until arr.length()) domains.add(arr.getString(i).trim())
        }

        val timer = app.policyStore.startFocusTimer(
            name = name,
            durationMinutes = duration,
            blockedPackages = pkgs,
            blockedDomains = domains
        )

        return 200 to JSONObject().apply {
            put("locked", true)
            put("timer_id", timer.id)
            put("end_epoch_ms", timer.endEpochMs)
        }
    }

    private fun writeJson(output: OutputStream, statusCode: Int, json: JSONObject) {
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val bodyBytes = json.toString().toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }

    companion object {
        const val DEFAULT_PORT = 48271
    }
}
