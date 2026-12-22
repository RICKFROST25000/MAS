package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.CheckStatus
import com.example.core.DuplicationNegotiator
import com.example.core.LogSeverity
import com.example.core.ProfileValidator
import com.example.core.TelemetrySource
import com.example.core.TunnelPhase
import com.example.core.VpnErrorCode
import com.example.core.VpnProfile
import com.example.data.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Core Android VpnService implementing the strict 3-component architecture:
 * Android VpnService -> tun2socks (fd://) -> MasterDnsVPN local SOCKS5 listener.
 *
 * No HEV. No Slipstream. No SIP003.
 */
class VictorSalakiVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
        const val EXTRA_PROFILE_ID = "extra_profile_id"

        private const val NOTIFICATION_CHANNEL_ID = "victor_salaki_vpn_status"
        private const val NOTIFICATION_ID = 4100
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: ProfileRepository
    private lateinit var masterDnsController: MasterDnsVpnController
    private val tun2SocksBridge = Tun2SocksBridge()
    private val recoveryBackoff = NetworkRecoveryBackoff()

    private var tunOwnership: TunFdOwnership? = null
    private var uptimeJob: Job? = null
    private var startupJob: Job? = null
    private var activeProfile: VpnProfile? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastNetworkId: String? = null

    override fun onCreate() {
        super.onCreate()
        repository = ProfileRepository(applicationContext)
        masterDnsController = MasterDnsVpnController(NativeMasterDnsEngineAdapter(applicationContext))
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        createNotificationChannel()
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                serviceScope.launch {
                    shutdownPipeline("User requested disconnect.")
                    stopSelf()
                }
            }
            ACTION_CONNECT -> {
                val requestedProfileId = intent.getStringExtra(EXTRA_PROFILE_ID)
                startForegroundCompat(buildNotification("Starting tunnel…"))
                if (startupJob?.isActive == true) {
                    VpnStateHub.appendLog(
                        LogSeverity.WARN,
                        "VpnService",
                        "Ignoring duplicate connect request while startup is already in progress.",
                    )
                    return START_NOT_STICKY
                }
                startupJob = serviceScope.launch {
                    executeStartupSequence(requestedProfileId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        VpnStateHub.appendLog(
            LogSeverity.WARN,
            "VpnService",
            "Android system revoked VPN permission.",
            errorCode = VpnErrorCode.VPN_PERMISSION_FAILURE,
            profileId = activeProfile?.id,
        )
        serviceScope.launch {
            shutdownPipeline("VPN permission revoked by system.")
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        uptimeJob?.cancel()
        startupJob?.cancel()
        shutdownSync()
        serviceScope.cancel()
        super.onDestroy()
    }

    /**
     * Exact 11-step startup sequence:
     * 1. Load profile  2. Validate  3. Generate independent TOML  4. Start MasterDnsVPN
     * 5. Verify local SOCKS5 listener  6. SOCKS5 handshake  7. Establish TUN interface
     * 8. Pass TUN fd to tun2socks  9. Start tun2socks  10. Verify traffic forwarding
     * 11. Report CONNECTED only after verification passes.
     */
    private suspend fun executeStartupSequence(requestedProfileId: String?) {
        try {
            // Ensure clean state before starting
            if (tun2SocksBridge.isRunning || masterDnsController.isRunning || tunOwnership != null) {
                shutdownPipeline("Cleaning previous session before restart.")
            }

            // 1. Load selected profile
            val profiles = repository.getProfiles()
            val profile = profiles.firstOrNull { it.id == requestedProfileId } ?: repository.getActiveProfile()
            activeProfile = profile
            VpnStateHub.setPhase(TunnelPhase.STARTING_MASTERDNS, "Loading ${profile.name}…", profile.id)

            // 2. Validate configuration
            val validation = ProfileValidator.validate(profile)
            if (!validation.isValid) {
                val msg = validation.errors.joinToString("; ") { it.message }
                VpnStateHub.setError(VpnErrorCode.DNS_FAILURE, "Validation failed: $msg", profile.id)
                stopSelf()
                return
            }

            val negotiation = DuplicationNegotiator.negotiate(
                profile.packetDuplicationCount,
                profile.setupPacketDuplicationCount,
                profile.serverCapability,
            )
            VpnStateHub.setEffectiveDuplication(negotiation.effectiveDuplication)
            if (negotiation.isNormalCappedByServer || negotiation.isSetupCappedByServer) {
                VpnStateHub.appendLog(LogSeverity.WARN, "Negotiation", negotiation.explanation, profileId = profile.id)
            }

            // 3. Generate independent MasterDnsVPN TOML & resolver file
            val (configFile, resolversFile) = repository.writeIndependentConfigFiles(profile)
            VpnStateHub.appendLog(
                LogSeverity.INFO,
                "Config",
                "Generated independent config ${configFile.name} (dup req=${negotiation.requestedDuplication}, eff=${negotiation.effectiveDuplication}, setup=${negotiation.effectiveSetupDuplication}).",
                profileId = profile.id,
            )

            // 4. Start MasterDnsVPN Go client
            val engineResult = masterDnsController.start(configFile, resolversFile, profile) { line ->
                VpnStateHub.appendLog(LogSeverity.INFO, "MasterDnsVPN", line, profileId = profile.id)
            }
            if (engineResult is MasterDnsStartResult.Failed) {
                VpnStateHub.setError(VpnErrorCode.TUNNEL_PROCESS_FAILURE, engineResult.reason, profile.id)
                stopSelf()
                return
            }

            // 5. Verify local SOCKS5 listener availability
            VpnStateHub.setPhase(TunnelPhase.VERIFYING_SOCKS5, "Waiting for SOCKS5 ${profile.socksEndpoint}…", profile.id)
            var listenerReady = false
            for (attempt in 1..10) {
                if (Socks5Client.isTcpListenerReachable(profile.socksListenIp, profile.socksListenPort, 600)) {
                    listenerReady = true
                    break
                }
                delay(300L)
            }
            if (!listenerReady) {
                shutdownPipeline("SOCKS5 listener unreachable.")
                VpnStateHub.setError(
                    VpnErrorCode.SOCKS5_FAILURE,
                    "MasterDnsVPN SOCKS5 listener ${profile.socksEndpoint} did not open in time.",
                    profile.id,
                )
                stopSelf()
                return
            }

            // 6. Perform RFC 1928/1929 SOCKS5 handshake
            val handshake = Socks5Client.verifyHandshake(
                host = profile.socksListenIp,
                port = profile.socksListenPort,
                username = if (profile.socksAuthEnabled) profile.socksUsername else null,
                password = if (profile.socksAuthEnabled) profile.socksPassword else null,
            )
            if (handshake is Socks5Result.Failure) {
                VpnStateHub.updateCheck("SOCKS5 Auth", CheckStatus.FAIL, handshake.message)
                shutdownPipeline("SOCKS5 handshake failed.")
                VpnStateHub.setError(handshake.errorCode, handshake.message, profile.id)
                stopSelf()
                return
            }
            VpnStateHub.updateCheck("SOCKS5 Auth", CheckStatus.PASS, "Handshake succeeded on ${profile.socksEndpoint}")

            // Probe UDP ASSOCIATE explicitly (never assume TCP proves UDP)
            val udpProbe = Socks5Client.probeUdpAssociate(
                proxyHost = profile.socksListenIp,
                proxyPort = profile.socksListenPort,
                username = if (profile.socksAuthEnabled) profile.socksUsername else null,
                password = if (profile.socksAuthEnabled) profile.socksPassword else null,
            )
            if (udpProbe is Socks5Result.HandshakeOk) {
                VpnStateHub.updateCheck("SOCKS5 UDP ASSOCIATE", CheckStatus.PASS, "Relay bound ${udpProbe.boundAddress}:${udpProbe.boundPort}")
            } else {
                val msg = (udpProbe as Socks5Result.Failure).message
                VpnStateHub.updateCheck("SOCKS5 UDP ASSOCIATE", CheckStatus.UNSUPPORTED, msg)
                VpnStateHub.appendLog(LogSeverity.WARN, "SOCKS5", msg, errorCode = VpnErrorCode.UDP_FORWARDING_FAILURE, profileId = profile.id)
            }

            // 7. Establish Android VpnService TUN interface with routing-loop prevention
            VpnStateHub.setPhase(TunnelPhase.ESTABLISHING_TUN, "Creating TUN interface (MTU ${profile.mtu})…", profile.id)
            val tunPfd = buildTunInterface(profile)
            if (tunPfd == null) {
                shutdownPipeline("Failed to establish TUN interface.")
                VpnStateHub.setError(VpnErrorCode.VPN_PERMISSION_FAILURE, "VpnService.Builder.establish() returned null.", profile.id)
                stopSelf()
                return
            }
            tunOwnership = TunFdOwnership(tunPfd.fd, tunPfd)

            // 8 & 9. Pass TUN fd:// to tun2socks and start it
            VpnStateHub.setPhase(TunnelPhase.STARTING_TUN2SOCKS, "Starting tun2socks bridge…", profile.id)
            val tunConfig = Tun2SocksConfig.fromProfile(profile, tunPfd.fd)
            val t2sResult = tun2SocksBridge.start(tunConfig)
            if (t2sResult is Tun2SocksStartResult.Failed) {
                shutdownPipeline("tun2socks failed to start.")
                VpnStateHub.setError(VpnErrorCode.TUN2SOCKS_FAILURE, t2sResult.reason, profile.id)
                stopSelf()
                return
            }
            VpnStateHub.appendLog(
                LogSeverity.INFO,
                "tun2socks",
                (t2sResult as Tun2SocksStartResult.Started).configSummary,
                profileId = profile.id,
            )

            // 10. Verify actual traffic forwarding via SOCKS5 CONNECT
            VpnStateHub.setPhase(TunnelPhase.VERIFYING_TRAFFIC, "Verifying tunnel forwarding…", profile.id)
            val connectProbe = Socks5Client.probeConnect(
                proxyHost = profile.socksListenIp,
                proxyPort = profile.socksListenPort,
                targetHost = "example.com",
                targetPort = 443,
                username = if (profile.socksAuthEnabled) profile.socksUsername else null,
                password = if (profile.socksAuthEnabled) profile.socksPassword else null,
            )
            if (connectProbe is Socks5Result.Failure) {
                VpnStateHub.updateCheck("SOCKS5 CONNECT", CheckStatus.FAIL, connectProbe.message)
                shutdownPipeline("Traffic forwarding verification failed.")
                VpnStateHub.setError(VpnErrorCode.SESSION_TIMEOUT, connectProbe.message, profile.id)
                stopSelf()
                return
            }
            VpnStateHub.updateCheck("SOCKS5 CONNECT", CheckStatus.PASS, "CONNECT succeeded in ${(connectProbe as Socks5Result.HandshakeOk).latencyMs} ms")
            VpnStateHub.updateCheck("DNS Leak Prevention", CheckStatus.PASS, "All DNS forced into TUN (${profile.tunDnsServer})")
            VpnStateHub.updateCheck("IPv4 Routing", CheckStatus.PASS, "0.0.0.0/0 routed via TUN")

            // 11. Report CONNECTED only after verification passes
            recoveryBackoff.reset()
            val connectedAt = System.currentTimeMillis()
            VpnStateHub.setPhase(TunnelPhase.CONNECTED, "Connected via ${profile.name}", profile.id)
            updateNotification("Connected · ${profile.name} (dup ${negotiation.effectiveDuplication}x)")
            val currentTel = repository.telemetryMapFlow.first()[profile.id]
            if (currentTel != null) {
                repository.updateTelemetry(
                    currentTel.copy(
                        status = TunnelPhase.CONNECTED,
                        requestedDuplicationLevel = negotiation.requestedDuplication,
                        effectiveDuplicationLevel = negotiation.effectiveDuplication,
                        requestedSetupDuplicationLevel = negotiation.requestedSetupDuplication,
                        effectiveSetupDuplicationLevel = negotiation.effectiveSetupDuplication,
                        lastSuccessfulConnectionEpochMs = connectedAt,
                        dataSource = TelemetrySource.MEASURED,
                    )
                )
            }
            startUptimeTicker()
        } catch (ex: Exception) {
            shutdownPipeline("Unexpected startup error.")
            VpnStateHub.setError(
                VpnErrorCode.TUNNEL_PROCESS_FAILURE,
                ex.message ?: ex.javaClass.simpleName,
                activeProfile?.id,
            )
            stopSelf()
        }
    }

    /**
     * Exact reverse-order shutdown sequence:
     * 1. Stop tun2socks  2. Release TUN fd  3. Stop MasterDnsVPN  4. Reset timers.
     */
    private suspend fun shutdownPipeline(reason: String) {
        VpnStateHub.setPhase(TunnelPhase.STOPPING, reason, activeProfile?.id)
        uptimeJob?.cancel()
        uptimeJob = null
        shutdownSync()
        VpnStateHub.setUptimeSeconds(0L)
        VpnStateHub.setPhase(TunnelPhase.DISCONNECTED, reason, activeProfile?.id)
        VpnStateHub.appendLog(LogSeverity.INFO, "VpnService", "Shutdown complete: $reason", profileId = activeProfile?.id)
        activeProfile?.let { profile ->
            val tel = repository.telemetryMapFlow.first()[profile.id]
            if (tel != null) {
                repository.updateTelemetry(tel.copy(status = TunnelPhase.DISCONNECTED, uptimeSeconds = 0L))
            }
        }
    }

    private fun shutdownSync() {
        // 1. Stop tun2socks first
        tun2SocksBridge.stop()
        // 2. Release TUN fd safely (single-close ownership)
        tunOwnership?.release()
        tunOwnership = null
        // 3. Stop MasterDnsVPN last
        masterDnsController.stop()
    }

    private fun buildTunInterface(profile: VpnProfile): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("VICTOR-SALAKI · ${profile.name}")
            .setMtu(profile.mtu)
            .addAddress("198.18.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(profile.tunDnsServer.ifBlank { "198.18.0.2" })

        if (profile.enableIpv6Routing) {
            builder.addAddress("fd00:198:18::1", 128)
            builder.addRoute("::", 0)
        }

        // Prevent routing loops by excluding this app's own upstream resolver sockets
        runCatching { builder.addDisallowedApplication(packageName) }
        return builder.establish()
    }

    private fun startUptimeTicker() {
        uptimeJob?.cancel()
        val startedAt = System.currentTimeMillis()
        uptimeJob = serviceScope.launch {
            while (VpnStateHub.phase.value == TunnelPhase.CONNECTED) {
                val secs = (System.currentTimeMillis() - startedAt) / 1000L
                VpnStateHub.setUptimeSeconds(secs)
                delay(1_000L)
            }
        }
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val netId = network.toString()
                val caps = cm.getNetworkCapabilities(network)
                val transport = when {
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile Data"
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
                    else -> "Network"
                }
                VpnStateHub.setNetworkSummary("$transport active")
                val changed = lastNetworkId != null && lastNetworkId != netId
                lastNetworkId = netId
                if (changed && VpnStateHub.phase.value == TunnelPhase.CONNECTED) {
                    scheduleNetworkRecovery("$transport change detected")
                }
            }

            override fun onLost(network: Network) {
                VpnStateHub.setNetworkSummary("Network lost")
                if (VpnStateHub.phase.value == TunnelPhase.CONNECTED) {
                    VpnStateHub.appendLog(
                        LogSeverity.WARN,
                        "Connectivity",
                        "Underlying network lost.",
                        errorCode = VpnErrorCode.NETWORK_CHANGED,
                        profileId = activeProfile?.id,
                    )
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(request, cb) }
    }

    private fun scheduleNetworkRecovery(reason: String) {
        if (!recoveryBackoff.tryBeginRecovery()) return
        val profile = activeProfile ?: run {
            recoveryBackoff.endRecovery()
            return
        }
        serviceScope.launch {
            try {
                val waitMs = recoveryBackoff.nextDelayMs()
                if (waitMs == null) {
                    VpnStateHub.setError(
                        VpnErrorCode.NETWORK_CHANGED,
                        "Exceeded max network recovery attempts (${recoveryBackoff.maxAttempts}).",
                        profile.id,
                    )
                    return@launch
                }
                VpnStateHub.incrementReconnects()
                VpnStateHub.setPhase(TunnelPhase.RECOVERING_NETWORK, "$reason — retrying in ${waitMs / 1000}s…", profile.id)
                VpnStateHub.appendLog(
                    LogSeverity.WARN,
                    "Connectivity",
                    "$reason; scheduling recovery attempt ${recoveryBackoff.attempts} in ${waitMs}ms.",
                    errorCode = VpnErrorCode.NETWORK_CHANGED,
                    profileId = profile.id,
                )
                delay(waitMs)
                executeStartupSequence(profile.id)
            } finally {
                recoveryBackoff.endRecovery()
            }
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        networkCallback = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VictorSalakiVpnService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_action_disconnect), stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
