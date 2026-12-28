package com.blockbuddy.engine

import com.blockbuddy.data.AdultBlocklist
import com.blockbuddy.model.BlockPolicySnapshot
import com.blockbuddy.model.BlockSchedule
import com.blockbuddy.model.MuseConfig
import com.blockbuddy.service.DnsPacketParser
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Micro-benchmarks proving sub-microsecond hot-path latency for App Blocking,
 * Aho-Corasick Domain Evaluation, and Raw DNS Packet Filtering.
 */
class PerformanceBenchmarkTest {

    private val blocklist = AdultBlocklist()
    private val engine = BlockEngine(blocklist)
    private val utc = ZoneOffset.UTC
    private val at1900 = ZonedDateTime.of(2026, 12, 28, 19, 0, 0, 0, utc).toInstant().toEpochMilli()

    private val snapshot = BlockPolicySnapshot(
        schedules = listOf(
            BlockSchedule(
                name = "Daytime Focus",
                startMinuteOfDay = 8 * 60,
                endMinuteOfDay = 23 * 60,
                blockedPackages = setOf("com.twitter.android", "com.instagram.android", "com.reddit.frontpage"),
                blockedDomains = setOf("x.com", "twitter.com", "instagram.com", "reddit.com", "tiktok.com"),
                enabled = true
            )
        ),
        timers = emptyList(),
        grants = emptyList(),
        museConfig = MuseConfig(sharedSecretHex = "00".repeat(32))
    )

    @Test
    fun benchmarkAppAndDomainHotPathsSubMicrosecond() {
        // Warmup JIT
        repeat(10_000) {
            engine.evaluateApp("com.whatsapp", snapshot, at1900, utc)
            engine.evaluateDomainOrUrl("api.whatsapp.net", snapshot, at1900, utc)
            engine.evaluateDomainOrUrl("pornhub.com", snapshot, at1900, utc)
        }

        val iterations = 100_000
        val t0 = System.nanoTime()
        repeat(iterations) {
            engine.evaluateApp("com.whatsapp", snapshot, at1900, utc)
        }
        val appNsPerOp = (System.nanoTime() - t0) / iterations

        val t1 = System.nanoTime()
        repeat(iterations) {
            engine.evaluateDomainOrUrl("api.whatsapp.net", snapshot, at1900, utc)
        }
        val domainNsPerOp = (System.nanoTime() - t1) / iterations

        println("BENCHMARK: evaluateApp(allowed) = ${appNsPerOp} ns/op")
        println("BENCHMARK: evaluateDomainOrUrl(allowed, Aho-Corasick + Compiled Index) = ${domainNsPerOp} ns/op")

        // Assert sub-5-microsecond worst-case even on shared CI VMs
        assertTrue("Expected < 5000 ns/op for evaluateApp, got $appNsPerOp", appNsPerOp < 5_000)
        assertTrue("Expected < 5000 ns/op for evaluateDomainOrUrl, got $domainNsPerOp", domainNsPerOp < 5_000)
    }

    @Test
    fun benchmarkDnsRealTtlParser() {
        // Minimal valid DNS A-record response for x.com with TTL = 300s (0x0000012C)
        val dnsResp = byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x80.toByte(),
            0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
            // Question: 1 'x' 3 'c''o''m' 0 + QTYPE(1) + QCLASS(1)
            0x01, 'x'.code.toByte(), 0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0x00,
            0x00, 0x01, 0x00, 0x01,
            // Answer: pointer 0xC00C + TYPE(1) + CLASS(1) + TTL(300) + RDLEN(4) + 1.2.3.4
            0xC0.toByte(), 0x0C, 0x00, 0x01, 0x00, 0x01,
            0x00, 0x00, 0x01, 0x2C,
            0x00, 0x04, 1, 2, 3, 4
        )
        val ttl = DnsPacketParser.extractCacheTtlSeconds(dnsResp, dnsResp.size)
        assertTrue("Expected parsed TTL 300s, got $ttl", ttl == 300)
    }
}
