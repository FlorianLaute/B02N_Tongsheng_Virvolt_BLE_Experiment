package com.example.virvolt.navigation

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Échantillon horodaté d'un trajet (vitesse, niveau PAS, batterie %, altitude)
 * utilisé pour les courbes et la répartition du temps par niveau d'assistance.
 */
data class TripMetricSample(
    val elapsedSec: Long,
    val speedKmh: Float,
    val pasLevel: Int? = null,
    val batteryPercent: Int? = null,
    val altitudeM: Double? = null
)

object TripMetricsCodec {

    fun encodeSamples(samples: List<TripMetricSample>, maxSamples: Int = 360): String {
        if (samples.isEmpty()) return ""
        val sampled = downsample(samples, maxSamples)
        return sampled.joinToString("\n") { s ->
            val pasStr = s.pasLevel?.toString() ?: ""
            val batStr = s.batteryPercent?.toString() ?: ""
            val altStr = s.altitudeM?.let { String.format(Locale.US, "%.1f", it) } ?: ""
            String.format(Locale.US, "%d,%.1f,%s,%s,%s", s.elapsedSec, s.speedKmh, pasStr, batStr, altStr)
        }
    }

    fun decodeSamples(raw: String): List<TripMetricSample> {
        if (raw.isBlank()) return emptyList()
        val result = ArrayList<TripMetricSample>()
        raw.lineSequence().forEach { line ->
            val parts = line.trim().split(",")
            if (parts.size >= 2) {
                val sec = parts[0].toLongOrNull() ?: return@forEach
                val speed = parts[1].toFloatOrNull() ?: return@forEach
                val pas = parts.getOrNull(2)?.takeIf { it.isNotBlank() }?.toIntOrNull()
                val bat = parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.toIntOrNull()
                val alt = parts.getOrNull(4)?.takeIf { it.isNotBlank() }?.toDoubleOrNull()
                result.add(
                    TripMetricSample(
                        elapsedSec = sec,
                        speedKmh = speed,
                        pasLevel = pas,
                        batteryPercent = bat,
                        altitudeM = alt
                    )
                )
            }
        }
        return result
    }

    /**
     * Reconstruit des échantillons vitesse + altitude à partir des points GPS bruts
     * pour les trajets enregistrés avant l'ajout de metricsJson.
     */
    fun fallbackSamplesFromTrack(points: List<GpsPoint>): List<TripMetricSample> {
        if (points.size < 2) return emptyList()
        val startTs = points.first().timestampMs
        val result = ArrayList<TripMetricSample>(points.size)
        for (i in points.indices) {
            val pt = points[i]
            val elapsedSec = if (startTs > 0L && pt.timestampMs >= startTs) {
                (pt.timestampMs - startTs) / 1000L
            } else {
                (i * 5L)
            }
            val speedKmh = if (i > 0) {
                val prev = points[i - 1]
                val distM = RoutingService.haversineMeters(prev.latitude, prev.longitude, pt.latitude, pt.longitude)
                val dtSec = ((pt.timestampMs - prev.timestampMs) / 1000f).coerceAtLeast(1f)
                ((distM / dtSec) * 3.6f).coerceIn(0f, 65f)
            } else {
                0f
            }
            result.add(
                TripMetricSample(
                    elapsedSec = elapsedSec,
                    speedKmh = speedKmh,
                    altitudeM = pt.altitudeMeters
                )
            )
        }
        return result
    }

    /**
     * Calcule la répartition en pourcentage du temps passé à chaque niveau PAS (0..5+).
     */
    fun computePasDistributionPercent(samples: List<TripMetricSample>): Map<Int, Int> {
        val pasSamples = samples.mapNotNull { it.pasLevel }
        if (pasSamples.isEmpty()) return emptyMap()

        val counts = mutableMapOf<Int, Int>()
        pasSamples.forEach { pas ->
            counts[pas] = (counts[pas] ?: 0) + 1
        }
        val total = pasSamples.size.toFloat()
        return counts.toSortedMap().mapValues { (_, c) ->
            ((c / total) * 100f).roundToInt()
        }
    }

    private fun downsample(samples: List<TripMetricSample>, maxSamples: Int): List<TripMetricSample> {
        if (samples.size <= maxSamples || maxSamples < 2) return samples
        val result = ArrayList<TripMetricSample>(maxSamples)
        val step = (samples.size - 1).toDouble() / (maxSamples - 1).toDouble()
        for (i in 0 until maxSamples) {
            val idx = (i * step).toInt().coerceIn(0, samples.lastIndex)
            result.add(samples[idx])
        }
        return result
    }
}
