package com.example.core

/**
 * Redacts passwords, encryption keys, bearer tokens, and secret key-value fields
 * from all logs, TOML previews, and exported diagnostic reports.
 */
object SecretRedactor {
    private const val MASK = "[REDACTED]"

    private val keyValuePatterns = listOf(
        Regex("""(?i)(ENCRYPTION_KEY\s*=\s*)(["']?)([^"'\r\n]+)(\2)"""),
        Regex("""(?i)(SOCKS5_PASS\s*=\s*)(["']?)([^"'\r\n]+)(\2)"""),
        Regex("""(?i)(password\s*[:=]\s*)(["']?)([^"',\s\r\n]+)(\2)"""),
        Regex("""(?i)(passwd\s*[:=]\s*)(["']?)([^"',\s\r\n]+)(\2)"""),
        Regex("""(?i)(secret\s*[:=]\s*)(["']?)([^"',\s\r\n]+)(\2)"""),
        Regex("""(?i)(token\s*[:=]\s*)(["']?)([^"',\s\r\n]+)(\2)"""),
        Regex("""(?i)(api_key\s*[:=]\s*)(["']?)([^"',\s\r\n]+)(\2)"""),
        Regex("""(?i)(authorization\s*[:=]\s*Bearer\s+)([^\s\r\n]+)"""),
        Regex("""(?i)(MASTERDNSVPN_REPO_TOKEN\s*[:=]\s*)([^\s\r\n]+)"""),
        // Mask embedded credentials inside proxy URLs: socks5://user:pass@host:port
        Regex("""(socks5h?://[^:@/\s]+:)([^@/\s]+)(@)"""),
    )

    private val dynamicSecrets = mutableSetOf<String>()

    @Synchronized
    fun registerSecret(secret: String) {
        val trimmed = secret.trim()
        if (trimmed.length >= 4) {
            dynamicSecrets.add(trimmed)
        }
    }

    @Synchronized
    fun clearDynamicSecrets() {
        dynamicSecrets.clear()
    }

    fun redact(input: String): String {
        var result = input
        val secretsSnapshot = synchronized(this) { dynamicSecrets.toList() }
        for (secret in secretsSnapshot) {
            if (secret.isNotEmpty() && result.contains(secret)) {
                result = result.replace(secret, MASK)
            }
        }
        for (pattern in keyValuePatterns) {
            result = pattern.replace(result) { match ->
                when (match.groupValues.size) {
                    5 -> "${match.groupValues[1]}${match.groupValues[2]}$MASK${match.groupValues[4]}"
                    4 -> "${match.groupValues[1]}$MASK${match.groupValues[3]}"
                    3 -> "${match.groupValues[1]}$MASK"
                    else -> MASK
                }
            }
        }
        return result
    }

    fun redactMap(meta: Map<String, String>): Map<String, String> =
        meta.mapValues { (key, value) ->
            val lower = key.lowercase()
            if (
                lower.contains("pass") ||
                lower.contains("secret") ||
                lower.contains("token") ||
                lower.contains("key") ||
                lower.contains("auth")
            ) {
                MASK
            } else {
                redact(value)
            }
        }
}
