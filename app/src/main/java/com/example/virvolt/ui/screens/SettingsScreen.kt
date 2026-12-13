package com.example.virvolt.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.virvolt.ble.ConnectionState
import com.example.virvolt.ble.DisplayRegisterEntry
import com.example.virvolt.data.local.BikeProfileEntity
import com.example.virvolt.utils.VirvoltViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: VirvoltViewModel,
    onOpenScanner: () -> Unit,
    onOpenTelemetryInspector: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val connectionState by viewModel.connectionState.collectAsState()
    val registers by viewModel.displayRegisters.collectAsState()
    val isReading by viewModel.isReadingRegisters.collectAsState()
    val feedback by viewModel.registerFeedback.collectAsState()
    var backupStatusMessage by remember { mutableStateOf<String?>(null) }

    val backupExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                try {
                    val json = viewModel.exportBackupJson()
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                    backupStatusMessage = "Sauvegarde JSON exportée avec succès !"
                } catch (e: Exception) {
                    backupStatusMessage = "Erreur export sauvegarde : ${e.localizedMessage ?: "échec"}"
                }
            }
        }
    }

    val backupImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                try {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    if (raw.isNullOrBlank()) {
                        backupStatusMessage = "Fichier de sauvegarde vide"
                        return@launch
                    }
                    viewModel.importBackupJson(raw).fold(
                        onSuccess = { summary ->
                            backupStatusMessage =
                                "Restauré : ${summary.bikesImported} vélo(s), ${summary.destinationsImported} destination(s), ${summary.tripsImported} trajet(s)"
                        },
                        onFailure = { err ->
                            backupStatusMessage = "Sauvegarde invalide : ${err.localizedMessage ?: "format JSON incorrect"}"
                        }
                    )
                } catch (e: Exception) {
                    backupStatusMessage = "Erreur lecture sauvegarde : ${e.localizedMessage ?: "échec"}"
                }
            }
        }
    }
    val autoReconnect by viewModel.autoReconnect.collectAsState()
    val autoStartTrip by viewModel.autoStartTrip.collectAsState()
    val autoPauseTrip by viewModel.autoPauseTrip.collectAsState()
    val voiceGuidanceEnabled by viewModel.voiceGuidanceEnabled.collectAsState()
    val headlightOffset by viewModel.headlightOffset.collectAsState()
    val headlightOn by viewModel.headlightOn.collectAsState()
    val odoScale by viewModel.odoScaleFactor.collectAsState()
    val tripScale by viewModel.tripScaleFactor.collectAsState()
    val selectedAddress by viewModel.selectedDeviceAddress.collectAsState()
    val bikeProfiles by viewModel.bikeProfiles.collectAsState()
    var editingBikeProfile by remember { mutableStateOf<BikeProfileEntity?>(null) }

    val isConnected = connectionState == ConnectionState.CONNECTED

    var odoScaleText by remember(odoScale) { mutableStateOf(odoScale.toString()) }
    var tripScaleText by remember(tripScale) { mutableStateOf(tripScale.toString()) }
    var headlightOffsetText by remember(headlightOffset) { mutableStateOf(headlightOffset.toString()) }
    var probeOffsetText by remember { mutableStateOf("51") }
    var probeValueText by remember { mutableStateOf("1") }

    // Dialogue d'édition d'un profil vélo (nom + taille de roue)
    editingBikeProfile?.let { profile ->
        var nameInput by remember(profile) { mutableStateOf(profile.displayName) }
        var wheelInput by remember(profile) { mutableStateOf(profile.wheelDiameterInches.toString()) }
        AlertDialog(
            onDismissRequest = { editingBikeProfile = null },
            title = { Text("Modifier le profil vélo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "MAC : ${profile.macAddress}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF94A3B8)
                    )
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Nom du vélo") },
                        placeholder = { Text("Vélo Florian, Vélo Madame...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = wheelInput,
                        onValueChange = { wheelInput = it },
                        label = { Text("Taille de roue (pouces)") },
                        placeholder = { Text("27.5") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveBikeProfile(
                            macAddress = profile.macAddress,
                            displayName = nameInput,
                            wheelDiameterInches = wheelInput.replace(',', '.').toFloatOrNull()
                                ?: profile.wheelDiameterInches,
                            odoScale = profile.odoScaleFactor,
                            tripScale = profile.tripScaleFactor,
                            headlightOffset = profile.headlightOffset
                        )
                        editingBikeProfile = null
                    },
                    enabled = nameInput.isNotBlank()
                ) {
                    Text("Enregistrer")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingBikeProfile = null }) {
                    Text("Annuler")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Réglages B02N (table 0x10)") }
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
            if (feedback != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF172554)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = feedback!!,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF93C5FD),
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Connexion & Vélo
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
                        text = "Connexion BLE",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "MAC actuelle : $selectedAddress",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF94A3B8)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Reconnexion automatique", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = autoReconnect,
                            onCheckedChange = { viewModel.setAutoReconnect(it) }
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenScanner,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Scanner / Changer de vélo BLE")
                    }
                    OutlinedButton(
                        onClick = onOpenTelemetryInspector,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Inspecteur télémétrie (trames brutes)")
                    }
                }
            }

            // Profils multi-vélos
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
                        text = "Profils multi-vélos (${bikeProfiles.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Chaque vélo conserve son nom, sa taille de roue, ses coefficients ODO/Trip et ses statistiques de trajets séparées.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                    if (bikeProfiles.isEmpty()) {
                        Text(
                            text = "Appaire un vélo via QR code ou le scanner BLE pour créer son profil.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                    } else {
                        bikeProfiles.forEach { profile ->
                            val isActive = profile.macAddress.equals(selectedAddress, ignoreCase = true)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isActive) "${profile.displayName} (actif)" else profile.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isActive) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${profile.macAddress} · ${profile.wheelDiameterInches}\"",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = Color(0xFF94A3B8)
                                    )
                                }
                                if (!isActive) {
                                    TextButton(
                                        onClick = { viewModel.switchToBikeProfile(profile, connectImmediately = true) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text("Activer")
                                    }
                                }
                                IconButton(onClick = { editingBikeProfile = profile }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Renommer le vélo",
                                        tint = Color(0xFF94A3B8)
                                    )
                                }
                                if (!isActive) {
                                    IconButton(onClick = { viewModel.deleteBikeProfile(profile.macAddress) }) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Supprimer profil",
                                            tint = Color(0xFFF87171)
                                        )
                                    }
                                }
                            }
                            Divider(color = Color(0xFF1E293B))
                        }
                    }
                }
            }

            // Sauvegarde / Restauration locale JSON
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
                        text = "Sauvegarde & Restauration (JSON)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Exporte ou restaure tes profils vélos, favoris, historique de destinations et trajets enregistrés lors d'un changement de téléphone.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                    if (backupStatusMessage != null) {
                        Text(
                            text = backupStatusMessage!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF4ADE80)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                backupExportLauncher.launch("virvolt_backup_$stamp.json")
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Exporter JSON", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                backupImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Importer JSON", maxLines = 1)
                        }
                    }
                }
            }

            // Mode conduite (téléphone dans la poche)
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
                        text = "Mode conduite (téléphone en poche)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Un service actif en arrière-plan maintient automatiquement le GPS, le trajet et les flèches B02N même écran éteint.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Démarrage auto des trajets", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Démarre dès que le vélo roule (> 2,5 km/h)",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = autoStartTrip,
                            onCheckedChange = { viewModel.setAutoStartTrip(it) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Pause auto aux feux rouges", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Met en pause à l'arrêt et reprend au redémarrage",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = autoPauseTrip,
                            onCheckedChange = { viewModel.setAutoPauseTrip(it) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Guidage vocal (français)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Annonce les virages dans le casque / haut-parleur",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Switch(
                            checked = voiceGuidanceEnabled,
                            onCheckedChange = { viewModel.setVoiceGuidanceEnabled(it) }
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.testVoiceGuidance() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Tester la voix de guidage")
                    }
                }
            }

            // Phare (test et réglage de l'offset)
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
                        text = "Commande Phare (table 0x10)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Protocole §11 : l'offset exact du phare est à confirmer (candidat par défaut : 57). Ajuste l'offset et teste ON/OFF lorsque le vélo est connecté.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = headlightOffsetText,
                            onValueChange = { text ->
                                headlightOffsetText = text.filter { it.isDigit() }
                                headlightOffsetText.toIntOrNull()?.let { viewModel.setHeadlightOffset(it) }
                            },
                            label = { Text("Offset") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.width(100.dp)
                        )
                        Button(
                            onClick = { viewModel.toggleHeadlight() },
                            enabled = isConnected,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = if (headlightOn) Color(0xFFFBBF24) else MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (headlightOn) "Éteindre (0x00)" else "Allumer (0x01)")
                        }
                    }
                }
            }

            // Calibration des coefficients distance (§9)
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
                        text = "Calibration distances (ODO / Trip)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = odoScaleText,
                            onValueChange = { odoScaleText = it },
                            label = { Text("Coeff ODO") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = tripScaleText,
                            onValueChange = { tripScaleText = it },
                            label = { Text("Coeff Trip") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = {
                            val odo = odoScaleText.toFloatOrNull()
                            val trip = tripScaleText.toFloatOrNull()
                            if (odo != null && trip != null) {
                                viewModel.updateCalibrationScales(odo, trip)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Appliquer les coefficients")
                    }
                }
            }

            // Lecture / écriture manuelle sécurisée (table 0x10 uniquement)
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
                        text = "Test registre table 0x10 (1 octet)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Restreint à la table 0x10 (écran) pour ne jamais couper le lien BLE.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = probeOffsetText,
                            onValueChange = { probeOffsetText = it.filter { c -> c.isDigit() } },
                            label = { Text("Offset (0..255)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = probeValueText,
                            onValueChange = { probeValueText = it.filter { c -> c.isDigit() } },
                            label = { Text("Valeur (0..255)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                probeOffsetText.toIntOrNull()?.let { viewModel.readSingleRegister(it, 1) }
                            },
                            enabled = isConnected,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Lire (READ)")
                        }
                        Button(
                            onClick = {
                                val off = probeOffsetText.toIntOrNull()
                                val value = probeValueText.toIntOrNull()
                                if (off != null && value != null) {
                                    viewModel.writeRegisterByte(off, value)
                                }
                            },
                            enabled = isConnected,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Écrire (WRITE)")
                        }
                    }
                }
            }

            // Dump complet de la table 0x10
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
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Registres connus (table 0x10)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Button(
                            onClick = { viewModel.readAllDisplayRegisters() },
                            enabled = isConnected && !isReading,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            if (isReading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Tout lire")
                        }
                    }

                    registers.forEach { entry ->
                        RegisterRow(
                            entry = entry,
                            canRead = isConnected && !isReading,
                            onRead = { viewModel.readSingleRegister(entry.offset, entry.length) }
                        )
                        Divider(color = Color(0xFF334155))
                    }
                }
            }
        }
    }
}

@Composable
private fun RegisterRow(
    entry: DisplayRegisterEntry,
    canRead: Boolean,
    onRead: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "off ${entry.offset} (${entry.length}B) · ${entry.label}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "${entry.decodedPreview()}  [${entry.hexValue()}]",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = if (entry.rawBytes != null) Color(0xFF4ADE80) else Color(0xFF64748B)
            )
        }
        TextButton(
            onClick = onRead,
            enabled = canRead
        ) {
            Text("Lire")
        }
    }
}
