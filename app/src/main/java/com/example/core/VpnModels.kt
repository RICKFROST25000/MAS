package com.example.core

/**
 * Exact 3-profile invariant for VICTOR-SALAKI.
 * Architecture strictly uses: Android VpnService + tun2socks + MasterDnsVPN.
 */
object VpnConstants {
    const val PROFILE_COUNT = 3
    const val DEFAULT_SOCKS_HOST = "127.0.0.1"
    const val DEFAULT_SOCKS_PORT = 18000
    const val DEFAULT_TUN_IPV4 = "198.18.0.1"
    const val DEFAULT_TUN_IPV4_PREFIX = 32
    const val DEFAULT_TUN_IPV6 = "fd00:198:18::1"
    const val DEFAULT_TUN_IPV6_PREFIX = 128
    const val DEFAULT_MTU = 1400
    const val MIN_MTU = 1200
    const val MAX_MTU = 1500
    const val MIN_DUPLICATION = 1
    const val MAX_DUPLICATION = 12
    const val DEFAULT_DUPLICATION = 4
    const val DEFAULT_SETUP_DUPLICATION = 6
    const val DEFAULT_CONTROL_BLOCK_DUPLICATION = 1

    // Pinned upstream references (no unpinned latest dependencies)
    const val TUN2SOCKS_REPO = "https://github.com/xjasonlyu/tun2socks"
    const val TUN2SOCKS_PINNED_TAG = "v2.6.0"
    const val TUN2SOCKS_GO_MODULE = "github.com/xjasonlyu/tun2socks/v2@v2.6.0"
    const val MASTERDNSVPN_UPSTREAM_REF = "masterking32/MasterDnsVPN"
    const val MASTERDNSVPN_FORK_REF = "RICKFROST25000/MasterDnsVPN"

    const val PROFILE_ID_1 = "profile_1"
    const val PROFILE_ID_2 = "profile_2"
    const val PROFILE_ID_3 = "profile_3"
}

enum class VpnErrorCode(val label: String, val summary: String) {
    DNS_FAILURE("DNS_FAILURE", "DNS query failed or timed out."),
    ENCRYPTION_MISMATCH("ENCRYPTION_MISMATCH", "Tunnel cipher or key mismatch with VPS."),
    SESSION_TIMEOUT("SESSION_TIMEOUT", "MasterDnsVPN session handshake timed out."),
    NETWORK_CHANGED("NETWORK_CHANGED", "Underlying Wi-Fi or mobile network changed."),
    RESOLVER_UNAVAILABLE("RESOLVER_UNAVAILABLE", "No healthy DNS resolver reachable."),
    SOCKS5_FAILURE("SOCKS5_FAILURE", "Local SOCKS5 listener or handshake failed."),
    TUNNEL_PROCESS_FAILURE("TUNNEL_PROCESS_FAILURE", "MasterDnsVPN engine failed to start or exited."),
    TUN2SOCKS_FAILURE("TUN2SOCKS_FAILURE", "tun2socks bridge failed to bind TUN fd or proxy."),
    VPN_PERMISSION_FAILURE("VPN_PERMISSION_FAILURE", "Android VPN permission was denied or revoked."),
    UDP_FORWARDING_FAILURE("UDP_FORWARDING_FAILURE", "SOCKS5 UDP ASSOCIATE or UDP relay failed."),
}

enum class EncryptionMethod(val code: Int, val label: String, val requiresKey: Boolean) {
    NONE(0, "None (Plaintext)", false),
    XOR(1, "XOR (Lightweight)", true),
    CHACHA20(2, "ChaCha20", true),
    AES_128_GCM(3, "AES-128-GCM", true),
    AES_192_GCM(4, "AES-192-GCM", true),
    AES_256_GCM(5, "AES-256-GCM", true);

    companion object {
        fun fromCode(code: Int): EncryptionMethod =
            entries.firstOrNull { it.code == code } ?: XOR
    }
}

enum class ResolverBalancingStrategy(val code: Int, val label: String, val description: String) {
    ROUND_ROBIN(0, "Round Robin", "Cycles sequentially across resolvers."),
    RANDOM(1, "Random", "Distributes queries randomly."),
    ROUND_ROBIN_ALT(2, "Round Robin (Strict)", "Sequential distribution without bias."),
    LEAST_LOSS(3, "Least Loss", "Prefers resolvers with lowest packet loss."),
    LOWEST_LATENCY(4, "Lowest Latency", "Prefers resolvers with lowest RTT."),
    HYBRID_SCORE(5, "Hybrid Score", "Combines loss-first weighting and RTT."),
    LOSS_THEN_LATENCY(6, "Loss Then Latency", "Shortlists by loss, ranks by latency."),
    LEAST_LOSS_TOP_RANDOM(7, "Top 10% Loss Random", "Randomly selects in top 10% loss tier."),
    LEAST_LOSS_TOP_RR(8, "Top 10% Loss RR", "Round-robins inside top 10% loss tier."),
    COMMON_SCORE(9, "Common Score (Default)", "Composite RTT, loss, and burst score.");

