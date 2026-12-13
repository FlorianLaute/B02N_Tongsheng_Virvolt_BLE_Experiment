package com.example.virvolt.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.virvolt.ble.B02nNavIcon
import com.example.virvolt.ble.ConnectionState
import com.example.virvolt.navigation.CyclingRoute
import com.example.virvolt.navigation.GpsPoint
import com.example.virvolt.navigation.GpsTrackState
import com.example.virvolt.utils.VirvoltViewModel
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    viewModel: VirvoltViewModel,
    onRequestPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gps by viewModel.gpsState.collectAsState()
    val navUi by viewModel.navigationUi.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()

    val isBikeConnected = connectionState == ConnectionState.CONNECTED
    var addressQuery by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (gps.hasPermission && !gps.isTracking) {
            viewModel.startGpsTracking()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Navigation & Écran B02N") },
                actions = {
                    if (navUi.route != null) {
                        TextButton(onClick = { viewModel.clearRoute() }) {
                            Text("Effacer", color = Color(0xFFF87171))
                        }
                    }
                }
            )
        },
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Barre de recherche d'adresse (OpenStreetMap Nominatim gratuit)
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
                        text = "Destination (adresse ou lieu)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = addressQuery,
                            onValueChange = { addressQuery = it },
                            placeholder = { Text("Ex : 10 rue de Rivoli, Paris") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { viewModel.searchDestinationAddress(addressQuery) }
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { viewModel.searchDestinationAddress(addressQuery) },
                            enabled = !navUi.isSearching && !navUi.isCalculatingRoute
                        ) {
                            if (navUi.isSearching || navUi.isCalculatingRoute) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(Icons.Default.Search, contentDescription = "Rechercher")
                            }
                        }
                    }

                    if (navUi.statusMessage != null) {
                        Text(
                            text = navUi.statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF93C5FD)
                        )
                    }

                    // Liste de suggestions d'adresses
                    if (navUi.suggestions.isNotEmpty()) {
                        Divider(color = Color(0xFF334155))
                        navUi.suggestions.forEach { place ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        addressQuery = place.shortName
                                        viewModel.selectDestinationAndComputeRoute(place)
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LocationOn,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = place.shortName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = place.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF94A3B8),
                                        maxLines = 2
                                    )
                                }
                            }
                            Divider(color = Color(0xFF1E293B))
                        }
                    }
                }
            }

            // 2. Carte guidage actif & Projection vers l'écran B02N
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (navUi.isProjectingToBike) Color(0xFF0C4A6E) else Color(0xFF0B1120)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val proj = navUi.projection
                    if (proj != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Surface(
                                color = Color(0xFF1E293B),
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.size(64.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = B02nNavIcon.symbol(proj.curIconType),
                                        fontSize = 34.sp,
                                        color = Color(0xFF38BDF8),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = formatMeters(proj.curStepRetainDistance),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White
                                )
                                Text(
                                    text = proj.currentInstruction,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(0xFFE2E8F0)
                                )
                                if (proj.nextInstruction != null) {
                                    Text(
                                        text = "Ensuite (${formatMeters(proj.nextStepDistance)}) : ${B02nNavIcon.symbol(proj.nextIconType)} ${proj.nextInstruction}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF94A3B8)
                                    )
                                }
                                Text(
                                    text = "Total restant : ${formatMeters(proj.pathRetainDistance)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF4ADE80)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (navUi.isProjectingToBike) {
                                Button(
                                    onClick = { viewModel.stopBikeNavigationProjection() },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Arrêter projection B02N", color = Color.White)
                                }
                            } else {
                                Button(
                                    onClick = { viewModel.startBikeNavigationProjection() },
                                    enabled = isBikeConnected,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Projeter sur l'écran B02N")
                                }
                            }
                        }

                        // Boutons Préc./Suiv. pour tester chaque virage sur l'écran du vélo même à l'arrêt
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.stepNavigationPreview(-1) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("← Étape préc.")
                            }
                            OutlinedButton(
                                onClick = { viewModel.stepNavigationPreview(1) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Étape suiv. →")
                            }
                        }
                    } else {
                        Text(
                            text = "Projection guidage écran B02N (100% gratuit via OSM)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Saisis une adresse ci-dessus pour calculer un itinéraire vélo, ou envoie une flèche de test directement sur l'écran B02N.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { viewModel.sendTestNavigationToBike() },
                                enabled = isBikeConnected,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Tester flèche sur B02N")
                            }
                            if (navUi.isProjectingToBike) {
                                OutlinedButton(
                                    onClick = { viewModel.stopBikeNavigationProjection() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Arrêter B02N")
                                }
                            }
                        }
                        if (!isBikeConnected) {
                            Text(
                                text = "Connecte le vélo dans l'onglet Tableau pour activer l'envoi vers l'écran B02N.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFBBF24)
                            )
                        }
                    }
                }
            }

            // 3. Carte Canvas (itinéraire vélo + tracé GPS + position)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .padding(10.dp)
                ) {
                    RouteCanvas(
                        gps = gps,
                        route = navUi.route,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (gps.trackPoints.isEmpty() && navUi.route == null) {
                        Text(
                            text = "En attente d'un itinéraire ou d'une position GPS",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF64748B),
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
            }

            // 4. Statut GPS compact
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = gps.statusText,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (gps.isTracking) Color(0xFF4ADE80) else Color(0xFF94A3B8)
                            )
                            Text(
                                text = if (gps.latitude != null && gps.longitude != null) {
                                    String.format(Locale.US, "%.5f, %.5f", gps.latitude, gps.longitude)
                                } else {
                                    "Aucune coordonnée GPS"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        if (!gps.hasPermission) {
                            TextButton(onClick = onRequestPermissions) {
                                Text("Autoriser GPS")
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    if (gps.isTracking) viewModel.stopGpsTracking() else viewModel.startGpsTracking()
                                }
                            ) {
                                Text(if (gps.isTracking) "Pause GPS" else "Démarrer GPS")
                            }
                        }
                    }
                }
            }

            // 5. Liste des étapes turn-by-turn de l'itinéraire calculé
            val route = navUi.route
            if (route != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Étapes vers ${route.destinationName} (${formatMeters(route.totalDistanceMeters)} · ${route.totalDurationSeconds / 60} min)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        route.steps.forEachIndexed { idx, step ->
                            val isActive = idx == navUi.currentStepIndex + 1
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isActive) Color(0xFF172554) else Color.Transparent,
                                        MaterialTheme.shapes.extraSmall
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = B02nNavIcon.symbol(step.iconCode),
                                    fontSize = 18.sp,
                                    color = if (isActive) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                                    fontWeight = FontWeight.Bold
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = step.humanInstruction(),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isActive) Color.White else Color(0xFFCBD5E1)
                                    )
                                }
                                Text(
                                    text = formatMeters(step.distanceMeters),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF94A3B8)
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
private fun RouteCanvas(
    gps: GpsTrackState,
    route: CyclingRoute?,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.background(Color(0xFF0B1120))) {
        val gridColor = Color(0xFF1E293B)
        val step = 48.dp.toPx()
        var x = step
        while (x < size.width) {
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += step
        }
        var y = step
        while (y < size.height) {
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += step
        }

        val routePoints = route?.geometry.orEmpty()
        val allPoints = buildList<GpsPoint> {
            addAll(routePoints)
            addAll(gps.trackPoints)
            gps.targetWaypoint?.let { add(it) }
            if (gps.latitude != null && gps.longitude != null) {
                add(GpsPoint(gps.latitude, gps.longitude))
            }
        }
        if (allPoints.isEmpty()) return@Canvas

        val minLat = allPoints.minOf { it.latitude }
        val maxLat = allPoints.maxOf { it.latitude }
        val minLon = allPoints.minOf { it.longitude }
        val maxLon = allPoints.maxOf { it.longitude }

        val latSpan = (maxLat - minLat).coerceAtLeast(0.0005)
        val lonSpan = (maxLon - minLon).coerceAtLeast(0.0005)
        val pad = 24.dp.toPx()
        val drawW = (size.width - pad * 2).coerceAtLeast(1f)
        val drawH = (size.height - pad * 2).coerceAtLeast(1f)

        fun project(pt: GpsPoint): Offset {
            val nx = ((pt.longitude - minLon) / lonSpan).toFloat()
            val ny = 1f - ((pt.latitude - minLat) / latSpan).toFloat()
            return Offset(pad + nx * drawW, pad + ny * drawH)
        }

        // Itinéraire calculé (cyan)
        if (routePoints.size >= 2) {
            val path = Path()
            routePoints.forEachIndexed { idx, pt ->
                val p = project(pt)
                if (idx == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(
                path = path,
                color = Color(0xFF38BDF8),
                style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        // Tracé GPS parcouru (vert)
        if (gps.trackPoints.size >= 2) {
            val path = Path()
            gps.trackPoints.forEachIndexed { idx, pt ->
                val p = project(pt)
                if (idx == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(
                path = path,
                color = Color(0xFF4ADE80),
                style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        // Destination (rouge)
        val targetPt = route?.destinationPoint ?: gps.targetWaypoint
        if (targetPt != null) {
            val tp = project(targetPt)
            drawCircle(color = Color(0xFFF87171), radius = 12f, center = tp)
            drawCircle(color = Color.White, radius = 5f, center = tp)
        }

        // Position actuelle + cap
        val currentPt = if (gps.latitude != null && gps.longitude != null) {
            GpsPoint(gps.latitude, gps.longitude)
        } else {
            gps.trackPoints.lastOrNull()
        }
        if (currentPt != null) {
            val cp = project(currentPt)
            val rad = Math.toRadians(gps.bearingDeg.toDouble())
            val dirEnd = Offset(
                cp.x + (sin(rad) * 26f).toFloat(),
                cp.y - (cos(rad) * 26f).toFloat()
            )
            drawLine(color = Color(0xFFFBBF24), start = cp, end = dirEnd, strokeWidth = 5f)
            drawCircle(color = Color(0xFF2563EB), radius = 12f, center = cp)
            drawCircle(color = Color.White, radius = 5f, center = cp)
        }
    }
}

private fun formatMeters(meters: Int): String {
    return if (meters >= 1000) {
        String.format(Locale.US, "%.2f km", meters / 1000f)
    } else {
        "$meters m"
    }
}
