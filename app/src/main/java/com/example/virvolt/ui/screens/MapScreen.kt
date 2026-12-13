package com.example.virvolt.ui.screens

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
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
import com.example.virvolt.data.local.SavedDestinationEntity
import com.example.virvolt.navigation.BatteryCheckStatus
import com.example.virvolt.navigation.BatteryRangeEstimator
import com.example.virvolt.navigation.CyclingProfile
import com.example.virvolt.navigation.CyclingRoute
import com.example.virvolt.navigation.GpsTrackState
import com.example.virvolt.navigation.PlaceSuggestion
import com.example.virvolt.utils.VirvoltViewModel
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.TileSourcePolicy
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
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

private val OSM_STANDARD_TILE_SOURCE = XYTileSource(
    "OSMStandard",
    0,
    19,
    256,
    ".png",
    arrayOf("https://tile.openstreetmap.org/"),
    "© OpenStreetMap contributors",
    TileSourcePolicy(
        2,
        TileSourcePolicy.FLAG_NO_BULK or
            TileSourcePolicy.FLAG_NO_PREVENTIVE or
            TileSourcePolicy.FLAG_USER_AGENT_MEANINGFUL
    )
)

private data class FavoriteDialogDraft(
    val existingFavoriteId: Long? = null,
    val initialLabel: String,
    val address: String,
    val latitude: Double,
    val longitude: Double
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    viewModel: VirvoltViewModel,
    onRequestPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val gps by viewModel.gpsState.collectAsState()
    val navUi by viewModel.navigationUi.collectAsState()
    val connectionState by viewModel.connectionState.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val trips by viewModel.trips.collectAsState()
    val favorites by viewModel.favoriteDestinations.collectAsState()
    val recentHistory by viewModel.recentDestinations.collectAsState()
    val voiceGuidanceEnabled by viewModel.voiceGuidanceEnabled.collectAsState()

    val isBikeConnected = connectionState == ConnectionState.CONNECTED
    var addressQuery by remember { mutableStateOf("") }
    var useCyclOsmLayer by remember { mutableStateOf(true) }
    var followGps by remember { mutableStateOf(true) }
    var headingUpMode by remember { mutableStateOf(false) }
    var recenterTrigger by remember { mutableStateOf(0) }
    var selectedPlacesTab by remember { mutableStateOf(0) } // 0 = Favoris, 1 = Historique
    var favoriteDialogDraft by remember { mutableStateOf<FavoriteDialogDraft?>(null) }
    var longPressPoint by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var isCachingOffline by remember { mutableStateOf(false) }
    var offlineCacheStatus by remember { mutableStateOf<String?>(null) }

    val gpxImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val xml = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                if (!xml.isNullOrBlank()) {
                    val fileName = uri.lastPathSegment?.substringAfterLast('/')?.removeSuffix(".gpx") ?: "Trace GPX"
                    viewModel.importGpxRoute(xml, fileName)
                }
            } catch (e: Exception) {
                offlineCacheStatus = "Erreur lecture GPX : ${e.localizedMessage ?: "fichier illisible"}"
            }
        }
    }

    val gpxRouteExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        if (uri != null) {
            val gpx = viewModel.buildGpxForCurrentRoute()
            if (gpx != null) {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(gpx.toByteArray(Charsets.UTF_8))
                    }
                    offlineCacheStatus = "Itinéraire exporté en GPX !"
                } catch (e: Exception) {
                    offlineCacheStatus = "Erreur export GPX : ${e.localizedMessage ?: "échec"}"
                }
            }
        }
    }

    val routeBatteryAssessment = remember(navUi.route, telemetry.batteryPercent, telemetry.pasLevel, trips) {
        navUi.route?.let { route ->
            BatteryRangeEstimator.assessRoute(
                route = route,
                batteryPercent = telemetry.batteryPercent,
                pasLevel = telemetry.pasLevel,
                pastTrips = trips
            )
        }
    }

    LaunchedEffect(Unit) {
        if (gps.hasPermission && !gps.isTracking) {
            viewModel.startGpsTracking()
        }
    }

    // Dialogue sur appui long sur la carte : Destination / Étape intermédiaire / Favori
    longPressPoint?.let { (lat, lon) ->
        AlertDialog(
            onDismissRequest = { longPressPoint = null },
            title = { Text("Point sélectionné sur la carte") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = String.format(Locale.US, "Coordonnées : %.5f, %.5f", lat, lon),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                    Button(
                        onClick = {
                            longPressPoint = null
                            viewModel.selectDestinationByCoordinates(lat, lon)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Définir comme destination")
                    }
                    FilledTonalButton(
                        onClick = {
                            longPressPoint = null
                            viewModel.addWaypointByCoordinates(lat, lon)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Ajouter comme étape intermédiaire")
                    }
                    OutlinedButton(
                        onClick = {
                            longPressPoint = null
                            favoriteDialogDraft = FavoriteDialogDraft(
                                initialLabel = "Point favori",
                                address = String.format(Locale.US, "Point carte (%.5f, %.5f)", lat, lon),
                                latitude = lat,
                                longitude = lon
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Enregistrer en favori")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { longPressPoint = null }) {
                    Text("Annuler")
                }
            }
        )
    }

    // Dialogue d'ajout / renommage de favori avec label personnalisé
    favoriteDialogDraft?.let { draft ->
        FavoriteLabelDialog(
            draft = draft,
            onDismiss = { favoriteDialogDraft = null },
            onConfirm = { chosenLabel ->
                if (draft.existingFavoriteId != null) {
                    viewModel.renameFavoriteDestination(draft.existingFavoriteId, chosenLabel)
                } else {
                    viewModel.saveFavoriteDestination(
                        label = chosenLabel,
                        address = draft.address,
                        latitude = draft.latitude,
                        longitude = draft.longitude
                    )
                }
                favoriteDialogDraft = null
            }
        )
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.screenWidthDp >= 600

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
        val searchAndOptionsSection: @Composable () -> Unit = {
            // 1. Recherche d'adresse + raccourcis Favoris + profil vélo sécurisé + recalcul auto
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

                    // Bandeau rapide Favoris (accès en 1 clic : Home, Work, etc. + bouton ajouter)
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(favorites, key = { it.id }) { fav ->
                            AssistChip(
                                onClick = {
                                    addressQuery = fav.label
                                    viewModel.navigateToSavedDestination(fav)
                                },
                                label = {
                                    Text(
                                        text = fav.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Star,
                                        contentDescription = null,
                                        tint = Color(0xFFFBBF24),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }

                        // Bouton pour sauvegarder la destination active en favori
                        val activeDest = navUi.selectedDestination
                        if (activeDest != null) {
                            item(key = "add_dest_fav") {
                                AssistChip(
                                    onClick = {
                                        favoriteDialogDraft = FavoriteDialogDraft(
                                            initialLabel = activeDest.shortName,
                                            address = activeDest.displayName,
                                            latitude = activeDest.latitude,
                                            longitude = activeDest.longitude
                                        )
                                    },
                                    label = { Text("+ Favori") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                )
                            }
                        }

                        // Bouton pour sauvegarder sa position GPS actuelle (ex. Home / Work)
                        val curLat = gps.latitude
                        val curLon = gps.longitude
                        if (curLat != null && curLon != null) {
                            item(key = "add_gps_fav") {
                                AssistChip(
                                    onClick = {
                                        favoriteDialogDraft = FavoriteDialogDraft(
                                            initialLabel = "Home",
                                            address = String.format(Locale.US, "Position GPS (%.5f, %.5f)", curLat, curLon),
                                            latitude = curLat,
                                            longitude = curLon
                                        )
                                    },
                                    label = { Text("+ Position actuelle") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.LocationOn,
                                            contentDescription = null,
                                            tint = Color(0xFF4ADE80),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                )
                            }
                        }

                        // Bouton Import GPX (Komoot, Strava, EuroVelo...)
                        item(key = "import_gpx") {
                            AssistChip(
                                onClick = {
                                    gpxImportLauncher.launch(
                                        arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*")
                                    )
                                },
                                label = { Text("Importer GPX") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        tint = Color(0xFF38BDF8),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                    }

                    // Étapes intermédiaires actives (waypoints)
                    if (navUi.waypoints.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(navUi.waypoints) { index, wp ->
                                InputChip(
                                    selected = true,
                                    onClick = { viewModel.removeWaypoint(index) },
                                    label = {
                                        Text(
                                            text = "Étape ${index + 1} : ${wp.shortName}",
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    trailingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Retirer étape",
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                )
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
                            color = Color(0xFFCBD5E1),
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        Switch(
                            checked = navUi.autoRerouteEnabled,
                            onCheckedChange = { viewModel.setAutoRerouteEnabled(it) }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Guidage vocal (français)",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1),
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        Switch(
                            checked = voiceGuidanceEnabled,
                            onCheckedChange = { viewModel.setVoiceGuidanceEnabled(it) }
                        )
                    }

                    if (navUi.statusMessage != null) {
                        Text(
                            text = navUi.statusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (navUi.isRerouting) Color(0xFFFBBF24) else Color(0xFF93C5FD)
                        )
                    }

                    // Liste de suggestions d'adresses (Nominatim)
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
                                IconButton(
                                    onClick = { viewModel.addWaypoint(place) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Ajouter comme étape",
                                        tint = Color(0xFF38BDF8)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        favoriteDialogDraft = FavoriteDialogDraft(
                                            initialLabel = place.shortName,
                                            address = place.displayName,
                                            latitude = place.latitude,
                                            longitude = place.longitude
                                        )
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Star,
                                        contentDescription = "Ajouter aux favoris",
                                        tint = Color(0xFFFBBF24)
                                    )
                                }
                            }
                            Divider(color = Color(0xFF1E293B))
                        }
                    }
                }
            }

            // 2. Vraie carte interactive OpenStreetMap / CyclOSM (pistes cyclables & voies vertes)
        }

        val mapSection: @Composable (Modifier) -> Unit = { mapCardModifier ->
            Card(
                modifier = mapCardModifier,
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120))
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = if (isLandscape) {
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .height(340.dp)
                        }
                    ) {
                        InteractiveOsmMap(
                            gps = gps,
                            route = navUi.route,
                            waypoints = navUi.waypoints,
                            useCyclOsm = useCyclOsmLayer,
                            followGps = followGps,
                            headingUpMode = headingUpMode,
                            recenterTrigger = recenterTrigger,
                            onMapViewReady = { mapViewRef = it },
                            onUserPan = { followGps = false },
                            onLongPressCoordinate = { lat, lon ->
                                longPressPoint = Pair(lat, lon)
                            },
                            modifier = Modifier.fillMaxSize()
                        )

                        FilledTonalButton(
                            onClick = { useCyclOsmLayer = !useCyclOsmLayer },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                        ) {
                            Text(
                                text = if (useCyclOsmLayer) "CyclOSM" else "OSM Std",
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }

                        // Bascule orientation carte : Nord en haut vs Cap GPS en haut
                        FilledTonalButton(
                            onClick = { headingUpMode = !headingUpMode },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                        ) {
                            Text(
                                text = if (headingUpMode) "Cap ↑" else "Nord ↑",
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }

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

                        Surface(
                            color = Color(0xAA0F172A),
                            shape = MaterialTheme.shapes.extraSmall,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 8.dp, end = 64.dp, bottom = 8.dp)
                        ) {
                            Text(
                                text = "© OSM · CyclOSM · Appui long = menu point",
                                fontSize = 9.sp,
                                color = Color(0xFFE2E8F0),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    // Barre cache hors-ligne (osmdroid CacheManager)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = offlineCacheStatus
                                ?: if (navUi.route != null) {
                                    "Pré-télécharger les tuiles du parcours"
                                } else {
                                    "Cache hors-ligne de la zone affichée"
                                },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFCBD5E1),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )
                        OutlinedButton(
                            onClick = {
                                val mv = mapViewRef ?: return@OutlinedButton
                                if (isCachingOffline) return@OutlinedButton
                                isCachingOffline = true
                                offlineCacheStatus = "Téléchargement des tuiles hors-ligne..."
                                try {
                                    val cacheManager = CacheManager(mv)
                                    val callback = object : CacheManager.CacheManagerCallback {
                                        override fun onTaskComplete() {
                                            isCachingOffline = false
                                            offlineCacheStatus = "Carte enregistrée en cache hors-ligne !"
                                        }
                                        override fun onTaskFailed(errors: Int) {
                                            isCachingOffline = false
                                            offlineCacheStatus = "Cache terminé ($errors erreur(s))"
                                        }
                                        override fun updateProgress(
                                            progress: Int,
                                            currentZoomLevel: Int,
                                            zoomMin: Int,
                                            zoomMax: Int
                                        ) {
                                            offlineCacheStatus = "Cache hors-ligne : $progress tuiles (z$currentZoomLevel)"
                                        }
                                        override fun downloadStarted() = Unit
                                        override fun setPossibleTilesInArea(total: Int) {
                                            offlineCacheStatus = "Cache hors-ligne : $total tuiles à charger..."
                                        }
                                    }
                                    val activeRoute = navUi.route
                                    if (activeRoute != null && activeRoute.geometry.size >= 2) {
                                        val pts = ArrayList(activeRoute.geometry.map { GeoPoint(it.latitude, it.longitude) })
                                        cacheManager.downloadAreaAsyncNoUI(context, pts, 13, 16, callback)
                                    } else {
                                        cacheManager.downloadAreaAsyncNoUI(context, mv.boundingBox, 13, 15, callback)
                                    }
                                } catch (e: Exception) {
                                    isCachingOffline = false
                                    offlineCacheStatus = "Erreur cache : ${e.localizedMessage ?: "indisponible"}"
                                }
                            },
                            enabled = !isCachingOffline,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (isCachingOffline) "En cours..." else "Hors-ligne",
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // 3. Guidage actif & Projection vers l'écran B02N
        }

        val guidanceAndPlacesSection: @Composable () -> Unit = {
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
                                val activeRoute = navUi.route
                                val climbSuffix = activeRoute?.elevationGainMeters?.let { gain ->
                                    val loss = activeRoute.elevationLossMeters ?: 0
                                    " · D+ ${gain}m / D- ${loss}m"
                                } ?: ""
                                Text(
                                    text = "Total restant : ${formatMeters(proj.pathRetainDistance)}$climbSuffix$offRouteSuffix",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (proj.isOffRoute) Color(0xFFFBBF24) else Color(0xFF4ADE80)
                                )
                            }
                        }

                        // Alerte / estimation d'autonomie batterie pour cet itinéraire
                        routeBatteryAssessment?.let { assessment ->
                            val (bgColor, fgColor) = when (assessment.status) {
                                BatteryCheckStatus.OK -> Color(0xFF14532D) to Color(0xFF86EFAC)
                                BatteryCheckStatus.TIGHT -> Color(0xFF78350F) to Color(0xFFFDE68A)
                                BatteryCheckStatus.INSUFFICIENT -> Color(0xFF7F1D1D) to Color(0xFFFECACA)
                                BatteryCheckStatus.UNKNOWN -> Color(0xFF1E293B) to Color(0xFFCBD5E1)
                            }
                            Surface(
                                color = bgColor,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = assessment.summaryText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = fgColor,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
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
                                Text("← Préc.", fontSize = 12.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { viewModel.stepNavigationPreview(1) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Suiv. →", fontSize = 12.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = {
                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                    gpxRouteExportLauncher.launch("virvolt_route_$stamp.gpx")
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Exporter GPX",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("GPX", fontSize = 12.sp, maxLines = 1)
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
                            text = "Choisis une destination (adresse, favori, historique ou appui long sur la carte) pour tracer un parcours vélo sécurisé.",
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

            // 4. Favoris & Historique des destinations (Room)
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedPlacesTab == 0,
                            onClick = { selectedPlacesTab = 0 },
                            label = { Text("Favoris (${favorites.size})", fontSize = 12.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = Color(0xFFFBBF24),
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = selectedPlacesTab == 1,
                            onClick = { selectedPlacesTab = 1 },
                            label = { Text("Historique (${recentHistory.size})", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (selectedPlacesTab == 0) {
                        if (favorites.isEmpty()) {
                            Text(
                                text = "Aucun favori enregistré. Recherche une adresse ou clique sur « + Position actuelle » ci-dessus pour enregistrer Home, Work, etc.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8)
                            )
                        } else {
                            favorites.forEach { fav ->
                                SavedDestinationRow(
                                    item = fav,
                                    isFavorite = true,
                                    onNavigate = {
                                        addressQuery = fav.label
                                        viewModel.navigateToSavedDestination(fav)
                                    },
                                    onPrimaryAction = {
                                        favoriteDialogDraft = FavoriteDialogDraft(
                                            existingFavoriteId = fav.id,
                                            initialLabel = fav.label,
                                            address = fav.address,
                                            latitude = fav.latitude,
                                            longitude = fav.longitude
                                        )
                                    },
                                    onDelete = { viewModel.deleteSavedDestination(fav.id) }
                                )
                                Divider(color = Color(0xFF1E293B))
                            }
                        }
                    } else {
                        if (recentHistory.isEmpty()) {
                            Text(
                                text = "Aucune destination récente pour l'instant.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8)
                            )
                        } else {
                            recentHistory.forEach { hist ->
                                SavedDestinationRow(
                                    item = hist,
                                    isFavorite = false,
                                    onNavigate = {
                                        addressQuery = hist.label
                                        viewModel.navigateToSavedDestination(hist)
                                    },
                                    onPrimaryAction = {
                                        favoriteDialogDraft = FavoriteDialogDraft(
                                            initialLabel = hist.label,
                                            address = hist.address,
                                            latitude = hist.latitude,
                                            longitude = hist.longitude
                                        )
                                    },
                                    onDelete = { viewModel.deleteSavedDestination(hist.id) }
                                )
                                Divider(color = Color(0xFF1E293B))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { viewModel.clearDestinationHistory() }) {
                                    Text("Vider l'historique", color = Color(0xFFF87171))
                                }
                            }
                        }
                    }
                }
            }

            // 5. Statut GPS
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

            // 6. Étapes détaillées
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

        if (isLandscape) {
            // Mode guidon / paysage : carte pleine hauteur à gauche, guidage B02N + recherche à droite
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                mapSection(
                    Modifier
                        .weight(1.2f)
                        .fillMaxHeight()
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    guidanceAndPlacesSection()
                    searchAndOptionsSection()
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                searchAndOptionsSection()
                mapSection(Modifier.fillMaxWidth())
                guidanceAndPlacesSection()
            }
        }
    }
}

@Composable
private fun SavedDestinationRow(
    item: SavedDestinationEntity,
    isFavorite: Boolean,
    onNavigate: () -> Unit,
    onPrimaryAction: () -> Unit,
    onDelete: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE) }
    val dateLabel = remember(item.lastUsedMs) { dateFormat.format(Date(item.lastUsedMs)) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onNavigate)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.LocationOn,
            contentDescription = null,
            tint = if (isFavorite) Color(0xFFFBBF24) else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.address,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF94A3B8),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!isFavorite) {
                Text(
                    text = "$dateLabel · ${item.useCount}×",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF64748B)
                )
            }
        }
        IconButton(onClick = onPrimaryAction) {
            Icon(
                imageVector = if (isFavorite) Icons.Default.Edit else Icons.Default.Star,
                contentDescription = if (isFavorite) "Renommer" else "Passer en favori",
                tint = if (isFavorite) Color(0xFF94A3B8) else Color(0xFFFBBF24)
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Supprimer",
                tint = Color(0xFFF87171)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FavoriteLabelDialog(
    draft: FavoriteDialogDraft,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var labelText by remember(draft) { mutableStateOf(draft.initialLabel) }
    val presets = listOf("Home", "Work", "Famille", "Courses", "Sport")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (draft.existingFavoriteId != null) {
                    "Renommer le favori"
                } else {
                    "Enregistrer en favori"
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = draft.address,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF94A3B8),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { preset ->
                        FilterChip(
                            selected = labelText.equals(preset, ignoreCase = true),
                            onClick = { labelText = preset },
                            label = { Text(preset, fontSize = 12.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = labelText,
                    onValueChange = { labelText = it },
                    label = { Text("Nom personnalisé") },
                    placeholder = { Text("Home, Work, Gare, ...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(labelText) },
                enabled = labelText.isNotBlank()
            ) {
                Text("Enregistrer")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annuler")
            }
        }
    )
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun InteractiveOsmMap(
    gps: GpsTrackState,
    route: CyclingRoute?,
    waypoints: List<PlaceSuggestion>,
    useCyclOsm: Boolean,
    followGps: Boolean,
    headingUpMode: Boolean,
    recenterTrigger: Int,
    onMapViewReady: (MapView) -> Unit,
    onUserPan: () -> Unit,
    onLongPressCoordinate: (Double, Double) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val onUserPanState = rememberUpdatedState(onUserPan)
    val onLongPressState = rememberUpdatedState(onLongPressCoordinate)

    val mapView = remember {
        MapView(context, MapTileProviderBasic(context, CYCLOSM_TILE_SOURCE)).apply {
            setUseDataConnection(true)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            overlayManager.tilesOverlay.loadingBackgroundColor = Color(0xFF1E293B).toArgb()
            overlayManager.tilesOverlay.loadingLineColor = Color(0xFF334155).toArgb()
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

    LaunchedEffect(mapView) {
        onMapViewReady(mapView)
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
            icon = createCircleDrawable(
                fillColor = Color(0xFF2563EB).toArgb(),
                strokeColor = android.graphics.Color.WHITE,
                sizePx = 34
            )
        }
    }
    val destinationMarker = remember {
        Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = createCircleDrawable(
                fillColor = Color(0xFFEF4444).toArgb(),
                strokeColor = android.graphics.Color.WHITE,
                sizePx = 38
            )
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

    LaunchedEffect(useCyclOsm) {
        mapView.setTileSource(if (useCyclOsm) CYCLOSM_TILE_SOURCE else OSM_STANDARD_TILE_SOURCE)
        mapView.invalidate()
    }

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

            if (gps.trackPoints.size >= 2) {
                trackPolyline.setPoints(gps.trackPoints.map { GeoPoint(it.latitude, it.longitude) })
                view.overlays.add(trackPolyline)
            }

            // Marqueurs ambre pour chaque étape intermédiaire
            waypoints.forEachIndexed { idx, wp ->
                val wpMarker = Marker(view).apply {
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    position = GeoPoint(wp.latitude, wp.longitude)
                    title = "Étape ${idx + 1} : ${wp.shortName}"
                    icon = createCircleDrawable(
                        fillColor = Color(0xFFF59E0B).toArgb(),
                        strokeColor = android.graphics.Color.WHITE,
                        sizePx = 32
                    )
                }
                view.overlays.add(wpMarker)
            }

            // Rotation de la carte selon le cap GPS (mode "Cap ↑") ou Nord fixe ("Nord ↑")
            if (headingUpMode) {
                if (gps.gpsSpeedKmh >= 1.5f) {
                    view.mapOrientation = -gps.bearingDeg
                }
            } else if (view.mapOrientation != 0f) {
                view.mapOrientation = 0f
            }

            val destPt = route?.destinationPoint ?: gps.targetWaypoint
            if (destPt != null) {
                destinationMarker.position = GeoPoint(destPt.latitude, destPt.longitude)
                destinationMarker.title = route?.destinationName ?: gps.targetName ?: "Destination"
                view.overlays.add(destinationMarker)
            }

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
