package com.example.virvolt.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.virvolt.ble.ConnectionState
import com.example.virvolt.ble.FaultSeverity
import com.example.virvolt.navigation.BatteryRangeEstimator
import com.example.virvolt.utils.VirvoltViewModel
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: VirvoltViewModel,
    onOpenScanner: () -> Unit,
    onScanQrCode: () -> Unit,
    modifier: Modifier = Modifier
) {
    val connectionState by viewModel.connectionState.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val deviceAddress by viewModel.selectedDeviceAddress.collectAsState()
    val deviceName by viewModel.selectedDeviceName.collectAsState()
    val rssi by viewModel.rssi.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val activeTrip by viewModel.activeTrip.collectAsState()
    val trips by viewModel.trips.collectAsState()
    val bikeProfiles by viewModel.bikeProfiles.collectAsState()
    val autoStartTrip by viewModel.autoStartTrip.collectAsState()
    val gpsState by viewModel.gpsState.collectAsState()
    val rangeEstimate = remember(telemetry.batteryPercent, telemetry.pasLevel, trips) {
        BatteryRangeEstimator.estimateRemainingRange(
            batteryPercent = telemetry.batteryPercent,
            pasLevel = telemetry.pasLevel,
            pastTrips = trips
        )
    }
    val headlightOn by viewModel.headlightOn.collectAsState()

    val stateColor = when (connectionState) {
        ConnectionState.CONNECTED -> Color(0xFF4ADE80)
        ConnectionState.CONNECTING -> Color(0xFFFBBF24)
        ConnectionState.ERROR -> Color(0xFFF87171)
        ConnectionState.DISCONNECTING -> Color(0xFFFB923C)
        ConnectionState.DISCONNECTED -> Color(0xFF94A3B8)
    }

    val stateLabel = when (connectionState) {
        ConnectionState.CONNECTED -> "CONNECTÉ"
        ConnectionState.CONNECTING -> "CONNEXION..."
        ConnectionState.ERROR -> "ERREUR"
        ConnectionState.DISCONNECTING -> "DÉCONNEXION..."
        ConnectionState.DISCONNECTED -> "DÉCONNECTÉ"
    }

    val useBleSpeed = connectionState == ConnectionState.CONNECTED || telemetry.records.containsKey(1)
    val displayedSpeed = when {
        useBleSpeed -> telemetry.speedKmh
        gpsState.isTracking -> gpsState.gpsSpeedKmh
        else -> 0f
    }
    val speedSource = if (useBleSpeed) "BLE" else "GPS"

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.screenWidthDp >= 600

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Virvolt 900 B02N") },
                actions = {
                    IconButton(onClick = onOpenScanner) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Scanner BLE"
                        )
                    }
                }
            )
        },
        modifier = modifier
    ) { padding ->
        val connectionAndFaultSection: @Composable () -> Unit = {
            // Carte de connexion BLE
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
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (connectionState == ConnectionState.CONNECTING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = stateColor
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(stateColor)
                                )
                            }
                            Text(
                                text = "$stateLabel · $deviceName",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = stateColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (rssi != null) {
                            Text(
                                text = "$rssi dBm",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }

                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCBD5E1)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.connect() },
                            enabled = connectionState != ConnectionState.CONNECTING &&
                                connectionState != ConnectionState.CONNECTED,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            AdaptiveSingleLineText(text = "Connecter")
                        }
                        OutlinedButton(
                            onClick = { viewModel.disconnect() },
                            enabled = connectionState == ConnectionState.CONNECTED ||
                                connectionState == ConnectionState.CONNECTING,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            AdaptiveSingleLineText(text = "Déconnecter")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "MAC : ${deviceAddress.ifBlank { "Non configurée" }}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onScanQrCode,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            AdaptiveSingleLineText(
                                text = "Scanner QR",
                                maxFontSize = 12.sp
                            )
                        }
                    }

                    // Sélecteur rapide multi-vélos si >= 2 vélos enregistrés
                    if (bikeProfiles.size >= 2) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(bikeProfiles, key = { it.macAddress }) { profile ->
                                val isCurrent = profile.macAddress.equals(deviceAddress, ignoreCase = true)
                                FilterChip(
                                    selected = isCurrent,
                                    onClick = {
                                        if (!isCurrent) {
                                            viewModel.switchToBikeProfile(profile, connectImmediately = true)
                                        }
                                    },
                                    label = { Text(profile.displayName, fontSize = 12.sp, maxLines = 1) }
                                )
                            }
                        }
                    }
                }
            }

            // Alerte défaut moteur / contrôleur B02N (si code != 0)
            telemetry.activeFault?.let { fault ->
                val isCritical = fault.severity == FaultSeverity.CRITICAL
                val bgColor = if (isCritical) Color(0xFF7F1D1D) else Color(0xFF78350F)
                val accentColor = if (isCritical) Color(0xFFFCA5A5) else Color(0xFFFDE68A)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = bgColor)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Alerte défaut vélo",
                                tint = accentColor
                            )
                            Text(
                                text = "${fault.formattedCode} · ${fault.title}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                        Text(
                            text = fault.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFF8FAFC)
                        )
                        Text(
                            text = "Conseil : ${fault.advice}",
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor
                        )
                    }
                }
            }

            // Compteur principal style écran B02N
        }

        val speedometerSection: @Composable () -> Unit = {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val isLightOn = telemetry.headlightOn ?: headlightOn
                    val pasDisplay = when {
                        telemetry.pasLevel != null && telemetry.maxPasLevel != null ->
                            "${telemetry.pasLevel}/${telemetry.maxPasLevel}"
                        telemetry.pasLevel != null -> telemetry.pasLevel.toString()
                        else -> "—"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MetricBadge(
                            label = "PAS",
                            value = pasDisplay,
                            accent = Color(0xFF38BDF8)
                        )

                        FilledTonalButton(
                            onClick = { viewModel.toggleHeadlight() },
                            enabled = connectionState == ConnectionState.CONNECTED,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = "Phare",
                                tint = if (isLightOn) Color(0xFFFBBF24) else Color(0xFF94A3B8),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            AdaptiveSingleLineText(
                                text = if (isLightOn) "Phare ON" else "Phare OFF",
                                maxFontSize = 12.sp
                            )
                        }

                        MetricBadge(
                            label = "BAT",
                            value = telemetry.batteryPercent?.let { pct ->
                                val km = rangeEstimate.estimatedRangeKm?.toInt()
                                if (km != null) "$pct% · ~${km}km" else "$pct%"
                            } ?: "—",
                            accent = Color(0xFF4ADE80)
                        )
                    }

                    Spacer(Modifier.height(12.dp))

                    Text(
                        text = String.format(Locale.US, "%.1f", displayedSpeed),
                        fontSize = 64.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = FontFamily.Monospace,
                        color = Color.White
                    )
                    Text(
                        text = "km/h ($speedSource)",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFF38BDF8)
                    )

                    Spacer(Modifier.height(16.dp))
                    Divider(color = Color(0xFF1E293B))
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        BottomStatItem(
                            label = "ODO",
                            value = telemetry.odometerKm?.let {
                                String.format(Locale.US, "%.1f km", it)
                            } ?: "—"
                        )
                        BottomStatItem(
                            label = "TRIP",
                            value = telemetry.tripKm?.let {
                                String.format(Locale.US, "%.2f km", it)
                            } ?: "—"
                        )
                        BottomStatItem(
                            label = "ROULAGE",
                            value = telemetry.totalRidingTimeSec?.let { formatDuration(it) } ?: "—"
                        )
                        BottomStatItem(
                            label = "GPS",
                            value = String.format(Locale.US, "%.1f", gpsState.gpsSpeedKmh)
                        )
                    }
                }
            }

            // Enregistreur de trajet (compact, sur une seule ligne)
        }

        val tripSection: @Composable () -> Unit = {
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
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val tripLabel = when {
                            activeTrip.isRecording && activeTrip.isPaused && activeTrip.autoPaused ->
                                "En pause (auto)"
                            activeTrip.isRecording && activeTrip.isPaused ->
                                "En pause"
                            activeTrip.isRecording && activeTrip.startedAutomatically ->
                                "Trajet auto"
                            activeTrip.isRecording ->
                                "Trajet en cours"
                            autoStartTrip ->
                                "Trajet (auto)"
                            else ->
                                "Trajet"
                        }
                        val tripColor = when {
                            activeTrip.isRecording && activeTrip.isPaused -> Color(0xFFFBBF24)
                            activeTrip.isRecording -> Color(0xFF4ADE80)
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                        Text(
                            text = tripLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = tripColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (activeTrip.isRecording) {
                            OutlinedButton(
                                onClick = { viewModel.toggleTripPause() },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                AdaptiveSingleLineText(
                                    text = if (activeTrip.isPaused) "Reprendre" else "Pause",
                                    maxFontSize = 12.sp
                                )
                            }
                            Button(
                                onClick = { viewModel.stopAndSaveTrip() },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                AdaptiveSingleLineText(
                                    text = "Arrêter",
                                    color = Color.White,
                                    maxFontSize = 12.sp
                                )
                            }
                        } else {
                            Button(
                                onClick = { viewModel.startTripRecording() },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                AdaptiveSingleLineText(
                                    text = "Démarrer",
                                    maxFontSize = 13.sp
                                )
                            }
                        }
                    }

                    if (activeTrip.isRecording) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            BottomStatItem(
                                label = if (activeTrip.pausedSec > 0L) "ROULAGE" else "DURÉE",
                                value = formatDuration(activeTrip.elapsedSec)
                            )
                            BottomStatItem(
                                label = "DISTANCE",
                                value = String.format(Locale.US, "%.2f km", activeTrip.distanceKm)
                            )
                            BottomStatItem(
                                label = "MOY / MAX",
                                value = String.format(
                                    Locale.US,
                                    "%.1f / %.1f",
                                    activeTrip.avgSpeedKmh,
                                    activeTrip.maxSpeedKmh
                                )
                            )
                        }
                        if (activeTrip.pausedSec > 0L) {
                            Text(
                                text = "Temps en pause cumulé : ${formatDuration(activeTrip.pausedSec)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }
                }
            }
        }

        if (isLandscape) {
            // Mode guidon / paysage : compteur B02N géant à gauche, connexion & trajet à droite
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier
                        .weight(1.1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center
                ) {
                    speedometerSection()
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    connectionAndFaultSection()
                    tripSection()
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
                connectionAndFaultSection()
                speedometerSection()
                tripSection()
            }
        }
    }
}

/**
 * Texte de bouton sur une seule ligne qui réduit automatiquement sa taille si le texte déborde
 * (évite le passage sur 2 lignes même avec une grande taille de police système).
 */
@Composable
private fun AdaptiveSingleLineText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    maxFontSize: TextUnit = 13.sp,
    minFontSize: TextUnit = 10.sp
) {
    var fontSize by remember(text, maxFontSize) { mutableStateOf(maxFontSize) }

    Text(
        text = text,
        color = color,
        fontSize = fontSize,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { result ->
            if (result.didOverflowWidth && fontSize > minFontSize) {
                fontSize = (fontSize.value - 1f).coerceAtLeast(minFontSize.value).sp
            }
        },
        modifier = modifier
    )
}

@Composable
private fun MetricBadge(label: String, value: String, accent: Color) {
    Surface(
        color = Color(0xFF1E293B),
        shape = MaterialTheme.shapes.small
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF94A3B8)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = accent
            )
        }
    }
}

@Composable
private fun BottomStatItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF94A3B8)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            softWrap = false
        )
    }
}

private fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
