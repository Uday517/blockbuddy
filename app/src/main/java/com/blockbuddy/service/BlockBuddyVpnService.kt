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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-low-battery local DNS-only VPN service.
 *
 * Battery architecture:
 * - Routes ONLY the virtual DNS server IP (10.215.173.2/32) through TUN — NOT 0.0.0.0/0.
 * - All normal HTTPS, streaming, messaging, and app traffic completely bypasses this VPN
 *   at native kernel speed with 0% CPU and 0% battery overhead.
 * - Single blocking reader thread sleeps at 0% CPU until a DNS query arrives.
 * - Blocked domains (permanent 18+ or active scheduled/timer sites) receive an instant
 *   local NXDOMAIN response in <1ms with zero network I/O.
 * - Allowed queries are forwarded via a protected UDP socket to Cloudflare for Families
 *   (1.1.1.3 / 1.0.0.3) as an extra defense-in-depth adult-blocking layer.
 */
class BlockBuddyVpnService : VpnService() {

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
            .addAddress(LOCAL_TUN_IP, 32)
            .addDnsServer(VIRTUAL_DNS_IP)
            // Route ONLY DNS queries destined for our virtual DNS server!
            .addRoute(VIRTUAL_DNS_IP, 32)

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
            // Safe to ignore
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
            val decision = app.blockEngine.evaluateDomainOrUrl(
                rawUrlOrDomain = parsed.domain,
                snapshot = app.policyStore.currentSnapshot()
            )

            val isBlocked = decision is BlockDecision.BlockedPermanentAdult ||
                decision is BlockDecision.BlockedBySchedule ||
                decision is BlockDecision.BlockedByTimer

            if (isBlocked) {
                val nxResp = DnsPacketParser.buildNxDomainResponse(buffer, parsed)
                synchronized(writeLock) {
                    try {
                        output.write(nxResp)
                    } catch (_: Exception) {
                        // TUN closed
                    }
                }
            } else {
                // Copy packet for async forwarding so we never block the TUN reader
                val reqCopy = buffer.copyOf(bytesRead)
                forwardPool?.execute {
                    forwardDnsQuery(reqCopy, parsed, output, primaryUpstream, secondaryUpstream)
                }
            }
        }
    }

    private fun forwardDnsQuery(
        requestPacket: ByteArray,
        parsed: DnsPacketParser.ParsedDnsQuery,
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

                val wrapped = DnsPacketParser.wrapDnsResponse(
                    request = requestPacket,
                    reqIhl = parsed.ipHeaderLen,
                    dnsResponse = respBuf,
                    dnsResponseLen = respPacket.length
                )
                synchronized(writeLock) {
                    output.write(wrapped)
                }
                return
            } catch (_: Exception) {
                // Try secondary upstream
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun stopVpn() {
        running.set(false)
        isRunning.set(false)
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
            .setContentText(getString(R.string.vpn_notification_text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(launchIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "com.blockbuddy.vpn.START"
        const val ACTION_STOP = "com.blockbuddy.vpn.STOP"

        private const val LOCAL_TUN_IP = "10.215.173.1"
        private const val VIRTUAL_DNS_IP = "10.215.173.2"

        // Cloudflare for Families: blocks malware + adult content at upstream DNS too
        private const val UPSTREAM_DNS_PRIMARY = "1.1.1.3"
        private const val UPSTREAM_DNS_SECONDARY = "1.0.0.3"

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