    companion object {
        fun fromCode(code: Int): ResolverBalancingStrategy =
            entries.firstOrNull { it.code == code } ?: COMMON_SCORE
    }
}

enum class TunnelPhase(val label: String, val isTransitioning: Boolean = false) {
    DISCONNECTED("Disconnected"),
    STARTING_MASTERDNS("Starting MasterDnsVPN", true),
    VERIFYING_SOCKS5("Verifying SOCKS5", true),
    ESTABLISHING_TUN("Establishing TUN", true),
    STARTING_TUN2SOCKS("Starting tun2socks", true),
    VERIFYING_TRAFFIC("Verifying Traffic", true),
    CONNECTED("Connected"),
    RECOVERING_NETWORK("Recovering Network", true),
    STOPPING("Stopping", true),
    ERROR("Attention Needed");

    val isActive: Boolean
        get() = this != DISCONNECTED && this != ERROR
}

enum class TelemetrySource(val badge: String) {
    MEASURED("MEASURED"),
    ESTIMATED("ESTIMATED"),
    UNAVAILABLE("NOT COLLECTED"),
}

enum class LogSeverity {
    INFO,
    WARN,
    ERROR,
}

data class ResolverEntry(
    val id: String,
    val address: String,
    val port: Int = 53,
    val label: String = "",
    val enabled: Boolean = true,
    val plainDnsSuccess: Boolean? = null,
    val tunnelSessionSuccess: Boolean? = null,
    val responseTimeMs: Double? = null,
    val packetLossPercent: Double? = null,
    val retransmissionRate: Double? = null,
    val uploadThroughputKbps: Double? = null,
    val downloadThroughputKbps: Double? = null,
    val uploadMtu: Int? = null,
    val downloadMtu: Int? = null,
    val lastTestedEpochMs: Long? = null,
) {
    val hostPort: String
        get() = if (port == 53) address else "$address:$port"

    val isTunnelHealthy: Boolean
        get() = tunnelSessionSuccess == true
}

data class ServerCapability(
    val advertisedMaxDuplication: Int? = null,
    val advertisedMaxSetupDuplication: Int? = null,
    val supportsUdpAssociate: Boolean? = null,
    val negotiatedAtEpochMs: Long? = null,
    val note: String = "Server has not advertised a duplication limit yet.",
)

data class VpnProfile(
    val id: String,
    val name: String,
    val subtitle: String,
    val tunnelDomain: String = "v.example.com",
    val encryptionMethod: EncryptionMethod = EncryptionMethod.AES_256_GCM,
    val encryptionKey: String = "",
    val baseEncodeData: Boolean = false,
    val socksListenIp: String = VpnConstants.DEFAULT_SOCKS_HOST,
    val socksListenPort: Int = VpnConstants.DEFAULT_SOCKS_PORT,
    val socksAuthEnabled: Boolean = false,
    val socksUsername: String = "master_dns_vpn",
    val socksPassword: String = "",
    val packetDuplicationCount: Int = VpnConstants.DEFAULT_DUPLICATION,
    val setupPacketDuplicationCount: Int = VpnConstants.DEFAULT_SETUP_DUPLICATION,
    val adaptiveDuplicationEnabled: Boolean = false,
    val adaptiveMinDuplication: Int = 2,
    val resolverBalancingStrategy: ResolverBalancingStrategy = ResolverBalancingStrategy.COMMON_SCORE,
    val resolvers: List<ResolverEntry> = defaultResolvers(),
    val mtu: Int = VpnConstants.DEFAULT_MTU,
    val enableIpv6Routing: Boolean = false,
    val preventDnsLeak: Boolean = true,
    val tunDnsServer: String = "198.18.0.2",
    val lastValidatedEpochMs: Long? = null,
    val serverCapability: ServerCapability = ServerCapability(),
    val preferredNotes: String = "",
) {
    val socksEndpoint: String
        get() = "$socksListenIp:$socksListenPort"

    val effectiveConfigFileName: String
        get() = "${id}_client_config.toml"

    val effectiveResolversFileName: String
        get() = "${id}_client_resolvers.txt"

    companion object {
        fun defaultResolvers(): List<ResolverEntry> = listOf(
            ResolverEntry(id = "res_cf", address = "1.1.1.1", port = 53, label = "Cloudflare"),
            ResolverEntry(id = "res_google", address = "8.8.8.8", port = 53, label = "Google DNS"),
            ResolverEntry(id = "res_quad9", address = "9.9.9.9", port = 53, label = "Quad9"),
        )

        fun defaultThreeProfiles(): List<VpnProfile> = listOf(
            VpnProfile(
                id = VpnConstants.PROFILE_ID_1,
                name = "Profile 1 — Standard",
                subtitle = "Balanced daily DNS tunnel",
                packetDuplicationCount = VpnConstants.DEFAULT_DUPLICATION,
                setupPacketDuplicationCount = 6,
                adaptiveDuplicationEnabled = false,
                adaptiveMinDuplication = 2,
                resolverBalancingStrategy = ResolverBalancingStrategy.COMMON_SCORE,
                socksListenPort = 18000,
                preferredNotes = "Default general-purpose profile.",
            ),
            VpnProfile(
                id = VpnConstants.PROFILE_ID_2,
                name = "Profile 2 — Low Latency",
                subtitle = "Speed-focused resolver routing",
                packetDuplicationCount = VpnConstants.DEFAULT_DUPLICATION,
                setupPacketDuplicationCount = 6,
                adaptiveDuplicationEnabled = false,
                adaptiveMinDuplication = 1,
                resolverBalancingStrategy = ResolverBalancingStrategy.LOWEST_LATENCY,
                socksListenPort = 18000,
                preferredNotes = "Favors lowest RTT resolvers when links are stable.",
            ),
            VpnProfile(
                id = VpnConstants.PROFILE_ID_3,
                name = "Profile 3 — Resilient",
                subtitle = "Loss-resistant link recovery",
                packetDuplicationCount = VpnConstants.DEFAULT_DUPLICATION,
                setupPacketDuplicationCount = 8,
                adaptiveDuplicationEnabled = false,
                adaptiveMinDuplication = 3,
                resolverBalancingStrategy = ResolverBalancingStrategy.LEAST_LOSS,
                socksListenPort = 18000,
                preferredNotes = "Ready for high duplication (up to 12) on lossy links.",
            ),
        )
    }
}

