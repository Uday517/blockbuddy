package com.blockbuddy.service

import java.util.Locale

/**
 * Pure Kotlin IPv4 + UDP + DNS packet parser and response builder.
 * Zero external dependencies and minimal allocations for ultra-low-battery DNS filtering.
 */
object DnsPacketParser {

    data class ParsedDnsQuery(
        val domain: String,
        val ipHeaderLen: Int,
        val dnsOffset: Int,
        val dnsLength: Int,
        val questionEndOffset: Int
    )

    fun parseQuery(packet: ByteArray, length: Int): ParsedDnsQuery? {
        if (length < 28) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 8 + 12) return null

        val protocol = packet[9].toInt() and 0xFF
        if (protocol != 17) return null // UDP only

        val dstPort = readUInt16(packet, ihl + 2)
        if (dstPort != 53) return null

        val udpLength = readUInt16(packet, ihl + 4)
        val dnsOffset = ihl + 8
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
            // Reject compression pointers in query QNAME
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

        // QTYPE (2 bytes) + QCLASS (2 bytes)
        if (pos + 4 > endLimit) return null
        val questionEndOffset = pos + 4

        val domain = sb.toString().lowercase(Locale.ROOT).trimEnd('.')
        if (domain.isEmpty()) return null

        return ParsedDnsQuery(
            domain = domain,
            ipHeaderLen = ihl,
            dnsOffset = dnsOffset,
            dnsLength = dnsLength,
            questionEndOffset = questionEndOffset
        )
    }

    /**
     * Synthesizes a valid IPv4/UDP DNS NXDOMAIN (RCODE=3) response directly from the query packet.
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
        val respFlags = 0x8083 or rdBit
        writeUInt16(dnsPayload, 2, respFlags)

        // QDCOUNT = 1, ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        writeUInt16(dnsPayload, 4, 1)
        writeUInt16(dnsPayload, 6, 0)
        writeUInt16(dnsPayload, 8, 0)
        writeUInt16(dnsPayload, 10, 0)

        // Copy original Question section
        System.arraycopy(request, parsed.dnsOffset + 12, dnsPayload, 12, questionSectionLen)

        return wrapDnsResponse(request, parsed.ipHeaderLen, dnsPayload, dnsRespLen)
    }

    /**
     * Wraps a raw DNS response payload into a valid IPv4/UDP response packet with swapped src/dst.
     */
    fun wrapDnsResponse(
        request: ByteArray,
        reqIhl: Int,
        dnsResponse: ByteArray,
        dnsResponseLen: Int
    ): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + dnsResponseLen
        val totalLen = ipHeaderLen + udpLen
        val out = ByteArray(totalLen)

        // IPv4 Header
        out[0] = 0x45.toByte() // Version 4, IHL 5 (20 bytes)
        out[1] = 0x00
        writeUInt16(out, 2, totalLen)
        out[4] = request[4]
        out[5] = request[5]
        out[6] = 0x00
        out[7] = 0x00
        out[8] = 64.toByte() // TTL
        out[9] = 17.toByte() // Protocol UDP
        out[10] = 0
        out[11] = 0

        // Swap Source IP (12..15) and Destination IP (16..19)
        System.arraycopy(request, 16, out, 12, 4)
        System.arraycopy(request, 12, out, 16, 4)

        // IPv4 Header Checksum
        val checksum = computeIpv4Checksum(out, 0, ipHeaderLen)
        writeUInt16(out, 10, checksum)

        // UDP Header: Swap Source Port and Destination Port
        out[ipHeaderLen] = request[reqIhl + 2]
        out[ipHeaderLen + 1] = request[reqIhl + 3]
        out[ipHeaderLen + 2] = request[reqIhl]
        out[ipHeaderLen + 3] = request[reqIhl + 1]
        writeUInt16(out, ipHeaderLen + 4, udpLen)
        // UDP checksum = 0 (optional in IPv4 per RFC 768)
        writeUInt16(out, ipHeaderLen + 6, 0)

        // DNS Payload
        System.arraycopy(dnsResponse, 0, out, ipHeaderLen + 8, dnsResponseLen)
        return out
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

    private fun readUInt16(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
    }

    private fun writeUInt16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 1] = (value and 0xFF).toByte()
    }
}
