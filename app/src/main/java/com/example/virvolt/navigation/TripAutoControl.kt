package com.example.virvolt.navigation

enum class TripAutoAction {
    NONE,
    AUTO_START,
    AUTO_PAUSE,
    AUTO_RESUME
}

/**
 * Automate pur (testable unitairement) qui pilote le démarrage automatique et la pause
 * automatique aux feux rouges d'un trajet vélo.
 */
class TripAutoControl(
    private val startSpeedThresholdKmh: Float = 2.5f,
    private val startSustainMs: Long = 3_000L,
    private val pauseSpeedThresholdKmh: Float = 1.2f,
    private val pauseSustainMs: Long = 6_000L,
    private val resumeSpeedThresholdKmh: Float = 2.0f,
    private val manualStopCooldownMs: Long = 20_000L
) {
    private var movingSinceMs: Long? = null
    private var stoppedSinceMs: Long? = null
    private var cooldownUntilMs: Long = 0L

    fun onManualStop(nowMs: Long) {
        movingSinceMs = null
        stoppedSinceMs = null
        cooldownUntilMs = nowMs + manualStopCooldownMs
    }

    fun resetTimers() {
        movingSinceMs = null
        stoppedSinceMs = null
    }

    fun evaluate(
        speedKmh: Float,
        nowMs: Long,
        isRecording: Boolean,
        isPaused: Boolean,
        autoStartEnabled: Boolean,
        autoPauseEnabled: Boolean,
        speedReliable: Boolean = true
    ): TripAutoAction {
        if (!isRecording) {
            stoppedSinceMs = null
            if (!autoStartEnabled || !speedReliable || nowMs < cooldownUntilMs) {
                movingSinceMs = null
                return TripAutoAction.NONE
            }
            if (speedKmh >= startSpeedThresholdKmh) {
                val since = movingSinceMs ?: nowMs.also { movingSinceMs = it }
                if (nowMs - since >= startSustainMs) {
                    movingSinceMs = null
                    return TripAutoAction.AUTO_START
                }
            } else {
                movingSinceMs = null
            }
            return TripAutoAction.NONE
        }

        // Trajet en cours
        movingSinceMs = null

        if (!autoPauseEnabled) {
            stoppedSinceMs = null
            return if (isPaused) TripAutoAction.AUTO_RESUME else TripAutoAction.NONE
        }

        if (!isPaused) {
            if (speedKmh < pauseSpeedThresholdKmh) {
                val since = stoppedSinceMs ?: nowMs.also { stoppedSinceMs = it }
                if (nowMs - since >= pauseSustainMs) {
                    stoppedSinceMs = null
                    return TripAutoAction.AUTO_PAUSE
                }
            } else {
                stoppedSinceMs = null
            }
        } else {
            stoppedSinceMs = null
            if (speedReliable && speedKmh >= resumeSpeedThresholdKmh) {
                return TripAutoAction.AUTO_RESUME
            }
        }

        return TripAutoAction.NONE
    }
}
