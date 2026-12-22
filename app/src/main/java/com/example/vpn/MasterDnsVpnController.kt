package com.example.vpn

import android.content.Context
import com.example.core.SecretRedactor
import com.example.core.VpnProfile
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

sealed class MasterDnsStartResult {
    data class Started(val pidLabel: String, val configPath: String) : MasterDnsStartResult()
    data class Failed(val reason: String, val missingNativeArtifact: Boolean = false) : MasterDnsStartResult()
}

interface MasterDnsEngineAdapter {
    val isNativeAvailable: Boolean
    val artifactDescription: String
    fun start(
        configFile: File,
        resolversFile: File,
        profile: VpnProfile,
        onOutputLine: (String) -> Unit,
    ): MasterDnsStartResult

    fun stop()
    fun isProcessAlive(): Boolean
}

/**
 * Default adapter that supports either:
 * 1) Staged native executable `libmasterdnsvpn.so` inside `applicationInfo.nativeLibraryDir`
 * 2) Staged gomobile AAR class `masterdnsvpn.Masterdnsvpn` (optional fork export)
 */
class NativeMasterDnsEngineAdapter(
    private val context: Context,
) : MasterDnsEngineAdapter {
    private var process: Process? = null
    private var readerJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    private val nativeBinary: File
        get() = File(context.applicationInfo.nativeLibraryDir, "libmasterdnsvpn.so")

    private val aarClass: Class<*>? = runCatching { Class.forName("masterdnsvpn.Masterdnsvpn") }.getOrNull()

    override val isNativeAvailable: Boolean
        get() = nativeBinary.exists() || aarClass != null

    override val artifactDescription: String
        get() = when {
            nativeBinary.exists() -> "Native binary libmasterdnsvpn.so (${nativeBinary.length()} bytes)"
            aarClass != null -> "Go AAR binding masterdnsvpn.Masterdnsvpn"
            else -> "Not staged in this build (built via GitHub Actions)"
        }

    override fun start(
        configFile: File,
        resolversFile: File,
        profile: VpnProfile,
        onOutputLine: (String) -> Unit,
    ): MasterDnsStartResult {
        if (nativeBinary.exists() && nativeBinary.canExecute()) {
            return runCatching {
                val pb = ProcessBuilder(
                    nativeBinary.absolutePath,
                    "-config",
                    configFile.absolutePath,
                ).redirectErrorStream(true)
                pb.directory(configFile.parentFile)
                val proc = pb.start()
                process = proc
                readerJob = scope.launch {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            onOutputLine(SecretRedactor.redact(line))
                        }
                    }
                }
                MasterDnsStartResult.Started("libmasterdnsvpn.so", configFile.absolutePath)
            }.getOrElse { ex ->
                MasterDnsStartResult.Failed("Failed to launch libmasterdnsvpn.so: ${ex.message}")
            }
        }

        val cls = aarClass
        if (cls != null) {
            return runCatching {
                cls.getMethod("start", String::class.java).invoke(null, configFile.absolutePath)
                MasterDnsStartResult.Started("masterdnsvpn.aar", configFile.absolutePath)
            }.getOrElse { ex ->
                MasterDnsStartResult.Failed("Failed to start MasterDnsVPN AAR: ${ex.cause?.message ?: ex.message}")
            }
        }

        return MasterDnsStartResult.Failed(
            reason = "MasterDnsVPN native client (libmasterdnsvpn.so or AAR) is not staged in this build. " +
                "Use the automated GitHub Actions workflow to build ARM64/ARMv7 native artifacts.",
            missingNativeArtifact = true,
        )
    }

    override fun stop() {
        readerJob?.cancel()
        readerJob = null
        process?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.destroyForcibly() }
        }
        process = null
        aarClass?.let { cls ->
            runCatching { cls.getMethod("stop").invoke(null) }
        }
    }

    override fun isProcessAlive(): Boolean {
        val proc = process
        if (proc != null) return proc.isAlive
        return aarClass != null
    }
}

/**
 * Coordinates single-instance lifecycle of the MasterDnsVPN Go client.
 * Prevents duplicate processes and duplicate SOCKS5 listeners.
 */
class MasterDnsVpnController(
    private val adapter: MasterDnsEngineAdapter,
) {
    private val running = AtomicBoolean(false)

    @Volatile
    var activeProfileId: String? = null
        private set

    val isRunning: Boolean
        get() = running.get()

    val isNativeAvailable: Boolean
        get() = adapter.isNativeAvailable

    val artifactDescription: String
        get() = adapter.artifactDescription

    @Synchronized
    fun start(
        configFile: File,
        resolversFile: File,
        profile: VpnProfile,
        onOutputLine: (String) -> Unit,
    ): MasterDnsStartResult {
        if (running.get()) {
            return MasterDnsStartResult.Failed(
                "MasterDnsVPN is already running for profile '$activeProfileId'. Stop it first to prevent duplicate listeners."
            )
        }
        if (profile.encryptionKey.isNotBlank()) {
            SecretRedactor.registerSecret(profile.encryptionKey)
        }
        if (profile.socksPassword.isNotBlank()) {
            SecretRedactor.registerSecret(profile.socksPassword)
        }
        val result = adapter.start(configFile, resolversFile, profile, onOutputLine)
        if (result is MasterDnsStartResult.Started) {
            running.set(true)
            activeProfileId = profile.id
        }
        return result
    }

    @Synchronized
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { adapter.stop() }
        activeProfileId = null
    }
}
