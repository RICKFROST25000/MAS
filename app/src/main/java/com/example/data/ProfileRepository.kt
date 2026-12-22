package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.EncryptionMethod
import com.example.core.MasterDnsTomlGenerator
import com.example.core.ProfileTelemetry
import com.example.core.ResolverBalancingStrategy
import com.example.core.ResolverEntry
import com.example.core.ServerCapability
import com.example.core.TelemetrySource
import com.example.core.TunnelPhase
import com.example.core.VpnConstants
import com.example.core.VpnProfile
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.victorDataStore by preferencesDataStore(name = "victor_salaki_profiles")

/**
 * Persists strictly three independent VPN profiles and their independent telemetry snapshots.
 * Never allows creating fewer or more than VpnConstants.PROFILE_COUNT (3) profiles.
 */
class ProfileRepository(private val context: Context) {

    private val profilesKey = stringPreferencesKey("profiles_json_v1")
    private val activeProfileIdKey = stringPreferencesKey("active_profile_id_v1")
    private val telemetryKey = stringPreferencesKey("telemetry_json_v1")

    val profilesFlow: Flow<List<VpnProfile>> = context.victorDataStore.data.map { prefs ->
        val raw = prefs[profilesKey]
        if (raw.isNullOrBlank()) {
            VpnProfile.defaultThreeProfiles()
        } else {
            runCatching { decodeProfiles(raw) }
                .getOrElse { VpnProfile.defaultThreeProfiles() }
                .let { enforceThreeProfiles(it) }
        }
    }

    val activeProfileIdFlow: Flow<String> = context.victorDataStore.data.map { prefs ->
        val id = prefs[activeProfileIdKey]
        if (id in validProfileIds) id!! else VpnConstants.PROFILE_ID_1
    }

    val telemetryMapFlow: Flow<Map<String, ProfileTelemetry>> = context.victorDataStore.data.map { prefs ->
        val raw = prefs[telemetryKey]
        if (raw.isNullOrBlank()) {
            defaultTelemetryMap()
        } else {
            runCatching { decodeTelemetryMap(raw) }.getOrElse { defaultTelemetryMap() }
        }
    }

    suspend fun getProfiles(): List<VpnProfile> = profilesFlow.first()

