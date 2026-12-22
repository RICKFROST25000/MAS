package com.example.core

data class ValidationIssue(
    val field: String,
    val message: String,
    val isWarning: Boolean = false,
)

data class ValidationResult(
    val issues: List<ValidationIssue>,
) {
    val errors: List<ValidationIssue> get() = issues.filter { !it.isWarning }
    val warnings: List<ValidationIssue> get() = issues.filter { it.isWarning }
    val isValid: Boolean get() = errors.isEmpty()
}

object ProfileValidator {
    private val domainRegex = Regex("""^(?=.{3,253}$)([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\.)+[a-zA-Z]{2,63}$""")
    private val ipv4Regex = Regex("""^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$""")

    fun validate(profile: VpnProfile): ValidationResult {
        val issues = mutableListOf<ValidationIssue>()

        if (profile.name.isBlank()) {
            issues.add(ValidationIssue("name", "Profile name cannot be empty."))
        }
        if (!domainRegex.matches(profile.tunnelDomain.trim())) {
            issues.add(ValidationIssue("tunnelDomain", "Enter a valid tunnel domain (e.g. v.example.com)."))
        }
        if (profile.encryptionMethod.requiresKey && profile.encryptionKey.isBlank()) {
            issues.add(ValidationIssue("encryptionKey", "${profile.encryptionMethod.label} requires an encryption key."))
        }
        if (!ipv4Regex.matches(profile.socksListenIp.trim()) && profile.socksListenIp.trim() != "::1") {
            issues.add(ValidationIssue("socksListenIp", "SOCKS5 listen IP must be a valid IPv4 address or ::1."))
        }
        if (profile.socksListenPort !in 1024..65535) {
            issues.add(ValidationIssue("socksListenPort", "SOCKS5 port must be between 1024 and 65535."))
        }
        if (profile.socksAuthEnabled && (profile.socksUsername.isBlank() || profile.socksPassword.isBlank())) {
            issues.add(ValidationIssue("socksAuth", "SOCKS5 username and password are required when auth is enabled."))
        }
        if (profile.packetDuplicationCount !in VpnConstants.MIN_DUPLICATION..VpnConstants.MAX_DUPLICATION) {
            issues.add(
                ValidationIssue(
                    "packetDuplicationCount",
                    "Packet duplication must be between ${VpnConstants.MIN_DUPLICATION} and ${VpnConstants.MAX_DUPLICATION}.",
                )
            )
        }
        if (profile.setupPacketDuplicationCount !in profile.packetDuplicationCount..VpnConstants.MAX_DUPLICATION) {
            issues.add(
                ValidationIssue(
                    "setupPacketDuplicationCount",
                    "Setup duplication must be between ${profile.packetDuplicationCount} and ${VpnConstants.MAX_DUPLICATION}.",
                )
            )
        }
        if (profile.mtu !in VpnConstants.MIN_MTU..VpnConstants.MAX_MTU) {
            issues.add(ValidationIssue("mtu", "MTU must be between ${VpnConstants.MIN_MTU} and ${VpnConstants.MAX_MTU}."))
        }
        val enabledResolvers = profile.resolvers.filter { it.enabled }
        if (enabledResolvers.isEmpty()) {
            issues.add(ValidationIssue("resolvers", "Enable at least one DNS resolver."))
        } else {
            enabledResolvers.forEach { entry ->
                if (!ipv4Regex.matches(entry.address.trim())) {
                    issues.add(ValidationIssue("resolvers", "Resolver '${entry.address}' is not a valid IPv4 address."))
                }
                if (entry.port !in 1..65535) {
                    issues.add(ValidationIssue("resolvers", "Resolver '${entry.address}' has an invalid port ${entry.port}."))
                }
            }
        }

        val neg = DuplicationNegotiator.negotiate(
            profile.packetDuplicationCount,
            profile.setupPacketDuplicationCount,
            profile.serverCapability,
        )
        if (neg.isNormalCappedByServer || neg.isSetupCappedByServer) {
            issues.add(ValidationIssue("serverCapability", neg.explanation, isWarning = true))
        }
        if (profile.encryptionMethod == EncryptionMethod.NONE) {
            issues.add(ValidationIssue("encryptionMethod", "Plaintext mode disables tunnel encryption.", isWarning = true))
        }

        return ValidationResult(issues)
    }
}

data class GeneratedConfigBundle(
    val profileId: String,
    val configFileName: String,
    val resolversFileName: String,
    val clientConfigToml: String,
    val resolversTxt: String,
    val negotiation: DuplicationNegotiationResult,
)

