package com.example.virvolt.navigation

import kotlin.math.abs

/**
 * Représentation pure (indépendante d'Android) d'un fix GPS entrant pour le filtrage
 * anti-sauts, l'arbitrage GPS vs Réseau et le lissage d'altitude.
 */
data class GpsFixCandidate(
    val provider: String,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val altitudeMeters: Double?,
    val verticalAccuracyMeters: Float?,
    val speedMps: Float?,
    val bearingDeg: Float?,
    val timeMs: Long,
    val isLiveFix: Boolean = true
)

object GpsFixFilter {

    /** Durée pendant laquelle un fix GPS satellite récent bloque totalement NETWORK_PROVIDER */
    const val GPS_PRIORITY_WINDOW_MS = 20_000L

    /** Précision horizontale maximale acceptée pour enregistrer un point de trace GPX */
    const val MAX_TRACK_ACCURACY_METERS = 25f

    /** Vitesse maximale plausible sur un VAE (90 km/h = 25 m/s) pour rejeter les sauts aberrants */
    const val MAX_PLAUSIBLE_SPEED_MPS = 25.0

    /** Distance minimale entre deux points consécutifs de la trace pour éviter le bruit statique */
    const val MIN_TRACK_STEP_METERS = 3.0f

    /** Coefficient EMA pour lisser le bruit vertical GPS (0.25 = lissage doux sans retard excessif) */
    private const val ALTITUDE_EMA_ALPHA = 0.25

    fun isSatelliteProvider(provider: String): Boolean {
        return provider.equals("gps", ignoreCase = true) ||
            provider.equals("fused", ignoreCase = true)
    }

    /**
     * Détermine si un fix peut mettre à jour la position affichée sur la carte.
     * Un fix NETWORK_PROVIDER est ignoré dès que le GPS satellite fonctionne, afin de ne jamais
     * faire sauter le curseur ou déclencher de faux hors-route.
     */
    fun shouldAcceptForDisplay(candidate: GpsFixCandidate, lastGoodGpsTimeMs: Long): Boolean {
        if (isSatelliteProvider(candidate.provider)) {
            val acc = candidate.accuracyMeters
            return acc == null || acc <= 80f
        }
        // Fournisseur réseau/Wi-Fi : uniquement en secours (avant le premier fix GPS ou perte > 20 s)
        val gpsRecentlyActive = lastGoodGpsTimeMs > 0L &&
            (candidate.timeMs - lastGoodGpsTimeMs) < GPS_PRIORITY_WINDOW_MS
        if (gpsRecentlyActive) return false
        val acc = candidate.accuracyMeters
        return acc == null || acc <= 150f
    }

    /**
     * Filtre strict pour l'enregistrement de trace GPX et le calcul de distance GPS :
     * - Uniquement GPS satellite / fused en direct (jamais NETWORK_PROVIDER ni getLastKnownLocation)
     * - Précision <= 25 m
     * - Rejet des micro-dérives statiques et des sauts de téléportation (> 90 km/h)
     */
    fun shouldAcceptForTrack(candidate: GpsFixCandidate, lastAccepted: GpsPoint?): Boolean {
        if (!candidate.isLiveFix) return false
        if (!isSatelliteProvider(candidate.provider)) return false

        val acc = candidate.accuracyMeters ?: return false
        if (acc <= 0f || acc > MAX_TRACK_ACCURACY_METERS) return false

        if (lastAccepted == null) return true

        // Rejeter les fixes dupliqués ou hors ordre chronologique
        if (candidate.timeMs <= lastAccepted.timestampMs) return false

        val distM = RoutingService.haversineMeters(
            lastAccepted.latitude,
            lastAccepted.longitude,
            candidate.latitude,
            candidate.longitude
        )

        val minStep = maxOf(MIN_TRACK_STEP_METERS, if (acc > 10f) acc * 0.4f else MIN_TRACK_STEP_METERS)
        if (distM < minStep) return false

        val dtSec = ((candidate.timeMs - lastAccepted.timestampMs) / 1000.0).coerceAtLeast(0.5)
        val impliedSpeedMps = distM / dtSec

        // Rejeter tout saut physiquement impossible à vélo (> 90 km/h)
        if (impliedSpeedMps > MAX_PLAUSIBLE_SPEED_MPS) return false

        // Sur intervalle très court (<= 4 s), rejeter tout saut > 100 m
        if (dtSec <= 4.0 && distM > 100f) return false

        return true
    }

    /**
     * Lisse l'altitude GPS (filtre EMA + rejet des pics verticaux aberrants) pour éviter
     * les dénivelés D+ gonflés par le bruit vertical GPS.
     */
    fun smoothAltitude(
        previousSmoothed: Double?,
        rawAltitude: Double?,
        horizontalAccuracyMeters: Float?,
        verticalAccuracyMeters: Float?
    ): Double? {
        if (rawAltitude == null || rawAltitude.isNaN() || rawAltitude.isInfinite()) {
            return previousSmoothed
        }
        if (horizontalAccuracyMeters != null && horizontalAccuracyMeters > 20f) {
            return previousSmoothed
        }
        if (verticalAccuracyMeters != null && verticalAccuracyMeters > 25f) {
            return previousSmoothed
        }
        if (previousSmoothed == null) {
            return rawAltitude
        }
        // Rejeter un pic vertical brutal > 15 m en un seul échantillon
        if (abs(rawAltitude - previousSmoothed) > 15.0) {
            return previousSmoothed
        }
        return previousSmoothed + ALTITUDE_EMA_ALPHA * (rawAltitude - previousSmoothed)
    }
}
