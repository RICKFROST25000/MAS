package com.example.vpn

import com.example.core.DnsCodecLab
import com.example.core.DnsRecordType
import com.example.core.ResolverEntry
import com.example.core.VpnProfile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ResolverProbeReport(
    val updatedResolver: ResolverEntry,
    val note: String,
)

/**
 * Real resolver health tester.
 * Strictly distinguishes between:
 *  - Ordinary DNS responses outside the tunnel (`plainDnsSuccess`)
 *  - Verified MasterDnsVPN tunnel session health (`tunnelSessionSuccess`)
 * Never marks a resolver tunnel-healthy solely because plain DNS responded.
 */
object ResolverHealthTester {

    suspend fun probeResolver(
        resolver: ResolverEntry,
        profile: VpnProfile,
        timeoutMs: Int = 2_500,
    ): ResolverProbeReport = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        var plainSuccess = false
        var rttMs: Double? = null
        var lossPercent: Double? = null
        var note = ""

        val queryBytes = DnsCodecLab.buildDnsQuery(
            qName = profile.tunnelDomain.ifBlank { "example.com" },
            qType = DnsRecordType.A,
            transactionId = (now and 0xFFFF).toInt(),
        )

        var received = 0
        val attempts = 2
        val rttSamples = mutableListOf<Double>()

        runCatching {
            val target = InetAddress.getByName(resolver.address.trim())
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                repeat(attempts) { attempt ->
                    val startNs = System.nanoTime()
                    runCatching {
                        val packet = DatagramPacket(queryBytes, queryBytes.size, target, resolver.port)
                        socket.send(packet)
                        val respBuf = ByteArray(1500)
                        val respPacket = DatagramPacket(respBuf, respBuf.size)
                        socket.receive(respPacket)
                        val parsed = DnsCodecLab.parseDnsMessage(respPacket.data.copyOf(respPacket.length))
                        if (parsed.isResponse) {
                            received++
                            rttSamples.add((System.nanoTime() - startNs) / 1_000_000.0)
                        }
                    }
                    if (attempt == 0 && received == 0) {
                        // continue to second sample to compute real packet loss
                    }
                }
            }
            plainSuccess = received > 0
            lossPercent = ((attempts - received).toDouble() / attempts.toDouble()) * 100.0
            rttMs = if (rttSamples.isNotEmpty()) rttSamples.average() else null
        }.onFailure { ex ->
            plainSuccess = false
            lossPercent = 100.0
            note = "UDP DNS query error: ${ex.message ?: ex.javaClass.simpleName}. "
        }

        // Check whether the MasterDnsVPN local SOCKS5 listener is actually alive.
        // We do NOT claim tunnelSessionSuccess just because plain DNS replied.
        val socksAlive = Socks5Client.isTcpListenerReachable(
            host = profile.socksListenIp,
            port = profile.socksListenPort,
            timeoutMs = 800,
        )
        val tunnelOk: Boolean? = if (!socksAlive) {
            null
        } else {
            val handshake = Socks5Client.probeConnect(
                proxyHost = profile.socksListenIp,
                proxyPort = profile.socksListenPort,
                targetHost = "example.com",
                targetPort = 443,
                username = if (profile.socksAuthEnabled) profile.socksUsername else null,
                password = if (profile.socksAuthEnabled) profile.socksPassword else null,
                timeoutMs = 2_000,
            )
            handshake is Socks5Result.HandshakeOk
        }

        note += when {
            !plainSuccess -> "No plain DNS response from ${resolver.hostPort}."
            tunnelOk == true -> "Plain DNS responded AND SOCKS5 tunnel verified."
            tunnelOk == false -> "Plain DNS answered, but MasterDnsVPN tunnel session failed."
            else -> "Plain DNS answered (${rttMs?.let { "${"%.1f".format(it)} ms" } ?: "—"}). Tunnel not running, so VPS tunnel health is NOT yet verified."
        }

        val updated = resolver.copy(
            plainDnsSuccess = plainSuccess,
            tunnelSessionSuccess = tunnelOk,
            responseTimeMs = rttMs,
            packetLossPercent = lossPercent,
            lastTestedEpochMs = now,
        )
        ResolverProbeReport(updatedResolver = updated, note = note)
    }
}
