package com.blockbuddy.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.blockbuddy.BlockBuddyApp
import com.blockbuddy.R
import com.blockbuddy.model.BlockDecision
import com.blockbuddy.ui.MainActivity
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-low-battery Dual-Stack (IPv4 + IPv6) DNS-Only Local VPN Service.
 *
 * Battery & Security Architecture:
 * - Routes ONLY virtual DNS IPs (10.215.173.2/32 and fd00:1:fd00:1:fd00:1:fd00:2/128) through TUN.
 * - Normal HTTPS/video/messaging traffic NEVER enters TUN (0% proxy overhead).
 * - Blocks IPv6 DNS leaks on 5G/Wi-Fi networks.
 * - Blocks browser DoH canary/bootstrap domains (e.g. use-application-dns.net, dns.google)
 *   so browsers automatically respect the local DNS shield.
 * - In-memory LRU DNS cache (512 entries) answers repeat allowed queries in <0.1ms without
 *   waking the cellular/Wi-Fi radio.
 * - Forwards allowed queries to Cloudflare for Families (1.1.1.3 / 1.0.0.3) for defense-in-depth
 *   adult & malware blocking.
 */
class BlockBuddyVpnService : VpnService() {

    private data class CachedDnsEntry(
        val dnsPayload: ByteArray,
        val expiresElapsedMs: Long
    )

