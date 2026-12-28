package com.blockbuddy.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DnsPacketParserTest {

    private fun buildTestDnsQueryPacket(domain: String, txId: Int = 0x1234): ByteArray {
        val labels = domain.split('.')
        val qname = mutableListOf<Byte>()
        for (label in labels) {
            qname.add(label.length.toByte())
            for (c in label) qname.add(c.code.toByte())
        }
        qname.add(0)

        val dnsLen = 12 + qname.size + 4
        val udpLen = 8 + dnsLen
        val totalLen = 20 + udpLen
        val pkt = ByteArray(totalLen)

        // IPv4 header
        pkt[0] = 0x45
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[8] = 64
        pkt[9] = 17 // UDP
        // Src IP: 10.215.173.1
        pkt[12] = 10; pkt[13] = 215.toByte(); pkt[14] = 173.toByte(); pkt[15] = 1
        // Dst IP: 10.215.173.2
        pkt[16] = 10; pkt[17] = 215.toByte(); pkt[18] = 173.toByte(); pkt[19] = 2

        // UDP header: srcPort = 54321, dstPort = 53
        pkt[20] = ((54321 ushr 8) and 0xFF).toByte()
        pkt[21] = (54321 and 0xFF).toByte()
        pkt[22] = 0
        pkt[23] = 53
        pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[25] = (udpLen and 0xFF).toByte()

        // DNS header
        pkt[28] = ((txId ushr 8) and 0xFF).toByte()
        pkt[29] = (txId and 0xFF).toByte()
        pkt[30] = 0x01 // RD = 1
        pkt[31] = 0x00
        pkt[32] = 0x00
        pkt[33] = 0x01 // QDCOUNT = 1

        // QNAME + QTYPE(A=1) + QCLASS(IN=1)
        var pos = 40
        for (b in qname) pkt[pos++] = b
        pkt[pos++] = 0; pkt[pos++] = 1
        pkt[pos++] = 0; pkt[pos] = 1

        return pkt
    }

    @Test
    fun parsesDomainAndBuildsValidNxDomainResponse() {
        val req = buildTestDnsQueryPacket("mobile.x.com", txId = 0xBEEF)
        val parsed = DnsPacketParser.parseQuery(req, req.size)
        assertNotNull(parsed)
        assertEquals("mobile.x.com", parsed!!.domain)

        val resp = DnsPacketParser.buildNxDomainResponse(req, parsed)
        // Verify swapped IPs (src is now 10.215.173.2, dst is 10.215.173.1)
        assertEquals(2, resp[15].toInt() and 0xFF)
        assertEquals(1, resp[19].toInt() and 0xFF)
        // Verify swapped UDP ports (src=53, dst=54321)
        assertEquals(53, ((resp[20].toInt() and 0xFF) shl 8) or (resp[21].toInt() and 0xFF))
        assertEquals(54321, ((resp[22].toInt() and 0xFF) shl 8) or (resp[23].toInt() and 0xFF))
        // Verify DNS txId preserved & RCODE=3 (NXDOMAIN) & QR=1
        assertEquals(0xBE, resp[28].toInt() and 0xFF)
        assertEquals(0xEF, resp[29].toInt() and 0xFF)
        val flags = ((resp[30].toInt() and 0xFF) shl 8) or (resp[31].toInt() and 0xFF)
        assertEquals(0x8000, flags and 0x8000) // QR = 1
        assertEquals(3, flags and 0x000F) // RCODE = NXDOMAIN
    }
}
