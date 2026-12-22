package com.example.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64

enum class DnsCodecMode(val label: String, val bitsPerChar: String) {
    BASE32("Base32 (RFC 4648)", "5 bits/char · DNS-safe"),
    BASE64URL("Base64URL", "6 bits/char · compact"),
    HEX("Hex (Base16)", "4 bits/char · legacy"),
}

enum class DnsRecordType(val code: Int, val label: String) {
    A(1, "A"),
    CNAME(5, "CNAME"),
    NULL(10, "NULL"),
    TXT(16, "TXT"),
    AAAA(28, "AAAA"),
}

data class DnsCodecResult(
    val fqdn: String,
    val labels: List<String>,
    val encodedPayload: String,
    val byteLength: Int,
    val totalWireBytes: Int,
    val isValidDnsLength: Boolean,
    val validationNote: String,
)

data class DnsWireSummary(
    val transactionId: Int,
    val isResponse: Boolean,
    val rcode: Int,
    val questionCount: Int,
    val answerCount: Int,
    val qName: String,
    val qType: Int,
    val rawPacketBytes: ByteArray,
    val ipv4Answers: List<String> = emptyList(),
)

/**
 * DNS Codec Laboratory: real RFC 4648 Base32 / Base64URL / Hex label encoder-decoder
 * and RFC 1035 DNS wire-format query builder & response parser.
 */
object DnsCodecLab {
    private const val MAX_LABEL_LEN = 63
    private const val MAX_FQDN_LEN = 253
    private const val BASE32_ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"

    fun encodeToFqdn(
        payload: ByteArray,
        tunnelDomain: String,
        mode: DnsCodecMode,
    ): DnsCodecResult {
        val cleanDomain = tunnelDomain.trim().trimEnd('.').lowercase()
        val encoded = when (mode) {
            DnsCodecMode.BASE32 -> encodeBase32NoPad(payload)
            DnsCodecMode.BASE64URL -> Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
            DnsCodecMode.HEX -> payload.joinToString("") { "%02x".format(it) }
        }
        val labels = encoded.chunked(MAX_LABEL_LEN).filter { it.isNotEmpty() }
        val fqdn = if (labels.isEmpty()) cleanDomain else "${labels.joinToString(".")}.$cleanDomain"
        val validLabel = labels.all { it.length in 1..MAX_LABEL_LEN }
        val validLen = fqdn.length <= MAX_FQDN_LEN && validLabel
        val note = when {
            !validLabel -> "One or more DNS labels exceed 63 octets."
            fqdn.length > MAX_FQDN_LEN -> "FQDN is ${fqdn.length} bytes (exceeds 253-byte DNS limit)."
            else -> "Valid DNS query name (${fqdn.length}/$MAX_FQDN_LEN bytes, ${labels.size} data labels)."
        }
        return DnsCodecResult(
            fqdn = fqdn,
            labels = labels,
            encodedPayload = encoded,
            byteLength = payload.size,
            totalWireBytes = fqdn.length + 2 + 16,
            isValidDnsLength = validLen,
            validationNote = note,
        )
    }

