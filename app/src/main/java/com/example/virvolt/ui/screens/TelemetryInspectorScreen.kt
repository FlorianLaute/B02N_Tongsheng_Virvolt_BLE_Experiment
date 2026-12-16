package com.example.virvolt.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.example.virvolt.ble.B02nFaultDecoder
import com.example.virvolt.ble.ConnectionState
import com.example.virvolt.ble.TelemetryRecordSnapshot
import com.example.virvolt.utils.VirvoltViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TelemetryInspectorScreen(
    viewModel: VirvoltViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val connectionState by viewModel.connectionState.collectAsState()
    val telemetry by viewModel.telemetry.collectAsState()
    val deviceAddress by viewModel.selectedDeviceAddress.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Inspecteur télémétrie") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = "Retour"
                        )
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
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Trames reçues : ${telemetry.totalFramesReceived} · État : ${connectionState.name}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "MAC : $deviceAddress",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF94A3B8)
                    )
                    Text(
                        text = "TRIP (id=1[11..14]) : ${telemetry.rawTripCounter ?: "—"} · ODO (id=1[15..18]) : ${telemetry.rawOdometer ?: "—"} · Temps (id=9[0..3]) : ${telemetry.totalRidingTimeSec?.let { "${it}s" } ?: "—"}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF38BDF8)
                    )
                    Text(
                        text = "Les octets surlignés en jaune ont changé sur la dernière trame reçue (cmd=0x06).",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                }
            }

            // Diagnostic code défaut moteur / contrôleur B02N
            var lookupCodeText by remember { mutableStateOf("") }
            val lookupFault = remember(lookupCodeText) {
                val parsed = lookupCodeText.trim().let { raw ->
                    if (raw.startsWith("0x", ignoreCase = true)) {
                        raw.drop(2).toIntOrNull(16)
                    } else {
                        raw.toIntOrNull()
                    }
                }
                parsed?.let { B02nFaultDecoder.decode(it) }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (telemetry.activeFault != null) Color(0xFF7F1D1D) else MaterialTheme.colorScheme.surface
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val activeFault = telemetry.activeFault
                    Text(
                        text = if (activeFault != null) {
                            "Défaut actif : ${activeFault.formattedCode} · ${activeFault.title}"
                        } else {
                            "Diagnostic moteur / B02N : OK (code 0x00)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (activeFault != null) Color(0xFFFCA5A5) else Color(0xFF4ADE80)
                    )
                    if (activeFault != null) {
                        Text(activeFault.description, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Conseil : ${activeFault.advice}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFDE68A)
                        )
                    }
                    OutlinedTextField(
                        value = lookupCodeText,
                        onValueChange = { lookupCodeText = it },
                        label = { Text("Consulter un code erreur (ex. 8, 21, 30, 0x09)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (lookupFault != null) {
                        Text(
                            text = "${lookupFault.formattedCode} — ${lookupFault.title} : ${lookupFault.description} (${lookupFault.advice})",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF93C5FD)
                        )
                    }
                }
            }

            if (telemetry.records.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = if (connectionState == ConnectionState.CONNECTED) {
                            "En attente des trames cmd=0x06 du vélo..."
                        } else {
                            "Aucune trame reçue. Connecte le vélo depuis le tableau de bord pour observer les blocs id=1 et id=9 en direct."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8),
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                telemetry.records.entries
                    .sortedBy { it.key }
                    .forEach { (_, record) ->
                        TelemetryRecordInspectorCard(record)
                    }
            }
        }
    }
}

@Composable
private fun TelemetryRecordInspectorCard(record: TelemetryRecordSnapshot) {
    val description = when (record.id) {
        1 -> "Bloc tableau de bord (21 B : vitesse, TRIP, ODO)"
        9 -> "Bloc temps / stats (16 B : temps roulage s)"
        else -> "Bloc télémétrie"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF0B1120))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "id=${record.id} · $description",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF38BDF8),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${record.bytes.size}B · #${record.updateCount}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    softWrap = false
                )
            }

            val chunkedIndices = record.bytes.indices.chunked(7)
            chunkedIndices.forEach { rowIndices ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    rowIndices.forEach { idx ->
                        val changed = idx in record.changedIndices
                        val byteVal = record.bytes[idx].toInt() and 0xFF
                        Surface(
                            color = if (changed) Color(0xFFFBBF24) else Color(0xFF1E293B),
                            shape = MaterialTheme.shapes.extraSmall,
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = idx.toString(),
                                    fontSize = 9.sp,
                                    color = if (changed) Color.Black else Color(0xFF64748B),
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = "%02X".format(byteVal),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (changed) FontWeight.Bold else FontWeight.Normal,
                                    color = if (changed) Color.Black else Color.White,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                    repeat(7 - rowIndices.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