data class ProfileTelemetry(
    val profileId: String,
    val status: TunnelPhase = TunnelPhase.DISCONNECTED,
    val uptimeSeconds: Long = 0L,
    val avgResolverLatencyMs: Double? = null,
    val resolverSuccessRatePercent: Double? = null,
    val resolverAvailableCount: Int = 0,
    val resolverTotalCount: Int = 0,
    val packetLossPercent: Double? = null,
    val retransmissionPercent: Double? = null,
    val uploadSpeedBytesPerSec: Long = 0L,
    val downloadSpeedBytesPerSec: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val originalTunnelPackets: Long = 0L,
    val transmittedPacketCopies: Long = 0L,
    val requestedDuplicationLevel: Int = VpnConstants.DEFAULT_DUPLICATION,
    val effectiveDuplicationLevel: Int = VpnConstants.DEFAULT_DUPLICATION,
    val requestedSetupDuplicationLevel: Int = VpnConstants.DEFAULT_SETUP_DUPLICATION,
    val effectiveSetupDuplicationLevel: Int = VpnConstants.DEFAULT_SETUP_DUPLICATION,
    val reconnectionCount: Int = 0,
    val lastSuccessfulConnectionEpochMs: Long? = null,
    val lastNetworkRecoveryEpochMs: Long? = null,
    val dataSource: TelemetrySource = TelemetrySource.UNAVAILABLE,
) {
    val duplicationOverheadPercent: Double
        get() = if (originalTunnelPackets <= 0L) {
            ((effectiveDuplicationLevel - 1).coerceAtLeast(0)) * 100.0
        } else {
            (((transmittedPacketCopies - originalTunnelPackets).coerceAtLeast(0L)).toDouble() /
                originalTunnelPackets.toDouble()) * 100.0
        }

    val isOverheadEstimated: Boolean
        get() = originalTunnelPackets <= 0L
}

data class StructuredLogEvent(
    val id: Long,
    val timestampEpochMs: Long,
    val severity: LogSeverity,
    val component: String,
    val message: String,
    val errorCode: VpnErrorCode? = null,
    val profileId: String? = null,
    val metadata: Map<String, String> = emptyMap(),
) {
    fun toJsonLine(): String {
        val sb = StringBuilder("{")
        sb.append("\"ts\":").append(timestampEpochMs)
        sb.append(",\"level\":\"").append(severity.name).append('"')
        sb.append(",\"component\":\"").append(escapeJson(component)).append('"')
        if (errorCode != null) {
            sb.append(",\"error_code\":\"").append(errorCode.name).append('"')
        }
        if (profileId != null) {
            sb.append(",\"profile_id\":\"").append(escapeJson(profileId)).append('"')
        }
        sb.append(",\"msg\":\"").append(escapeJson(message)).append('"')
        if (metadata.isNotEmpty()) {
            sb.append(",\"meta\":{")
            metadata.entries.forEachIndexed { idx, (k, v) ->
                if (idx > 0) sb.append(',')
                sb.append('"').append(escapeJson(k)).append("\":\"").append(escapeJson(v)).append('"')
            }
            sb.append('}')
        }
        sb.append('}')
        return sb.toString()
    }

    private fun escapeJson(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
}

data class CompatibilityCheckItem(
    val capability: String,
    val status: CheckStatus,
    val detail: String,
)

enum class CheckStatus(val label: String) {
    PASS("PASS"),
    FAIL("FAIL"),
    UNSUPPORTED("UNSUPPORTED"),
    PENDING("UNTESTED"),
}
