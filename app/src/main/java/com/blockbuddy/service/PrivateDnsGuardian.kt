package com.blockbuddy.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.blockbuddy.BlockBuddyApp
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-polling, self-healing Android Private DNS guardian.
 *
 * Allows running BlockBuddy with ZERO "VPN" status bar icon by using Android's native
 * DNS-over-TLS (`family.adguard-dns.com` -> Ads + Trackers + 18+ blocked system-wide).
 *
 * When granted `WRITE_SECURE_SETTINGS` (one-time adb grant, no root):
 * - Automatically detects public Wi-Fi networks (e.g. Rossmann, trains, hotels) that block
 *   outbound port 853 or require a captive portal login, and temporarily switches Private DNS
 *   to `opportunistic` (Automatic) ONLY while connected to that broken Wi-Fi.
 * - The instant the device leaves that Wi-Fi (back to 5G/LTE or home Wi-Fi), immediately
 *   restores `family.adguard-dns.com`.
 */
object PrivateDnsGuardian {

    const val FAMILY_DNS_HOST = "family.adguard-dns.com"
    private const val MODE_KEY = "private_dns_mode"
    private const val SPECIFIER_KEY = "private_dns_specifier"
    private const val MODE_HOSTNAME = "hostname"
    private const val MODE_OPPORTUNISTIC = "opportunistic"
    private const val BROKEN_WIFI_CHECK_DELAY_MS = 3500L

    private val KNOWN_FAMILY_HOSTS = setOf(
        "family.adguard-dns.com",
        "dns-family.adguard.com",
        "family-filter-dns.cleanbrowsing.org",
        "adult-filter-dns.cleanbrowsing.org",
        "family.cloudflare-dns.com"
    )

    private val monitoring = AtomicBoolean(false)
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var fallbackWifiHandle: Long? = null

    @Volatile
    private var pendingCheckRunnable: Runnable? = null

    fun isKnownFamilyDnsHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return clean.isNotEmpty() && clean in KNOWN_FAMILY_HOSTS
    }

    fun isFamilyPrivateDnsActive(context: Context): Boolean {
        return runCatching {
            val mode = Settings.Global.getString(context.contentResolver, MODE_KEY)
            val host = Settings.Global.getString(context.contentResolver, SPECIFIER_KEY)
            mode == MODE_HOSTNAME && isKnownFamilyDnsHost(host)
        }.getOrDefault(false)
    }

    fun isInPublicWifiFallback(): Boolean = fallbackWifiHandle != null

    fun hasWriteSecureSettings(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun enforceFamilyPrivateDns(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        return runCatching {
            Settings.Global.putString(context.contentResolver, SPECIFIER_KEY, FAMILY_DNS_HOST)
            Settings.Global.putString(context.contentResolver, MODE_KEY, MODE_HOSTNAME)
            true
        }.getOrDefault(false)
    }

    private fun setOpportunisticPrivateDns(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        return runCatching {
            Settings.Global.putString(context.contentResolver, MODE_KEY, MODE_OPPORTUNISTIC)
            true
        }.getOrDefault(false)
    }

    fun startMonitoring(context: Context) {
        if (!monitoring.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: run {
            monitoring.set(false)
            return
        }

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cancelPendingCheck()
                val prevFallback = fallbackWifiHandle
                if (prevFallback != null && network.networkHandle != prevFallback) {
                    // Left the broken public Wi-Fi -> immediately restore family.adguard-dns.com
                    fallbackWifiHandle = null
                    if (!BlockBuddyVpnService.isRunning.get()) {
                        enforceFamilyPrivateDns(appCtx)
                    }
                }
            }

            override fun onLost(network: Network) {
                cancelPendingCheck()
                if (fallbackWifiHandle == network.networkHandle) {
                    fallbackWifiHandle = null
                    if (!BlockBuddyVpnService.isRunning.get()) {
                        enforceFamilyPrivateDns(appCtx)
                    }
                }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                evaluateNetworkHealth(appCtx, cm, network, caps)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                evaluateNetworkHealth(appCtx, cm, network, caps)
            }
        }

        try {
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (_: Exception) {
            monitoring.set(false)
        }
    }

    fun stopMonitoring(context: Context) {
        if (!monitoring.compareAndSet(true, false)) return
        cancelPendingCheck()
        callback?.let { cb ->
            runCatching {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(cb)
            }
        }
        callback = null
    }

    private fun evaluateNetworkHealth(
        context: Context,
        cm: ConnectivityManager,
        network: Network,
        caps: NetworkCapabilities
    ) {
        // Never fight with the local VPN if the user intentionally turned VPN mode on
        if (BlockBuddyVpnService.isRunning.get()) return
        if (!hasWriteSecureSettings(context)) return

        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val isNotVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

        if (!isNotVpn) return

        // If we previously fell back for a broken Wi-Fi and are now on a different network, restore immediately
        val currentFallback = fallbackWifiHandle
        if (currentFallback != null && currentFallback != network.networkHandle) {
            fallbackWifiHandle = null
            enforceFamilyPrivateDns(context)
            return
        }

        // If this Wi-Fi is validated with Family DNS, everything is healthy
        if (isValidated && !isCaptivePortal) {
            cancelPendingCheck()
            // If anti-tamper is armed and user somehow cleared Private DNS while not in fallback, re-enforce
            if (currentFallback == null &&
                !isFamilyPrivateDnsActive(context) &&
                BlockBuddyApp.instance.policyStore.currentSnapshot().museConfig.antiTamperArmed
            ) {
                enforceFamilyPrivateDns(context)
            }
            return
        }

        // Only consider temporary fallback on Wi-Fi networks when Family Private DNS is currently active
        if (isWifi && isFamilyPrivateDnsActive(context) && (isCaptivePortal || !isValidated)) {
            scheduleBrokenWifiFallback(context, cm, network.networkHandle)
        }
    }

    private fun scheduleBrokenWifiFallback(
        context: Context,
        cm: ConnectivityManager,
        targetHandle: Long
    ) {
        if (pendingCheckRunnable != null) return
        val check = Runnable {
            pendingCheckRunnable = null
            if (BlockBuddyVpnService.isRunning.get()) return@Runnable
            val activeNet = cm.activeNetwork ?: return@Runnable
            if (activeNet.networkHandle != targetHandle) return@Runnable
            val caps = cm.getNetworkCapabilities(activeNet) ?: return@Runnable
            val stillBroken = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) ||
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            if (stillBroken && isFamilyPrivateDnsActive(context)) {
                fallbackWifiHandle = targetHandle
                setOpportunisticPrivateDns(context)
            }
        }
        pendingCheckRunnable = check
        handler.postDelayed(check, BROKEN_WIFI_CHECK_DELAY_MS)
    }

    private fun cancelPendingCheck() {
        pendingCheckRunnable?.let { handler.removeCallbacks(it) }
        pendingCheckRunnable = null
    }
}
