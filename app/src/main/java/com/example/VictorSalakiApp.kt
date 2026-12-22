package com.example

import android.app.Application
import com.example.core.LogSeverity
import com.example.data.ProfileRepository
import com.example.vpn.GomobileTun2SocksAdapter
import com.example.vpn.NativeMasterDnsEngineAdapter
import com.example.vpn.NativeArtifactStatus
import com.example.vpn.VpnStateHub

class VictorSalakiApp : Application() {
    lateinit var profileRepository: ProfileRepository
        private set

    override fun onCreate() {
        super.onCreate()
        profileRepository = ProfileRepository(applicationContext)

        val t2s = GomobileTun2SocksAdapter()
        val mdns = NativeMasterDnsEngineAdapter(applicationContext)
        VpnStateHub.setNativeStatus(
            NativeArtifactStatus(
                tun2SocksAvailable = t2s.isNativeAvailable,
                tun2SocksDetail = if (t2s.isNativeAvailable) {
                    "tun2socks ${t2s.engineVersion} AAR loaded"
                } else {
                    "tun2socks ${t2s.engineVersion} Go AAR not staged in this build"
                },
                masterDnsAvailable = mdns.isNativeAvailable,
                masterDnsDetail = mdns.artifactDescription,
            )
        )
        VpnStateHub.appendLog(
            severity = LogSeverity.INFO,
            component = "Bootstrap",
            message = "VICTOR-SALAKI initialized (VpnService + tun2socks ${t2s.engineVersion} + MasterDnsVPN). Native staged: tun2socks=${t2s.isNativeAvailable}, masterdns=${mdns.isNativeAvailable}.",
        )
    }
}
