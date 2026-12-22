package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.VictorSalakiApp
import com.example.core.CheckStatus
import com.example.core.CompatibilityCheckItem
import com.example.core.DnsCodecLab
import com.example.core.DnsCodecMode
import com.example.core.DnsCodecResult
import com.example.core.DnsRecordType
import com.example.core.DuplicationNegotiator
import com.example.core.LogSeverity
import com.example.core.MasterDnsTomlGenerator
import com.example.core.ProfileTelemetry
import com.example.core.ProfileValidator
import com.example.core.ResolverEntry
import com.example.core.SecretRedactor
import com.example.core.StructuredLogEvent
import com.example.core.TelemetrySource
import com.example.core.TunnelPhase
import com.example.core.VpnConstants
import com.example.core.VpnErrorCode
import com.example.core.VpnProfile
import com.example.vpn.NativeArtifactStatus
import com.example.vpn.ResolverHealthTester
import com.example.vpn.Socks5Client
import com.example.vpn.Socks5Result
import com.example.vpn.VictorSalakiVpnService
import com.example.vpn.VpnStateHub
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DnsLabState(
    val inputPayload: String = "victor-salaki:hello-tunnel",
    val mode: DnsCodecMode = DnsCodecMode.BASE32,
    val recordType: DnsRecordType = DnsRecordType.TXT,
    val encodedResult: DnsCodecResult? = null,
    val roundTripDecoded: String = "",
    val roundTripMatches: Boolean? = null,
    val wireHexDump: String = "",
    val wireByteCount: Int = 0,
    val errorMessage: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as VictorSalakiApp).profileRepository

    val profiles: StateFlow<List<VpnProfile>> = repository.profilesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, VpnProfile.defaultThreeProfiles())

    val activeProfileId: StateFlow<String> = repository.activeProfileIdFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, VpnConstants.PROFILE_ID_1)

    val activeProfile: StateFlow<VpnProfile> = combine(profiles, activeProfileId) { list, id ->
        list.firstOrNull { it.id == id } ?: list.first()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, VpnProfile.defaultThreeProfiles().first())

    val telemetryMap: StateFlow<Map<String, ProfileTelemetry>> = repository.telemetryMapFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val phase: StateFlow<TunnelPhase> = VpnStateHub.phase
    val statusDetail: StateFlow<String> = VpnStateHub.statusDetail
    val lastErrorCode: StateFlow<VpnErrorCode?> = VpnStateHub.lastErrorCode
    val lastErrorMessage: StateFlow<String?> = VpnStateHub.lastErrorMessage
    val effectiveDuplication: StateFlow<Int> = VpnStateHub.effectiveDuplication
    val networkSummary: StateFlow<String> = VpnStateHub.activeNetworkSummary
    val uptimeSeconds: StateFlow<Long> = VpnStateHub.uptimeSeconds
    val nativeStatus: StateFlow<NativeArtifactStatus> = VpnStateHub.nativeStatus
    val logs: StateFlow<List<StructuredLogEvent>> = VpnStateHub.logs
    val compatibilityChecks: StateFlow<List<CompatibilityCheckItem>> = VpnStateHub.compatibilityChecks

    private val _testingResolverIds = MutableStateFlow<Set<String>>(emptySet())
    val testingResolverIds: StateFlow<Set<String>> = _testingResolverIds.asStateFlow()

    private val _isProbingCompatibility = MutableStateFlow(false)
    val isProbingCompatibility: StateFlow<Boolean> = _isProbingCompatibility.asStateFlow()

    private val _dnsLabState = MutableStateFlow(DnsLabState())
    val dnsLabState: StateFlow<DnsLabState> = _dnsLabState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        runDnsLabEncode()
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun selectProfile(profileId: String) {
        viewModelScope.launch {
            repository.selectActiveProfile(profileId)
            val chosen = profiles.value.firstOrNull { it.id == profileId }
            if (chosen != null) {
                val neg = DuplicationNegotiator.negotiate(
                    chosen.packetDuplicationCount,
                    chosen.setupPacketDuplicationCount,
                    chosen.serverCapability,
                )
                VpnStateHub.setEffectiveDuplication(neg.effectiveDuplication)
                VpnStateHub.appendLog(
                    LogSeverity.INFO,
                    "Profiles",
                    "Switched active profile to ${chosen.name} (dup req=${neg.requestedDuplication}, eff=${neg.effectiveDuplication}).",
                    profileId = chosen.id,
                )
            }
        }
    }

    fun updateProfile(profile: VpnProfile) {
        viewModelScope.launch {
            repository.updateProfile(profile)
            val neg = DuplicationNegotiator.negotiate(
                profile.packetDuplicationCount,
                profile.setupPacketDuplicationCount,
                profile.serverCapability,
            )
            if (profile.id == activeProfileId.value) {
                VpnStateHub.setEffectiveDuplication(neg.effectiveDuplication)
            }
        }
    }

    fun resetProfile(profileId: String) {
        viewModelScope.launch {
            repository.resetProfileDefaults(profileId)
            _snackbarMessage.value = "Profile reset to defaults (duplication = 4)."
            VpnStateHub.appendLog(LogSeverity.INFO, "Profiles", "Reset $profileId to defaults.", profileId = profileId)
        }
    }

    fun startVpnService() {
        val profile = activeProfile.value
        val validation = ProfileValidator.validate(profile)
        if (!validation.isValid) {
            val message = validation.errors.first().message
            VpnStateHub.setError(VpnErrorCode.DNS_FAILURE, message, profile.id)
            _snackbarMessage.value = "Cannot connect: $message"
            return
        }
        val intent = Intent(getApplication(), VictorSalakiVpnService::class.java).apply {
            action = VictorSalakiVpnService.ACTION_CONNECT
            putExtra(VictorSalakiVpnService.EXTRA_PROFILE_ID, profile.id)
        }
        ContextCompat.startForegroundService(getApplication(), intent)
    }

    fun stopVpnService() {
        val intent = Intent(getApplication(), VictorSalakiVpnService::class.java).apply {
            action = VictorSalakiVpnService.ACTION_DISCONNECT
        }
        getApplication<Application>().startService(intent)
    }

    fun notifyVpnPermissionDenied() {
        VpnStateHub.setError(
            VpnErrorCode.VPN_PERMISSION_FAILURE,
            "Android VPN permission was denied by the user.",
            activeProfileId.value,
        )
        _snackbarMessage.value = "VPN permission is required to create the TUN interface."
    }

    fun saveIndependentTomlConfig(profile: VpnProfile) {
        viewModelScope.launch {
            runCatching {
                val (configFile, _) = repository.writeIndependentConfigFiles(profile)
                _snackbarMessage.value = "Saved ${configFile.name}"
                VpnStateHub.appendLog(
                    LogSeverity.INFO,
                    "Config",
                    "Generated independent config file ${configFile.name}.",
                    profileId = profile.id,
                )
            }.onFailure { ex ->
                _snackbarMessage.value = ex.message ?: "Validation failed."
                VpnStateHub.appendLog(
                    LogSeverity.ERROR,
                    "Config",
                    ex.message ?: "TOML generation failed.",
                    errorCode = VpnErrorCode.DNS_FAILURE,
                    profileId = profile.id,
                )
            }
        }
    }

    fun addResolver(profile: VpnProfile, address: String, portText: String, label: String) {
        val cleanIp = address.trim()
        val port = portText.toIntOrNull() ?: 53
        if (cleanIp.isBlank() || port !in 1..65535) {
            _snackbarMessage.value = "Enter a valid resolver IPv4 address and port (1–65535)."
            return
        }
        val entry = ResolverEntry(
            id = "res_${UUID.randomUUID().toString().take(8)}",
            address = cleanIp,
            port = port,
            label = label.trim().ifBlank { "Custom DNS" },
            enabled = true,
        )
        updateProfile(profile.copy(resolvers = profile.resolvers + entry))
        _snackbarMessage.value = "Added resolver ${entry.hostPort}"
    }

    fun removeResolver(profile: VpnProfile, resolverId: String) {
        updateProfile(profile.copy(resolvers = profile.resolvers.filterNot { it.id == resolverId }))
    }

    fun toggleResolverEnabled(profile: VpnProfile, resolverId: String) {
        val updated = profile.resolvers.map {
            if (it.id == resolverId) it.copy(enabled = !it.enabled) else it
        }
        updateProfile(profile.copy(resolvers = updated))
    }

    fun testAllResolvers(profile: VpnProfile) {
        val targets = profile.resolvers.filter { it.enabled }
        if (targets.isEmpty()) {
            _snackbarMessage.value = "Enable at least one resolver to test."
            return
        }
        viewModelScope.launch {
            _testingResolverIds.update { it + targets.map { r -> r.id } }
            val updatedList = profile.resolvers.toMutableList()
            var sumLatency = 0.0
            var latencyCount = 0
            var plainSuccessCount = 0
            var tunnelSuccessCount = 0

            for (entry in targets) {
                val report = ResolverHealthTester.probeResolver(entry, profile)
                val idx = updatedList.indexOfFirst { it.id == entry.id }
                if (idx >= 0) updatedList[idx] = report.updatedResolver
                if (report.updatedResolver.plainDnsSuccess == true) plainSuccessCount++
                if (report.updatedResolver.tunnelSessionSuccess == true) tunnelSuccessCount++
                report.updatedResolver.responseTimeMs?.let {
                    sumLatency += it
                    latencyCount++
                }
                VpnStateHub.appendLog(
                    severity = if (report.updatedResolver.plainDnsSuccess == true) LogSeverity.INFO else LogSeverity.WARN,
                    component = "ResolverTest",
                    message = "${entry.hostPort}: ${report.note}",
                    errorCode = if (report.updatedResolver.plainDnsSuccess == true) null else VpnErrorCode.RESOLVER_UNAVAILABLE,
                    profileId = profile.id,
                )
                _testingResolverIds.update { it - entry.id }
            }

            repository.updateProfile(profile.copy(resolvers = updatedList))
            val currentTel = telemetryMap.value[profile.id] ?: ProfileTelemetry(profileId = profile.id)
            val neg = DuplicationNegotiator.negotiate(
                profile.packetDuplicationCount,
                profile.setupPacketDuplicationCount,
                profile.serverCapability,
            )
            repository.updateTelemetry(
                currentTel.copy(
                    avgResolverLatencyMs = if (latencyCount > 0) sumLatency / latencyCount else null,
                    resolverSuccessRatePercent = (plainSuccessCount.toDouble() / targets.size.toDouble()) * 100.0,
                    resolverAvailableCount = tunnelSuccessCount,
                    resolverTotalCount = targets.size,
                    requestedDuplicationLevel = neg.requestedDuplication,
                    effectiveDuplicationLevel = neg.effectiveDuplication,
                    requestedSetupDuplicationLevel = neg.requestedSetupDuplication,
                    effectiveSetupDuplicationLevel = neg.effectiveSetupDuplication,
                    dataSource = if (latencyCount > 0) TelemetrySource.MEASURED else TelemetrySource.UNAVAILABLE,
                )
            )
            _snackbarMessage.value = "Tested ${targets.size} resolvers: $plainSuccessCount plain DNS, $tunnelSuccessCount tunnel-verified."
        }
    }

    fun probeLocalSocksCompatibility() {
        val profile = activeProfile.value
        viewModelScope.launch {
            _isProbingCompatibility.value = true
            val reachable = Socks5Client.isTcpListenerReachable(profile.socksListenIp, profile.socksListenPort, 1_200)
            if (!reachable) {
                VpnStateHub.updateCheck("SOCKS5 Auth", CheckStatus.FAIL, "No listener on ${profile.socksEndpoint}")
                VpnStateHub.updateCheck("SOCKS5 CONNECT", CheckStatus.PENDING, "Requires active MasterDnsVPN listener")
                VpnStateHub.updateCheck("SOCKS5 UDP ASSOCIATE", CheckStatus.PENDING, "Requires active MasterDnsVPN listener")
                VpnStateHub.appendLog(
                    LogSeverity.WARN,
                    "CompatProbe",
                    "Local SOCKS5 listener ${profile.socksEndpoint} is not running.",
                    errorCode = VpnErrorCode.SOCKS5_FAILURE,
                    profileId = profile.id,
                )
                _snackbarMessage.value = "SOCKS5 listener ${profile.socksEndpoint} is not active."
                _isProbingCompatibility.value = false
                return@launch
            }
            val authRes = Socks5Client.verifyHandshake(
                profile.socksListenIp,
                profile.socksListenPort,
                if (profile.socksAuthEnabled) profile.socksUsername else null,
                if (profile.socksAuthEnabled) profile.socksPassword else null,
            )
            VpnStateHub.updateCheck(
                "SOCKS5 Auth",
                if (authRes is Socks5Result.HandshakeOk) CheckStatus.PASS else CheckStatus.FAIL,
                if (authRes is Socks5Result.HandshakeOk) "Handshake OK (${authRes.latencyMs} ms)" else (authRes as Socks5Result.Failure).message,
            )
            val udpRes = Socks5Client.probeUdpAssociate(
                profile.socksListenIp,
                profile.socksListenPort,
                if (profile.socksAuthEnabled) profile.socksUsername else null,
                if (profile.socksAuthEnabled) profile.socksPassword else null,
            )
            VpnStateHub.updateCheck(
                "SOCKS5 UDP ASSOCIATE",
                if (udpRes is Socks5Result.HandshakeOk) CheckStatus.PASS else CheckStatus.UNSUPPORTED,
                if (udpRes is Socks5Result.HandshakeOk) "Relay ${udpRes.boundAddress}:${udpRes.boundPort}" else (udpRes as Socks5Result.Failure).message,
            )
            _snackbarMessage.value = "SOCKS5 compatibility probe completed."
            _isProbingCompatibility.value = false
        }
    }

    fun updateDnsLabInput(payload: String) {
        _dnsLabState.update { it.copy(inputPayload = payload) }
        runDnsLabEncode()
    }

    fun updateDnsLabMode(mode: DnsCodecMode) {
        _dnsLabState.update { it.copy(mode = mode) }
        runDnsLabEncode()
    }

    fun updateDnsLabRecordType(type: DnsRecordType) {
        _dnsLabState.update { it.copy(recordType = type) }
        runDnsLabEncode()
    }

    fun runDnsLabEncode() {
        val state = _dnsLabState.value
        val domain = activeProfile.value.tunnelDomain.ifBlank { "v.example.com" }
        runCatching {
            val payloadBytes = state.inputPayload.toByteArray(Charsets.UTF_8)
            val result = DnsCodecLab.encodeToFqdn(payloadBytes, domain, state.mode)
            val decodedBytes = DnsCodecLab.decodeFromFqdn(result.fqdn, domain, state.mode)
            val decodedStr = String(decodedBytes, Charsets.UTF_8)
            val wire = if (result.isValidDnsLength) {
                DnsCodecLab.buildDnsQuery(result.fqdn, state.recordType)
            } else {
                ByteArray(0)
            }
            val hexDump = if (wire.isNotEmpty()) {
                wire.take(48).joinToString(" ") { "%02X".format(it) } +
                    if (wire.size > 48) " … (+${wire.size - 48}B)" else ""
            } else {
                ""
            }
            _dnsLabState.update {
                it.copy(
                    encodedResult = result,
                    roundTripDecoded = decodedStr,
                    roundTripMatches = decodedStr == state.inputPayload,
                    wireHexDump = hexDump,
                    wireByteCount = wire.size,
                    errorMessage = null,
                )
            }
        }.onFailure { ex ->
            _dnsLabState.update {
                it.copy(
                    roundTripMatches = false,
                    errorMessage = ex.message ?: "Codec error",
                )
            }
        }
    }

    fun clearLogs() {
        VpnStateHub.clearLogs()
        _snackbarMessage.value = "Structured telemetry logs cleared."
    }

    fun buildRedactedDiagnosticReport(): String {
        val p = activeProfile.value
        val neg = DuplicationNegotiator.negotiate(
            p.packetDuplicationCount,
            p.setupPacketDuplicationCount,
            p.serverCapability,
        )
        val raw = buildString {
            appendLine("=== VICTOR-SALAKI Diagnostic Report (Redacted) ===")
            appendLine("Architecture: Android VpnService + tun2socks (${VpnConstants.TUN2SOCKS_PINNED_TAG}) + MasterDnsVPN")
            appendLine("Active Profile: ${p.name} (${p.id})")
            appendLine("Phase: ${phase.value.name}")
            appendLine("SOCKS5 Endpoint: ${p.socksEndpoint}")
            appendLine("Duplication (normal): req=${neg.requestedDuplication}, eff=${neg.effectiveDuplication}, serverMax=${neg.serverMaxDuplication ?: "unadvertised"}")
            appendLine("Duplication (setup):  req=${neg.requestedSetupDuplication}, eff=${neg.effectiveSetupDuplication}")
            appendLine("Native Staged: tun2socks=${nativeStatus.value.tun2SocksAvailable}, masterdns=${nativeStatus.value.masterDnsAvailable}")
            appendLine()
            appendLine("--- Redacted TOML Preview ---")
            appendLine(MasterDnsTomlGenerator.generate(p, redactSecrets = true).clientConfigToml)
            appendLine("--- Recent Structured Logs (${logs.value.take(25).size}) ---")
            logs.value.take(25).forEach { appendLine(it.toJsonLine()) }
        }
        return SecretRedactor.redact(raw)
    }
}
