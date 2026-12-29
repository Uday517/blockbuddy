package com.blockbuddy.service

/**
 * Curated safe VPN bypass packages (captive portals, Indian UPI & major banking apps)
 * that never need DNS filtering and may complain if they detect TRANSPORT_VPN.
 *
 * Security invariant: Browser packages can NEVER be bypassed.
 */
object VpnBypassPolicy {

    val DEFAULT_SAFE_BYPASS_PACKAGES: Set<String> = setOf(
        // Android Captive Portal & System Network Stack (prevents public Wi-Fi login issues)
        "com.android.captiveportallogin",
        "com.google.android.captiveportallogin",
        "com.android.networkstack",
        "com.google.android.networkstack",
        // Google Core Services & Gemini (prevent PrivateDnsBroken / offline false-positives)
        "com.google.android.apps.bard",
        "com.google.android.googlequicksearchbox",
        "com.google.android.gms",
        "com.android.vending",
        // Major Indian UPI & Payment Apps
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.dreamplug.androidapp",
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.whatsapp", // WhatsApp calls/payments
        // Major Indian Banking Apps
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.snapwork.hdfc",
        "com.axis.mobile",
        "com.kotak811mobilebankingapp.instafin",
        "com.msf.kbank.mobile",
        "com.bobibanking.bobworld",
        "com.canarabank.mobility",
        "com.fss.pnbpsp",
        "com.idfcfirstbank.optimus"
    )

    /**
     * Returns the effective set of packages allowed to bypass the local DNS VPN.
     * Strictly strips any browser package so 18+ & website blocking can NEVER be bypassed.
     */
    fun resolveEffectiveBypassPackages(
        selfPackage: String,
        userBypassPackages: Set<String>
    ): Set<String> {
        val result = LinkedHashSet<String>(DEFAULT_SAFE_BYPASS_PACKAGES.size + userBypassPackages.size + 1)
        result.add(selfPackage)
        for (pkg in DEFAULT_SAFE_BYPASS_PACKAGES) {
            if (!BrowserUrlExtractor.isBrowserPackage(pkg)) {
                result.add(pkg)
            }
        }
        for (pkg in userBypassPackages) {
            val clean = pkg.trim()
            if (clean.isNotEmpty() && !BrowserUrlExtractor.isBrowserPackage(clean)) {
                result.add(clean)
            }
        }
        return result
    }
}
