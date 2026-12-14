package com.example.virvolt.navigation

import com.example.virvolt.ble.B02nNavIcon
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Import / Export GPX 1.1 (compatible Strava, Komoot, Garmin, Géovélo)
 * et sérialisation compacte des traces GPS pour Room.
 */
object GpxCodec {

    private const val ELEVATION_DEADBAND_M = 4.0

    fun exportTripToGpx(
        name: String,
        startTimeMs: Long,
        points: List<GpsPoint>,
        distanceKm: Float,
        elevationGainM: Float = 0f
    ): String {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val safeName = escapeXml(name)
        val desc = escapeXml(
            String.format(
                Locale.US,
                "Trajet vélo Virvolt B02N - %.2f km, D+ %d m",
                distanceKm,
                elevationGainM.toInt()
            )
        )
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine(
                """<gpx version="1.1" creator="Virvolt B02N BLE" xmlns="http://www.topografix.com/GPX/1/1">"""
            )
            appendLine("  <metadata>")
            appendLine("    <name>$safeName</name>")
            appendLine("    <desc>$desc</desc>")
            appendLine("    <time>${iso.format(Date(startTimeMs))}</time>")
            appendLine("  </metadata>")
            appendLine("  <trk>")
            appendLine("    <name>$safeName</name>")
            appendLine("    <type>cycling</type>")
            appendLine("    <trkseg>")
            points.forEach { pt ->
                append(
                    String.format(
                        Locale.US,
                        "      <trkpt lat=\"%.6f\" lon=\"%.6f\">",
                        pt.latitude,
                        pt.longitude
                    )
                )
                pt.altitudeMeters?.let { ele ->
                    append(String.format(Locale.US, "<ele>%.1f</ele>", ele))
                }
                append("<time>${iso.format(Date(pt.timestampMs))}</time>")
                appendLine("</trkpt>")
            }
            appendLine("    </trkseg>")
            appendLine("  </trk>")
            appendLine("</gpx>")
        }
    }

    fun exportRouteToGpx(route: CyclingRoute): String {
        return exportTripToGpx(
            name = "Itinéraire ${route.destinationName}",
            startTimeMs = System.currentTimeMillis(),
            points = route.geometry,
            distanceKm = route.totalDistanceMeters / 1000f,
            elevationGainM = (route.elevationGainMeters ?: 0).toFloat()
        )
    }

    /**
     * Importe une trace GPX (<trkpt> ou <rtept>) en CyclingRoute navigable sur la carte
     * et projetable sur l'écran B02N (avec génération automatique des virages + D+/D-).
     */
    fun importGpxToRoute(gpxXml: String, fallbackName: String = "Trace GPX"): Result<CyclingRoute> {
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
            }
            val builder = factory.newDocumentBuilder()
            val doc = builder.parse(ByteArrayInputStream(gpxXml.toByteArray(Charsets.UTF_8)))
            doc.documentElement.normalize()

            val trackName = findFirstText(doc.documentElement, "name")
                ?.takeIf { it.isNotBlank() }
                ?: fallbackName

            val points = extractPoints(doc.documentElement, "trkpt").ifEmpty {
                extractPoints(doc.documentElement, "rtept")
            }

            if (points.size < 2) {
                return Result.failure(IllegalArgumentException("Fichier GPX vide (moins de 2 points GPS)"))
            }

            var totalDistM = 0.0
            for (i in 1 until points.size) {
                totalDistM += RoutingService.haversineMeters(
                    points[i - 1].latitude,
                    points[i - 1].longitude,
                    points[i].latitude,
                    points[i].longitude
                )
            }

            val elevations = points.mapNotNull { it.altitudeMeters }
            val (gainM, lossM) = if (elevations.size >= 2) {
                computeElevationGainLoss(elevations)
            } else {
                Pair(null, null)
            }

            val steps = synthesizeTurnSteps(points, trackName)
            val totalDistanceInt = totalDistM.toInt().coerceAtLeast(1)
            // Estimation durée vélo ~18 km/h (5 m/s) + pénalité D+
            val estimatedDurationSec = ((totalDistM / 5.0) + ((gainM ?: 0) * 1.5)).toInt().coerceAtLeast(60)
            val last = points.last()

            Result.success(
                CyclingRoute(
                    destinationName = trackName,
                    destinationPoint = GpsPoint(last.latitude, last.longitude, altitudeMeters = last.altitudeMeters),
                    totalDistanceMeters = totalDistanceInt,
                    totalDurationSeconds = estimatedDurationSec,
                    geometry = points,
                    steps = steps,
                    profile = CyclingProfile.SAFE,
                    engineName = "Import GPX",
                    elevationGainMeters = gainM,
                    elevationLossMeters = lossM
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Calcule le dénivelé positif (D+) et négatif (D-) avec filtre anti-bruit (deadband 2m).
     */
    fun computeElevationGainLoss(elevations: List<Double>): Pair<Int, Int> {
        if (elevations.size < 2) return Pair(0, 0)
        var gain = 0.0
        var loss = 0.0
        var refEle = elevations.first()
        for (i in 1 until elevations.size) {
            val delta = elevations[i] - refEle
            if (delta >= ELEVATION_DEADBAND_M) {
                gain += delta
                refEle = elevations[i]
            } else if (delta <= -ELEVATION_DEADBAND_M) {
                loss += -delta
                refEle = elevations[i]
            }
        }
        return Pair(gain.toInt(), loss.toInt())
    }

    /**
     * Sérialise une trace GPS en format texte compact (1 point par ligne) pour stockage Room.
     */
    fun encodeTrackPoints(points: List<GpsPoint>, maxPoints: Int = 2000): String {
        if (points.isEmpty()) return ""
        val sampled = downsample(points, maxPoints)
        return sampled.joinToString("\n") { pt ->
            val altStr = pt.altitudeMeters?.let { String.format(Locale.US, "%.1f", it) } ?: ""
            String.format(Locale.US, "%.6f,%.6f,%s,%d", pt.latitude, pt.longitude, altStr, pt.timestampMs)
        }
    }

    fun decodeTrackPoints(raw: String): List<GpsPoint> {
        if (raw.isBlank()) return emptyList()
        val result = ArrayList<GpsPoint>()
        raw.lineSequence().forEach { line ->
            val parts = line.trim().split(",")
            if (parts.size >= 2) {
                val lat = parts[0].toDoubleOrNull() ?: return@forEach
                val lon = parts[1].toDoubleOrNull() ?: return@forEach
                val ele = parts.getOrNull(2)?.takeIf { it.isNotBlank() }?.toDoubleOrNull()
                val ts = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                result.add(GpsPoint(latitude = lat, longitude = lon, timestampMs = ts, altitudeMeters = ele))
            }
        }
        return result
    }

    internal fun downsample(points: List<GpsPoint>, maxPoints: Int): List<GpsPoint> {
        if (points.size <= maxPoints || maxPoints < 2) return points
        val result = ArrayList<GpsPoint>(maxPoints)
        val step = (points.size - 1).toDouble() / (maxPoints - 1).toDouble()
        for (i in 0 until maxPoints) {
            val idx = (i * step).toInt().coerceIn(0, points.lastIndex)
            result.add(points[idx])
        }
        return result
    }

    private fun extractPoints(root: Element, tagName: String): List<GpsPoint> {
        val nodes = root.getElementsByTagName(tagName)
        val result = ArrayList<GpsPoint>(nodes.length)
        for (i in 0 until nodes.length) {
            val elem = nodes.item(i) as? Element ?: continue
            val lat = elem.getAttribute("lat").toDoubleOrNull() ?: continue
            val lon = elem.getAttribute("lon").toDoubleOrNull() ?: continue
            val ele = findFirstText(elem, "ele")?.toDoubleOrNull()
            result.add(GpsPoint(latitude = lat, longitude = lon, altitudeMeters = ele))
        }
        return result
    }

    private fun findFirstText(parent: Element, tagName: String): String? {
        val list = parent.getElementsByTagName(tagName)
        if (list.length == 0) return null
        return list.item(0)?.textContent?.trim()
    }

    /**
     * Synthétise des étapes de guidage (virages + arrivée) à partir d'une géométrie GPX brute.
     */
    private fun synthesizeTurnSteps(points: List<GpsPoint>, trackName: String): List<RouteStep> {
        // Simplifier légèrement la trace (un point tous les >= 18m) pour éviter les micro-angles GPS
        val simplified = mutableListOf(points.first())
        for (i in 1 until points.lastIndex) {
            val d = RoutingService.haversineMeters(
                simplified.last().latitude,
                simplified.last().longitude,
                points[i].latitude,
                points[i].longitude
            )
            if (d >= 18.0) {
                simplified.add(points[i])
            }
        }
        simplified.add(points.last())

        val steps = mutableListOf<RouteStep>()
        var legDist = 0.0

        for (i in 1 until simplified.lastIndex) {
            val prev = simplified[i - 1]
            val cur = simplified[i]
            val next = simplified[i + 1]

            legDist += RoutingService.haversineMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            val b1 = bearingDeg(prev, cur)
            val b2 = bearingDeg(cur, next)
            val delta = normalizeDeltaDeg(b2 - b1)

            if (abs(delta) >= 35.0 && legDist >= 30.0) {
                val icon = when {
                    delta <= -135.0 || delta >= 135.0 -> B02nNavIcon.UTURN
                    delta <= -110.0 -> B02nNavIcon.SHARP_LEFT
                    delta <= -50.0 -> B02nNavIcon.LEFT
                    delta < 0.0 -> B02nNavIcon.SLIGHT_LEFT
                    delta >= 110.0 -> B02nNavIcon.SHARP_RIGHT
                    delta >= 50.0 -> B02nNavIcon.RIGHT
                    else -> B02nNavIcon.SLIGHT_RIGHT
                }
                steps.add(
                    RouteStep(
                        distanceMeters = legDist.toInt(),
                        roadName = "",
                        maneuverType = "turn",
                        maneuverModifier = if (delta < 0) "left" else "right",
                        iconCode = icon,
                        maneuverPoint = cur
                    )
                )
                legDist = 0.0
            }
        }

        if (simplified.size >= 2) {
            val a = simplified[simplified.lastIndex - 1]
            val b = simplified.last()
            legDist += RoutingService.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        }

        steps.add(
            RouteStep(
                distanceMeters = legDist.toInt().coerceAtLeast(1),
                roadName = trackName,
                maneuverType = "arrive",
                maneuverModifier = "",
                iconCode = B02nNavIcon.ARRIVE,
                maneuverPoint = simplified.last(),
                customInstruction = "Arrivée à $trackName"
            )
        )

        return steps
    }

    private fun bearingDeg(from: GpsPoint, to: GpsPoint): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    private fun normalizeDeltaDeg(delta: Double): Double {
        var d = (delta + 540.0) % 360.0 - 180.0
        if (d < -180.0) d += 360.0
        return d
    }

    private fun escapeXml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