    suspend fun getActiveProfile(): VpnProfile {
        val activeId = activeProfileIdFlow.first()
        val profiles = getProfiles()
        return profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    suspend fun selectActiveProfile(profileId: String) {
        require(profileId in validProfileIds) { "Unknown profile ID: $profileId" }
        context.victorDataStore.edit { prefs ->
            prefs[activeProfileIdKey] = profileId
        }
    }

    suspend fun updateProfile(updated: VpnProfile) {
        require(updated.id in validProfileIds) { "Profile ID must be one of the 3 existing profiles." }
        val clamped = updated.copy(
            packetDuplicationCount = updated.packetDuplicationCount
                .coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
            setupPacketDuplicationCount = updated.setupPacketDuplicationCount
                .coerceIn(
                    updated.packetDuplicationCount.coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
                    VpnConstants.MAX_DUPLICATION,
                ),
            mtu = updated.mtu.coerceIn(VpnConstants.MIN_MTU, VpnConstants.MAX_MTU),
        )
        context.victorDataStore.edit { prefs ->
            val current = prefs[profilesKey]
                ?.let { runCatching { decodeProfiles(it) }.getOrNull() }
                ?.let { enforceThreeProfiles(it) }
                ?: VpnProfile.defaultThreeProfiles()
            val next = current.map { if (it.id == clamped.id) clamped else it }
            prefs[profilesKey] = encodeProfiles(next)
        }
    }

    suspend fun updateTelemetry(telemetry: ProfileTelemetry) {
        require(telemetry.profileId in validProfileIds) { "Unknown profile ID: ${telemetry.profileId}" }
        context.victorDataStore.edit { prefs ->
            val current = prefs[telemetryKey]
                ?.let { runCatching { decodeTelemetryMap(it) }.getOrNull() }
                ?.toMutableMap()
                ?: defaultTelemetryMap().toMutableMap()
            current[telemetry.profileId] = telemetry
            prefs[telemetryKey] = encodeTelemetryMap(current)
        }
    }

    suspend fun resetProfileDefaults(profileId: String) {
        val defaultMatch = VpnProfile.defaultThreeProfiles().firstOrNull { it.id == profileId } ?: return
        updateProfile(defaultMatch)
    }

    /**
     * Writes independent per-profile config TOML and resolver files under app internal storage.
     */
    fun writeIndependentConfigFiles(profile: VpnProfile): Pair<File, File> {
        val dir = File(context.filesDir, "profiles/${profile.id}").apply { mkdirs() }
        val resolversFile = File(dir, profile.effectiveResolversFileName)
        val configFile = File(dir, profile.effectiveConfigFileName)
        val bundle = MasterDnsTomlGenerator.generate(
            profile = profile,
            redactSecrets = false,
            resolversPathOverride = resolversFile.absolutePath,
        )
        resolversFile.writeText(bundle.resolversTxt)
        configFile.writeText(bundle.clientConfigToml)
        return configFile to resolversFile
    }

    fun getConfigFile(profile: VpnProfile): File =
        File(File(context.filesDir, "profiles/${profile.id}"), profile.effectiveConfigFileName)

    private fun enforceThreeProfiles(list: List<VpnProfile>): List<VpnProfile> {
        val defaults = VpnProfile.defaultThreeProfiles()
        return defaults.map { def ->
            list.firstOrNull { it.id == def.id } ?: def
        }
    }

    private fun defaultTelemetryMap(): Map<String, ProfileTelemetry> =
        validProfileIds.associateWith { id ->
            ProfileTelemetry(
                profileId = id,
                resolverTotalCount = VpnProfile.defaultResolvers().size,
            )
        }

    companion object {
        val validProfileIds = setOf(
            VpnConstants.PROFILE_ID_1,
            VpnConstants.PROFILE_ID_2,
            VpnConstants.PROFILE_ID_3,
        )

        fun encodeProfiles(profiles: List<VpnProfile>): String {
            val arr = JSONArray()
            profiles.forEach { p ->
                val obj = JSONObject()
                obj.put("id", p.id)
                obj.put("name", p.name)
                obj.put("subtitle", p.subtitle)
                obj.put("tunnelDomain", p.tunnelDomain)
                obj.put("encryptionMethod", p.encryptionMethod.code)
                obj.put("encryptionKey", p.encryptionKey)
                obj.put("baseEncodeData", p.baseEncodeData)
                obj.put("socksListenIp", p.socksListenIp)
                obj.put("socksListenPort", p.socksListenPort)
                obj.put("socksAuthEnabled", p.socksAuthEnabled)
                obj.put("socksUsername", p.socksUsername)
                obj.put("socksPassword", p.socksPassword)
                obj.put("packetDuplicationCount", p.packetDuplicationCount)
                obj.put("setupPacketDuplicationCount", p.setupPacketDuplicationCount)
                obj.put("adaptiveDuplicationEnabled", p.adaptiveDuplicationEnabled)
                obj.put("adaptiveMinDuplication", p.adaptiveMinDuplication)
                obj.put("resolverBalancingStrategy", p.resolverBalancingStrategy.code)
                obj.put("mtu", p.mtu)
                obj.put("enableIpv6Routing", p.enableIpv6Routing)
                obj.put("preventDnsLeak", p.preventDnsLeak)
                obj.put("tunDnsServer", p.tunDnsServer)
                obj.put("preferredNotes", p.preferredNotes)
                p.lastValidatedEpochMs?.let { obj.put("lastValidatedEpochMs", it) }

                val capObj = JSONObject()
                p.serverCapability.advertisedMaxDuplication?.let { capObj.put("maxDup", it) }
                p.serverCapability.advertisedMaxSetupDuplication?.let { capObj.put("maxSetupDup", it) }
                p.serverCapability.supportsUdpAssociate?.let { capObj.put("udp", it) }
                p.serverCapability.negotiatedAtEpochMs?.let { capObj.put("ts", it) }
                capObj.put("note", p.serverCapability.note)
                obj.put("serverCapability", capObj)

                val resArr = JSONArray()
                p.resolvers.forEach { r ->
                    val ro = JSONObject()
                    ro.put("id", r.id)
                    ro.put("address", r.address)
                    ro.put("port", r.port)
                    ro.put("label", r.label)
                    ro.put("enabled", r.enabled)
                    r.plainDnsSuccess?.let { ro.put("plainDnsSuccess", it) }
                    r.tunnelSessionSuccess?.let { ro.put("tunnelSessionSuccess", it) }
                    r.responseTimeMs?.let { ro.put("responseTimeMs", it) }
                    r.packetLossPercent?.let { ro.put("packetLossPercent", it) }
                    r.retransmissionRate?.let { ro.put("retransmissionRate", it) }
                    r.uploadThroughputKbps?.let { ro.put("uploadThroughputKbps", it) }
                    r.downloadThroughputKbps?.let { ro.put("downloadThroughputKbps", it) }
                    r.uploadMtu?.let { ro.put("uploadMtu", it) }
                    r.downloadMtu?.let { ro.put("downloadMtu", it) }
                    r.lastTestedEpochMs?.let { ro.put("lastTestedEpochMs", it) }
                    resArr.put(ro)
                }
                obj.put("resolvers", resArr)
                arr.put(obj)
            }
            return arr.toString()
        }

        fun decodeProfiles(json: String): List<VpnProfile> {
            val arr = JSONArray(json)
            val result = mutableListOf<VpnProfile>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val cap = o.optJSONObject("serverCapability")
                val serverCap = if (cap != null) {
                    ServerCapability(
                        advertisedMaxDuplication = if (cap.has("maxDup")) cap.getInt("maxDup") else null,
                        advertisedMaxSetupDuplication = if (cap.has("maxSetupDup")) cap.getInt("maxSetupDup") else null,
                        supportsUdpAssociate = if (cap.has("udp")) cap.getBoolean("udp") else null,
                        negotiatedAtEpochMs = if (cap.has("ts")) cap.getLong("ts") else null,
                        note = cap.optString("note", "Server has not advertised a duplication limit yet."),
                    )
                } else {
                    ServerCapability()
                }
                val resolvers = mutableListOf<ResolverEntry>()
                val resArr = o.optJSONArray("resolvers")
                if (resArr != null) {
                    for (j in 0 until resArr.length()) {
                        val r = resArr.getJSONObject(j)
                        resolvers.add(
                            ResolverEntry(
                                id = r.getString("id"),
                                address = r.getString("address"),
                                port = r.optInt("port", 53),
                                label = r.optString("label", ""),
                                enabled = r.optBoolean("enabled", true),
                                plainDnsSuccess = if (r.has("plainDnsSuccess")) r.getBoolean("plainDnsSuccess") else null,
                                tunnelSessionSuccess = if (r.has("tunnelSessionSuccess")) r.getBoolean("tunnelSessionSuccess") else null,
                                responseTimeMs = if (r.has("responseTimeMs")) r.getDouble("responseTimeMs") else null,
                                packetLossPercent = if (r.has("packetLossPercent")) r.getDouble("packetLossPercent") else null,
                                retransmissionRate = if (r.has("retransmissionRate")) r.getDouble("retransmissionRate") else null,
                                uploadThroughputKbps = if (r.has("uploadThroughputKbps")) r.getDouble("uploadThroughputKbps") else null,
                                downloadThroughputKbps = if (r.has("downloadThroughputKbps")) r.getDouble("downloadThroughputKbps") else null,
                                uploadMtu = if (r.has("uploadMtu")) r.getInt("uploadMtu") else null,
                                downloadMtu = if (r.has("downloadMtu")) r.getInt("downloadMtu") else null,
                                lastTestedEpochMs = if (r.has("lastTestedEpochMs")) r.getLong("lastTestedEpochMs") else null,
                            )
                        )
                    }
                }
                result.add(
                    VpnProfile(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        subtitle = o.optString("subtitle", ""),
                        tunnelDomain = o.optString("tunnelDomain", "v.example.com"),
                        encryptionMethod = EncryptionMethod.fromCode(o.optInt("encryptionMethod", EncryptionMethod.AES_256_GCM.code)),
                        encryptionKey = o.optString("encryptionKey", ""),
                        baseEncodeData = o.optBoolean("baseEncodeData", false),
                        socksListenIp = o.optString("socksListenIp", VpnConstants.DEFAULT_SOCKS_HOST),
                        socksListenPort = o.optInt("socksListenPort", VpnConstants.DEFAULT_SOCKS_PORT),
                        socksAuthEnabled = o.optBoolean("socksAuthEnabled", false),
                        socksUsername = o.optString("socksUsername", "master_dns_vpn"),
                        socksPassword = o.optString("socksPassword", ""),
                        packetDuplicationCount = o.optInt("packetDuplicationCount", VpnConstants.DEFAULT_DUPLICATION)
                            .coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
                        setupPacketDuplicationCount = o.optInt("setupPacketDuplicationCount", VpnConstants.DEFAULT_SETUP_DUPLICATION)
                            .coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
                        adaptiveDuplicationEnabled = o.optBoolean("adaptiveDuplicationEnabled", false),
                        adaptiveMinDuplication = o.optInt("adaptiveMinDuplication", 2)
                            .coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
                        resolverBalancingStrategy = ResolverBalancingStrategy.fromCode(
                            o.optInt("resolverBalancingStrategy", ResolverBalancingStrategy.COMMON_SCORE.code)
                        ),
                        resolvers = resolvers.ifEmpty { VpnProfile.defaultResolvers() },
                        mtu = o.optInt("mtu", VpnConstants.DEFAULT_MTU).coerceIn(VpnConstants.MIN_MTU, VpnConstants.MAX_MTU),
                        enableIpv6Routing = o.optBoolean("enableIpv6Routing", false),
                        preventDnsLeak = o.optBoolean("preventDnsLeak", true),
                        tunDnsServer = o.optString("tunDnsServer", "198.18.0.2"),
                        lastValidatedEpochMs = if (o.has("lastValidatedEpochMs")) o.getLong("lastValidatedEpochMs") else null,
                        serverCapability = serverCap,
                        preferredNotes = o.optString("preferredNotes", ""),
                    )
                )
            }
            return result
        }

        fun encodeTelemetryMap(map: Map<String, ProfileTelemetry>): String {
            val root = JSONObject()
            map.forEach { (id, t) ->
                val o = JSONObject()
                o.put("profileId", t.profileId)
                o.put("status", t.status.name)
                o.put("uptimeSeconds", t.uptimeSeconds)
                t.avgResolverLatencyMs?.let { o.put("avgResolverLatencyMs", it) }
                t.resolverSuccessRatePercent?.let { o.put("resolverSuccessRatePercent", it) }
                o.put("resolverAvailableCount", t.resolverAvailableCount)
                o.put("resolverTotalCount", t.resolverTotalCount)
                t.packetLossPercent?.let { o.put("packetLossPercent", it) }
                t.retransmissionPercent?.let { o.put("retransmissionPercent", it) }
                o.put("uploadSpeedBytesPerSec", t.uploadSpeedBytesPerSec)
                o.put("downloadSpeedBytesPerSec", t.downloadSpeedBytesPerSec)
                o.put("totalUploadBytes", t.totalUploadBytes)
                o.put("totalDownloadBytes", t.totalDownloadBytes)
                o.put("originalTunnelPackets", t.originalTunnelPackets)
                o.put("transmittedPacketCopies", t.transmittedPacketCopies)
                o.put("requestedDuplicationLevel", t.requestedDuplicationLevel)
                o.put("effectiveDuplicationLevel", t.effectiveDuplicationLevel)
                o.put("requestedSetupDuplicationLevel", t.requestedSetupDuplicationLevel)
                o.put("effectiveSetupDuplicationLevel", t.effectiveSetupDuplicationLevel)
                o.put("reconnectionCount", t.reconnectionCount)
                t.lastSuccessfulConnectionEpochMs?.let { o.put("lastSuccessfulConnectionEpochMs", it) }
                t.lastNetworkRecoveryEpochMs?.let { o.put("lastNetworkRecoveryEpochMs", it) }
                o.put("dataSource", t.dataSource.name)
                root.put(id, o)
            }
            return root.toString()
        }

        fun decodeTelemetryMap(json: String): Map<String, ProfileTelemetry> {
            val root = JSONObject(json)
            val result = mutableMapOf<String, ProfileTelemetry>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val o = root.getJSONObject(id)
                result[id] = ProfileTelemetry(
                    profileId = o.optString("profileId", id),
                    status = runCatching { TunnelPhase.valueOf(o.optString("status", "DISCONNECTED")) }
                        .getOrDefault(TunnelPhase.DISCONNECTED),
                    uptimeSeconds = o.optLong("uptimeSeconds", 0L),
                    avgResolverLatencyMs = if (o.has("avgResolverLatencyMs")) o.getDouble("avgResolverLatencyMs") else null,
                    resolverSuccessRatePercent = if (o.has("resolverSuccessRatePercent")) o.getDouble("resolverSuccessRatePercent") else null,
                    resolverAvailableCount = o.optInt("resolverAvailableCount", 0),
                    resolverTotalCount = o.optInt("resolverTotalCount", 0),
                    packetLossPercent = if (o.has("packetLossPercent")) o.getDouble("packetLossPercent") else null,
                    retransmissionPercent = if (o.has("retransmissionPercent")) o.getDouble("retransmissionPercent") else null,
                    uploadSpeedBytesPerSec = o.optLong("uploadSpeedBytesPerSec", 0L),
                    downloadSpeedBytesPerSec = o.optLong("downloadSpeedBytesPerSec", 0L),
                    totalUploadBytes = o.optLong("totalUploadBytes", 0L),
                    totalDownloadBytes = o.optLong("totalDownloadBytes", 0L),
                    originalTunnelPackets = o.optLong("originalTunnelPackets", 0L),
                    transmittedPacketCopies = o.optLong("transmittedPacketCopies", 0L),
                    requestedDuplicationLevel = o.optInt("requestedDuplicationLevel", VpnConstants.DEFAULT_DUPLICATION),
                    effectiveDuplicationLevel = o.optInt("effectiveDuplicationLevel", VpnConstants.DEFAULT_DUPLICATION),
                    requestedSetupDuplicationLevel = o.optInt("requestedSetupDuplicationLevel", VpnConstants.DEFAULT_SETUP_DUPLICATION),
                    effectiveSetupDuplicationLevel = o.optInt("effectiveSetupDuplicationLevel", VpnConstants.DEFAULT_SETUP_DUPLICATION),
                    reconnectionCount = o.optInt("reconnectionCount", 0),
                    lastSuccessfulConnectionEpochMs = if (o.has("lastSuccessfulConnectionEpochMs")) o.getLong("lastSuccessfulConnectionEpochMs") else null,
                    lastNetworkRecoveryEpochMs = if (o.has("lastNetworkRecoveryEpochMs")) o.getLong("lastNetworkRecoveryEpochMs") else null,
                    dataSource = runCatching { TelemetrySource.valueOf(o.optString("dataSource", "UNAVAILABLE")) }
                        .getOrDefault(TelemetrySource.UNAVAILABLE),
                )
            }
            return result
        }
    }
}
