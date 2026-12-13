package com.example.virvolt.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCodecTest {

    @Test
    fun backupCodec_roundTrip_preservesBikesDestinationsAndTrips() {
        val bikes = listOf(
            BikeProfileEntity(
                macAddress = "AA:BB:CC:DD:EE:01",
                displayName = "Vélo Florian",
                wheelDiameterInches = 28f,
                odoScaleFactor = 0.1f,
                tripScaleFactor = 0.01f,
                headlightOffset = 57,
                lastConnectedMs = 1_700_000_000_000L
            )
        )
        val dests = listOf(
            SavedDestinationEntity(
                id = 1,
                label = "Home",
                address = "10 Rue de la Paix",
                latitude = 48.8686,
                longitude = 2.3315,
                isFavorite = true,
                lastUsedMs = 1_700_000_001_000L,
                useCount = 4
            )
        )
        val trips = listOf(
            TripEntity(
                id = 1,
                startTimeMs = 1_700_000_000_000L,
                endTimeMs = 1_700_001_800_000L,
                durationSec = 1800L,
                distanceKm = 12.4f,
                maxSpeedKmh = 27.3f,
                avgSpeedKmh = 24.8f,
                startOdoRaw = 1000L,
                endOdoRaw = 1124L,
                deviceAddress = "AA:BB:CC:DD:EE:01",
                trackJson = "48.86,2.33,40.0,1000",
                elevationGainM = 95f,
                startBatteryPercent = 90,
                endBatteryPercent = 72,
                metricsJson = "0,15.0,2,90,40.0"
            )
        )

        val encoded = BackupCodec.encode(bikes, dests, trips, exportedAtMs = 1_700_002_000_000L)
        assertTrue(encoded.contains("Vélo Florian"))
        assertTrue(encoded.contains("\"schemaVersion\": 1"))

        val decoded = BackupCodec.decode(encoded).getOrThrow()
        assertEquals(1, decoded.bikeProfiles.size)
        assertEquals("Vélo Florian", decoded.bikeProfiles[0].displayName)
        assertEquals(28f, decoded.bikeProfiles[0].wheelDiameterInches, 0.01f)
        assertEquals(1, decoded.destinations.size)
        assertEquals("Home", decoded.destinations[0].label)
        assertEquals(1, decoded.trips.size)
        assertEquals(95f, decoded.trips[0].elevationGainM, 0.01f)
        assertEquals(72, decoded.trips[0].endBatteryPercent)
    }

    @Test
    fun backupCodec_ignoresUnknownFutureFields() {
        val futureJson = """{"schemaVersion":2,"futureField":true,"bikeProfiles":[],"destinations":[],"trips":[]}"""
        val decoded = BackupCodec.decode(futureJson).getOrThrow()
        assertEquals(2, decoded.schemaVersion)
        assertTrue(decoded.trips.isEmpty())
    }
}
