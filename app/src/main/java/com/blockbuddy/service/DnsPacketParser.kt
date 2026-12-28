package com.blockbuddy.service

import java.util.Locale

/**
 * Pure Kotlin IPv4 + IPv6 + UDP + DNS packet parser and response builder.
 *
 * - Supports both IPv4 (RFC 791/768) and IPv6 (RFC 8200, including mandatory UDP pseudo-header checksum)
 *   so 5G/Wi-Fi IPv6 DNS traffic can NEVER leak past the local DNS shield.
 * - Zero external dependencies, minimal allocations, bounds-checked against malformed packets.
 */
object DnsPacketParser {

    enum class IpVersion { IPV4, IPV6 }

    data class ParsedDnsQuery(
        val ipVersion: IpVersion,
        val domain: String,
        val ipHeaderLen: Int,
        val dnsOffset: Int,
        val dnsLength: Int,
        val questionEndOffset: Int,
        val qType: Int
    )

    fun parseQuery(packet: ByteArray, length: Int): ParsedDnsQuery? {
        if (length < 28) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F

        val ipVersion: IpVersion
        val ipHeaderLen: Int

        when (version) {
            4 -> {
                ipVersion = IpVersion.IPV4
                ipHeaderLen = (packet[0].toInt() and 0x0F) * 4
                if (ipHeaderLen < 20 || length < ipHeaderLen + 8 + 12) return null
                val protocol = packet[9].toInt() and 0xFF
                if (protocol != 17) return null // UDP only
            }
            6 -> {
                ipVersion = IpVersion.IPV6
                ipHeaderLen = 40
                if (length < ipHeaderLen + 8 + 12) return null
                val nextHeader = packet[6].toInt() and 0xFF
                if (nextHeader != 17) return null // UDP only
            }
            else -> return null
        }

        val dstPort = readUInt16(packet, ipHeaderLen + 2)
        if (dstPort != 53) return null

        val udpLength = readUInt16(packet, ipHeaderLen + 4)
        val dnsOffset = ipHeaderLen + 8
        val dnsLength = minOf(length - dnsOffset, udpLength - 8)
        if (dnsLength < 12) return null

        // QR bit must be 0 (query)
        val flags = readUInt16(packet, dnsOffset + 2)
        if ((flags and 0x8000) != 0) return null

        val qdCount = readUInt16(packet, dnsOffset + 4)
        if (qdCount < 1) return null

        // Parse QNAME starting at dnsOffset + 12
        var pos = dnsOffset + 12
        val endLimit = dnsOffset + dnsLength
        val sb = StringBuilder(64)
        var labelCount = 0

        while (pos < endLimit) {
            val labelLen = packet[pos].toInt() and 0xFF
            if (labelLen == 0) {
                pos += 1
                break
            }
            if ((labelLen and 0xC0) != 0) return null
            pos += 1
            if (pos + labelLen > endLimit) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until labelLen) {
                sb.append((packet[pos + i].toInt() and 0xFF).toChar())
            }
            pos += labelLen
            labelCount++
            if (labelCount > 64) return null
        }

        if (pos + 4 > endLimit) return null
        val qType = readUInt16(packet, pos)
        val questionEndOffset = pos + 4

        val domain = sb.toString().lowercase(Locale.ROOT).trimEnd('.')
        if (domain.isEmpty()) return null

