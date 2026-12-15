package com.example.virvolt.ui.screens

import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.virvolt.navigation.GpsPoint
import com.example.virvolt.navigation.GpxCodec
import com.example.virvolt.navigation.RoutingService
import com.example.virvolt.navigation.TripMetricSample
import com.example.virvolt.navigation.TripMetricsCodec
import com.example.virvolt.utils.VirvoltViewModel
import kotlin.math.abs
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TRIP_DETAIL_CYCLOSM = XYTileSource(
    "CyclOSM",
    0,
    20,
    256,
    ".png",
    arrayOf(
        "https://a.tile-cyclosm.openstreetmap.fr/cyclosm/",
        "https://b.tile-cyclosm.openstreetmap.fr/cyclosm/",
        "https://c.tile-cyclosm.openstreetmap.fr/cyclosm/"
    ),
    "© OpenStreetMap contributors, CyclOSM"
)

private enum class ChartMetric(val label: String, val unit: String, val color: Color) {
    SPEED("Vitesse", "km/h", Color(0xFF38BDF8)),
    PAS("PAS", "", Color(0xFFA855F7)),
    BATTERY("Batterie", "%", Color(0xFF4ADE80)),
    ALTITUDE("Altitude", "m", Color(0xFFFBBF24))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripDetailScreen(
    tripId: Long,
    viewModel: VirvoltViewModel,
    onBack: () -> Unit,
    onOpenOnMap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val trips by viewModel.trips.collectAsState()
    val bikeProfiles by viewModel.bikeProfiles.collectAsState()

    val trip = remember(trips, tripId) { trips.firstOrNull { it.id == tripId } }
    val bikeName = remember(trip, bikeProfiles) {
        val mac = trip?.deviceAddress.orEmpty()
        bikeProfiles.firstOrNull { it.macAddress.equals(mac, ignoreCase = true) }?.displayName
            ?: mac.ifBlank { "Vélo" }
    }

    var selectedChart by remember { mutableStateOf(ChartMetric.SPEED) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    val gpxExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        if (uri != null && trip != null) {
            try {
                val gpx = viewModel.buildGpxForTrip(trip)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(gpx.toByteArray(Charsets.UTF_8))
                }
                feedbackMessage = "Trace GPX exportée avec succès !"
            } catch (e: Exception) {
                feedbackMessage = "Erreur export GPX : ${e.localizedMessage ?: "échec"}"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Détail du trajet") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Retour")
                    }
                },
                actions = {
                    if (trip != null && trip.trackJson.isNotBlank()) {
                        IconButton(
                            onClick = {
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                                    .format(Date(trip.startTimeMs))
                                gpxExportLauncher.launch("virvolt_trajet_$stamp.gpx")
                            }
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Exporter GPX")
                        }
                    }
                }
            )
        },
        modifier = modifier
    ) { padding ->
        if (trip == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("Trajet introuvable.", color = Color(0xFF94A3B8))
            }
            return@Scaffold
        }

        val trackPoints = remember(trip.trackJson) { GpxCodec.decodeTrackPoints(trip.trackJson) }
        val trackGpsDistanceKm = remember(trackPoints) {
            if (trackPoints.size < 2) {
                null
            } else {
                var meters = 0.0
                for (i in 1 until trackPoints.size) {
                    val d = RoutingService.haversineMeters(
                        trackPoints[i - 1].latitude,
                        trackPoints[i - 1].longitude,
                        trackPoints[i].latitude,
                        trackPoints[i].longitude
                    )
                    if (d <= 250f) meters += d
                }
                (meters / 1000.0).toFloat()
            }
        }
        val samples = remember(trip.metricsJson, trackPoints) {
            TripMetricsCodec.decodeSamples(trip.metricsJson).ifEmpty {
                TripMetricsCodec.fallbackSamplesFromTrack(trackPoints)
            }
        }
        val pasDistribution = remember(samples) {
            TripMetricsCodec.computePasDistributionPercent(samples)
        }
        val dateText = remember(trip.startTimeMs) {
            SimpleDateFormat("EEEE dd MMMM yyyy · HH:mm", Locale.FRANCE).format(Date(trip.startTimeMs))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (feedbackMessage != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF172554))
                ) {
                    Text(
                        text = feedbackMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF93C5FD),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // 1. Résumé du trajet
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = dateText.replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Vélo : $bikeName",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF38BDF8)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        DetailStat("DISTANCE", String.format(Locale.US, "%.2f km", trip.distanceKm))
                        DetailStat("ROULAGE", formatDetailDuration(trip.durationSec))
                        DetailStat("MOY", String.format(Locale.US, "%.1f km/h", trip.avgSpeedKmh))
                        DetailStat("MAX", String.format(Locale.US, "%.1f km/h", trip.maxSpeedKmh))
                    }
                    val extras = buildList {
                        if (trip.elevationGainM >= 1f) add("D+ ${trip.elevationGainM.toInt()} m")
                        val sb = trip.startBatteryPercent
                        val eb = trip.endBatteryPercent
                        if (sb != null && eb != null) {
                            val diff = eb - sb
                            add("Batterie : $sb% -> $eb% (${if (diff > 0) "+$diff" else "$diff"}%)")
                        }
                    }
                    if (extras.isNotEmpty()) {
                        Text(
                            text = extras.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF4ADE80)
                        )
                    }
                    if (trip.startOdoRaw != null || trip.endOdoRaw != null) {
                        Text(
                            text = "ODO brut BLE : ${trip.startOdoRaw ?: "—"} -> ${trip.endOdoRaw ?: "—"}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    if (trackGpsDistanceKm != null && abs(trip.distanceKm - trackGpsDistanceKm) > 0.5f) {
                        Surface(
                            color = Color(0xFF78350F),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "Écart détecté : le tracé GPS mesure %.2f km (au lieu de %.2f km).",
                                        trackGpsDistanceKm,
                                        trip.distanceKm
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFDE68A)
                                )
                                Button(
                                    onClick = {
                                        viewModel.repairTripDistanceFromGpsTrack(trip)
                                        feedbackMessage = String.format(
                                            Locale.US,
                                            "Trajet recalculé depuis le GPS : %.2f km",
                                            trackGpsDistanceKm
                                        )
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "Corriger depuis le tracé GPS (%.2f km)",
                                            trackGpsDistanceKm
                                        ),
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Tracé sur carte CyclOSM
            if (trackPoints.size >= 2) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120))
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TripReplayMap(
                            points = trackPoints,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Button(
                                onClick = {
                                    if (viewModel.loadTripAsNavigationRoute(trip)) {
                                        onOpenOnMap()
                                    }
                                }
                            ) {
                                Icon(Icons.Default.Place, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Refaire ce parcours (guidage B02N)")
                            }
                        }
                    }
                }
            } else {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = "Aucun tracé GPS enregistré pour cet ancien trajet (les nouveaux trajets conservent leur tracé complet).",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            // 3. Courbe vitesse / PAS / batterie / altitude
            if (samples.size >= 2) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Courbes du trajet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChartMetric.values().forEach { metric ->
                                FilterChip(
                                    selected = selectedChart == metric,
                                    onClick = { selectedChart = metric },
                                    label = { Text(metric.label, fontSize = 11.sp, maxLines = 1) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        val seriesValues: List<Pair<Long, Float>> = remember(samples, selectedChart) {
                            samples.mapNotNull { s ->
                                val v = when (selectedChart) {
                                    ChartMetric.SPEED -> s.speedKmh
                                    ChartMetric.PAS -> s.pasLevel?.toFloat()
                                    ChartMetric.BATTERY -> s.batteryPercent?.toFloat()
                                    ChartMetric.ALTITUDE -> s.altitudeM?.toFloat()
                                }
                                v?.let { s.elapsedSec to it }
                            }
                        }

                        if (seriesValues.size >= 2) {
                            val minVal = seriesValues.minOf { it.second }
                            val maxVal = seriesValues.maxOf { it.second }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Min : ${formatMetricValue(minVal, selectedChart)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF94A3B8)
                                )
                                Text(
                                    text = "Max : ${formatMetricValue(maxVal, selectedChart)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = selectedChart.color
                                )
                            }
                            MetricLineChart(
                                points = seriesValues,
                                lineColor = selectedChart.color,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(150.dp)
                            )
                        } else {
                            Text(
                                text = "Pas de données « ${selectedChart.label} » enregistrées pour ce trajet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }
                }
            }

            // 4. Répartition du temps par niveau d'assistance PAS
            if (pasDistribution.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Temps par niveau d'assistance (PAS)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        pasDistribution.forEach { (pas, percent) ->
                            val barColor = when (pas) {
                                0 -> Color(0xFF94A3B8)
                                1 -> Color(0xFF4ADE80)
                                2 -> Color(0xFF38BDF8)
                                3 -> Color(0xFFFBBF24)
                                4 -> Color(0xFFFB923C)
                                else -> Color(0xFFF87171)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "PAS $pas",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.width(52.dp)
                                )
                                LinearProgressIndicator(
                                    progress = (percent / 100f).coerceIn(0f, 1f),
                                    color = barColor,
                                    trackColor = Color(0xFF1E293B),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(10.dp)
                                )
                                Text(
                                    text = "$percent%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = barColor,
                                    modifier = Modifier.width(40.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripReplayMap(
    points: List<GpsPoint>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val mapView = remember {
        MapView(context, MapTileProviderBasic(context, TRIP_DETAIL_CYCLOSM)).apply {
            setUseDataConnection(true)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            overlayManager.tilesOverlay.loadingBackgroundColor = Color(0xFF1E293B).toArgb()
            overlayManager.tilesOverlay.loadingLineColor = Color(0xFF334155).toArgb()
            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        mapView.onResume()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onDetach()
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier,
        update = { view ->
            view.overlays.clear()
            val geoPoints = points.map { GeoPoint(it.latitude, it.longitude) }
            val poly = Polyline(view).apply {
                outlinePaint.color = Color(0xFF38BDF8).toArgb()
                outlinePaint.strokeWidth = 10f
                setPoints(geoPoints)
            }
            view.overlays.add(poly)

            val startMarker = Marker(view).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                position = geoPoints.first()
                title = "Départ"
                icon = dotDrawable(Color(0xFF22C55E).toArgb())
            }
            val endMarker = Marker(view).apply {
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                position = geoPoints.last()
                title = "Arrivée"
                icon = dotDrawable(Color(0xFFEF4444).toArgb())
            }
            view.overlays.add(startMarker)
            view.overlays.add(endMarker)

            try {
                val box = BoundingBox.fromGeoPointsSafe(geoPoints)
                view.post { view.zoomToBoundingBox(box, false, 60) }
            } catch (_: Exception) {
                view.controller.setZoom(15.0)
                view.controller.setCenter(geoPoints.first())
            }
            view.invalidate()
        }
    )
}

@Composable
private fun MetricLineChart(
    points: List<Pair<Long, Float>>,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || points.size < 2) return@Canvas

        // Lignes de repère horizontales
        val gridColor = Color(0xFF334155)
        for (i in 0..3) {
            val y = h * (i / 3f)
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }

        val minX = points.first().first.toFloat()
        val maxX = points.last().first.toFloat().coerceAtLeast(minX + 1f)
        val rawMinY = points.minOf { it.second }
        val rawMaxY = points.maxOf { it.second }
        val spanY = (rawMaxY - rawMinY).coerceAtLeast(1f)
        val padY = h * 0.08f
        val usableH = h - padY * 2f

        val path = Path()
        points.forEachIndexed { idx, (sec, value) ->
            val x = ((sec - minX) / (maxX - minX)) * w
            val y = padY + (1f - ((value - rawMinY) / spanY)) * usableH
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        drawPath(
            path = path,
            color = lineColor,
            style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private fun dotDrawable(fillColor: Int): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
        setStroke(5, android.graphics.Color.WHITE)
        setSize(34, 34)
    }
}

@Composable
private fun DetailStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
        Text(text = value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}

private fun formatDetailDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.US, "%dh%02dm", h, m) else String.format(Locale.US, "%02d:%02d", m, s)
}

private fun formatMetricValue(value: Float, metric: ChartMetric): String {
    return when (metric) {
        ChartMetric.SPEED -> String.format(Locale.US, "%.1f %s", value, metric.unit)
        ChartMetric.PAS -> "PAS ${value.toInt()}"
        ChartMetric.BATTERY -> "${value.toInt()}%"
        ChartMetric.ALTITUDE -> "${value.toInt()} m"
    }
}
