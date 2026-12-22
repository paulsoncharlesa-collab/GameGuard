package org.gameguard.android.vpn

import org.gameguard.android.filter.AdDomainFilter

internal object DnsPacketProcessor {
    fun process(packet: ByteArray, filter: AdDomainFilter, upstream: (ByteArray) -> ByteArray?, onDomain: (String, Boolean) -> Unit = { _, _ -> }): ByteArray? {
        if (packet.size < 28 || ((packet[0].toInt() ushr 4) and 0x0f) != 4) return null
        val ipHeaderLength = (packet[0].toInt() and 0x0f) * 4
        if (ipHeaderLength < 20 || packet.size < ipHeaderLength + 8) return null
        if ((packet[9].toInt() and 0xff) != 17) return null
        val udpOffset = ipHeaderLength
        val sourcePort = readU16(packet, udpOffset)
        val destinationPort = readU16(packet, udpOffset + 2)
        val udpLength = readU16(packet, udpOffset + 4)
        if (destinationPort != 53 || udpLength < 20 || udpOffset + udpLength > packet.size) return null
        val query = packet.copyOfRange(udpOffset + 8, udpOffset + udpLength)
        val host = dnsQuestionHost(query) ?: return null
        val blocked = filter.shouldBlock(host)
        onDomain(host, blocked)
        val dnsResponse = if (blocked) blockedResponse(query) else upstream(query) ?: return null
        return buildIpv4UdpResponse(packet, ipHeaderLength, sourcePort, destinationPort, dnsResponse)
    }

    private fun dnsQuestionHost(message: ByteArray): String? {
        if (message.size < 17 || readU16(message, 4) < 1) return null
        var index = 12
        val labels = mutableListOf<String>()
        while (index < message.size) {
            val size = message[index++].toInt() and 0xff
            if (size == 0) break
            if (size > 63 || index + size > message.size) return null
            labels += String(message, index, size, Charsets.US_ASCII)
            index += size
        }
        if (labels.isEmpty() || index + 4 > message.size) return null
        return labels.joinToString(".")
    }

    private fun blockedResponse(query: ByteArray): ByteArray {
        val response = query.copyOf()
        if (response.size >= 12) {
            response[2] = 0x81.toByte()
            response[3] = 0x83.toByte()
            for (i in 6..11) response[i] = 0
        }
        return response
    }

    private fun buildIpv4UdpResponse(request: ByteArray, ipHeaderLength: Int, sourcePort: Int, destinationPort: Int, dns: ByteArray): ByteArray {
        val udpLength = 8 + dns.size
        val response = ByteArray(ipHeaderLength + udpLength)
        response[0] = 0x45
        response[1] = request[1]
        writeU16(response, 2, response.size)
        response[4] = request[4]
        response[5] = request[5]
        response[8] = 64
        response[9] = 17
        System.arraycopy(request, 16, response, 12, 4)
        System.arraycopy(request, 12, response, 16, 4)
        writeU16(response, 10, checksum(response, 0, ipHeaderLength))
        writeU16(response, ipHeaderLength, destinationPort)
        writeU16(response, ipHeaderLength + 2, sourcePort)
        writeU16(response, ipHeaderLength + 4, udpLength)
        System.arraycopy(dns, 0, response, ipHeaderLength + 8, dns.size)
        return response
    }

    private fun checksum(bytes: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        while (i + 1 < offset + length) {
            sum += ((bytes[i].toInt() and 0xff) shl 8) or (bytes[i + 1].toInt() and 0xff)
            i += 2
        }
        if (i < offset + length) sum += (bytes[i].toInt() and 0xff) shl 8
        while (sum ushr 16 != 0L) sum = (sum and 0xffff) + (sum ushr 16)
        return sum.inv().toInt() and 0xffff
    }

    private fun readU16(bytes: ByteArray, offset: Int) =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun writeU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }
}
