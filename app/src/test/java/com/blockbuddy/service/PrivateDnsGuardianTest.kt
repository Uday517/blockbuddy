package com.blockbuddy.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateDnsGuardianTest {

    @Test
    fun recognizesKnownFamilyPrivateDnsHosts() {
        assertTrue(PrivateDnsGuardian.isKnownFamilyDnsHost("family.adguard-dns.com"))
        assertTrue(PrivateDnsGuardian.isKnownFamilyDnsHost("  FAMILY.ADGUARD-DNS.COM "))
        assertTrue(PrivateDnsGuardian.isKnownFamilyDnsHost("family.cloudflare-dns.com"))
        assertTrue(PrivateDnsGuardian.isKnownFamilyDnsHost("family-filter-dns.cleanbrowsing.org"))

        // Standard ad-only DNS (not family/18+) must not satisfy the 18+ family DNS shield check
        assertFalse(PrivateDnsGuardian.isKnownFamilyDnsHost("dns.adguard-dns.com"))
        assertFalse(PrivateDnsGuardian.isKnownFamilyDnsHost("dns.google"))
        assertFalse(PrivateDnsGuardian.isKnownFamilyDnsHost(""))
        assertFalse(PrivateDnsGuardian.isKnownFamilyDnsHost(null))
    }
}
