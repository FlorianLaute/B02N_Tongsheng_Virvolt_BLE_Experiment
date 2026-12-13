package com.example.virvolt.navigation

import com.example.virvolt.data.local.TripEntity
import kotlin.math.roundToInt

enum class BatteryCheckStatus {
    UNKNOWN,
    OK,
    TIGHT,
    INSUFFICIENT
}

data class RangeEstimate(
    val estimatedRangeKm: Float?,
    val consumptionPercentPerKm: Float,
    val calibratedFromTripsCount: Int
)

data class RouteBatteryAssessment(
    val status: BatteryCheckStatus,
    val estimatedPercentNeeded: Int,
    val remainingPercentAfterRoute: Int?,
    val summaryText: String
)

/**
 * Estime l'autonomie restante du VAE (en km) à partir du % batterie actuel,
 * du niveau PAS, du dénivelé positif (D+) et de l'historique réel de consommation.
 */
object BatteryRangeEstimator {

    /** Consommation nominale par défaut d'un VAE Virvolt 900 / Tongsheng (~62 km sur 100%) */
    private const val DEFAULT_PERCENT_PER_KM = 1.6f

    /** Coût batterie supplémentaire estimé par 100 m de dénivelé positif (D+) */
    private const val PERCENT_PER_100M_CLIMB = 0.85f

    fun estimateRemainingRange(
        batteryPercent: Int?,
        pasLevel: Int?,
        pastTrips: List<TripEntity>
    ): RangeEstimate {
        val validSamples = pastTrips.mapNotNull { trip ->
            val start = trip.startBatteryPercent
            val end = trip.endBatteryPercent
            if (trip.distanceKm >= 1.0f && start != null && end != null && start > end) {
                val usedPct = (start - end).toFloat()
                val rate = (usedPct / trip.distanceKm).coerceIn(0.4f, 6.0f)
                rate
            } else {
                null
            }
        }

        val baseRate = if (validSamples.isNotEmpty()) {
            validSamples.average().toFloat()
        } else {
            DEFAULT_PERCENT_PER_KM
        }

        // Ajustement doux selon le niveau d'assistance PAS actif
        val pasMultiplier = when (pasLevel) {
            0 -> 0.45f
            1 -> 0.75f
            2 -> 0.90f
            3 -> 1.00f
            4 -> 1.25f
            5 -> 1.50f
            else -> 1.00f
        }
        val effectiveRate = (baseRate * pasMultiplier).coerceIn(0.4f, 6.5f)
        val rangeKm = batteryPercent?.let { pct ->
            if (pct <= 0) 0f else (pct.toFloat() / effectiveRate)
        }

        return RangeEstimate(
            estimatedRangeKm = rangeKm,
            consumptionPercentPerKm = effectiveRate,
            calibratedFromTripsCount = validSamples.size
        )
    }

    fun assessRoute(
        route: CyclingRoute,
        batteryPercent: Int?,
        pasLevel: Int?,
        pastTrips: List<TripEntity>
    ): RouteBatteryAssessment {
        val estimate = estimateRemainingRange(batteryPercent, pasLevel, pastTrips)
        val distKm = route.totalDistanceMeters / 1000f
        val climbM = (route.elevationGainMeters ?: 0).coerceAtLeast(0)
        val neededPct = ((distKm * estimate.consumptionPercentPerKm) + (climbM / 100f * PERCENT_PER_100M_CLIMB))
            .roundToInt()
            .coerceAtLeast(1)

        if (batteryPercent == null) {
            return RouteBatteryAssessment(
                status = BatteryCheckStatus.UNKNOWN,
                estimatedPercentNeeded = neededPct,
                remainingPercentAfterRoute = null,
                summaryText = "Conso estimée : ~$neededPct% batterie (connecte le vélo pour vérifier l'autonomie)"
            )
        }

        val after = batteryPercent - neededPct
        return when {
            after < 5 -> RouteBatteryAssessment(
                status = BatteryCheckStatus.INSUFFICIENT,
                estimatedPercentNeeded = neededPct,
                remainingPercentAfterRoute = after.coerceAtLeast(0),
                summaryText = "Batterie insuffisante : ~$neededPct% requis (actuel $batteryPercent%) — baisse le PAS ou recharge"
            )
            after < 18 -> RouteBatteryAssessment(
                status = BatteryCheckStatus.TIGHT,
                estimatedPercentNeeded = neededPct,
                remainingPercentAfterRoute = after,
                summaryText = "Batterie juste : ~$neededPct% requis (il resterait ~$after% à l'arrivée)"
            )
            else -> RouteBatteryAssessment(
                status = BatteryCheckStatus.OK,
                estimatedPercentNeeded = neededPct,
                remainingPercentAfterRoute = after,
                summaryText = "Autonomie OK : ~$neededPct% requis (il resterait ~$after% à l'arrivée)"
            )
        }
    }
}
