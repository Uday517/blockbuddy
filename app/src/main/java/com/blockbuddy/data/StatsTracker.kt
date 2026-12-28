package com.blockbuddy.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class ShieldStats(
    val appsBlocked: Long = 0,
    val sitesBlocked: Long = 0,
    val adultBlocked: Long = 0,
    val dnsCacheHits: Long = 0,
    val dnsForwards: Long = 0
) {
    val totalBlocked: Long get() = appsBlocked + sitesBlocked + adultBlocked
    val dnsCacheHitPercent: Int
        get() {
            val total = dnsCacheHits + dnsForwards
            return if (total == 0L) 0 else ((dnsCacheHits * 100L) / total).toInt()
        }
}

/**
 * Lock-free atomic stats tracker for Shield Dashboard telemetry.
 * Zero disk I/O on hot path.
 */
class StatsTracker {
    private val appsBlocked = AtomicLong(0)
    private val sitesBlocked = AtomicLong(0)
    private val adultBlocked = AtomicLong(0)
    private val dnsCacheHits = AtomicLong(0)
    private val dnsForwards = AtomicLong(0)

    private val _statsFlow = MutableStateFlow(ShieldStats())
    val statsFlow: StateFlow<ShieldStats> = _statsFlow.asStateFlow()

    fun recordAppBlocked() {
        appsBlocked.incrementAndGet()
        publish()
    }

    fun recordSiteBlocked() {
        sitesBlocked.incrementAndGet()
        publish()
    }

    fun recordAdultBlocked() {
        adultBlocked.incrementAndGet()
        publish()
    }

    fun recordDnsCacheHit() {
        dnsCacheHits.incrementAndGet()
        publish()
    }

    fun recordDnsForward() {
        dnsForwards.incrementAndGet()
        publish()
    }

    private fun publish() {
        _statsFlow.value = ShieldStats(
            appsBlocked = appsBlocked.get(),
            sitesBlocked = sitesBlocked.get(),
            adultBlocked = adultBlocked.get(),
            dnsCacheHits = dnsCacheHits.get(),
            dnsForwards = dnsForwards.get()
        )
    }
}
