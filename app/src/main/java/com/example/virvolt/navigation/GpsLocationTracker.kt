package com.example.virvolt.navigation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GpsPoint(
    val latitude: Double,
    val longitude: Double,
    val timestampMs: Long = System.currentTimeMillis(),
    val altitudeMeters: Double? = null
)

data class GpsTrackState(
    val isTracking: Boolean = false,
    val hasPermission: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeMeters: Double? = null,
    val gpsSpeedKmh: Float = 0f,
    val bearingDeg: Float = 0f,
    val accuracyMeters: Float? = null,
    val provider: String? = null,
    val lastFixTimeMs: Long = 0L,
    val isGpsReliableForTrack: Boolean = false,
    val gpsDistanceKm: Float = 0f,
    val trackPoints: List<GpsPoint> = emptyList(),
    val targetName: String? = null,
    val targetWaypoint: GpsPoint? = null,
    val distanceToTargetMeters: Float? = null,
    val bearingToTargetDeg: Float? = null,
    val statusText: String = "GPS inactif"
)

/**
 * Suivi GPS natif (LocationManager) avec arbitrage strict GPS satellite vs Réseau :
 * - NETWORK_PROVIDER ne sert qu'au centrage initial de la carte avant le premier fix GPS
 *   et est totalement ignoré dès que le GPS satellite fonctionne (plus aucun saut de 500 m).
 * - Seuls les fixes GPS satellites en direct (précision <= 25 m, vitesse plausible <= 90 km/h)
 *   alimentent le tracé GPX, la distance GPS et le lissage d'altitude.
 */
class GpsLocationTracker(private val context: Context) {

    companion object {
        private const val TAG = "GpsLocationTracker"
        private const val MIN_TIME_MS = 1000L
        private const val MIN_DISTANCE_M = 2f
        private const val MAX_TRACK_POINTS = 3000
    }

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private var lastDisplayLocation: Location? = null
    private var lastGoodGpsTimeMs: Long = 0L
    private var lastAcceptedTrackPoint: GpsPoint? = null
    private var smoothedAltitudeM: Double? = null

