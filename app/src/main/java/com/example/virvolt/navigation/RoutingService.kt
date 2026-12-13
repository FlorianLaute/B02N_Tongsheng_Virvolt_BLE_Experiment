package com.example.virvolt.navigation

import android.location.Location
import android.util.Log
import com.example.virvolt.ble.B02nNavIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class PlaceSuggestion(
    val displayName: String,
    val shortName: String,
    val latitude: Double,
    val longitude: Double
)

data class RouteStep(
    val distanceMeters: Int,
    val roadName: String,
    val maneuverType: String,
    val maneuverModifier: String,
    val iconCode: Int,
    val maneuverPoint: GpsPoint
) {
    fun humanInstruction(): String {
        val action = when (iconCode) {
            B02nNavIcon.STRAIGHT -> "Continuer tout droit"
            B02nNavIcon.LEFT -> "Tourner à gauche"
            B02nNavIcon.RIGHT -> "Tourner à droite"
            B02nNavIcon.SLIGHT_LEFT -> "Serrer légèrement à gauche"
            B02nNavIcon.SLIGHT_RIGHT -> "Serrer légèrement à droite"
            B02nNavIcon.SHARP_LEFT -> "Tourner fortement à gauche"
            B02nNavIcon.SHARP_RIGHT -> "Tourner fortement à droite"
            B02nNavIcon.UTURN -> "Faire demi-tour"
            B02nNavIcon.ARRIVE -> "Arrivée à destination"
            else -> "Suivre l'itinéraire"
        }
        return if (roadName.isNotBlank() && iconCode != B02nNavIcon.ARRIVE) {
            "$action sur $roadName"
        } else {
            action
        }
    }
}

data class CyclingRoute(
    val destinationName: String,
    val destinationPoint: GpsPoint,
    val totalDistanceMeters: Int,
    val totalDurationSeconds: Int,
    val geometry: List<GpsPoint>,
    val steps: List<RouteStep>
)

data class NavigationProjectionUpdate(
    val currentStepIndex: Int,
    val curIconType: Int,
    val curStepRetainDistance: Int,
    val nextIconType: Int,
    val nextStepDistance: Int,
    val nextNextIconType: Int,
    val nextNextStepDistance: Int,
    val pathRetainDistance: Int,
    val currentInstruction: String,
    val nextInstruction: String?,
    val arrived: Boolean
)

/**
 * Service gratuit de recherche d'adresse (OpenStreetMap Nominatim) et de calcul d'itinéraire vélo
 * étape par étape (OSRM Cycling) — aucune clé API payante requise.
 */
object RoutingService {

    private const val TAG = "RoutingService"
    private const val USER_AGENT = "Virvolt900B02N-Android/1.0 (open-source ebike app)"
    private const val TIMEOUT_MS = 10_000

