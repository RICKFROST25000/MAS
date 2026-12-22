package com.example.vpn

import com.example.core.CheckStatus
import com.example.core.CompatibilityCheckItem
import com.example.core.LogSeverity
import com.example.core.SecretRedactor
import com.example.core.StructuredLogEvent
import com.example.core.TunnelPhase
import com.example.core.VpnConstants
import com.example.core.VpnErrorCode
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class NativeArtifactStatus(
    val tun2SocksAvailable: Boolean = false,
    val tun2SocksDetail: String = "tun2socks ${VpnConstants.TUN2SOCKS_PINNED_TAG} AAR not bundled in this APK.",
    val masterDnsAvailable: Boolean = false,
    val masterDnsDetail: String = "MasterDnsVPN native client not bundled in this APK.",
) {
    val fullyReadyForRealTraffic: Boolean
        get() = tun2SocksAvailable && masterDnsAvailable
}

/**
 * Shared reactive hub between VictorSalakiVpnService and UI ViewModel.
 * All log messages and metadata are automatically redacted via SecretRedactor.
 */
object VpnStateHub {
    private const val MAX_LOGS = 250
    private val logSeq = AtomicLong(1L)

    private val _phase = MutableStateFlow(TunnelPhase.DISCONNECTED)
    val phase: StateFlow<TunnelPhase> = _phase.asStateFlow()

    private val _activeProfileId = MutableStateFlow(VpnConstants.PROFILE_ID_1)
    val activeProfileId: StateFlow<String> = _activeProfileId.asStateFlow()

    private val _lastErrorCode = MutableStateFlow<VpnErrorCode?>(null)
    val lastErrorCode: StateFlow<VpnErrorCode?> = _lastErrorCode.asStateFlow()

    private val _lastErrorMessage = MutableStateFlow<String?>(null)
    val lastErrorMessage: StateFlow<String?> = _lastErrorMessage.asStateFlow()

    private val _statusDetail = MutableStateFlow("Ready — VpnService + tun2socks (${VpnConstants.TUN2SOCKS_PINNED_TAG}) + MasterDnsVPN")
    val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

    private val _effectiveDuplication = MutableStateFlow(VpnConstants.DEFAULT_DUPLICATION)
    val effectiveDuplication: StateFlow<Int> = _effectiveDuplication.asStateFlow()

    private val _activeNetworkSummary = MutableStateFlow("Monitoring network")
    val activeNetworkSummary: StateFlow<String> = _activeNetworkSummary.asStateFlow()

    private val _uptimeSeconds = MutableStateFlow(0L)
    val uptimeSeconds: StateFlow<Long> = _uptimeSeconds.asStateFlow()

    private val _reconnectionCount = MutableStateFlow(0)
    val reconnectionCount: StateFlow<Int> = _reconnectionCount.asStateFlow()

    private val _nativeStatus = MutableStateFlow(NativeArtifactStatus())
    val nativeStatus: StateFlow<NativeArtifactStatus> = _nativeStatus.asStateFlow()

    private val _logs = MutableStateFlow<List<StructuredLogEvent>>(emptyList())
    val logs: StateFlow<List<StructuredLogEvent>> = _logs.asStateFlow()

    private val _compatibilityChecks = MutableStateFlow(defaultChecks())
    val compatibilityChecks: StateFlow<List<CompatibilityCheckItem>> = _compatibilityChecks.asStateFlow()

    fun setPhase(phase: TunnelPhase, detail: String, profileId: String? = null) {
        _phase.value = phase
        _statusDetail.value = SecretRedactor.redact(detail)
        if (profileId != null) _activeProfileId.value = profileId
        if (phase != TunnelPhase.ERROR) {
            if (phase == TunnelPhase.CONNECTED) {
                _lastErrorCode.value = null
                _lastErrorMessage.value = null
            }
        }
    }

    fun setError(code: VpnErrorCode, message: String, profileId: String? = null) {
        val redacted = SecretRedactor.redact(message)
        _lastErrorCode.value = code
        _lastErrorMessage.value = redacted
        _phase.value = TunnelPhase.ERROR
        _statusDetail.value = "${code.label}: $redacted"
        if (profileId != null) _activeProfileId.value = profileId
        appendLog(
            severity = LogSeverity.ERROR,
            component = "VpnService",
            message = redacted,
            errorCode = code,
            profileId = profileId ?: _activeProfileId.value,
        )
    }

    fun setEffectiveDuplication(value: Int) {
        _effectiveDuplication.value = value.coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION)
    }

    fun setNetworkSummary(summary: String) {
        _activeNetworkSummary.value = summary
    }

    fun setUptimeSeconds(seconds: Long) {
        _uptimeSeconds.value = seconds.coerceAtLeast(0L)
    }

    fun incrementReconnects() {
        _reconnectionCount.update { it + 1 }
    }

    fun setNativeStatus(status: NativeArtifactStatus) {
        _nativeStatus.value = status
    }

    fun updateCheck(capability: String, status: CheckStatus, detail: String) {
        _compatibilityChecks.update { current ->
            val exists = current.any { it.capability == capability }
            if (exists) {
                current.map {
                    if (it.capability == capability) it.copy(status = status, detail = detail) else it
                }
            } else {
                current + CompatibilityCheckItem(capability, status, detail)
            }
        }
    }

    fun appendLog(
        severity: LogSeverity,
        component: String,
        message: String,
        errorCode: VpnErrorCode? = null,
        profileId: String? = null,
        metadata: Map<String, String> = emptyMap(),
    ) {
        val event = StructuredLogEvent(
            id = logSeq.getAndIncrement(),
            timestampEpochMs = System.currentTimeMillis(),
            severity = severity,
            component = component,
            message = SecretRedactor.redact(message),
            errorCode = errorCode,
            profileId = profileId,
            metadata = SecretRedactor.redactMap(metadata),
        )
        _logs.update { current ->
            (listOf(event) + current).take(MAX_LOGS)
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun defaultChecks(): List<CompatibilityCheckItem> = listOf(
        CompatibilityCheckItem("SOCKS5 Auth", CheckStatus.PENDING, "Verified on connect via RFC 1928/1929 handshake"),
        CompatibilityCheckItem("SOCKS5 CONNECT", CheckStatus.PENDING, "Probed against target after local listener starts"),
        CompatibilityCheckItem("SOCKS5 UDP ASSOCIATE", CheckStatus.PENDING, "Required for UDP, DNS, and QUIC relay"),
        CompatibilityCheckItem("TCP Forwarding", CheckStatus.PENDING, "Requires physical device + live VPS"),
        CompatibilityCheckItem("UDP Forwarding", CheckStatus.PENDING, "Requires physical device + live VPS"),
        CompatibilityCheckItem("DNS Leak Prevention", CheckStatus.PENDING, "All DNS forced into TUN interface (0.0.0.0/0)"),
        CompatibilityCheckItem("IPv4 Routing", CheckStatus.PENDING, "TUN 198.18.0.1/32 -> default route"),
        CompatibilityCheckItem("IPv6 Routing", CheckStatus.PENDING, "Optional per profile (fd00:198:18::1/128)"),
        CompatibilityCheckItem("QUIC (UDP/443)", CheckStatus.PENDING, "Depends on MasterDnsVPN UDP ASSOCIATE support"),
    )
}
