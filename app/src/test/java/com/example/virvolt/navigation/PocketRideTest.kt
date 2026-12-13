package com.example.virvolt.navigation

import com.example.virvolt.ble.B02nNavIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketRideTest {

    @Test
    fun tripAutoControl_startsAfterSustainedMovement_andRespectsCooldown() {
        val ctrl = TripAutoControl()

        // Pas de démarrage tant que la durée < 3 s
        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 12f, nowMs = 1_000L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 14f, nowMs = 3_500L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        // À 4_100 ms (>= 3 s), démarrage automatique
        assertEquals(
            TripAutoAction.AUTO_START,
            ctrl.evaluate(speedKmh = 15f, nowMs = 4_100L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )

        // Arrêt manuel -> cooldown 20 s
        ctrl.onManualStop(nowMs = 10_000L)
        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 15f, nowMs = 15_000L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 15f, nowMs = 25_000L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        // Après 30_000 ms, reprend le décompte normal
        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 15f, nowMs = 31_000L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        assertEquals(
            TripAutoAction.AUTO_START,
            ctrl.evaluate(speedKmh = 15f, nowMs = 34_500L, isRecording = false, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
    }

    @Test
    fun tripAutoControl_pausesAtTrafficLight_andResumesImmediately() {
        val ctrl = TripAutoControl()

        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 0.5f, nowMs = 1_000L, isRecording = true, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        assertEquals(
            TripAutoAction.NONE,
            ctrl.evaluate(speedKmh = 0.0f, nowMs = 5_000L, isRecording = true, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )
        assertEquals(
            TripAutoAction.AUTO_PAUSE,
            ctrl.evaluate(speedKmh = 0.0f, nowMs = 7_500L, isRecording = true, isPaused = false, autoStartEnabled = true, autoPauseEnabled = true)
        )

        // Reprise immédiate au démarrage (>= 2.0 km/h)
        assertEquals(
            TripAutoAction.AUTO_RESUME,
            ctrl.evaluate(speedKmh = 4.2f, nowMs = 8_000L, isRecording = true, isPaused = true, autoStartEnabled = true, autoPauseEnabled = true)
        )
    }

    @Test
    fun voiceGuidancePlanner_announcesTiersOncePerStep_andFormatsFrench() {
        val planner = VoiceGuidancePlanner()

        fun makeUpdate(step: Int, dist: Int, icon: Int = B02nNavIcon.RIGHT, instruction: String = "Tourner à droite sur Rue de la Paix", arrived: Boolean = false) =
            NavigationProjectionUpdate(
                currentStepIndex = step,
                curIconType = icon,
                curStepRetainDistance = dist,
                nextIconType = B02nNavIcon.STRAIGHT,
                nextStepDistance = 300,
                nextNextIconType = B02nNavIcon.ARRIVE,
                nextNextStepDistance = 500,
                pathRetainDistance = dist + 500,
                currentInstruction = instruction,
                nextInstruction = null,
                distanceFromRouteMeters = 2f,
                isOffRoute = false,
                arrived = arrived
            )

        val far = planner.onNavigationUpdate(makeUpdate(0, 240))
        assertNotNull(far)
        assertTrue(far!!.contains("250 mètres"))
        assertTrue(far.contains("tournez à droite"))
        // Pas de répétition dans le même palier
        assertNull(planner.onNavigationUpdate(makeUpdate(0, 210)))

        val near = planner.onNavigationUpdate(makeUpdate(0, 82))
        assertNotNull(near)
        assertTrue(near!!.contains("80 mètres"))
        assertNull(planner.onNavigationUpdate(makeUpdate(0, 65)))

        val now = planner.onNavigationUpdate(makeUpdate(0, 25))
        assertNotNull(now)
        assertTrue(now!!.startsWith("Maintenant, tournez à droite"))
        assertNull(planner.onNavigationUpdate(makeUpdate(0, 15)))

        val arrival = planner.onNavigationUpdate(makeUpdate(1, 5, icon = B02nNavIcon.ARRIVE, arrived = true))
        assertEquals("Vous êtes arrivé à destination.", arrival)
        assertNull(planner.onNavigationUpdate(makeUpdate(1, 3, icon = B02nNavIcon.ARRIVE, arrived = true)))
    }
}
