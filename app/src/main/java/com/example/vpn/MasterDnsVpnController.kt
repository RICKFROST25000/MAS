package com.example.vpn

import android.content.Context
import android.os.Build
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
 * Launches the MasterDnsVPN Android executable staged in:
 * assets/native/<abi>/masterdnsvpn-client
 *
 * This is a PIE executable, not a JNI shared library. It must not be looked
 * up in applicationInfo.nativeLibraryDir or loaded with System.loadLibrary.
 */
class NativeMasterDnsEngineAdapter(
    private val context: Context,
) : MasterDnsEngineAdapter {
    companion object {
        private const val ASSET_BINARY_NAME = "masterdnsvpn-client"
        private const val SOCKS_STARTUP_TIMEOUT_MS = 8_000L
    }

    private var process: Process? = null
    private var readerJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)

    @Volatile
    private var selectedAbi: String? = null

    private val supportedAssetAbi: String?
        get() = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
            when (abi) {
                "arm64-v8a" -> "arm64-v8a"
                "armeabi-v7a", "armeabi" -> "armeabi-v7a"
                else -> null
            }
        }

    private fun assetPath(): String? {
        val abi = supportedAssetAbi ?: return null
        val path = "native/$abi/$ASSET_BINARY_NAME"
        return runCatching {
            context.assets.open(path).use { /* Verify that the APK contains the asset. */ }
            selectedAbi = abi
            path
        }.getOrNull()
    }

    override val isNativeAvailable: Boolean
        get() = assetPath() != null

    override val artifactDescription: String
        get() {
            val path = assetPath()
            return if (path != null) {
                "MasterDnsVPN executable in assets/$path"
            } else {
                "MasterDnsVPN executable is missing for supported ABIs: " +
                    Build.SUPPORTED_ABIS.joinToString()
            }
        }

    private fun installExecutable(): File {
        val asset = assetPath()
            ?: throw IllegalStateException(artifactDescription)
        val binDir = File(context.noBackupFilesDir, "native").apply {
            if (!exists() && !mkdirs()) {
                throw IllegalStateException("Cannot create private native directory: $absolutePath")
            }
        }
        val destination = File(binDir, ASSET_BINARY_NAME)
        val temporary = File(binDir, "$ASSET_BINARY_NAME.tmp")

        context.assets.open(asset).use { input ->
            temporary.outputStream().buffered().use { output ->
                input.copyTo(output)
                output.flush()
            }
        }

        if (temporary.length() <= 0L) {
            temporary.delete()
            throw IllegalStateException("Extracted MasterDnsVPN executable is empty.")
        }
        if (destination.exists() && !destination.delete()) {
            temporary.delete()
            throw IllegalStateException("Cannot replace previous MasterDnsVPN executable.")
        }
        if (!temporary.renameTo(destination)) {
            temporary.delete()
            throw IllegalStateException("Cannot install MasterDnsVPN executable.")
        }

        destination.setReadable(true, true)
        destination.setWritable(true, true)
        if (!destination.setExecutable(true, true) || !destination.canExecute()) {
            throw IllegalStateException("Android could not mark MasterDnsVPN executable as executable.")
        }
        return destination
    }

    override fun start(
        configFile: File,
        resolversFile: File,
        profile: VpnProfile,
        onOutputLine: (String) -> Unit,
    ): MasterDnsStartResult {
        if (process?.isAlive == true) {
            return MasterDnsStartResult.Failed("MasterDnsVPN process is already running.")
        }

        return runCatching {
            val executable = installExecutable()
            val command = mutableListOf(
                executable.absolutePath,
                "-config",
                configFile.absolutePath,
            )
            if (resolversFile.exists()) {
                command += listOf("-resolvers", resolversFile.absolutePath)
            }

            val proc = ProcessBuilder(command)
                .directory(configFile.parentFile)
                .redirectErrorStream(true)
                .start()
            // The Android app is non-interactive. Closing stdin prevents the
            // upstream CLI's "Press Enter to exit" error path from hanging.
            runCatching { proc.outputStream.close() }
            process = proc
            readerJob = scope.launch {
                runCatching {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            onOutputLine(SecretRedactor.redact(line))
                        }
                    }
                }
            }

            // Give an immediate process failure a chance to surface before
            // reporting startup as successful. The service separately checks
            // that the configured SOCKS5 listener actually becomes reachable.
            Thread.sleep(250L)
            if (!proc.isAlive) {
                val exitCode = proc.exitValue()
                process = null
                throw IllegalStateException("MasterDnsVPN exited during startup (code $exitCode). Check its startup output.")
            }

            MasterDnsStartResult.Started("masterdnsvpn-client", configFile.absolutePath)
        }.getOrElse { ex ->
            MasterDnsStartResult.Failed(
                reason = "Failed to install or launch MasterDnsVPN: ${ex.cause?.message ?: ex.message ?: ex.javaClass.simpleName}",
                missingNativeArtifact = ex is IllegalStateException &&
                    (ex.message?.contains("missing for supported ABIs") == true),
            )
        }
    }

    override fun stop() {
        readerJob?.cancel()
        readerJob = null
        process?.let { proc ->
            runCatching { proc.destroy() }
            runCatching {
                if (!proc.waitFor(750L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
        process = null
    }

    override fun isProcessAlive(): Boolean = process?.isAlive == true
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
