package com.example.virvolt.ui.screens

import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.virvolt.ble.B02nNavIcon
import com.example.virvolt.ble.ConnectionState
import com.example.virvolt.navigation.CyclingProfile
import com.example.virvolt.navigation.CyclingRoute
import com.example.virvolt.navigation.GpsTrackState
import com.example.virvolt.utils.VirvoltViewModel
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.util.Locale

private val CYCLOSM_TILE_SOURCE = XYTileSource(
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
    var useCyclOsmLayer by remember { mutableStateOf(true) }
    var followGps by remember { mutableStateOf(true) }
    var recenterTrigger by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        if (gps.hasPermission && !gps.isTracking) {
            viewModel.startGpsTracking()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Navigation & Carte Vélo") },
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
            // 1. Recherche d'adresse + choix du profil vélo sécurisé + recalcul auto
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
                        text = "Destination (adresse ou appui long sur la carte)",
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
                            if (navUi.isSearching || navUi.isCalculatingRoute || navUi.isRerouting) {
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

                    // Sélecteur de profil vélo (Sécurisé / Équilibré / Direct)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CyclingProfile.values().forEach { profile ->
                            val selected = navUi.selectedProfile == profile
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.setCyclingProfile(profile) },
                                label = {
                                    Text(
                                        text = profile.shortLabel,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Recalcul automatique si hors-route",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                        Switch(
                            checked = navUi.autoRerouteEnabled,
                            onCheckedChange = { viewModel.setAutoRerouteEnabled(it) }
                        )
                    }

                    if (navUi.statusMessage != null) {
                        Text(
                            text = navUi.statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (navUi.isRerouting) Color(0xFFFBBF24) else Color(0xFF93C5FD)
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

            // 2. Vraie carte interactive OpenStreetMap / CyclOSM (pistes cyclables & voies vertes)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                ) {
                    InteractiveOsmMap(
                        gps = gps,
                        route = navUi.route,
                        useCyclOsm = useCyclOsmLayer,
                        followGps = followGps,
                        recenterTrigger = recenterTrigger,
                        onUserPan = { followGps = false },
                        onLongPressCoordinate = { lat, lon ->
                            viewModel.selectDestinationByCoordinates(lat, lon)
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Bouton de bascule CyclOSM (pistes vélo) / OSM Standard
                    FilledTonalButton(
                        onClick = { useCyclOsmLayer = !useCyclOsmLayer },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                    ) {
                        Text(
                            text = if (useCyclOsmLayer) "CyclOSM (pistes vélo)" else "OSM Standard",
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }

                    // Bouton Recentrer GPS
                    SmallFloatingActionButton(
                        onClick = {
                            followGps = true
                            recenterTrigger += 1
                            if (!gps.isTracking && gps.hasPermission) {
                                viewModel.startGpsTracking()
                            }
                        },
                        containerColor = if (followGps) MaterialTheme.colorScheme.primary else Color(0xFF1E293B),
                        contentColor = if (followGps) MaterialTheme.colorScheme.onPrimary else Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = "Centrer sur ma position GPS"
                        )
                    }

                    // Attribution OSM / CyclOSM discrète
                    Surface(
                        color = Color(0xAA0F172A),
                        shape = MaterialTheme.shapes.extraSmall,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                    ) {
                        Text(
                            text = "© OpenStreetMap · CyclOSM · Appui long = destination",
                            fontSize = 9.sp,
                            color = Color(0xFFE2E8F0),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // 3. Guidage actif & Projection vers l'écran B02N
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
                                val offRouteSuffix = if (proj.isOffRoute && proj.distanceFromRouteMeters != null) {
                                    " · Hors route (${proj.distanceFromRouteMeters.toInt()} m)"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "Total restant : ${formatMeters(proj.pathRetainDistance)}$offRouteSuffix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (proj.isOffRoute) Color(0xFFFBBF24) else Color(0xFF4ADE80)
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

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.stepNavigationPreview(-1) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("← Étape préc.", fontSize = 12.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { viewModel.stepNavigationPreview(1) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Étape suiv. →", fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    } else {
                        Text(
                            text = "Projection guidage écran B02N",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Choisis une destination (adresse ou appui long sur la carte) pour tracer un parcours vélo sécurisé, ou envoie une flèche de test.",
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
                                text = "Connecte le vélo dans l'onglet Tableau pour projeter sur l'écran B02N.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFBBF24)
                            )
                        }
                    }
                }
            }

            // 4. Statut GPS
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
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
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (gps.isTracking) "Pause GPS" else "Démarrer GPS", fontSize = 12.sp)
                        }
                    }
                }
            }

            // 5. Étapes détaillées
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
                            text = "${route.engineName} · ${formatMeters(route.totalDistanceMeters)} · ${route.totalDurationSeconds / 60} min",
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
                                Text(
                                    text = step.humanInstruction(),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isActive) Color.White else Color(0xFFCBD5E1),
                                    modifier = Modifier.weight(1f)
                                )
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

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun InteractiveOsmMap(
    gps: GpsTrackState,
    route: CyclingRoute?,
    useCyclOsm: Boolean,
    followGps: Boolean,
    recenterTrigger: Int,
    onUserPan: () -> Unit,
    onLongPressCoordinate: (Double, Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val onUserPanState = rememberUpdatedState(onUserPan)
    val onLongPressState = rememberUpdatedState(onLongPressCoordinate)

    val mapView = remember {
        MapView(context).apply {
            setTileSource(CYCLOSM_TILE_SOURCE)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            controller.setZoom(15.0)
            controller.setCenter(GeoPoint(48.8566, 2.3522))

            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        onUserPanState.value()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
        }
    }

    val routePolyline = remember {
        Polyline(mapView).apply {
            outlinePaint.color = Color(0xFF0EA5E9).toArgb()
            outlinePaint.strokeWidth = 12f
        }
    }
    val trackPolyline = remember {
        Polyline(mapView).apply {
            outlinePaint.color = Color(0xFF22C55E).toArgb()
            outlinePaint.strokeWidth = 7f
        }
    }
    val userMarker = remember {
        Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = "Ma position"
            icon = createCircleDrawable(fillColor = Color(0xFF2563EB).toArgb(), strokeColor = android.graphics.Color.WHITE, sizePx = 34)
        }
    }
    val destinationMarker = remember {
        Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = createCircleDrawable(fillColor = Color(0xFFEF4444).toArgb(), strokeColor = android.graphics.Color.WHITE, sizePx = 38)
        }
    }
    val mapEventsOverlay = remember {
        MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false
            override fun longPressHelper(p: GeoPoint?): Boolean {
                if (p != null) {
                    onLongPressState.value(p.latitude, p.longitude)
                    return true
                }
                return false
            }
        })
    }

    var lastFittedRouteRef by remember { mutableStateOf<CyclingRoute?>(null) }
    var hasCenteredInitialGps by remember { mutableStateOf(false) }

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

    // Changement de couche CyclOSM <-> OSM Standard
    LaunchedEffect(useCyclOsm) {
        mapView.setTileSource(if (useCyclOsm) CYCLOSM_TILE_SOURCE else TileSourceFactory.MAPNIK)
        mapView.invalidate()
    }

    // Centrage manuel quand l'utilisateur appuie sur le bouton GPS
    LaunchedEffect(recenterTrigger) {
        if (recenterTrigger > 0 && gps.latitude != null && gps.longitude != null) {
            mapView.controller.animateTo(GeoPoint(gps.latitude, gps.longitude), 16.5, 400L)
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier,
        update = { view ->
            view.overlays.clear()
            view.overlays.add(mapEventsOverlay)

            // Polyligne d'itinéraire calculé
            if (route != null && route.geometry.size >= 2) {
                val geoPoints = route.geometry.map { GeoPoint(it.latitude, it.longitude) }
                routePolyline.setPoints(geoPoints)
                view.overlays.add(routePolyline)

                if (lastFittedRouteRef !== route) {
                    lastFittedRouteRef = route
                    try {
                        val box = BoundingBox.fromGeoPointsSafe(geoPoints)
                        view.post {
                            view.zoomToBoundingBox(box, true, 64)
                        }
                    } catch (_: Exception) {
                        // Ignorer si bounding box dégénérée
                    }
                }
            } else {
                lastFittedRouteRef = null
            }

            // Tracé GPS parcouru
            if (gps.trackPoints.size >= 2) {
                trackPolyline.setPoints(gps.trackPoints.map { GeoPoint(it.latitude, it.longitude) })
                view.overlays.add(trackPolyline)
            }

            // Marqueur destination
            val destPt = route?.destinationPoint ?: gps.targetWaypoint
            if (destPt != null) {
                destinationMarker.position = GeoPoint(destPt.latitude, destPt.longitude)
                destinationMarker.title = route?.destinationName ?: gps.targetName ?: "Destination"
                view.overlays.add(destinationMarker)
            }

            // Marqueur position courante + suivi auto
            if (gps.latitude != null && gps.longitude != null) {
                val currentGeo = GeoPoint(gps.latitude, gps.longitude)
                userMarker.position = currentGeo
                view.overlays.add(userMarker)

                if (!hasCenteredInitialGps) {
                    hasCenteredInitialGps = true
                    view.controller.setZoom(16.0)
                    view.controller.setCenter(currentGeo)
                } else if (followGps && route == null) {
                    view.controller.animateTo(currentGeo)
                }
            }

            view.invalidate()
        }
    )
}

private fun createCircleDrawable(fillColor: Int, strokeColor: Int, sizePx: Int): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fillColor)
        setStroke(6, strokeColor)
        setSize(sizePx, sizePx)
    }
}

private fun formatMeters(meters: Int): String {
    return if (meters >= 1000) {
        String.format(Locale.US, "%.2f km", meters / 1000f)
    } else {
        "$meters m"
    }
}
