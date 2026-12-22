package org.gameguard.android.vpn

import org.gameguard.android.filter.AdDomainFilter
import org.junit.Assert.*
import org.junit.Test

class DnsPacketProcessorTest {
    private val filter = AdDomainFilter(setOf("ads.example.test"))

    @Test fun blocksMatchingDnsQuestionWithoutCallingUpstream() {
        var called = false
        val response = DnsPacketProcessor.process(packetFor("ads.example.test"), filter, upstream = { called = true; it })
        assertNotNull(response)
        assertFalse(called)
        assertEquals(0x83, response!![31].toInt() and 0xff)
    }

    @Test fun forwardsUnmatchedDnsQuestionToUpstream() {
        var called = false
        val upstreamReply = dnsQuery("content.example.test").also { it[2] = 0x81.toByte(); it[3] = 0x80.toByte() }
        val response = DnsPacketProcessor.process(packetFor("content.example.test"), filter, upstream = { called = true; upstreamReply })
        assertNotNull(response)
        assertTrue(called)
        assertEquals(0x80, response!![31].toInt() and 0xff)
    }

    @Test fun ignoresNonDnsTraffic() {
        val packet = packetFor("content.example.test").also { it[9] = 6 }
        assertNull(DnsPacketProcessor.process(packet, filter, upstream = { it }))
    }

    private fun packetFor(host: String): ByteArray {
        val dns = dnsQuery(host)
        val packet = ByteArray(28 + dns.size)
        packet[0] = 0x45
        packet[9] = 17
        packet[12] = 10; packet[15] = 9
        packet[16] = 10; packet[19] = 111
        packet[20] = 0x30; packet[21] = 0x39
        packet[22] = 0; packet[23] = 53
        val udpLength = 8 + dns.size
        packet[24] = (udpLength ushr 8).toByte(); packet[25] = udpLength.toByte()
        System.arraycopy(dns, 0, packet, 28, dns.size)
        return packet
    }

    private fun dnsQuery(host: String): ByteArray {
        val name = host.split('.').flatMap { label ->
            listOf(label.length.toByte()) + label.toByteArray(Charsets.US_ASCII).toList()
        } + listOf(0.toByte())
        return byteArrayOf(0x12, 0x34, 0x01, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
            name.toByteArray() + byteArrayOf(0, 1, 0, 1)
    }
}
