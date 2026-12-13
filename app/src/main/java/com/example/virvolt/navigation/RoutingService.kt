package com.example.virvolt.navigation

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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Profil de routage vélo : par défaut "Sécurisé" (privilégie pistes cyclables,
 * voies vertes, chemins dédiés et rues calmes en évitant les grands axes routiers).
 */
enum class CyclingProfile(
    val label: String,
    val shortLabel: String,
    val useRoads: Double,
    val useHills: Double,
    val avoidBadSurfaces: Double
) {
    SAFE(
        label = "Vélo sécurisé (pistes & voies vertes)",
        shortLabel = "Sécurisé",
        useRoads = 0.05,
        useHills = 0.25,
        avoidBadSurfaces = 0.4
    ),
    BALANCED(
        label = "Vélo équilibré",
        shortLabel = "Équilibré",
        useRoads = 0.25,
        useHills = 0.4,
        avoidBadSurfaces = 0.3
    ),
    FAST(
        label = "Vélo rapide / direct",
        shortLabel = "Direct",
        useRoads = 0.55,
        useHills = 0.5,
        avoidBadSurfaces = 0.6
    )
}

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
    val maneuverPoint: GpsPoint,
    val customInstruction: String? = null
) {
    fun humanInstruction(): String {
        if (!customInstruction.isNullOrBlank()) return customInstruction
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
    val steps: List<RouteStep>,
    val profile: CyclingProfile = CyclingProfile.SAFE,
    val engineName: String = "Valhalla OSM",
    val elevationGainMeters: Int? = null,
    val elevationLossMeters: Int? = null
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
    val distanceFromRouteMeters: Float?,
    val isOffRoute: Boolean,
    val arrived: Boolean
)

/**
 * Service gratuit de recherche d'adresse (OpenStreetMap Nominatim) et de calcul d'itinéraire vélo
 * sécurisé étape par étape :
 * 1. Valhalla FOSSGIS OSM (`costing = bicycle`, `use_roads = 0.05` pour privilégier pistes cyclables
 *    et voies vertes, instructions turn-by-turn natives en français).
 * 2. Fallback automatique vers OSRM Cycling si Valhalla est indisponible.
 */
object RoutingService {

    private const val TAG = "RoutingService"
    private const val USER_AGENT = "B02N-Virvolt-BLE-Android/1.0 (open-source cycling app)"
    private const val TIMEOUT_MS = 10_000
    const val OFF_ROUTE_THRESHOLD_METERS = 45f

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
     * Calcule un itinéraire vélo étape par étape (Valhalla sécurisé en priorité, fallback OSRM Bike),
     * avec prise en charge d'étapes intermédiaires et récupération du dénivelé D+/D-.
     */
    suspend fun fetchCyclingRoute(
        fromLat: Double,
        fromLon: Double,
        destination: PlaceSuggestion,
        profile: CyclingProfile = CyclingProfile.SAFE,
        waypoints: List<PlaceSuggestion> = emptyList()
    ): Result<CyclingRoute> = withContext(Dispatchers.IO) {
        var lastError: Exception? = null
        var computed: CyclingRoute? = null

        // 1. Moteur principal : Valhalla OSM (privilégie fortement pistes cyclables & voies vertes)
        try {
            val valhallaBody = buildValhallaRequestBody(fromLat, fromLon, destination, profile, waypoints)
            val response = httpPostJson("https://valhalla1.openstreetmap.de/route", valhallaBody)
            computed = parseValhallaResponse(response, destination, profile)
        } catch (e: Exception) {
            Log.w(TAG, "Échec Valhalla OSM, bascule vers OSRM Bike : ${e.message}")
            lastError = e
        }

        // 2. Fallback : OSRM Cycling
        if (computed == null) {
            val coordList = buildList {
                add(String.format(Locale.US, "%.6f,%.6f", fromLon, fromLat))
                waypoints.forEach { wp ->
                    add(String.format(Locale.US, "%.6f,%.6f", wp.longitude, wp.latitude))
                }
                add(String.format(Locale.US, "%.6f,%.6f", destination.longitude, destination.latitude))
            }
            val coords = coordList.joinToString(";")

            val endpoints = listOf(
                "https://routing.openstreetmap.de/routed-bike/route/v1/cycling/$coords?overview=full&geometries=geojson&steps=true",
                "https://router.project-osrm.org/route/v1/cycling/$coords?overview=full&geometries=geojson&steps=true"
            )

            for (url in endpoints) {
                try {
                    val body = httpGet(url)
                    val parsed = parseOsrmResponse(body, destination, profile)
                    if (parsed != null) {
                        computed = parsed
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Échec endpoint OSRM ($url): ${e.message}")
                    lastError = e
                }
            }
        }

        val route = computed
            ?: return@withContext Result.failure(lastError ?: IllegalStateException("Impossible de calculer l'itinéraire vélo"))

        // Enrichir avec le dénivelé D+ / D- (non bloquant si le service d'altitude échoue)
        val elevation = fetchElevationGainLoss(route.geometry)
        val enriched = if (elevation != null) {
            route.copy(
                elevationGainMeters = elevation.first,
                elevationLossMeters = elevation.second
            )
        } else {
            route
        }

        Result.success(enriched)
    }

    /**
     * Interroge l'API Valhalla /height pour calculer le dénivelé positif (D+) et négatif (D-) de l'itinéraire.
     */
    private fun fetchElevationGainLoss(geometry: List<GpsPoint>): Pair<Int, Int>? {
        if (geometry.size < 2) return null
        return try {
            val sampled = GpxCodec.downsample(geometry, maxPoints = 90)
            val shapeArr = JSONArray().apply {
                sampled.forEach { pt ->
                    put(JSONObject().apply {
                        put("lat", pt.latitude)
                        put("lon", pt.longitude)
                    })
                }
            }
            val req = JSONObject().apply {
                put("shape", shapeArr)
                put("range", false)
            }.toString()
            val body = httpPostJson("https://valhalla1.openstreetmap.de/height", req)
            val root = JSONObject(body)
            val heights = root.optJSONArray("height") ?: return null
            val list = ArrayList<Double>(heights.length())
            for (i in 0 until heights.length()) {
                if (!heights.isNull(i)) {
                    list.add(heights.getDouble(i))
                }
            }
            if (list.size < 2) null else GpxCodec.computeElevationGainLoss(list)
        } catch (e: Exception) {
            Log.d(TAG, "Profil d'altitude indisponible : ${e.message}")
            null
        }
    }

    internal fun buildValhallaRequestBody(
        fromLat: Double,
        fromLon: Double,
        destination: PlaceSuggestion,
        profile: CyclingProfile,
        waypoints: List<PlaceSuggestion> = emptyList()
    ): String {
        val root = JSONObject().apply {
            put(
                "locations",
                JSONArray().apply {
                    put(JSONObject().apply {
                        put("lat", fromLat)
                        put("lon", fromLon)
                    })
                    waypoints.forEach { wp ->
                        put(JSONObject().apply {
                            put("lat", wp.latitude)
                            put("lon", wp.longitude)
                            put("type", "break")
                        })
                    }
                    put(JSONObject().apply {
                        put("lat", destination.latitude)
                        put("lon", destination.longitude)
                    })
                }
            )
            put("costing", "bicycle")
            put(
                "costing_options",
                JSONObject().apply {
                    put(
                        "bicycle",
                        JSONObject().apply {
                            put("bicycle_type", "Hybrid")
                            put("use_roads", profile.useRoads)
                            put("use_hills", profile.useHills)
                            put("avoid_bad_surfaces", profile.avoidBadSurfaces)
                            put("cycling_speed", 20.0)
                        }
                    )
                }
            )
            put(
                "directions_options",
                JSONObject().apply {
                    put("units", "kilometers")
                    put("language", "fr-FR")
                }
            )
        }
        return root.toString()
    }

    internal fun parseValhallaResponse(
        jsonText: String,
        destination: PlaceSuggestion,
        profile: CyclingProfile = CyclingProfile.SAFE
    ): CyclingRoute? {
        val root = JSONObject(jsonText)
        val trip = root.optJSONObject("trip") ?: return null
        val legs = trip.optJSONArray("legs") ?: return null
        if (legs.length() == 0) return null

        val tripSummary = trip.optJSONObject("summary")
            ?: legs.getJSONObject(0).optJSONObject("summary")
        val totalDistance = ((tripSummary?.optDouble("length", 0.0) ?: 0.0) * 1000.0).toInt()
        val totalDuration = (tripSummary?.optDouble("time", 0.0) ?: 0.0).toInt()

        val geometry = mutableListOf<GpsPoint>()
        val stepsList = mutableListOf<RouteStep>()

        for (legIndex in 0 until legs.length()) {
            val leg = legs.getJSONObject(legIndex)
            val isLastLeg = legIndex == legs.length() - 1
            val encodedShape = leg.optString("shape", "")
            val legGeometry = if (encodedShape.isNotEmpty()) decodePolyline6(encodedShape) else emptyList()
            if (geometry.isEmpty()) {
                geometry.addAll(legGeometry)
            } else if (legGeometry.isNotEmpty()) {
                geometry.addAll(legGeometry.drop(1))
            }

            val maneuvers = leg.optJSONArray("maneuvers") ?: continue
            for (i in 0 until maneuvers.length()) {
                val m = maneuvers.getJSONObject(i)
                val typeInt = m.optInt("type", 8)
                val distMeters = (m.optDouble("length", 0.0) * 1000.0).toInt()
                val instruction = m.optString("instruction", "").trim()
                val streetNames = m.optJSONArray("street_names")
                val roadName = if (streetNames != null && streetNames.length() > 0) {
                    streetNames.optString(0, "")
                } else {
                    ""
                }
                val shapeIdx = m.optInt("begin_shape_index", 0)
                val point = legGeometry.getOrNull(shapeIdx)
                    ?: GpsPoint(destination.latitude, destination.longitude)

                val icon = B02nNavIcon.fromValhallaType(typeInt)
                // Éviter de marquer "Arrivée" sur une étape intermédiaire (remplacer par Tout droit)
                val effectiveIcon = if (!isLastLeg && icon == B02nNavIcon.ARRIVE) {
                    B02nNavIcon.STRAIGHT
                } else {
                    icon
                }

                stepsList.add(
                    RouteStep(
                        distanceMeters = distMeters,
                        roadName = roadName,
                        maneuverType = "valhalla_$typeInt",
                        maneuverModifier = "",
                        iconCode = effectiveIcon,
                        maneuverPoint = point,
                        customInstruction = instruction.ifBlank { null }
                    )
                )
            }
        }

        if (stepsList.isEmpty()) return null

        return CyclingRoute(
            destinationName = destination.shortName,
            destinationPoint = GpsPoint(destination.latitude, destination.longitude),
            totalDistanceMeters = totalDistance,
            totalDurationSeconds = totalDuration,
            geometry = geometry,
            steps = stepsList,
            profile = profile,
            engineName = "Valhalla (${profile.shortLabel})"
        )
    }

    internal fun parseOsrmResponse(
        jsonText: String,
        destination: PlaceSuggestion,
        profile: CyclingProfile = CyclingProfile.SAFE
    ): CyclingRoute? {
        val root = JSONObject(jsonText)
        if (root.optString("code") != "Ok") return null

        val routes = root.optJSONArray("routes") ?: return null
        if (routes.length() == 0) return null

        val route = routes.getJSONObject(0)
        val totalDistance = route.optDouble("distance", 0.0).toInt()
        val totalDuration = route.optDouble("duration", 0.0).toInt()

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
            steps = stepsList,
            profile = profile,
            engineName = "OSRM Vélo"
        )
    }

    /**
     * Décode une polyligne encodée Valhalla (précision 1e-6)
     */
    fun decodePolyline6(encoded: String): List<GpsPoint> {
        val points = ArrayList<GpsPoint>()
        var index = 0
        val len = encoded.length
        var lat = 0
        var lon = 0

        while (index < len) {
            var shift = 0
            var result = 0
            while (index < len) {
                val b = encoded[index++].code - 63
                result = result or ((b and 0x1F) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            val dLat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += dLat

            shift = 0
            result = 0
            while (index < len) {
                val b = encoded[index++].code - 63
                result = result or ((b and 0x1F) shl shift)
                shift += 5
                if (b < 0x20) break
            }
            val dLon = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lon += dLon

            points.add(GpsPoint(latitude = lat / 1e6, longitude = lon / 1e6))
        }
        return points
    }

    /**
     * Distance minimale (en mètres) entre la position GPS courante et la polyligne de l'itinéraire.
     * Sert à détecter une sortie de route pour déclencher le recalcul automatique.
     */
    fun distanceToRouteMeters(lat: Double, lon: Double, geometry: List<GpsPoint>): Float {
        if (geometry.isEmpty()) return 0f
        if (geometry.size == 1) {
            return haversineMeters(lat, lon, geometry[0].latitude, geometry[0].longitude)
        }

        val cosLat = cos(Math.toRadians(lat))
        val metersPerDegLat = 111_320.0
        val metersPerDegLon = 111_320.0 * cosLat

        var minDist = Double.MAX_VALUE
        for (i in 0 until geometry.lastIndex) {
            val a = geometry[i]
            val b = geometry[i + 1]
            val ax = (a.longitude - lon) * metersPerDegLon
            val ay = (a.latitude - lat) * metersPerDegLat
            val bx = (b.longitude - lon) * metersPerDegLon
            val by = (b.latitude - lat) * metersPerDegLat

            val dx = bx - ax
            val dy = by - ay
            val segLenSq = dx * dx + dy * dy
            val t = if (segLenSq > 1e-9) {
                ((-ax * dx - ay * dy) / segLenSq).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val projX = ax + t * dx
            val projY = ay + t * dy
            val dist = hypot(projX, projY)
            if (dist < minDist) {
                minDist = dist
            }
        }
        return minDist.toFloat()
    }

    /**
     * Calcule la progression courante sur l'itinéraire, détecte si le cycliste est hors-route,
     * et prépare les 3 prochaines manœuvres au format exact de l'écran B02N.
     */
    fun computeProjectionUpdate(
        route: CyclingRoute,
        currentLat: Double?,
        currentLon: Double?,
        previousStepIndex: Int
    ): NavigationProjectionUpdate {
        val steps = route.steps
        val lastIdx = steps.lastIndex
        var stepIdx = previousStepIndex.coerceIn(0, lastIdx)

        val distFromRoute = if (currentLat != null && currentLon != null && route.geometry.isNotEmpty()) {
            distanceToRouteMeters(currentLat, currentLon, route.geometry)
        } else {
            null
        }
        val isOffRoute = distFromRoute != null && distFromRoute > OFF_ROUTE_THRESHOLD_METERS

        // Avancer automatiquement vers l'étape suivante lorsqu'on franchit un virage
        if (currentLat != null && currentLon != null && stepIdx < lastIdx) {
            val distToUpcoming = haversineMeters(
                currentLat, currentLon,
                steps[stepIdx + 1].maneuverPoint.latitude,
                steps[stepIdx + 1].maneuverPoint.longitude
            )
            if (distToUpcoming < 22f) {
                stepIdx = (stepIdx + 1).coerceAtMost(lastIdx)
            } else if (stepIdx + 2 <= lastIdx) {
                // Si on a déjà passé le virage (ex. GPS rafraîchi tardivement) et qu'on est plus proche du suivant
                val distToAfter = haversineMeters(
                    currentLat, currentLon,
                    steps[stepIdx + 2].maneuverPoint.latitude,
                    steps[stepIdx + 2].maneuverPoint.longitude
                )
                if (distToAfter < distToUpcoming && distToAfter < steps[stepIdx + 1].distanceMeters.toFloat()) {
                    stepIdx = (stepIdx + 1).coerceAtMost(lastIdx)
                }
            }
        }

        val arrived = stepIdx >= lastIdx || (
            currentLat != null && currentLon != null &&
                haversineMeters(
                    currentLat, currentLon,
                    route.destinationPoint.latitude, route.destinationPoint.longitude
                ) < 22f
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
                distanceFromRouteMeters = distFromRoute,
                isOffRoute = false,
                arrived = true
            )
        }

        val upcomingStep = steps[(stepIdx + 1).coerceAtMost(lastIdx)]
        val curRetainDist = if (currentLat != null && currentLon != null) {
            haversineMeters(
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
            distanceFromRouteMeters = distFromRoute,
            isOffRoute = isOffRoute,
            arrived = false
        )
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return (r * c).toFloat()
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

    private fun httpPostJson(urlStr: String, jsonBody: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            conn.outputStream.use { out ->
                out.write(jsonBody.toByteArray(Charsets.UTF_8))
            }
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
