package com.example.virvolt.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsFixFilterTest {

    @Test
    fun networkProvider_isBlockedWhenGpsActive_andNeverRecordedInTrack() {
        val networkFix = GpsFixCandidate(
            provider = "network",
            latitude = 48.535589,
            longitude = -2.760808,
            accuracyMeters = 18f,
            altitudeMeters = 94.1,
            verticalAccuracyMeters = null,
            speedMps = 0f,
            bearingDeg = 0f,
            timeMs = 10_000L,
            isLiveFix = true
        )

        // Tant que le GPS a donné un fix il y a < 20s, network est ignoré même pour l'affichage
        assertFalse(GpsFixFilter.shouldAcceptForDisplay(networkFix, lastGoodGpsTimeMs = 5_000L))
        // Sans GPS récent, network peut centrer la carte
        assertTrue(GpsFixFilter.shouldAcceptForDisplay(networkFix, lastGoodGpsTimeMs = 0L))
        // Mais network n'est JAMAIS enregistré dans la trace GPX
        assertFalse(GpsFixFilter.shouldAcceptForTrack(networkFix, lastAccepted = null))
    }

    @Test
    fun teleportJumpOf534mIn1Second_isRejected_whileNormalCyclingPasses() {
        val lastGood = GpsPoint(
            latitude = 48.538209,
            longitude = -2.766963,
            timestampMs = 100_000L,
            altitudeMeters = 153.3
        )

        // Saut aberrant réel (534 m en 1 s) -> rejeté
        val teleport = GpsFixCandidate(
            provider = "gps",
            latitude = 48.533400,
            longitude = -2.766963,
            accuracyMeters = 8f,
            altitudeMeters = 151.2,
            verticalAccuracyMeters = 10f,
            speedMps = 5f,
            bearingDeg = 180f,
            timeMs = 101_000L,
            isLiveFix = true
        )
        assertFalse(GpsFixFilter.shouldAcceptForTrack(teleport, lastGood))

        // Déplacement vélo normal (~10 m en 2 s = 18 km/h, précision 5 m) -> accepté
        val normalRide = GpsFixCandidate(
            provider = "gps",
            latitude = 48.538119,
            longitude = -2.766963,
            accuracyMeters = 5f,
            altitudeMeters = 153.5,
            verticalAccuracyMeters = 8f,
            speedMps = 5f,
            bearingDeg = 180f,
            timeMs = 102_000L,
            isLiveFix = true
        )
        assertTrue(GpsFixFilter.shouldAcceptForTrack(normalRide, lastGood))

        // Fix en cache (getLastKnownLocation) -> rejeté
        assertFalse(GpsFixFilter.shouldAcceptForTrack(normalRide.copy(isLiveFix = false), lastGood))

        // Fix GPS imprécis (> 25 m) -> rejeté
        assertFalse(GpsFixFilter.shouldAcceptForTrack(normalRide.copy(accuracyMeters = 45f), lastGood))
    }

    @Test
    fun altitudeSmoothing_filtersVerticalSpikesAndJitter() {
        val rawNoisy = listOf(153.0, 161.0, 152.5, 160.5, 153.2, 154.0, 153.5, 154.2)
        var smoothed: Double? = null
        val smoothedSeries = mutableListOf<Double>()
        for (alt in rawNoisy) {
            smoothed = GpsFixFilter.smoothAltitude(smoothed, alt, horizontalAccuracyMeters = 6f, verticalAccuracyMeters = 10f)
            smoothed?.let { smoothedSeries.add(it) }
        }
        val (gain, _) = GpxCodec.computeElevationGainLoss(smoothedSeries)
        // Sur terrain plat bruité, le D+ doit rester quasi nul (<= 4 m au lieu de 20+ m)
        assertTrue("Expected flat smoothed D+ <= 4m, got $gain m", gain <= 4)

        // Un pic vertical brutal de +40 m est ignoré
        val afterSpike = GpsFixFilter.smoothAltitude(153.5, 195.0, horizontalAccuracyMeters = 6f, verticalAccuracyMeters = 10f)
        assertEquals(153.5, afterSpike!!, 0.01)
    }
}
