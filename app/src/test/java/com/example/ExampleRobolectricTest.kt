package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.ProfileTelemetry
import com.example.core.ServerCapability
import com.example.core.TelemetrySource
import com.example.core.VpnConstants
import com.example.core.VpnProfile
import com.example.data.ProfileRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches VICTOR-SALAKI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("VICTOR-SALAKI", context.getString(R.string.app_name))
    }

    @Test
    fun `profile JSON round trip preserves all three independent profiles and duplication settings`() {
        val defaults = VpnProfile.defaultThreeProfiles()
        val modified = listOf(
            defaults[0].copy(packetDuplicationCount = 1, setupPacketDuplicationCount = 3),
            defaults[1].copy(
                packetDuplicationCount = 12,
                setupPacketDuplicationCount = 12,
                serverCapability = ServerCapability(advertisedMaxDuplication = 8, note = "cap 8"),
            ),
            defaults[2].copy(packetDuplicationCount = 8, setupPacketDuplicationCount = 10, adaptiveDuplicationEnabled = true),
        )
        val encoded = ProfileRepository.encodeProfiles(modified)
        val decoded = ProfileRepository.decodeProfiles(encoded)

        assertEquals(3, decoded.size)
        assertEquals(1, decoded[0].packetDuplicationCount)
        assertEquals(12, decoded[1].packetDuplicationCount)
        assertEquals(8, decoded[1].serverCapability.advertisedMaxDuplication)
        assertEquals(8, decoded[2].packetDuplicationCount)
        assertTrue(decoded[2].adaptiveDuplicationEnabled)
    }

    @Test
    fun `independent telemetry JSON round trip keeps profiles isolated`() {
        val map = mapOf(
            VpnConstants.PROFILE_ID_1 to ProfileTelemetry(
                profileId = VpnConstants.PROFILE_ID_1,
                totalUploadBytes = 1024L,
                requestedDuplicationLevel = 4,
                effectiveDuplicationLevel = 4,
                dataSource = TelemetrySource.MEASURED,
            ),
            VpnConstants.PROFILE_ID_2 to ProfileTelemetry(
                profileId = VpnConstants.PROFILE_ID_2,
                totalUploadBytes = 9999L,
                requestedDuplicationLevel = 12,
                effectiveDuplicationLevel = 8,
                dataSource = TelemetrySource.ESTIMATED,
            ),
        )
        val decoded = ProfileRepository.decodeTelemetryMap(ProfileRepository.encodeTelemetryMap(map))
        assertEquals(1024L, decoded[VpnConstants.PROFILE_ID_1]?.totalUploadBytes)
        assertEquals(9999L, decoded[VpnConstants.PROFILE_ID_2]?.totalUploadBytes)
        assertEquals(8, decoded[VpnConstants.PROFILE_ID_2]?.effectiveDuplicationLevel)
    }

    @Test
    fun `repository writes independent config files per profile without overwriting`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProfileRepository(context)
        val defaults = VpnProfile.defaultThreeProfiles()
        val p1 = defaults[0].copy(tunnelDomain = "p1.example.com", encryptionKey = "key1", packetDuplicationCount = 4, setupPacketDuplicationCount = 6)
        val p2 = defaults[1].copy(tunnelDomain = "p2.example.com", encryptionKey = "key2", packetDuplicationCount = 10, setupPacketDuplicationCount = 12)

        val (cfg1, res1) = repo.writeIndependentConfigFiles(p1)
        val (cfg2, res2) = repo.writeIndependentConfigFiles(p2)

        assertNotEquals(cfg1.absolutePath, cfg2.absolutePath)
        assertNotEquals(res1.absolutePath, res2.absolutePath)
        assertTrue(cfg1.readText().contains("PACKET_DUPLICATION_COUNT = 4"))
        assertTrue(cfg2.readText().contains("PACKET_DUPLICATION_COUNT = 10"))
    }
}
