package com.blockbuddy.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnBypassPolicyTest {

    @Test
    fun bankingAndCaptivePortalBypassedButBrowsersAreStrictlyRejected() {
        val effective = VpnBypassPolicy.resolveEffectiveBypassPackages(
            selfPackage = "com.blockbuddy",
            userBypassPackages = setOf(
                "com.android.chrome",
                "org.mozilla.firefox",
                "com.brave.browser",
                "com.custom.bank.app"
            )
        )

        // Self, UPI/banking, captive portal, and custom non-browser apps ARE bypassed
        assertTrue(effective.contains("com.blockbuddy"))
        assertTrue(effective.contains("com.phonepe.app"))
        assertTrue(effective.contains("com.google.android.apps.nbu.paisa.user"))
        assertTrue(effective.contains("com.android.captiveportallogin"))
        assertTrue(effective.contains("com.custom.bank.app"))

        // Browsers MUST NEVER be bypassed (protects 18+ & scheduled website blocking)
        assertFalse(effective.contains("com.android.chrome"))
        assertFalse(effective.contains("org.mozilla.firefox"))
        assertFalse(effective.contains("com.brave.browser"))
    }
}
