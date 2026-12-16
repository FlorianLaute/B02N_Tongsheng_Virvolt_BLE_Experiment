package com.example.virvolt.ble

import com.example.virvolt.models.TelemetryData
import com.example.virvolt.navigation.GpsPoint
import com.example.virvolt.navigation.TripMetricSample
import com.example.virvolt.navigation.TripMetricsCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class B02nPoint3Test {

    @Test
    fun faultDecoder_decodesKnownTongshengAndB02nErrors() {
        assertNull(B02nFaultDecoder.decode(0))

        val torque = B02nFaultDecoder.decode(0x08)
        assertNotNull(torque)
        assertTrue(torque!!.title.contains("couple", ignoreCase = true))

        val overheat = B02nFaultDecoder.decode(0x09)
        assertNotNull(overheat)
        assertEquals(FaultSeverity.CRITICAL, overheat!!.severity)

        val comm = B02nFaultDecoder.decode(30)
        assertNotNull(comm)
        assertTrue(comm!!.title.contains("communication", ignoreCase = true))
    }

    @Test
    fun telemetryDecoder_detectsActiveFaultFromByte0() {
        val decoder = TelemetryDecoder()
        val healthy = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x00, 0x02, 0x05, 0x55,
            0x02, 0x64, 0x00, 0x10, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00
        )
        val okState = decoder.onTelemetry(TelemetryData(id = 1, data = healthy, timestamp = 1000L, parsing = null))
        assertEquals(0, okState.faultCode)
        assertNull(okState.activeFault)

        val faulty = healthy.copyOf()
        faulty[0] = 0x09 // Surchauffe
        val errState = decoder.onTelemetry(TelemetryData(id = 1, data = faulty, timestamp = 2000L, parsing = null))
        assertEquals(9, errState.faultCode)
        assertNotNull(errState.activeFault)
        assertTrue(errState.activeFault!!.title.contains("Surchauffe", ignoreCase = true))
    }

    @Test
    fun tripMetricsCodec_roundTripAndPasDistribution() {
        val samples = listOf(
            TripMetricSample(0L, 12.5f, pasLevel = 1, batteryPercent = 90, altitudeM = 30.0),
            TripMetricSample(5L, 21.0f, pasLevel = 2, batteryPercent = 89, altitudeM = 32.5),
            TripMetricSample(10L, 24.0f, pasLevel = 2, batteryPercent = 88, altitudeM = 35.0),
            TripMetricSample(15L, 18.0f, pasLevel = 3, batteryPercent = 87, altitudeM = 40.0)
        )

        val encoded = TripMetricsCodec.encodeSamples(samples)
        val decoded = TripMetricsCodec.decodeSamples(encoded)
        assertEquals(4, decoded.size)
        assertEquals(21.0f, decoded[1].speedKmh, 0.1f)
        assertEquals(2, decoded[1].pasLevel)
        assertEquals(89, decoded[1].batteryPercent)
        assertEquals(32.5, decoded[1].altitudeM!!, 0.1)

        val pasDist = TripMetricsCodec.computePasDistributionPercent(decoded)
        assertEquals(25, pasDist[1])
        assertEquals(50, pasDist[2])
        assertEquals(25, pasDist[3])

        val fallback = TripMetricsCodec.fallbackSamplesFromTrack(
            listOf(
                GpsPoint(48.8566, 2.3522, timestampMs = 1_000L, altitudeMeters = 35.0),
                GpsPoint(48.8576, 2.3522, timestampMs = 21_000L, altitudeMeters = 40.0)
            )
        )
        assertEquals(2, fallback.size)
        assertTrue(fallback[1].speedKmh > 10f)
    }

    @Test
    fun telemetryDecoder_rejectsShortId1AndGlitchOdoJumps() {
        val decoder = TelemetryDecoder(odoScaleFactor = 0.01f)
        val valid21 = ByteArray(21).apply {
            // ODO à pos 15..18 = 61653 (0x0000F0D5)
            this[15] = 0xD5.toByte()
            this[16] = 0xF0.toByte()
        }
        val first = decoder.onTelemetry(TelemetryData(id = 1, data = valid21, timestamp = 1_000L, parsing = null))
        assertEquals(61653L, first.rawOdometer)

        // Trame id=1 tronquée (< 19 octets) -> n'écrase pas l'ODO
        val shortPayload = ByteArray(12)
        val afterShort = decoder.onTelemetry(TelemetryData(id = 1, data = shortPayload, timestamp = 2_000L, parsing = null))
        assertEquals(61653L, afterShort.rawOdometer)

        // Saut aberrant (+60 000 en 1 s) -> ignoré
        val glitch21 = valid21.copyOf().apply {
            this[15] = 0xFF.toByte()
            this[16] = 0xFF.toByte()
            this[17] = 0x01.toByte()
        }
        val afterGlitch = decoder.onTelemetry(TelemetryData(id = 1, data = glitch21, timestamp = 2_500L, parsing = null))
        assertEquals(61653L, afterGlitch.rawOdometer)
    }
}