    private val dnsCache: MutableMap<String, CachedDnsEntry> = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedDnsEntry>(512, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDnsEntry>?): Boolean {
                return size > MAX_CACHE_ENTRIES
            }
        }
    )

    private var vpnInterface: ParcelFileDescriptor? = null
    private var readerThread: Thread? = null
    private var forwardPool: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val writeLock = Any()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!running.get()) {
            startForeground(NOTIFICATION_ID, buildNotification())
            startVpn()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    private fun startVpn() {
        val builder = Builder()
            .setSession("BlockBuddy DNS Shield")
            .setMtu(1500)
            .setBlocking(true)
            // IPv4 DNS-only route
            .addAddress(LOCAL_TUN_IPV4, 32)
            .addDnsServer(VIRTUAL_DNS_IPV4)
            .addRoute(VIRTUAL_DNS_IPV4, 32)
            // IPv6 DNS-only route (prevents 5G/Wi-Fi IPv6 DNS bypass!)
            .addAddress(LOCAL_TUN_IPV6, 128)
            .addDnsServer(VIRTUAL_DNS_IPV6)
            .addRoute(VIRTUAL_DNS_IPV6, 128)

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        val tun = builder.establish() ?: run {
            stopSelf()
            return
        }

        vpnInterface = tun
        running.set(true)
        isRunning.set(true)
        forwardPool = Executors.newFixedThreadPool(4)

        readerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runDnsLoop(tun)
        }, "BlockBuddy-DNS").apply {
            isDaemon = true
            start()
        }
    }

    private fun runDnsLoop(tun: ParcelFileDescriptor) {
        val input = FileInputStream(tun.fileDescriptor)
        val output = FileOutputStream(tun.fileDescriptor)
        val buffer = ByteArray(2048)

        val app = BlockBuddyApp.instance
        val primaryUpstream = InetAddress.getByName(UPSTREAM_DNS_PRIMARY)
        val secondaryUpstream = InetAddress.getByName(UPSTREAM_DNS_SECONDARY)

        while (running.get()) {
            val bytesRead = try {
                input.read(buffer)
            } catch (_: Exception) {
                break
            }
            if (bytesRead <= 0) continue

            val parsed = DnsPacketParser.parseQuery(buffer, bytesRead) ?: continue

            // 1. Block DoH bootstrap / canary domains so browsers use our local DNS shield
            if (isDohBypassDomain(parsed.domain)) {
                sendNxDomain(buffer, parsed, output)
                continue
            }

            // 2. Evaluate against Permanent 18+ Shield + Active Schedules + Focus Timers
            val decision = app.blockEngine.evaluateDomainOrUrl(
                rawUrlOrDomain = parsed.domain,
                snapshot = app.policyStore.currentSnapshot()
            )

            when (decision) {
                is BlockDecision.BlockedPermanentAdult -> {
                    app.statsTracker.recordAdultBlocked()
                    sendNxDomain(buffer, parsed, output)
                    continue
                }
                is BlockDecision.BlockedBySchedule,
                is BlockDecision.BlockedByTimer -> {
                    app.statsTracker.recordSiteBlocked()
                    sendNxDomain(buffer, parsed, output)
                    continue
                }
                else -> Unit
            }

            // 3. Check in-memory LRU DNS cache (0 radio wakeup, <0.1ms response!)
            val cacheKey = "${parsed.domain}|${parsed.qType}"
            val nowElapsed = SystemClock.elapsedRealtime()
            val cached = dnsCache[cacheKey]
            if (cached != null && cached.expiresElapsedMs > nowElapsed) {
                app.statsTracker.recordDnsCacheHit()
                val patched = DnsPacketParser.patchTransactionId(
                    cached.dnsPayload,
                    buffer[parsed.dnsOffset],
                    buffer[parsed.dnsOffset + 1]
                )
                val wrapped = DnsPacketParser.wrapDnsResponse(buffer, parsed, patched, patched.size)
                writePacket(output, wrapped)
                continue
            }

            // 4. Forward to Cloudflare for Families (1.1.1.3 / 1.0.0.3) asynchronously
            app.statsTracker.recordDnsForward()
            val reqCopy = buffer.copyOf(bytesRead)
            forwardPool?.execute {
                forwardDnsQuery(reqCopy, parsed, cacheKey, output, primaryUpstream, secondaryUpstream)
            }
        }
    }

    private fun sendNxDomain(buffer: ByteArray, parsed: DnsPacketParser.ParsedDnsQuery, output: FileOutputStream) {
        val nxResp = DnsPacketParser.buildNxDomainResponse(buffer, parsed)
        writePacket(output, nxResp)
    }

    private fun writePacket(output: FileOutputStream, packet: ByteArray) {
        synchronized(writeLock) {
            try {
                output.write(packet)
            } catch (_: Exception) {
            }
        }
    }

    private fun forwardDnsQuery(
        requestPacket: ByteArray,
        parsed: DnsPacketParser.ParsedDnsQuery,
        cacheKey: String,
        output: FileOutputStream,
        primary: InetAddress,
        secondary: InetAddress
    ) {
        val dnsQuery = requestPacket.copyOfRange(parsed.dnsOffset, parsed.dnsOffset + parsed.dnsLength)
        val respBuf = ByteArray(1500)

        for (upstream in arrayOf(primary, secondary)) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                protect(socket)
                socket.soTimeout = 2500
                socket.send(DatagramPacket(dnsQuery, dnsQuery.size, upstream, 53))
                val respPacket = DatagramPacket(respBuf, respBuf.size)
                socket.receive(respPacket)

                val respLen = respPacket.length
                val ttlSec = DnsPacketParser.extractCacheTtlSeconds(respBuf, respLen)
                dnsCache[cacheKey] = CachedDnsEntry(
                    dnsPayload = respBuf.copyOf(respLen),
                    expiresElapsedMs = SystemClock.elapsedRealtime() + ttlSec * 1000L
                )

                val wrapped = DnsPacketParser.wrapDnsResponse(
                    request = requestPacket,
                    parsed = parsed,
                    dnsResponse = respBuf,
                    dnsResponseLen = respLen
                )
                writePacket(output, wrapped)
                return
            } catch (_: Exception) {
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun isDohBypassDomain(domain: String): Boolean {
        return DOH_BYPASS_DOMAINS.contains(domain)
    }

    private fun stopVpn() {
        running.set(false)
        isRunning.set(false)
        dnsCache.clear()
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
        readerThread?.interrupt()
        readerThread = null
        forwardPool?.shutdownNow()
        forwardPool = null
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_notification_channel),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val launchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText("IPv4+IPv6 DNS Shield • DoH Guard • 0% Traffic Proxy")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(launchIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "com.blockbuddy.vpn.START"
        const val ACTION_STOP = "com.blockbuddy.vpn.STOP"

        private const val LOCAL_TUN_IPV4 = "10.215.173.1"
        private const val VIRTUAL_DNS_IPV4 = "10.215.173.2"
        private const val LOCAL_TUN_IPV6 = "fd00:1:fd00:1:fd00:1:fd00:1"
        private const val VIRTUAL_DNS_IPV6 = "fd00:1:fd00:1:fd00:1:fd00:2"

        private const val UPSTREAM_DNS_PRIMARY = "1.1.1.3"
        private const val UPSTREAM_DNS_SECONDARY = "1.0.0.3"
        private const val MAX_CACHE_ENTRIES = 512

        // Canary & DoH bootstrap domains so browsers fall back to our local DNS shield
        private val DOH_BYPASS_DOMAINS = setOf(
            "use-application-dns.net",
            "mask.icloud.com",
            "mask-h2.icloud.com",
            "dns.google",
            "dns.google.com",
            "dns64.dns.google",
            "cloudflare-dns.com",
            "mozilla.cloudflare-dns.com",
            "chrome.cloudflare-dns.com",
            "one.one.one.one",
            "dns.quad9.net",
            "dns9.quad9.net",
            "doh.opendns.com",
            "dns.nextdns.io",
            "dns.adguard-dns.com",
            "dns.adguard.com",
            "doh.cleanbrowsing.org",
            "dns.mullvad.net"
        )

        private const val CHANNEL_ID = "blockbuddy_dns_shield"
        private const val NOTIFICATION_ID = 1001

        val isRunning = AtomicBoolean(false)

        fun start(context: Context) {
            val intent = Intent(context, BlockBuddyVpnService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
