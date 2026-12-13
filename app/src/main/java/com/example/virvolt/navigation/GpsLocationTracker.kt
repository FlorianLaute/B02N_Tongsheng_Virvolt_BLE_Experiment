package com.example.virvolt.navigation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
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
    val gpsDistanceKm: Float = 0f,
    val trackPoints: List<GpsPoint> = emptyList(),
    val targetName: String? = null,
    val targetWaypoint: GpsPoint? = null,
    val distanceToTargetMeters: Float? = null,
    val bearingToTargetDeg: Float? = null,
    val statusText: String = "GPS inactif"
)

/**
 * Suivi GPS natif (LocationManager) pour carte/tracé local, vitesse GPS et guidage vers point cible.
 */
class GpsLocationTracker(private val context: Context) {

    companion object {
        private const val TAG = "GpsLocationTracker"
        private const val MIN_TIME_MS = 1000L
        private const val MIN_DISTANCE_M = 2f
        private const val MAX_TRACK_POINTS = 1000
    }

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private var lastLocation: Location? = null

    private val _state = MutableStateFlow(GpsTrackState(hasPermission = hasLocationPermission()))
    val state: StateFlow<GpsTrackState> = _state.asStateFlow()

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location)
        }

        override fun onProviderEnabled(provider: String) {
            _state.value = _state.value.copy(statusText = "GPS actif ($provider)")
        }

        override fun onProviderDisabled(provider: String) {
            _state.value = _state.value.copy(statusText = "Fournisseur désactivé ($provider)")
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
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { handleLocation(it, countDistance = false) }
                started = true
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    MIN_TIME_MS * 2,
                    MIN_DISTANCE_M * 2,
                    listener,
                    Looper.getMainLooper()
                )
                if (!started) {
                    lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let {
                        handleLocation(it, countDistance = false)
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
            statusText = "GPS en pause"
        )
    }

    fun clearTrack() {
        lastLocation = null
        _state.value = _state.value.copy(
            gpsDistanceKm = 0f,
            trackPoints = emptyList()
        )
    }

    fun setTargetWaypoint(name: String, latitude: Double, longitude: Double) {
        val waypoint = GpsPoint(latitude, longitude)
        val currentLoc = lastLocation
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

    private fun handleLocation(location: Location, countDistance: Boolean = true) {
        val prev = lastLocation
        var addedKm = 0f
        if (countDistance && prev != null) {
            val deltaM = prev.distanceTo(location)
            // Filtrer le bruit GPS statique (< 2m) et les sauts aberrants (> 200m/s)
            if (deltaM in 2f..200f) {
                addedKm = deltaM / 1000f
            }
        }
        lastLocation = location

        val current = _state.value
        val nextAlt = if (location.hasAltitude()) location.altitude else current.altitudeMeters
        val nextPoints = (current.trackPoints + GpsPoint(
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeMeters = nextAlt
        )).takeLast(MAX_TRACK_POINTS)

        val (distToTarget, bearingToTarget) = computeGuidance(location, current.targetWaypoint)

        _state.value = current.copy(
            hasPermission = true,
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeMeters = if (location.hasAltitude()) location.altitude else current.altitudeMeters,
            gpsSpeedKmh = if (countDistance && location.hasSpeed()) {
                val kmh = location.speed * 3.6f
                if (kmh < 0.8f) 0f else kmh
            } else {
                0f
            },
            bearingDeg = if (location.hasBearing()) location.bearing else current.bearingDeg,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            gpsDistanceKm = current.gpsDistanceKm + addedKm,
            trackPoints = nextPoints,
            distanceToTargetMeters = distToTarget,
            bearingToTargetDeg = bearingToTarget,
            statusText = "Fix GPS (±${location.accuracy.toInt()} m)"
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
