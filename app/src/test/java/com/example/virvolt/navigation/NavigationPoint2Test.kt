package com.example.virvolt.navigation

import com.example.virvolt.data.local.TripEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationPoint2Test {

    @Test
    fun gpxCodec_roundTripExportAndImport_preservesTrackElevationAndGeneratesSteps() {
        val points = listOf(
            GpsPoint(48.856600, 2.352200, timestampMs = 1_700_000_000_000L, altitudeMeters = 35.0),
            GpsPoint(48.857600, 2.352200, timestampMs = 1_700_000_010_000L, altitudeMeters = 45.0),
            GpsPoint(48.857600, 2.354200, timestampMs = 1_700_000_020_000L, altitudeMeters = 60.0),
            GpsPoint(48.856600, 2.354200, timestampMs = 1_700_000_030_000L, altitudeMeters = 40.0)
        )

        val gpx = GpxCodec.exportTripToGpx(
            name = "Boucle Test",
            startTimeMs = 1_700_000_000_000L,
            points = points,
            distanceKm = 0.4f,
            elevationGainM = 25f
        )

        assertTrue(gpx.contains("<gpx version=\"1.1\""))
        assertTrue(gpx.contains("<ele>60.0</ele>"))

        val imported = GpxCodec.importGpxToRoute(gpx).getOrThrow()
        assertEquals("Boucle Test", imported.destinationName)
        assertEquals(4, imported.geometry.size)
        assertEquals(25, imported.elevationGainMeters)
        assertEquals(20, imported.elevationLossMeters)
        assertTrue("Doit générer des étapes de virage + arrivée", imported.steps.size >= 2)
    }

    @Test
    fun gpxCodec_roomTrackJson_roundTrip() {
        val points = listOf(
            GpsPoint(48.5, -2.7, timestampMs = 1000L, altitudeMeters = 42.5),
            GpsPoint(48.51, -2.71, timestampMs = 2000L, altitudeMeters = null)
        )
        val encoded = GpxCodec.encodeTrackPoints(points)
        val decoded = GpxCodec.decodeTrackPoints(encoded)
        assertEquals(2, decoded.size)
        assertEquals(48.5, decoded[0].latitude, 1e-6)
        assertEquals(42.5, decoded[0].altitudeMeters!!, 1e-3)
        assertEquals(null, decoded[1].altitudeMeters)
    }

    @Test
    fun batteryRangeEstimator_calibratesFromHistory_andFlagsInsufficientBattery() {
        val history = listOf(
            TripEntity(
                startTimeMs = 1L,
                endTimeMs = 2L,
                durationSec = 1800L,
                distanceKm = 10f,
                maxSpeedKmh = 25f,
                avgSpeedKmh = 20f,
                startOdoRaw = null,
                endOdoRaw = null,
                deviceAddress = "AA:BB:CC:DD:EE:FF",
                startBatteryPercent = 80,
                endBatteryPercent = 60 // 2.0 %/km
            )
        )

        val range = BatteryRangeEstimator.estimateRemainingRange(
            batteryPercent = 40,
            pasLevel = 3,
            pastTrips = history
        )
        assertEquals(1, range.calibratedFromTripsCount)
        assertEquals(2.0f, range.consumptionPercentPerKm, 0.05f)
        assertEquals(20f, range.estimatedRangeKm!!, 0.5f)

        val longHillyRoute = CyclingRoute(
            destinationName = "Loin",
            destinationPoint = GpsPoint(48.9, 2.4),
            totalDistanceMeters = 25_000, // 25 km -> 50% + climb > 40%
            totalDurationSeconds = 5000,
            geometry = emptyList(),
            steps = emptyList(),
            elevationGainMeters = 300
        )

        val check = BatteryRangeEstimator.assessRoute(
            route = longHillyRoute,
            batteryPercent = 40,
            pasLevel = 3,
            pastTrips = history
        )
        assertEquals(BatteryCheckStatus.INSUFFICIENT, check.status)
    }

    @Test
    fun elevationGainLoss_filtersMicroJitter_andSumsRealClimbs() {
        val profile = listOf(10.0, 10.8, 10.2, 25.0, 24.5, 40.0, 30.0)
        val (gain, loss) = GpxCodec.computeElevationGainLoss(profile)
        assertEquals(30, gain)
        assertEquals(10, loss)
    }
}
