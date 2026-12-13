package com.example.virvolt.models

import java.util.Calendar
import java.util.Date

/**
 * Données de télémétrie
 */
data class TelemetryData(
    val id: Int,
    val data: ByteArray,
    val timestamp: Long,
    val parsing: ParsingResult?
) {
    fun getSpeed(): Float {
        // Parsing simplifié
        return 0f
    }
    
    fun getVoltage(): Float {
        // Parsing simplifié
        return 0f
    }
    
    fun getCurrent(): Float {
        // Parsing simplifié
        return 0f
    }
    
    fun getDistance(): Long {
        // Parsing simplifié
        return 0L
    }
}