    /**
     * Recherche d'adresses / lieux via OpenStreetMap Nominatim
     */
    suspend fun searchAddress(query: String): Result<List<PlaceSuggestion>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            return@withContext Result.success(emptyList())
        }

        try {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = "https://nominatim.openstreetmap.org/search?format=json&limit=5&addressdetails=1&q=$encoded"
            val body = httpGet(url)
            val arr = JSONArray(body)
            val results = mutableListOf<PlaceSuggestion>()

            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val displayName = obj.optString("display_name", trimmed)
                val lat = obj.optString("lat").toDoubleOrNull() ?: continue
                val lon = obj.optString("lon").toDoubleOrNull() ?: continue
                val shortName = displayName.split(",").take(2).joinToString(",").trim()
                results.add(
                    PlaceSuggestion(
                        displayName = displayName,
                        shortName = shortName.ifBlank { displayName },
                        latitude = lat,
                        longitude = lon
                    )
                )
            }
            Result.success(results)
        } catch (e: Exception) {
            Log.e(TAG, "Erreur géocodage Nominatim", e)
            Result.failure(e)
        }
    }

    /**
     * Calcule un itinéraire vélo étape par étape entre deux coordonnées GPS (OSRM Cycling gratuit)
     */
    suspend fun fetchCyclingRoute(
        fromLat: Double,
        fromLon: Double,
        destination: PlaceSuggestion
    ): Result<CyclingRoute> = withContext(Dispatchers.IO) {
        val coords = String.format(
            Locale.US,
            "%.6f,%.6f;%.6f,%.6f",
            fromLon, fromLat,
            destination.longitude, destination.latitude
        )

        val endpoints = listOf(
            "https://routing.openstreetmap.de/routed-bike/route/v1/cycling/$coords?overview=full&geometries=geojson&steps=true",
            "https://router.project-osrm.org/route/v1/cycling/$coords?overview=full&geometries=geojson&steps=true"
        )

        var lastError: Exception? = null
        for (url in endpoints) {
            try {
                val body = httpGet(url)
                val parsed = parseOsrmResponse(body, destination)
                if (parsed != null) {
                    return@withContext Result.success(parsed)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Échec endpoint OSRM ($url): ${e.message}")
                lastError = e
            }
        }

        Result.failure(lastError ?: IllegalStateException("Impossible de calculer l'itinéraire vélo"))
    }

    internal fun parseOsrmResponse(jsonText: String, destination: PlaceSuggestion): CyclingRoute? {
        val root = JSONObject(jsonText)
        if (root.optString("code") != "Ok") return null

        val routes = root.optJSONArray("routes") ?: return null
        if (routes.length() == 0) return null

        val route = routes.getJSONObject(0)
        val totalDistance = route.optDouble("distance", 0.0).toInt()
        val totalDuration = route.optDouble("duration", 0.0).toInt()

        // Polyligne complète de la route
        val geometryPoints = mutableListOf<GpsPoint>()
        val geom = route.optJSONObject("geometry")
        val coordArray = geom?.optJSONArray("coordinates")
        if (coordArray != null) {
            for (i in 0 until coordArray.length()) {
                val pair = coordArray.getJSONArray(i)
                if (pair.length() >= 2) {
                    val lon = pair.getDouble(0)
                    val lat = pair.getDouble(1)
                    geometryPoints.add(GpsPoint(latitude = lat, longitude = lon))
                }
            }
        }

        // Étapes turn-by-turn
        val stepsList = mutableListOf<RouteStep>()
        val legs = route.optJSONArray("legs")
        if (legs != null) {
            for (l in 0 until legs.length()) {
                val leg = legs.getJSONObject(l)
                val steps = leg.optJSONArray("steps") ?: continue
                for (s in 0 until steps.length()) {
                    val stepObj = steps.getJSONObject(s)
                    val dist = stepObj.optDouble("distance", 0.0).toInt()
                    val name = stepObj.optString("name", "")
                    val maneuver = stepObj.optJSONObject("maneuver") ?: continue
                    val type = maneuver.optString("type", "")
                    val modifier = maneuver.optString("modifier", "")
                    val loc = maneuver.optJSONArray("location")
                    val mLon = loc?.optDouble(0, destination.longitude) ?: destination.longitude
                    val mLat = loc?.optDouble(1, destination.latitude) ?: destination.latitude

                    val iconCode = B02nNavIcon.fromOsrmManeuver(type = type, modifier = modifier)
                    stepsList.add(
                        RouteStep(
                            distanceMeters = dist,
                            roadName = name,
                            maneuverType = type,
                            maneuverModifier = modifier,
                            iconCode = iconCode,
                            maneuverPoint = GpsPoint(latitude = mLat, longitude = mLon)
                        )
                    )
                }
            }
        }

        if (stepsList.isEmpty()) return null

        return CyclingRoute(
            destinationName = destination.shortName,
            destinationPoint = GpsPoint(destination.latitude, destination.longitude),
            totalDistanceMeters = totalDistance,
            totalDurationSeconds = totalDuration,
            geometry = geometryPoints,
            steps = stepsList
        )
    }

    /**
     * Calcule la progression courante sur l'itinéraire et prépare les 3 prochaines manœuvres
     * au format exact attendu par l'écran B02N (cf. LT3/z).
     */
    fun computeProjectionUpdate(
        route: CyclingRoute,
        currentLat: Double?,
        currentLon: Double?,
        previousStepIndex: Int
    ): NavigationProjectionUpdate {
        val steps = route.steps
        // Dans OSRM : steps[0] = "depart" (distance jusqu'au 1er virage = steps[0].distanceMeters),
        // steps[1] = 1er virage réel, ..., steps.last() = "arrive".
        val lastIdx = steps.lastIndex
        var stepIdx = previousStepIndex.coerceIn(0, lastIdx)

        // Si on a une position GPS, avancer automatiquement vers l'étape suivante lorsqu'on franchit un virage
        if (currentLat != null && currentLon != null && stepIdx < lastIdx) {
            val distToNextManeuver = distanceMeters(
                currentLat, currentLon,
                steps[stepIdx + 1].maneuverPoint.latitude,
                steps[stepIdx + 1].maneuverPoint.longitude
            )
            if (distToNextManeuver < 18f) {
                stepIdx = (stepIdx + 1).coerceAtMost(lastIdx)
            }
        }

        val arrived = stepIdx >= lastIdx || (
            currentLat != null && currentLon != null &&
                distanceMeters(
                    currentLat, currentLon,
                    route.destinationPoint.latitude, route.destinationPoint.longitude
                ) < 20f
            )

        if (arrived) {
            return NavigationProjectionUpdate(
                currentStepIndex = lastIdx,
                curIconType = B02nNavIcon.ARRIVE,
                curStepRetainDistance = 0,
                nextIconType = B02nNavIcon.NONE,
                nextStepDistance = 0,
                nextNextIconType = B02nNavIcon.NONE,
                nextNextStepDistance = 0,
                pathRetainDistance = 0,
                currentInstruction = "Vous êtes arrivé à ${route.destinationName}",
                nextInstruction = null,
                arrived = true
            )
        }

        // La manœuvre à afficher à l'écran B02N est celle vers laquelle on roule (steps[stepIdx + 1])
        val upcomingStep = steps[(stepIdx + 1).coerceAtMost(lastIdx)]
        val curRetainDist = if (currentLat != null && currentLon != null) {
            distanceMeters(
                currentLat, currentLon,
                upcomingStep.maneuverPoint.latitude,
                upcomingStep.maneuverPoint.longitude
            ).toInt().coerceAtLeast(0)
        } else {
            steps[stepIdx].distanceMeters
        }

        val nextStep = steps.getOrNull(stepIdx + 2)
        val nextNextStep = steps.getOrNull(stepIdx + 3)

        val nextStepDist = upcomingStep.distanceMeters
        val nextIcon = nextStep?.iconCode ?: B02nNavIcon.NONE

        val nextNextDist = nextStep?.distanceMeters ?: 0
        val nextNextIcon = nextNextStep?.iconCode ?: B02nNavIcon.NONE

        var remainingTotal = curRetainDist
        for (i in (stepIdx + 1) until lastIdx) {
            remainingTotal += steps[i].distanceMeters
        }

        return NavigationProjectionUpdate(
            currentStepIndex = stepIdx,
            curIconType = upcomingStep.iconCode,
            curStepRetainDistance = curRetainDist,
            nextIconType = nextIcon,
            nextStepDistance = nextStepDist,
            nextNextIconType = nextNextIcon,
            nextNextStepDistance = nextNextDist,
            pathRetainDistance = remainingTotal,
            currentInstruction = upcomingStep.humanInstruction(),
            nextInstruction = nextStep?.humanInstruction(),
            arrived = false
        )
    }

    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, out)
        return out[0]
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Language", "fr")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