        return ParsedDnsQuery(
            ipVersion = ipVersion,
            domain = domain,
            ipHeaderLen = ipHeaderLen,
            dnsOffset = dnsOffset,
            dnsLength = dnsLength,
            questionEndOffset = questionEndOffset,
            qType = qType
        )
    }

    /**
     * Synthesizes a valid IPv4 or IPv6 UDP DNS NXDOMAIN (RCODE=3) response directly from the query.
     */
    fun buildNxDomainResponse(request: ByteArray, parsed: ParsedDnsQuery): ByteArray {
        val questionSectionLen = parsed.questionEndOffset - (parsed.dnsOffset + 12)
        val dnsRespLen = 12 + questionSectionLen
        val dnsPayload = ByteArray(dnsRespLen)

        // Copy Transaction ID
        dnsPayload[0] = request[parsed.dnsOffset]
        dnsPayload[1] = request[parsed.dnsOffset + 1]

        // Flags: QR=1 (0x8000), copy RD (0x0100), RA=1 (0x0080), RCODE=3 NXDOMAIN (0x0003)
        val reqFlags = readUInt16(request, parsed.dnsOffset + 2)
        val rdBit = reqFlags and 0x0100
        writeUInt16(dnsPayload, 2, 0x8083 or rdBit)

        // QDCOUNT = 1, ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        writeUInt16(dnsPayload, 4, 1)
        writeUInt16(dnsPayload, 6, 0)
        writeUInt16(dnsPayload, 8, 0)
        writeUInt16(dnsPayload, 10, 0)

        System.arraycopy(request, parsed.dnsOffset + 12, dnsPayload, 12, questionSectionLen)

        return wrapDnsResponse(request, parsed, dnsPayload, dnsRespLen)
    }

    /**
     * Wraps a raw DNS response payload into a valid IPv4 or IPv6 UDP response packet with swapped src/dst.
     */
    fun wrapDnsResponse(
        request: ByteArray,
        parsed: ParsedDnsQuery,
        dnsResponse: ByteArray,
        dnsResponseLen: Int
    ): ByteArray {
        return when (parsed.ipVersion) {
            IpVersion.IPV4 -> wrapIpv4DnsResponse(request, parsed.ipHeaderLen, dnsResponse, dnsResponseLen)
            IpVersion.IPV6 -> wrapIpv6DnsResponse(request, parsed.ipHeaderLen, dnsResponse, dnsResponseLen)
        }
    }

    private fun wrapIpv4DnsResponse(
        request: ByteArray,
        reqIhl: Int,
        dnsResponse: ByteArray,
        dnsResponseLen: Int
    ): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + dnsResponseLen
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)

        out[0] = 0x45.toByte()
        out[1] = 0x00
        writeUInt16(out, 2, totalLen)
        out[4] = request[4]
        out[5] = request[5]
        out[6] = 0x00
        out[7] = 0x00
        out[8] = 64.toByte()
        out[9] = 17.toByte()
        out[10] = 0
        out[11] = 0

        // Swap Source IP (12..15) and Destination IP (16..19)
        System.arraycopy(request, 16, out, 12, 4)
        System.arraycopy(request, 12, out, 16, 4)

        writeUInt16(out, 10, computeIpv4Checksum(out, 0, ipHeaderLen))

        // UDP Header: Swap Source Port and Destination Port
        out[ipHeaderLen] = request[reqIhl + 2]
        out[ipHeaderLen + 1] = request[reqIhl + 3]
        out[ipHeaderLen + 2] = request[reqIhl]
        out[ipHeaderLen + 3] = request[reqIhl + 1]
        writeUInt16(out, ipHeaderLen + 4, udpLen)
        writeUInt16(out, ipHeaderLen + 6, 0) // Optional in IPv4

        System.arraycopy(dnsResponse, 0, out, ipHeaderLen + 8, dnsResponseLen)
        return out
    }

    private fun wrapIpv6DnsResponse(
        request: ByteArray,
        reqIhl: Int,
        dnsResponse: ByteArray,
        dnsResponseLen: Int
    ): ByteArray {
        val ipHeaderLen = 40
        val udpLen = 8 + dnsResponseLen
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)

        // Version 6, Traffic Class 0, Flow Label 0
        out[0] = 0x60.toByte()
        out[1] = 0x00
        out[2] = 0x00
        out[3] = 0x00
        // Payload Length = udpLen
        writeUInt16(out, 4, udpLen)
        out[6] = 17.toByte() // Next Header = UDP
        out[7] = 64.toByte() // Hop Limit

        // Swap Source IP (8..23) and Destination IP (24..39)
        System.arraycopy(request, 24, out, 8, 16)
        System.arraycopy(request, 8, out, 24, 16)

        // UDP Header: Swap Source Port and Destination Port
        out[ipHeaderLen] = request[reqIhl + 2]
        out[ipHeaderLen + 1] = request[reqIhl + 3]
        out[ipHeaderLen + 2] = request[reqIhl]
        out[ipHeaderLen + 3] = request[reqIhl + 1]
        writeUInt16(out, ipHeaderLen + 4, udpLen)
        writeUInt16(out, ipHeaderLen + 6, 0)

        System.arraycopy(dnsResponse, 0, out, ipHeaderLen + 8, dnsResponseLen)

        // IPv6 UDP checksum is MANDATORY per RFC 8200
        val udpChecksum = computeIpv6UdpChecksum(out, ipHeaderLen, udpLen)
        writeUInt16(out, ipHeaderLen + 6, udpChecksum)
        return out
    }

    /**
     * Parses the real minimum TTL (in seconds) across all DNS Answer Resource Records,
     * clamped to [60, 600] seconds to maximize cache hit rate and minimize cellular/Wi-Fi radio wakeups.
     */
    fun extractCacheTtlSeconds(dnsResponse: ByteArray, length: Int): Int {
        if (length < 12) return 60
        val rcode = dnsResponse[3].toInt() and 0x0F
        if (rcode != 0) return 45 // Short cache for NXDOMAIN/SERVFAIL

        val qdCount = readUInt16(dnsResponse, 4)
        val anCount = readUInt16(dnsResponse, 6)
        if (anCount == 0) return 60

        var pos = 12
        // Skip Question section(s)
        for (q in 0 until qdCount) {
            pos = skipDnsName(dnsResponse, pos, length)
            if (pos < 0 || pos + 4 > length) return 120
            pos += 4 // QTYPE + QCLASS
        }

        var minTtl = Int.MAX_VALUE
        for (a in 0 until anCount) {
            pos = skipDnsName(dnsResponse, pos, length)
            if (pos < 0 || pos + 10 > length) break
            // TYPE(2) + CLASS(2) + TTL(4) + RDLENGTH(2)
            val ttl = ((dnsResponse[pos + 4].toInt() and 0xFF) shl 24) or
                ((dnsResponse[pos + 5].toInt() and 0xFF) shl 16) or
                ((dnsResponse[pos + 6].toInt() and 0xFF) shl 8) or
                (dnsResponse[pos + 7].toInt() and 0xFF)
            val rdLen = readUInt16(dnsResponse, pos + 8)
            if (ttl > 0 && ttl < minTtl) minTtl = ttl
            pos += 10 + rdLen
            if (pos > length) break
        }

        return if (minTtl == Int.MAX_VALUE) 120 else minTtl.coerceIn(60, 600)
    }

    private fun skipDnsName(buf: ByteArray, start: Int, limit: Int): Int {
        var pos = start
        var steps = 0
        while (pos < limit && steps < 64) {
            val len = buf[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if ((len and 0xC0) == 0xC0) return if (pos + 2 <= limit) pos + 2 else -1
            pos += 1 + len
            steps++
        }
        return -1
    }

    /**
     * Rewrites the 2-byte DNS Transaction ID in a cached DNS response so it matches a new query.
     */
    fun patchTransactionId(cachedDnsResponse: ByteArray, queryTxIdHi: Byte, queryTxIdLo: Byte): ByteArray {
        val copy = cachedDnsResponse.copyOf()
        copy[0] = queryTxIdHi
        copy[1] = queryTxIdLo
        return copy
    }

    fun computeIpv4Checksum(buf: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        while (i < offset + length) {
            val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFF).toInt()
    }

    fun computeIpv6UdpChecksum(packet: ByteArray, udpOffset: Int, udpLen: Int): Int {
        var sum = 0L

        // Pseudo-header: Source IP (8..23) + Dest IP (24..39)
        var i = 8
        while (i < 40) {
            sum += ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
            i += 2
        }
        // Pseudo-header: UDP length (32-bit) + Next Header (17)
        sum += (udpLen ushr 16) and 0xFFFF
        sum += udpLen and 0xFFFF
        sum += 17L

        // UDP header + payload
        i = udpOffset
        val end = udpOffset + udpLen
        while (i + 1 < end) {
            sum += ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) {
            sum += (packet[i].toInt() and 0xFF) shl 8
        }

        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val result = (sum.inv() and 0xFFFF).toInt()
        return if (result == 0) 0xFFFF else result
    }

    private fun readUInt16(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
    }

    private fun writeUInt16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 1] = (value and 0xFF).toByte()
    }
}
