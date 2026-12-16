package com.example.virvolt.ble

import com.example.virvolt.models.TelemetryData
import com.example.virvolt.navigation.GpsPoint
import com.example.virvolt.navigation.RoutingService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BfiotProtocolTest {

    @Test
    fun `telemetry decoder parses captured id=9 riding time block`() {
        val decoder = TelemetryDecoder(odoScaleFactor = 0.01f, tripScaleFactor = 0.01f)
        // Exemple capturé réel : cd b8 00 00 ... -> 47309 s (13h 08m 29s de roulage total)
        val payloadId9 = byteArrayOf(
            0xCD.toByte(), 0xB8.toByte(), 0x00, 0x00,
            0xB3.toByte(), 0x07, 0x26, 0x02,
            0x18, 0x01, 0x19, 0x00,
            0x44, 0x00, 0x01, 0x05
        )

        val decoded = decoder.onTelemetry(TelemetryData(id = 9, data = payloadId9, timestamp = 1000L, parsing = null))

        assertEquals(47309L, decoded.totalRidingTimeSec)
        assertEquals(1, decoded.totalFramesReceived)
        assertTrue(decoded.records[9]!!.changedIndices.isEmpty())
    }

    @Test
    fun `telemetry decoder parses confirmed id=1 fields (TRIP, ODO, speed, PAS, light) and tracks byte diffs`() {
        val decoder = TelemetryDecoder(odoScaleFactor = 0.01f, tripScaleFactor = 0.01f)
        // Capture 1 : TRIP = 25911 (259.11 km), ODO = 13131964 (0x00C860BC)
        val capture1 = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x05, 0x64,
            0x02, 0x9A.toByte(), 0x00, 0x37, 0x65, 0x00, 0x00, 0xBC.toByte(),
            0x60, 0xC8.toByte(), 0x00, 0x00, 0x00
        )
        // Capture 2 : TRIP = 33318 (+7407 = +74.07 km), ODO = 13139371 (+7407 = +74.07 km)
        val standstill = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x05, 0x64,
            0x02, 0x00, 0x00, 0x26, 0x82.toByte(), 0x00, 0x00, 0xAB.toByte(),
            0x7D, 0xC8.toByte(), 0x00, 0x00, 0x00
        )

        val c1 = decoder.onTelemetry(TelemetryData(id = 1, data = capture1, timestamp = 1000L, parsing = null))
        assertEquals(25911L, c1.rawTripCounter)
        assertEquals(13131964L, c1.rawOdometer)

        val first = decoder.onTelemetry(TelemetryData(id = 1, data = standstill, timestamp = 10_000L, parsing = null))
        assertEquals(0.0f, first.speedKmh, 0.01f)
        assertFalse(first.headlightOn!!)
        assertEquals(1, first.pasLevel)
        assertEquals(5, first.maxPasLevel)
        assertEquals(100, first.batteryPercent)
        assertEquals(33318L, first.rawTripCounter)
        assertEquals(333.18f, first.tripKm!!, 0.01f)
        assertEquals(13139371L, first.rawOdometer)
        // Vérifie que TRIP et ODO ont progressé exactement du même delta (+7407 = +74.07 km)
        assertEquals(7407L, first.rawTripCounter!! - c1.rawTripCounter!!)
        assertEquals(7407L, first.rawOdometer!! - c1.rawOdometer!!)

        // Simuler phare ON (idx 4), PAS 3 (idx 5), vitesse 15.4 km/h (idx 9..10 = 9A 00 = 154)
        val moving = standstill.copyOf()
        moving[4] = 0x01
        moving[5] = 0x03
        moving[9] = 0x9A.toByte()
        moving[10] = 0x00

        val second = decoder.onTelemetry(TelemetryData(id = 1, data = moving, timestamp = 12_000L, parsing = null))
        assertTrue(second.headlightOn!!)
        assertEquals(3, second.pasLevel)
        assertEquals(15.4f, second.speedKmh, 0.01f)
        assertEquals(setOf(4, 5, 9), second.records[1]!!.changedIndices)
        assertEquals(3, second.records[1]!!.updateCount)
    }

    @Test
    fun `checksum matches confirmed BFIOT frames from protocol doc`() {
        val challengeBody = byteArrayOf(0x01, 0x11, 0x10, 0x01, 0x00, 0x04)
        assertEquals(0xFFD8, computeBfiotChecksum(challengeBody))

        val enableReportBody = byteArrayOf(0x01, 0x11, 0x10, 0x02, 0x32, 0x01)
        assertEquals(0xFFA8, computeBfiotChecksum(enableReportBody))
    }

    @Test
    fun `navigation projection frames match reverse-engineered LO3_m and LD2_N6 protocol`() {
        // Icon mapping (LD2/N6.a)
        assertEquals(1, B02nNavIcon.fromModifier("straight"))
        assertEquals(2, B02nNavIcon.fromModifier("left"))
        assertEquals(3, B02nNavIcon.fromModifier("right"))
        assertEquals(4, B02nNavIcon.fromModifier("slight left"))
        assertEquals(5, B02nNavIcon.fromModifier("slight right"))
        assertEquals(6, B02nNavIcon.fromModifier("sharp left"))
        assertEquals(7, B02nNavIcon.fromModifier("sharp right"))
        assertEquals(8, B02nNavIcon.fromModifier("uturn"))
        assertEquals(10, B02nNavIcon.fromModifier("COMPLETE"))

        // START frame : 55 AA 02 11 F1 03 00 01 01 <CS>
        val startFrame = B02nNavigationProtocol.buildFrame(B02nNavigationProtocol.buildStartPayload(1))
        assertEquals(11, startFrame.size)
        assertEquals(0x55.toByte(), startFrame[0])
        assertEquals(0xAA.toByte(), startFrame[1])
        assertEquals(0x02.toByte(), startFrame[2])
        assertEquals(0x11.toByte(), startFrame[3])
        assertEquals(0xF1.toByte(), startFrame[4])
        assertEquals(0x03.toByte(), startFrame[5])
        assertEquals(0x00.toByte(), startFrame[6])
        assertEquals(0x01.toByte(), startFrame[7])
        assertEquals(0x01.toByte(), startFrame[8])

        // UPDATE frame : 18 bytes payload -> 27 bytes total
        val updatePayload = B02nNavigationProtocol.buildUpdatePayload(
            seq = 2,
            curStepRetainDistanceM = 150,
            curIconType = B02nNavIcon.RIGHT,
            nextStepDistanceM = 400,
            nextIconType = B02nNavIcon.LEFT,
            nextNextStepDistanceM = 650,
            nextNextIconType = B02nNavIcon.ARRIVE,
            pathRetainDistanceM = 1200
        )
        assertEquals(18, updatePayload.size)
        assertEquals(2.toByte(), updatePayload[0])
        assertEquals(2.toByte(), updatePayload[1])
        assertEquals(150.toByte(), updatePayload[2])
        assertEquals(0.toByte(), updatePayload[3])
        assertEquals(0.toByte(), updatePayload[4])
        assertEquals(B02nNavIcon.RIGHT.toByte(), updatePayload[5])
        assertEquals(B02nNavIcon.LEFT.toByte(), updatePayload[9])
        assertEquals(B02nNavIcon.ARRIVE.toByte(), updatePayload[13])
        assertEquals(1200L, TelemetryDecoder.readU32Le(updatePayload, 14))

        val updateFrame = B02nNavigationProtocol.buildFrame(updatePayload)
        assertEquals(27, updateFrame.size)
        assertEquals(18.toByte(), updateFrame[2])
        assertEquals(0xF1.toByte(), updateFrame[4])
        assertEquals(0x03.toByte(), updateFrame[5])

        // STOP frame : payload [seq, 3]
        val stopFrame = B02nNavigationProtocol.buildFrame(B02nNavigationProtocol.buildStopPayload(3))
        assertEquals(11, stopFrame.size)
        assertEquals(3.toByte(), stopFrame[7])
        assertEquals(3.toByte(), stopFrame[8])
    }

    @Test
    fun `bike qr parser extracts MAC from standard, compact, URL, and JSON formats`() {
        assertEquals("AA:BB:CC:DD:EE:FF", BikeQrParser.parse("aa:bb:cc:dd:ee:ff")?.macAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", BikeQrParser.parse("AA-BB-CC-DD-EE-FF")?.macAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", BikeQrParser.parse("AABBCCDDEEFF")?.macAddress)
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            BikeQrParser.parse("https://example.invalid/bind?mac=aabbccddeeff&name=VIRVOLT")?.macAddress
        )
        assertEquals(
            "11:22:33:44:55:66",
            BikeQrParser.parse("""{"mac":"11:22:33:44:55:66","model":"B02N"}""")?.macAddress
        )
        assertEquals(null, BikeQrParser.parse("hello world"))
    }

    @Test
    fun `valhalla maneuver mapping, polyline6 decoding, and off-route distance work`() {
        assertEquals(B02nNavIcon.LEFT, B02nNavIcon.fromValhallaType(15))
        assertEquals(B02nNavIcon.RIGHT, B02nNavIcon.fromValhallaType(10))
        assertEquals(B02nNavIcon.SLIGHT_LEFT, B02nNavIcon.fromValhallaType(16))
        assertEquals(B02nNavIcon.SLIGHT_RIGHT, B02nNavIcon.fromValhallaType(9))
        assertEquals(B02nNavIcon.UTURN, B02nNavIcon.fromValhallaType(12))
        assertEquals(B02nNavIcon.ARRIVE, B02nNavIcon.fromValhallaType(4))

        // Polyligne simple 2 points (~500m plein nord)
        val routeGeom = listOf(
            GpsPoint(48.8566, 2.3522),
            GpsPoint(48.8611, 2.3522)
        )
        // Sur l'axe exact -> ~0 m
        val onRouteDist = RoutingService.distanceToRouteMeters(48.8588, 2.3522, routeGeom)
        assertTrue("Expected < 2m on route, got $onRouteDist", onRouteDist < 2f)

        // Décalé de ~100 m à l'est -> > 45 m (hors route)
        val offRouteDist = RoutingService.distanceToRouteMeters(48.8588, 2.3536, routeGeom)
        assertTrue("Expected > 80m off route, got $offRouteDist", offRouteDist > 80f)
    }

    private fun computeBfiotChecksum(body: ByteArray): Int {
        var sum = 0
        for (b in body) {
            sum += b.toInt() and 0xFF
        }
        return 0xFFFF xor (sum and 0xFFFF)
    }
}