    fun decodeFromFqdn(
        fqdn: String,
        tunnelDomain: String,
        mode: DnsCodecMode,
    ): ByteArray {
        val cleanFqdn = fqdn.trim().trimEnd('.')
        val cleanDomain = tunnelDomain.trim().trimEnd('.')
        val withoutSuffix = if (cleanDomain.isNotEmpty() && cleanFqdn.lowercase().endsWith(".${cleanDomain.lowercase()}")) {
            cleanFqdn.substring(0, cleanFqdn.length - cleanDomain.length - 1)
        } else {
            cleanFqdn
        }
        val joined = withoutSuffix.replace(".", "")
        if (joined.isEmpty()) return ByteArray(0)
        return when (mode) {
            DnsCodecMode.BASE32 -> decodeBase32NoPad(joined.lowercase())
            DnsCodecMode.BASE64URL -> Base64.getUrlDecoder().decode(joined)
            DnsCodecMode.HEX -> {
                require(joined.length % 2 == 0) { "Hex input length must be even." }
                ByteArray(joined.length / 2) { i ->
                    joined.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            }
        }
    }

    fun buildDnsQuery(
        qName: String,
        qType: DnsRecordType = DnsRecordType.TXT,
        transactionId: Int = 0x4A2B,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Header (12 bytes)
        out.write((transactionId shr 8) and 0xFF)
        out.write(transactionId and 0xFF)
        out.write(0x01) // RD = 1
        out.write(0x00)
        out.write(0x00); out.write(0x01) // QDCOUNT = 1
        out.write(0x00); out.write(0x00) // ANCOUNT = 0
        out.write(0x00); out.write(0x00) // NSCOUNT = 0
        out.write(0x00); out.write(0x00) // ARCOUNT = 0

        val labels = qName.trim().trimEnd('.').split('.').filter { it.isNotEmpty() }
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size <= MAX_LABEL_LEN) { "DNS label '$label' exceeds 63 bytes." }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00) // terminator
        out.write((qType.code shr 8) and 0xFF)
        out.write(qType.code and 0xFF)
        out.write(0x00); out.write(0x01) // QCLASS = IN
        return out.toByteArray()
    }

    fun parseDnsMessage(packet: ByteArray): DnsWireSummary {
        require(packet.size >= 12) { "DNS packet too short (${packet.size} bytes)." }
        val buf = ByteBuffer.wrap(packet)
        val txId = buf.short.toInt() and 0xFFFF
        val flags = buf.short.toInt() and 0xFFFF
        val isResponse = (flags and 0x8000) != 0
        val rcode = flags and 0x000F
        val qdCount = buf.short.toInt() and 0xFFFF
        val anCount = buf.short.toInt() and 0xFFFF
        buf.short // nscount
        buf.short // arcount

        val nameParts = mutableListOf<String>()
        var qType = 0
        if (qdCount > 0 && buf.hasRemaining()) {
            var pos = buf.position()
            while (pos < packet.size) {
                val len = packet[pos].toInt() and 0xFF
                if (len == 0) {
                    pos++
                    break
                }
                if (pos + 1 + len > packet.size) break
                nameParts.add(String(packet, pos + 1, len, Charsets.US_ASCII))
                pos += 1 + len
            }
            if (pos + 4 <= packet.size) {
                qType = ((packet[pos].toInt() and 0xFF) shl 8) or (packet[pos + 1].toInt() and 0xFF)
                pos += 4
            }
            buf.position(pos.coerceAtMost(packet.size))
        }

        val ipv4Answers = mutableListOf<String>()
        var pos = buf.position()
        repeat(anCount) {
            if (pos >= packet.size) return@repeat
            pos = skipDnsName(packet, pos)
            if (pos + 10 > packet.size) return@repeat
            val type = ((packet[pos].toInt() and 0xFF) shl 8) or (packet[pos + 1].toInt() and 0xFF)
            val rdLength = ((packet[pos + 8].toInt() and 0xFF) shl 8) or (packet[pos + 9].toInt() and 0xFF)
            pos += 10
            if (type == 1 && rdLength == 4 && pos + 4 <= packet.size) {
                val ip = (0 until 4).joinToString(".") { (packet[pos + it].toInt() and 0xFF).toString() }
                ipv4Answers.add(ip)
            }
            pos += rdLength
        }

        return DnsWireSummary(
            transactionId = txId,
            isResponse = isResponse,
            rcode = rcode,
            questionCount = qdCount,
            answerCount = anCount,
            qName = nameParts.joinToString("."),
            qType = qType,
            rawPacketBytes = packet,
            ipv4Answers = ipv4Answers,
        )
    }

    private fun skipDnsName(packet: ByteArray, start: Int): Int {
        var pos = start
        while (pos < packet.size) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if ((len and 0xC0) == 0xC0) return pos + 2
            pos += 1 + len
        }
        return packet.size
    }

    private fun encodeBase32NoPad(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val sb = StringBuilder()
        var buffer = 0
        var bitsLeft = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                val idx = (buffer shr (bitsLeft - 5)) and 0x1F
                sb.append(BASE32_ALPHABET[idx])
                bitsLeft -= 5
            }
        }
        if (bitsLeft > 0) {
            val idx = (buffer shl (5 - bitsLeft)) and 0x1F
            sb.append(BASE32_ALPHABET[idx])
        }
        return sb.toString()
    }

    private fun decodeBase32NoPad(encoded: String): ByteArray {
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bitsLeft = 0
        for (c in encoded) {
            val idx = BASE32_ALPHABET.indexOf(c)
            require(idx >= 0) { "Invalid Base32 character '$c'." }
            buffer = (buffer shl 5) or idx
            bitsLeft += 5
            if (bitsLeft >= 8) {
                out.write((buffer shr (bitsLeft - 8)) and 0xFF)
                bitsLeft -= 8
            }
        }
        return out.toByteArray()
    }
}

fun ByteArray.toHexDump(maxBytes: Int = 64): String =
    take(maxBytes).joinToString(" ") { "%02X".format(it) } +
        if (size > maxBytes) " … (+${size - maxBytes}B)" else ""
