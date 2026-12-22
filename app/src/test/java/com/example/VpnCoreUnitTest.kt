package com.example

import com.example.core.AdaptiveDuplicationController
import com.example.core.AdaptiveSample
import com.example.core.DnsCodecLab
import com.example.core.DnsCodecMode
import com.example.core.DnsRecordType
import com.example.core.DuplicationNegotiator
import com.example.core.EncryptionMethod
import com.example.core.MasterDnsTomlGenerator
import com.example.core.ProfileTelemetry
import com.example.core.ProfileValidator
import com.example.core.SecretRedactor
import com.example.core.ServerCapability
import com.example.core.StructuredLogEvent
import com.example.core.LogSeverity
import com.example.core.VpnConstants
import com.example.core.VpnErrorCode
import com.example.core.VpnProfile
import com.example.vpn.MasterDnsEngineAdapter
import com.example.vpn.MasterDnsStartResult
import com.example.vpn.MasterDnsVpnController
import com.example.vpn.NetworkRecoveryBackoff
import com.example.vpn.Tun2SocksAdapter
import com.example.vpn.Tun2SocksBridge
import com.example.vpn.Tun2SocksConfig
import com.example.vpn.Tun2SocksStartResult
import com.example.vpn.TunFdOwnership
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnCoreUnitTest {

    private fun validProfile(id: String = VpnConstants.PROFILE_ID_1): VpnProfile =
        VpnProfile.defaultThreeProfiles().first { it.id == id }.copy(
            tunnelDomain = "t.victor.example.com",
            encryptionKey = "super-secret-test-key-1234",
        )

    @Test
    fun `exactly three default profiles with default duplication 4`() {
        val profiles = VpnProfile.defaultThreeProfiles()
        assertEquals(3, profiles.size)
        profiles.forEach { p ->
            assertEquals(4, p.packetDuplicationCount)
            assertTrue(p.setupPacketDuplicationCount >= p.packetDuplicationCount)
        }
        assertEquals(3, profiles.map { it.id }.toSet().size)
    }

    @Test
    fun `duplication levels 1 4 8 and 12 are valid`() {
        listOf(1, 4, 8, 12).forEach { dup ->
            val p = validProfile().copy(
                packetDuplicationCount = dup,
                setupPacketDuplicationCount = 12,
            )
            assertTrue("Expected dup=$dup to be valid", ProfileValidator.validate(p).isValid)
        }
    }

    @Test
    fun `invalid duplication values and setup below normal are rejected`() {
        val zeroDup = validProfile().copy(packetDuplicationCount = 0, setupPacketDuplicationCount = 4)
        assertFalse(ProfileValidator.validate(zeroDup).isValid)

        val thirteenDup = validProfile().copy(packetDuplicationCount = 13, setupPacketDuplicationCount = 13)
        assertFalse(ProfileValidator.validate(thirteenDup).isValid)

        val setupBelowNormal = validProfile().copy(packetDuplicationCount = 6, setupPacketDuplicationCount = 4)
        assertFalse(ProfileValidator.validate(setupBelowNormal).isValid)
    }

    @Test
    fun `server negotiation caps effective duplication without overwriting requested preference`() {
        val neg = DuplicationNegotiator.negotiate(
            requestedDuplication = 12,
            requestedSetupDuplication = 12,
            capability = ServerCapability(advertisedMaxDuplication = 8),
        )
        assertEquals(12, neg.requestedDuplication)
        assertEquals(8, neg.effectiveDuplication)
        assertEquals(12, neg.requestedSetupDuplication)
        assertEquals(8, neg.effectiveSetupDuplication)
        assertTrue(neg.isNormalCappedByServer)
        assertTrue(neg.explanation.contains("8"))
    }

    @Test
    fun `unadvertised server limit never invents a cap`() {
        val neg = DuplicationNegotiator.negotiate(
            requestedDuplication = 12,
            requestedSetupDuplication = 12,
            capability = ServerCapability(advertisedMaxDuplication = null),
        )
        assertNull(neg.serverMaxDuplication)
        assertEquals(12, neg.effectiveDuplication)
        assertFalse(neg.isNormalCappedByServer)
    }

    @Test
    fun `independent TOML generation respects negotiated effective value and keeps secrets redactable`() {
        val p1 = validProfile(VpnConstants.PROFILE_ID_1).copy(
            packetDuplicationCount = 12,
            setupPacketDuplicationCount = 12,
            serverCapability = ServerCapability(advertisedMaxDuplication = 8),
        )
        val p2 = validProfile(VpnConstants.PROFILE_ID_2).copy(
            packetDuplicationCount = 2,
            setupPacketDuplicationCount = 5,
        )

        val b1 = MasterDnsTomlGenerator.generate(p1, redactSecrets = true)
        val b2 = MasterDnsTomlGenerator.generate(p2, redactSecrets = true)

        assertNotEquals(b1.configFileName, b2.configFileName)
        assertTrue(b1.clientConfigToml.contains("PACKET_DUPLICATION_COUNT = 8"))
        assertTrue(b1.clientConfigToml.contains("# Requested normal duplication: 12"))
        assertTrue(b1.clientConfigToml.contains("[REDACTED]"))
        assertFalse(b1.clientConfigToml.contains("super-secret-test-key-1234"))
        assertTrue(b2.clientConfigToml.contains("PACKET_DUPLICATION_COUNT = 2"))
        assertTrue(b2.clientConfigToml.contains("SETUP_PACKET_DUPLICATION_COUNT = 5"))
    }

    @Test
    fun `adaptive duplication never rises on latency alone and responds to sustained loss`() {
        val ctrl = AdaptiveDuplicationController(
            requiredHighWindows = 2,
            requiredRecoveryWindows = 2,
            cooldownMs = 1_000L,
        )

        // High RTT with mild loss (below increase threshold, above recovery) must HOLD at 4 and never increase
        repeat(4) { i ->
            val d = ctrl.evaluate(
                currentLevel = 4,
                minLevel = 2,
                profileRequestedMax = 10,
                serverAdvertisedMax = 8,
                sample = AdaptiveSample(packetLossPercent = 2.0, retransmissionPercent = 3.0, rttMs = 450.0, timestampEpochMs = i * 2_000L),
            )
            assertEquals(4, d.nextLevel)
            assertFalse(d.changed)
        }

        // Sustained packet loss raises gradually and respects serverAdvertisedMax = 8
        ctrl.evaluate(4, 2, 10, 8, AdaptiveSample(8.0, 9.0, 120.0, 10_000L))
        val up = ctrl.evaluate(4, 2, 10, 8, AdaptiveSample(8.0, 9.0, 120.0, 12_000L))
        assertTrue(up.changed)
        assertEquals(5, up.nextLevel)

        // Sustained recovery reduces gradually
        ctrl.evaluate(5, 2, 10, 8, AdaptiveSample(0.2, 0.5, 40.0, 15_000L))
        val down = ctrl.evaluate(5, 2, 10, 8, AdaptiveSample(0.2, 0.5, 40.0, 17_000L))
        assertTrue(down.changed)
        assertEquals(4, down.nextLevel)
    }

    @Test
    fun `secret redactor scrubs keys passwords bearer tokens and socks5 credentials`() {
        SecretRedactor.clearDynamicSecrets()
        SecretRedactor.registerSecret("MyUniqueKey999")
        val raw = """
            ENCRYPTION_KEY = "abc123key"
            SOCKS5_PASS = "pass456"
            socks5://user:pass789@127.0.0.1:18000
            Authorization: Bearer secret-jwt-token
            Leaked MyUniqueKey999 here
        """.trimIndent()
        val redacted = SecretRedactor.redact(raw)
        assertFalse(redacted.contains("abc123key"))
        assertFalse(redacted.contains("pass456"))
        assertFalse(redacted.contains("pass789"))
        assertFalse(redacted.contains("secret-jwt-token"))
        assertFalse(redacted.contains("MyUniqueKey999"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `all ten structured error classifications exist and serialize cleanly`() {
        val expected = setOf(
            "DNS_FAILURE", "ENCRYPTION_MISMATCH", "SESSION_TIMEOUT", "NETWORK_CHANGED",
            "RESOLVER_UNAVAILABLE", "SOCKS5_FAILURE", "TUNNEL_PROCESS_FAILURE",
            "TUN2SOCKS_FAILURE", "VPN_PERMISSION_FAILURE", "UDP_FORWARDING_FAILURE",
        )
        assertEquals(expected, VpnErrorCode.entries.map { it.name }.toSet())

        val evt = StructuredLogEvent(
            id = 1L,
            timestampEpochMs = 1000L,
            severity = LogSeverity.ERROR,
            component = "Test",
            message = "Socket failed",
            errorCode = VpnErrorCode.SOCKS5_FAILURE,
            profileId = VpnConstants.PROFILE_ID_1,
        )
        val json = evt.toJsonLine()
        assertTrue(json.contains("\"error_code\":\"SOCKS5_FAILURE\""))
    }

    @Test
    fun `dns codec lab round trips Base32 Base64URL and Hex and builds RFC 1035 packets`() {
        val payload = "victor-salaki-dns-test-123".toByteArray(Charsets.UTF_8)
        DnsCodecMode.entries.forEach { mode ->
            val encoded = DnsCodecLab.encodeToFqdn(payload, "v.example.com", mode)
            assertTrue(encoded.isValidDnsLength)
            assertTrue(encoded.labels.all { it.length <= 63 })
            val decoded = DnsCodecLab.decodeFromFqdn(encoded.fqdn, "v.example.com", mode)
            assertEquals(String(payload, Charsets.UTF_8), String(decoded, Charsets.UTF_8))

            val wire = DnsCodecLab.buildDnsQuery(encoded.fqdn, DnsRecordType.TXT, 0x1234)
            val parsed = DnsCodecLab.parseDnsMessage(wire)
            assertEquals(0x1234, parsed.transactionId)
            assertEquals(1, parsed.questionCount)
            assertEquals(DnsRecordType.TXT.code, parsed.qType)
            assertEquals(encoded.fqdn, parsed.qName)
        }
    }

    @Test
    fun `tun2socks config generation redacts auth and prevents duplicate instances`() {
        val p = validProfile().copy(socksAuthEnabled = true, socksUsername = "alice", socksPassword = "pw-secret")
        val cfg = Tun2SocksConfig.fromProfile(p, tunFd = 42, interfaceName = "wlan0")
        assertEquals("fd://42", cfg.deviceUri)
        assertTrue(cfg.proxyUri.startsWith("socks5://alice:pw-secret@127.0.0.1:18000"))
        assertFalse(cfg.proxyUriRedacted.contains("pw-secret"))

        val fakeAdapter = object : Tun2SocksAdapter {
            override val isNativeAvailable = true
            override val engineVersion = "v2.6.0"
            override fun start(config: Tun2SocksConfig) = Tun2SocksStartResult.Started("ok")
            override fun stop() {}
        }
        val bridge = Tun2SocksBridge(fakeAdapter)
        assertTrue(bridge.start(cfg) is Tun2SocksStartResult.Started)
        assertTrue(bridge.start(cfg) is Tun2SocksStartResult.Failed) // duplicate blocked
        bridge.stop()
        assertFalse(bridge.isRunning)
    }

    @Test
    fun `TUN fd ownership closes exactly once`() {
        val closes = AtomicInteger(0)
        val ownership = TunFdOwnership(7, Closeable { closes.incrementAndGet() })
        ownership.release()
        ownership.release()
        assertTrue(ownership.isClosed)
        assertEquals(1, closes.get())
    }

    @Test
    fun `MasterDnsVpnController prevents duplicate processes`() {
        val fake = object : MasterDnsEngineAdapter {
            override val isNativeAvailable = true
            override val artifactDescription = "fake"
            override fun start(configFile: File, resolversFile: File, profile: VpnProfile, onOutputLine: (String) -> Unit) =
                MasterDnsStartResult.Started("fake-pid", configFile.absolutePath)
            override fun stop() {}
            override fun isProcessAlive() = true
        }
        val ctrl = MasterDnsVpnController(fake)
        val p = validProfile()
        assertTrue(ctrl.start(File("/tmp/a.toml"), File("/tmp/a.txt"), p) {} is MasterDnsStartResult.Started)
        assertTrue(ctrl.start(File("/tmp/b.toml"), File("/tmp/b.txt"), p) {} is MasterDnsStartResult.Failed)
        ctrl.stop()
        assertFalse(ctrl.isRunning)
    }

    @Test
    fun `network recovery backoff is bounded and prevents overlapping restarts`() {
        val backoff = NetworkRecoveryBackoff(initialDelayMs = 1_000L, maxDelayMs = 4_000L, maxAttempts = 4)
        assertTrue(backoff.tryBeginRecovery())
        assertFalse(backoff.tryBeginRecovery())
        backoff.endRecovery()

        assertEquals(1_000L, backoff.nextDelayMs())
        assertEquals(2_000L, backoff.nextDelayMs())
        assertEquals(4_000L, backoff.nextDelayMs())
        assertEquals(4_000L, backoff.nextDelayMs())
        assertNull(backoff.nextDelayMs())
    }

    @Test
    fun `independent profile telemetry computes duplication overhead accurately`() {
        val t1 = ProfileTelemetry(
            profileId = VpnConstants.PROFILE_ID_1,
            originalTunnelPackets = 100L,
            transmittedPacketCopies = 400L,
            requestedDuplicationLevel = 4,
            effectiveDuplicationLevel = 4,
        )
        assertFalse(t1.isOverheadEstimated)
        assertEquals(300.0, t1.duplicationOverheadPercent, 0.01)

        val est = ProfileTelemetry(
            profileId = VpnConstants.PROFILE_ID_2,
            originalTunnelPackets = 0L,
            effectiveDuplicationLevel = 8,
        )
        assertTrue(est.isOverheadEstimated)
        assertEquals(700.0, est.duplicationOverheadPercent, 0.01)
    }
}
