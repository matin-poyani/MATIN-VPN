package com.example.matinvpn

import Models.ProbeReportRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the privacy and stability properties of server fingerprints used in reports. */
class ProbeReportRepositoryTest {
    @Test
    fun serverFingerprintIsStableAndDoesNotExposeConfigText() {
        val config = "vless://secret-id@example.net:443?security=tls#sample"
        val fingerprint = ProbeReportRepository.serverId(config)

        assertEquals(64, fingerprint.length)
        assertTrue(fingerprint.matches(Regex("[a-f0-9]{64}")))
        assertNotEquals(config, fingerprint)
        assertEquals(fingerprint, ProbeReportRepository.serverId(config))
    }

    @Test
    fun serverFingerprintChangesWhenTransportConfigChanges() {
        val grpc = "vless://secret-id@example.net:443?type=grpc#sample"
        val websocket = "vless://secret-id@example.net:443?type=ws#sample"

        assertNotEquals(
            ProbeReportRepository.serverId(grpc),
            ProbeReportRepository.serverId(websocket)
        )
    }
}