object MasterDnsTomlGenerator {
    /**
     * Generates an independent MasterDnsVPN client_config.toml and client_resolvers.txt
     * for the given profile. Throws IllegalArgumentException if validation fails.
     *
     * Note: PACKET_BLOCK_CONTROL_DUPLICATION is strictly a server-side parameter and is
     * never confused with client-side PACKET_DUPLICATION_COUNT or SETUP_PACKET_DUPLICATION_COUNT.
     */
    fun generate(
        profile: VpnProfile,
        redactSecrets: Boolean = false,
        resolversPathOverride: String? = null,
    ): GeneratedConfigBundle {
        val validation = ProfileValidator.validate(profile)
        if (!validation.isValid && !redactSecrets) {
            throw IllegalArgumentException(
                "Invalid profile '${profile.name}': ${validation.errors.joinToString("; ") { it.message }}"
            )
        }

        val negotiation = DuplicationNegotiator.negotiate(
            requestedDuplication = profile.packetDuplicationCount,
            requestedSetupDuplication = profile.setupPacketDuplicationCount,
            capability = profile.serverCapability,
        )

        val resolversPath = resolversPathOverride ?: profile.effectiveResolversFileName
        val safeKey = if (redactSecrets && profile.encryptionKey.isNotEmpty()) {
            "[REDACTED]"
        } else {
            escapeTomlString(profile.encryptionKey)
        }
        val safeSocksPass = if (redactSecrets && profile.socksPassword.isNotEmpty()) {
            "[REDACTED]"
        } else {
            escapeTomlString(profile.socksPassword)
        }

        val toml = buildString {
            appendLine("# ==========================================================================")
            appendLine("# VICTOR-SALAKI — Independent MasterDnsVPN Client Configuration")
            appendLine("# Profile: ${profile.name} (${profile.id})")
            appendLine("# Architecture: Android VpnService + tun2socks (${VpnConstants.TUN2SOCKS_PINNED_TAG}) + MasterDnsVPN")
            appendLine("# ==========================================================================")
            appendLine()
            appendLine("# 1) Tunnel Identity & Encryption")
            appendLine("DOMAINS = [\"${escapeTomlString(profile.tunnelDomain.trim())}\"]")
            appendLine("DATA_ENCRYPTION_METHOD = ${profile.encryptionMethod.code}")
            appendLine("ENCRYPTION_KEY = \"$safeKey\"")
            appendLine("BASE_ENCODE_DATA = ${profile.baseEncodeData}")
            appendLine()
            appendLine("# 2) Local SOCKS5 Listener (consumed by tun2socks)")
            appendLine("PROTOCOL_TYPE = \"SOCKS5\"")
            appendLine("PROXY_LISTEN_IP = \"${escapeTomlString(profile.socksListenIp.trim())}\"")
            appendLine("PROXY_LISTEN_PORT = ${profile.socksListenPort}")
            appendLine("SOCKS5_AUTH = ${profile.socksAuthEnabled}")
            if (profile.socksAuthEnabled) {
                appendLine("SOCKS5_USER = \"${escapeTomlString(profile.socksUsername)}\"")
                appendLine("SOCKS5_PASS = \"$safeSocksPass\"")
            }
            appendLine()
            appendLine("# 3) Resolver Pool & Balancing")
            appendLine("RESOLVERS_FILE = \"${escapeTomlString(resolversPath)}\"")
            appendLine("RESOLVER_BALANCING_STRATEGY = ${profile.resolverBalancingStrategy.code}")
            appendLine()
            appendLine("# 4) Client-Side Packet Duplication (1..12, negotiated against VPS cap)")
            appendLine("# Requested normal duplication: ${negotiation.requestedDuplication}")
            appendLine("# Requested setup duplication:  ${negotiation.requestedSetupDuplication}")
            if (negotiation.serverMaxDuplication != null) {
                appendLine("# VPS advertised max duplication: ${negotiation.serverMaxDuplication}")
            }
            appendLine("PACKET_DUPLICATION_COUNT = ${negotiation.effectiveDuplication}")
            appendLine("SETUP_PACKET_DUPLICATION_COUNT = ${negotiation.effectiveSetupDuplication}")
            appendLine("# Note: Server-side PACKET_BLOCK_CONTROL_DUPLICATION is configured on the VPS only.")
        }

        val resolversTxt = profile.resolvers
            .filter { it.enabled }
            .joinToString("\n") { it.hostPort }

        return GeneratedConfigBundle(
            profileId = profile.id,
            configFileName = profile.effectiveConfigFileName,
            resolversFileName = profile.effectiveResolversFileName,
            clientConfigToml = toml,
            resolversTxt = resolversTxt,
            negotiation = negotiation,
        )
    }

    private fun escapeTomlString(input: String): String = input
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "")
        .replace("\r", "")
}
