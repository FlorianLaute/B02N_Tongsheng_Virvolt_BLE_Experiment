package com.example.virvolt.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.virvolt.data.local.TripEntity
import com.example.virvolt.utils.VirvoltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripsScreen(
    viewModel: VirvoltViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val trips by viewModel.trips.collectAsState()
    val activeTrip by viewModel.activeTrip.collectAsState()

    var pendingExportTrip by remember { mutableStateOf<TripEntity?>(null) }
    var exportMessage by remember { mutableStateOf<String?>(null) }

    val gpxExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/gpx+xml")
    ) { uri ->
        val trip = pendingExportTrip
        pendingExportTrip = null
        if (uri != null && trip != null) {
            try {
                val gpxContent = viewModel.buildGpxForTrip(trip)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(gpxContent.toByteArray(Charsets.UTF_8))
                }
                exportMessage = "Trace GPX exportée avec succès !"
            } catch (e: Exception) {
                exportMessage = "Erreur export GPX : ${e.localizedMessage ?: "échec écriture"}"
            }
        }
    }

    val totalDistance = remember(trips) { trips.sumOf { it.distanceKm.toDouble() }.toFloat() }
    val totalDurationSec = remember(trips) { trips.sumOf { it.durationSec } }
    val bestMaxSpeed = remember(trips) { trips.maxOfOrNull { it.maxSpeedKmh } ?: 0f }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Historique des trajets") },
                actions = {
                    if (trips.isNotEmpty()) {
                        TextButton(onClick = { viewModel.clearAllTrips() }) {
                            Text("Vider", color = Color(0xFFF87171))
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (exportMessage != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF172554))
                ) {
                    Text(
                        text = exportMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF93C5FD),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Statistiques globales Room
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SummaryStat("TRAJETS", trips.size.toString())
                    SummaryStat("DISTANCE", String.format(Locale.US, "%.1f km", totalDistance))
                    SummaryStat("DURÉE", formatTripDuration(totalDurationSec))
                    SummaryStat("V. MAX", String.format(Locale.US, "%.1f", bestMaxSpeed))
                }
            }

            // Contrôle d'enregistrement rapide
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (activeTrip.isRecording) Color(0xFF14532D) else MaterialTheme.colorScheme.surface
                )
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
                            text = if (activeTrip.isRecording) "Enregistrement en cours" else "Nouveau trajet",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (activeTrip.isRecording) {
                                "${formatTripDuration(activeTrip.elapsedSec)} · ${String.format(Locale.US, "%.2f km", activeTrip.distanceKm)} · max ${String.format(Locale.US, "%.1f km/h", activeTrip.maxSpeedKmh)}"
                            } else {
                                "Sauvegarde locale + trace GPS exportable en GPX"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                    }
                    if (activeTrip.isRecording) {
                        Button(
                            onClick = { viewModel.stopAndSaveTrip() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                        ) {
                            Text("Sauver", color = Color.White)
                        }
                    } else {
                        Button(onClick = { viewModel.startTripRecording() }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Start")
                        }
                    }
                }
            }

            if (trips.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Aucun trajet enregistré pour l'instant.\nLance un enregistrement depuis le tableau de bord ou roule avec le démarrage auto.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFF94A3B8)
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(trips, key = { it.id }) { trip ->
                        TripCard(
                            trip = trip,
                            onExportGpx = {
                                pendingExportTrip = trip
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US)
                                    .format(Date(trip.startTimeMs))
                                gpxExportLauncher.launch("virvolt_trajet_$stamp.gpx")
                            },
                            onDelete = { viewModel.deleteTrip(trip.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF94A3B8)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun TripCard(
    trip: TripEntity,
    onExportGpx: () -> Unit,
    onDelete: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE) }
    val dateText = remember(trip.startTimeMs) { dateFormat.format(Date(trip.startTimeMs)) }
    val hasGpxTrack = trip.trackJson.isNotBlank()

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
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = dateText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "%.2f km · %s · moy %.1f · max %.1f km/h",
                        trip.distanceKm,
                        formatTripDuration(trip.durationSec),
                        trip.avgSpeedKmh,
                        trip.maxSpeedKmh
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1)
                )
                val extras = buildList {
                    if (trip.elevationGainM >= 1f) {
                        add("D+ ${trip.elevationGainM.toInt()} m")
                    }
                    val startBat = trip.startBatteryPercent
                    val endBat = trip.endBatteryPercent
                    if (startBat != null && endBat != null) {
                        val delta = endBat - startBat
                        add("Bat $startBat% -> $endBat% (${if (delta > 0) "+$delta" else "$delta"}%)")
                    }
                }
                if (extras.isNotEmpty()) {
                    Text(
                        text = extras.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF4ADE80)
                    )
                }
                if (trip.startOdoRaw != null && trip.endOdoRaw != null) {
                    Text(
                        text = "ODO brut : ${trip.startOdoRaw} -> ${trip.endOdoRaw} (${trip.deviceAddress})",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF64748B)
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasGpxTrack) {
                    IconButton(onClick = onExportGpx) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Exporter en GPX",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Supprimer trajet",
                        tint = Color(0xFFF87171)
                    )
                }
            }
        }
    }
}

private fun formatTripDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) {
        String.format(Locale.US, "%dh%02dm", h, m)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
