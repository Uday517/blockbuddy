package com.blockbuddy.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DnsPacketParserTest {

    private fun encodeQname(domain: String): ByteArray {
        val out = mutableListOf<Byte>()
        for (label in domain.split('.')) {
            out.add(label.length.toByte())
            for (c in label) out.add(c.code.toByte())
        }
        out.add(0)
        return out.toByteArray()
    }

    private fun buildTestIpv4DnsQuery(domain: String, txId: Int = 0x1234): ByteArray {
        val qname = encodeQname(domain)
        val dnsLen = 12 + qname.size + 4
        val udpLen = 8 + dnsLen
        val totalLen = 20 + udpLen
        val pkt = ByteArray(totalLen)

        pkt[0] = 0x45
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[8] = 64
        pkt[9] = 17
        pkt[12] = 10; pkt[13] = 215.toByte(); pkt[14] = 173.toByte(); pkt[15] = 1
        pkt[16] = 10; pkt[17] = 215.toByte(); pkt[18] = 173.toByte(); pkt[19] = 2

        pkt[20] = ((54321 ushr 8) and 0xFF).toByte()
        pkt[21] = (54321 and 0xFF).toByte()
        pkt[22] = 0; pkt[23] = 53
        pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[25] = (udpLen and 0xFF).toByte()

        pkt[28] = ((txId ushr 8) and 0xFF).toByte()
        pkt[29] = (txId and 0xFF).toByte()
        pkt[30] = 0x01; pkt[33] = 0x01

        System.arraycopy(qname, 0, pkt, 40, qname.size)
        val end = 40 + qname.size
        pkt[end] = 0; pkt[end + 1] = 1 // QTYPE A
        pkt[end + 2] = 0; pkt[end + 3] = 1 // QCLASS IN
        return pkt
    }

    private fun buildTestIpv6DnsQuery(domain: String, txId: Int = 0xCAFE): ByteArray {
        val qname = encodeQname(domain)
        val dnsLen = 12 + qname.size + 4
        val udpLen = 8 + dnsLen
        val totalLen = 40 + udpLen
        val pkt = ByteArray(totalLen)

        // IPv6 Header
        pkt[0] = 0x60.toByte()
        pkt[4] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[5] = (udpLen and 0xFF).toByte()
        pkt[6] = 17 // Next Header UDP
        pkt[7] = 64 // Hop Limit
        // Src IP: fd00::1
        pkt[8] = 0xFD.toByte(); pkt[23] = 1
        // Dst IP: fd00::2
        pkt[24] = 0xFD.toByte(); pkt[39] = 2

        // UDP Header
        pkt[40] = ((55555 ushr 8) and 0xFF).toByte()
        pkt[41] = (55555 and 0xFF).toByte()
        pkt[42] = 0; pkt[43] = 53
        pkt[44] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[45] = (udpLen and 0xFF).toByte()

        // DNS Header
        pkt[48] = ((txId ushr 8) and 0xFF).toByte()
        pkt[49] = (txId and 0xFF).toByte()
        pkt[50] = 0x01; pkt[53] = 0x01

        System.arraycopy(qname, 0, pkt, 60, qname.size)
        val end = 60 + qname.size
        pkt[end] = 0; pkt[end + 1] = 28 // QTYPE AAAA
        pkt[end + 2] = 0; pkt[end + 3] = 1 // QCLASS IN
        return pkt
    }

    @Test
    fun parsesIpv4DomainAndBuildsValidNxDomainResponse() {
        val req = buildTestIpv4DnsQuery("mobile.x.com", txId = 0xBEEF)
        val parsed = DnsPacketParser.parseQuery(req, req.size)
        assertNotNull(parsed)
        assertEquals(DnsPacketParser.IpVersion.IPV4, parsed!!.ipVersion)
        assertEquals("mobile.x.com", parsed.domain)

        val resp = DnsPacketParser.buildNxDomainResponse(req, parsed)
        assertEquals(2, resp[15].toInt() and 0xFF)
        assertEquals(1, resp[19].toInt() and 0xFF)
        assertEquals(53, ((resp[20].toInt() and 0xFF) shl 8) or (resp[21].toInt() and 0xFF))
        assertEquals(54321, ((resp[22].toInt() and 0xFF) shl 8) or (resp[23].toInt() and 0xFF))
        assertEquals(0xBE, resp[28].toInt() and 0xFF)
        assertEquals(0xEF, resp[29].toInt() and 0xFF)
        val flags = ((resp[30].toInt() and 0xFF) shl 8) or (resp[31].toInt() and 0xFF)
        assertEquals(0x8000, flags and 0x8000)
        assertEquals(3, flags and 0x000F)
    }

    @Test
    fun parsesIpv6DomainAndBuildsValidNxDomainResponseWithMandatoryChecksum() {
        val req = buildTestIpv6DnsQuery("pornhub.com", txId = 0xCAFE)
        val parsed = DnsPacketParser.parseQuery(req, req.size)
        assertNotNull(parsed)
        assertEquals(DnsPacketParser.IpVersion.IPV6, parsed!!.ipVersion)
        assertEquals("pornhub.com", parsed.domain)
        assertEquals(28, parsed.qType)

        val resp = DnsPacketParser.buildNxDomainResponse(req, parsed)
        assertEquals(6, (resp[0].toInt() ushr 4) and 0x0F)
        // Swapped IPv6 src/dst
        assertEquals(2, resp[23].toInt() and 0xFF)
        assertEquals(1, resp[39].toInt() and 0xFF)
        // Non-zero mandatory IPv6 UDP checksum
        val checksum = ((resp[46].toInt() and 0xFF) shl 8) or (resp[47].toInt() and 0xFF)
        assertNotEquals(0, checksum)
        // Preserved TXID + NXDOMAIN
        assertEquals(0xCA, resp[48].toInt() and 0xFF)
        assertEquals(0xFE, resp[49].toInt() and 0xFF)
        val flags = ((resp[50].toInt() and 0xFF) shl 8) or (resp[51].toInt() and 0xFF)
        assertEquals(3, flags and 0x000F)
    }

    @Test
    fun patchesCachedDnsTransactionIdCleanly() {
        val cached = byteArrayOf(0x11, 0x22, 0x81.toByte(), 0x80.toByte())
        val patched = DnsPacketParser.patchTransactionId(cached, 0xAB.toByte(), 0xCD.toByte())
        assertEquals(0xAB, patched[0].toInt() and 0xFF)
        assertEquals(0xCD, patched[1].toInt() and 0xFF)
        // Original cached array untouched
        assertEquals(0x11, cached[0].toInt() and 0xFF)
    }
}