    private val _state = MutableStateFlow(GpsTrackState(hasPermission = hasLocationPermission()))
    val state: StateFlow<GpsTrackState> = _state.asStateFlow()

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location, isLiveFix = true)
        }

        override fun onProviderEnabled(provider: String) {
            _state.value = _state.value.copy(statusText = "GPS actif ($provider)")
        }

        override fun onProviderDisabled(provider: String) {
            if (provider == LocationManager.GPS_PROVIDER) {
                _state.value = _state.value.copy(statusText = "GPS satellite désactivé")
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
            // Compatibilité API < 29
        }
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun startTracking() {
        val permitted = hasLocationPermission()
        if (!permitted) {
            _state.value = _state.value.copy(
                hasPermission = false,
                isTracking = false,
                statusText = "Permission localisation requise"
            )
            return
        }

        val lm = locationManager
        if (lm == null) {
            _state.value = _state.value.copy(statusText = "LocationManager indisponible")
            return
        }

        if (_state.value.isTracking) return

        try {
            var started = false
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    MIN_TIME_MS,
                    MIN_DISTANCE_M,
                    listener,
                    Looper.getMainLooper()
                )
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
                    handleLocation(it, isLiveFix = false)
                }
                started = true
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                // Secours basse fréquence pour centrage carte uniquement (jamais enregistré dans le GPX)
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    5000L,
                    25f,
                    listener,
                    Looper.getMainLooper()
                )
                if (!started) {
                    lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let {
                        handleLocation(it, isLiveFix = false)
                    }
                }
                started = true
            }

            _state.value = _state.value.copy(
                hasPermission = true,
                isTracking = started,
                statusText = if (started) "En attente de signal GPS..." else "Active la localisation sur le téléphone"
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission localisation refusée", e)
            _state.value = _state.value.copy(
                hasPermission = false,
                isTracking = false,
                statusText = "Permission localisation refusée"
            )
        }
    }

    fun stopTracking() {
        try {
            locationManager?.removeUpdates(listener)
        } catch (e: SecurityException) {
            Log.w(TAG, "Erreur arrêt GPS", e)
        }
        _state.value = _state.value.copy(
            isTracking = false,
            gpsSpeedKmh = 0f,
            isGpsReliableForTrack = false,
            statusText = "GPS en pause"
        )
    }

    fun clearTrack() {
        lastAcceptedTrackPoint = null
        smoothedAltitudeM = null
        _state.value = _state.value.copy(
            gpsDistanceKm = 0f,
            trackPoints = emptyList()
        )
    }

    fun setTargetWaypoint(name: String, latitude: Double, longitude: Double) {
        val waypoint = GpsPoint(latitude, longitude)
        val currentLoc = lastDisplayLocation
        val (dist, bearing) = computeGuidance(currentLoc, waypoint)
        _state.value = _state.value.copy(
            targetName = name,
            targetWaypoint = waypoint,
            distanceToTargetMeters = dist,
            bearingToTargetDeg = bearing
        )
    }

    fun clearTargetWaypoint() {
        _state.value = _state.value.copy(
            targetName = null,
            targetWaypoint = null,
            distanceToTargetMeters = null,
            bearingToTargetDeg = null
        )
    }

    private fun handleLocation(location: Location, isLiveFix: Boolean) {
        val provider = location.provider ?: ""
        val fixTimeMs = if (location.time > 0L) location.time else System.currentTimeMillis()
        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        val verticalAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy()) {
            location.verticalAccuracyMeters
        } else {
            null
        }
        val rawAltitude = if (location.hasAltitude() && GpsFixFilter.isSatelliteProvider(provider)) {
            location.altitude
        } else {
            null
        }

        val candidate = GpsFixCandidate(
            provider = provider,
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMeters = accuracy,
            altitudeMeters = rawAltitude,
            verticalAccuracyMeters = verticalAcc,
            speedMps = if (location.hasSpeed()) location.speed else null,
            bearingDeg = if (location.hasBearing()) location.bearing else null,
            timeMs = fixTimeMs,
            isLiveFix = isLiveFix
        )

        // Ignorer NETWORK_PROVIDER dès qu'un fix GPS satellite récent existe
        if (!GpsFixFilter.shouldAcceptForDisplay(candidate, lastGoodGpsTimeMs)) {
            return
        }

        val isSatellite = GpsFixFilter.isSatelliteProvider(provider)
        if (isSatellite && isLiveFix && (accuracy == null || accuracy <= 35f)) {
            lastGoodGpsTimeMs = fixTimeMs
        }

        lastDisplayLocation = location

        // Lissage EMA de l'altitude GPS satellite uniquement
        if (isSatellite && isLiveFix && rawAltitude != null) {
            smoothedAltitudeM = GpsFixFilter.smoothAltitude(
                previousSmoothed = smoothedAltitudeM,
                rawAltitude = rawAltitude,
                horizontalAccuracyMeters = accuracy,
                verticalAccuracyMeters = verticalAcc
            )
        }

        val current = _state.value
        val reliableForTrack = isLiveFix &&
            isSatellite &&
            accuracy != null &&
            accuracy in 0.1f..GpsFixFilter.MAX_TRACK_ACCURACY_METERS

        var addedKm = 0f
        var nextPoints = current.trackPoints

        if (GpsFixFilter.shouldAcceptForTrack(candidate, lastAcceptedTrackPoint)) {
            val prevTrackPt = lastAcceptedTrackPoint
            val newPt = GpsPoint(
                latitude = location.latitude,
                longitude = location.longitude,
                timestampMs = fixTimeMs,
                altitudeMeters = smoothedAltitudeM
            )
            if (prevTrackPt != null) {
                val deltaM = RoutingService.haversineMeters(
                    prevTrackPt.latitude,
                    prevTrackPt.longitude,
                    newPt.latitude,
                    newPt.longitude
                )
                addedKm = deltaM / 1000f
            }
            lastAcceptedTrackPoint = newPt
            nextPoints = (current.trackPoints + newPt).takeLast(MAX_TRACK_POINTS)
        }

        // Vitesse GPS uniquement à partir de fixes satellites fiables en direct
        val liveGpsSpeedKmh = if (reliableForTrack && location.hasSpeed()) {
            val kmh = location.speed * 3.6f
            if (kmh < 0.8f || kmh > 90f) 0f else kmh
        } else {
            0f
        }

        val (distToTarget, bearingToTarget) = computeGuidance(location, current.targetWaypoint)
        val sourceLabel = if (isSatellite) "GPS" else "Réseau"

        _state.value = current.copy(
            hasPermission = true,
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeMeters = smoothedAltitudeM ?: current.altitudeMeters,
            gpsSpeedKmh = liveGpsSpeedKmh,
            bearingDeg = if (isSatellite && location.hasBearing()) location.bearing else current.bearingDeg,
            accuracyMeters = accuracy,
            provider = provider,
            lastFixTimeMs = fixTimeMs,
            isGpsReliableForTrack = reliableForTrack,
            gpsDistanceKm = current.gpsDistanceKm + addedKm,
            trackPoints = nextPoints,
            distanceToTargetMeters = distToTarget,
            bearingToTargetDeg = bearingToTarget,
            statusText = "Fix $sourceLabel (±${accuracy?.toInt() ?: "?"} m)"
        )
    }

    private fun computeGuidance(current: Location?, waypoint: GpsPoint?): Pair<Float?, Float?> {
        if (current == null || waypoint == null) return Pair(null, null)
        val targetLoc = Location("target").apply {
            latitude = waypoint.latitude
            longitude = waypoint.longitude
        }
        val distance = current.distanceTo(targetLoc)
        val rawBearing = current.bearingTo(targetLoc)
        val normalizedBearing = (rawBearing + 360f) % 360f
        return Pair(distance, normalizedBearing)
    }
}
