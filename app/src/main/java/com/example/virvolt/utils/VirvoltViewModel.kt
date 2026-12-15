package com.example.virvolt.utils

import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.virvolt.VirvoltApplication
import com.example.virvolt.ble.B02nNavIcon
import com.example.virvolt.ble.BikeQrParser
import com.example.virvolt.ble.ConnectionState
import com.example.virvolt.ble.DecodedTelemetry
import com.example.virvolt.ble.DisplayRegisterEntry
import com.example.virvolt.ble.DisplayRegisters
import com.example.virvolt.ble.ScannedBleDevice
import com.example.virvolt.ble.TelemetryDecoder
import com.example.virvolt.ble.VirvoltClient
import com.example.virvolt.data.local.BackupCodec
import com.example.virvolt.data.local.BackupRestoreSummary
import com.example.virvolt.data.local.BikeProfileEntity
import com.example.virvolt.data.local.SavedDestinationEntity
import com.example.virvolt.data.local.TripEntity
import com.example.virvolt.navigation.CyclingProfile
import com.example.virvolt.navigation.CyclingRoute
import com.example.virvolt.navigation.GpsFixCandidate
import com.example.virvolt.navigation.GpsFixFilter
import com.example.virvolt.navigation.GpsPoint
import com.example.virvolt.navigation.GpsTrackState
import com.example.virvolt.navigation.GpxCodec
import com.example.virvolt.navigation.NavigationProjectionUpdate
import com.example.virvolt.navigation.PlaceSuggestion
import com.example.virvolt.navigation.RoutingService
import com.example.virvolt.navigation.TripAutoAction
import com.example.virvolt.navigation.TripAutoControl
import com.example.virvolt.navigation.TripMetricSample
import com.example.virvolt.navigation.TripMetricsCodec
import com.example.virvolt.navigation.VoiceGuidanceManager
import com.example.virvolt.navigation.VoiceGuidancePlanner
import com.example.virvolt.service.RideForegroundService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class NavigationUiState(
    val isSearching: Boolean = false,
    val suggestions: List<PlaceSuggestion> = emptyList(),
    val selectedProfile: CyclingProfile = CyclingProfile.SAFE,
    val waypoints: List<PlaceSuggestion> = emptyList(),
    val selectedDestination: PlaceSuggestion? = null,
    val isCalculatingRoute: Boolean = false,
    val isRerouting: Boolean = false,
    val autoRerouteEnabled: Boolean = true,
    val rerouteCount: Int = 0,
    val route: CyclingRoute? = null,
    val isProjectingToBike: Boolean = false,
    val currentStepIndex: Int = 0,
    val projection: NavigationProjectionUpdate? = null,
    val statusMessage: String? = null
)

data class ActiveTripState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val autoPaused: Boolean = false,
    val startedAutomatically: Boolean = false,
    val startTimeMs: Long = 0L,
    val elapsedSec: Long = 0L,
    val pausedSec: Long = 0L,
    val distanceKm: Float = 0f,
    val maxSpeedKmh: Float = 0f,
    val avgSpeedKmh: Float = 0f,
    val startOdoRaw: Long? = null,
    val startGpsDistanceKm: Float = 0f
)

/**
 * ViewModel central de l'application Virvolt 900 B02N
 */
class VirvoltViewModel(
    private val app: VirvoltApplication
) : AndroidViewModel(app) {

    companion object {
        private const val TAG = "VirvoltViewModel"
    }

    private val prefs = app.devicePreferences
    private val tripDao = app.database.tripDao()
    private val destinationDao = app.database.destinationDao()
    private val bikeProfileDao = app.database.bikeProfileDao()
    private val bleScanner = app.bleScanner
    private val gpsTracker = app.gpsTracker

    private val telemetryDecoder = TelemetryDecoder(
        odoScaleFactor = prefs.odoScaleFactor,
        tripScaleFactor = prefs.tripScaleFactor
    )

    private var virvoltClient: VirvoltClient? = null
    private var clientObserversJob: Job? = null
    private var connectJob: Job? = null
    private var tripTimerJob: Job? = null
    private var navigationProjectionJob: Job? = null
    private var rerouteJob: Job? = null
    private var consecutiveOffRouteCount: Int = 0
    private var lastRerouteTimestampMs: Long = 0L

    private val tripAutoControl = TripAutoControl()
    private val voicePlanner = VoiceGuidancePlanner()
    private val voiceGuidance = VoiceGuidanceManager(app)
    private var activeMovingMs: Long = 0L
    private var accumulatedPausedMs: Long = 0L
    private var lastTripTickMs: Long = 0L
    private var lastForegroundNotifMs: Long = 0L
    private val activeTripPoints = mutableListOf<GpsPoint>()
    private var activeTripGpsDistanceKm: Float = 0f
    private var lastRecordedTripFixTimeMs: Long = 0L
    private var tripStartCounterRaw: Int? = null
    private val activeTripSamples = mutableListOf<TripMetricSample>()
    private var lastSampleElapsedSec: Long = -10L
    private var tripStartBatteryPercent: Int? = null

    private val _autoStartTrip = MutableStateFlow(prefs.autoStartTrip)
    val autoStartTrip: StateFlow<Boolean> = _autoStartTrip.asStateFlow()

    private val _autoPauseTrip = MutableStateFlow(prefs.autoPauseTrip)
    val autoPauseTrip: StateFlow<Boolean> = _autoPauseTrip.asStateFlow()

    private val _voiceGuidanceEnabled = MutableStateFlow(prefs.voiceGuidanceEnabled)
    val voiceGuidanceEnabled: StateFlow<Boolean> = _voiceGuidanceEnabled.asStateFlow()

    // --- BLE Scanner & sélection ---
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = bleScanner.devices
    val isScanning: StateFlow<Boolean> = bleScanner.isScanning
    val scanError: StateFlow<String?> = bleScanner.scanError

    private val _selectedDeviceAddress = MutableStateFlow(prefs.lastDeviceAddress)
    val selectedDeviceAddress: StateFlow<String> = _selectedDeviceAddress.asStateFlow()

    private val _selectedDeviceName = MutableStateFlow(prefs.lastDeviceName)
    val selectedDeviceName: StateFlow<String> = _selectedDeviceName.asStateFlow()

    private val _autoReconnect = MutableStateFlow(prefs.autoReconnect)
    val autoReconnect: StateFlow<Boolean> = _autoReconnect.asStateFlow()

    // --- Connexion & Télémétrie ---
    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow(
        if (prefs.lastDeviceAddress.isBlank()) {
            "Aucun vélo appairé — scanne le QR code ou un vélo BLE"
        } else {
            "Déconnecté (${prefs.lastDeviceAddress})"
        }
    )
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _rssi = MutableStateFlow<Int?>(null)
    val rssi: StateFlow<Int?> = _rssi.asStateFlow()

    private val _telemetry = MutableStateFlow(DecodedTelemetry())
    val telemetry: StateFlow<DecodedTelemetry> = _telemetry.asStateFlow()

    // --- Réglages écran B02N (table 0x10) & Phare ---
    private val _displayRegisters = MutableStateFlow(DisplayRegisters.defaultSchema)
    val displayRegisters: StateFlow<List<DisplayRegisterEntry>> = _displayRegisters.asStateFlow()

    private val _isReadingRegisters = MutableStateFlow(false)
    val isReadingRegisters: StateFlow<Boolean> = _isReadingRegisters.asStateFlow()

    private val _registerFeedback = MutableStateFlow<String?>(null)
    val registerFeedback: StateFlow<String?> = _registerFeedback.asStateFlow()

    private val _headlightOffset = MutableStateFlow(prefs.headlightOffset)
    val headlightOffset: StateFlow<Int> = _headlightOffset.asStateFlow()

    private val _headlightOn = MutableStateFlow(false)
    val headlightOn: StateFlow<Boolean> = _headlightOn.asStateFlow()

    private val _odoScaleFactor = MutableStateFlow(prefs.odoScaleFactor)
    val odoScaleFactor: StateFlow<Float> = _odoScaleFactor.asStateFlow()

    private val _tripScaleFactor = MutableStateFlow(prefs.tripScaleFactor)
    val tripScaleFactor: StateFlow<Float> = _tripScaleFactor.asStateFlow()

    // --- Trajets & Profils multi-vélos (Room) ---
    val trips: StateFlow<List<TripEntity>> = tripDao.observeAll().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    val bikeProfiles: StateFlow<List<BikeProfileEntity>> = bikeProfileDao.observeAll().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    private val _activeTrip = MutableStateFlow(ActiveTripState())
    val activeTrip: StateFlow<ActiveTripState> = _activeTrip.asStateFlow()

    // --- GPS / Navigation ---
    val gpsState: StateFlow<GpsTrackState> = gpsTracker.state

    val favoriteDestinations: StateFlow<List<SavedDestinationEntity>> =
        destinationDao.observeFavorites().stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val recentDestinations: StateFlow<List<SavedDestinationEntity>> =
        destinationDao.observeRecentHistory(15).stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _navigationUi = MutableStateFlow(NavigationUiState())
    val navigationUi: StateFlow<NavigationUiState> = _navigationUi.asStateFlow()

    init {
        attachClientForAddress(prefs.lastDeviceAddress)
        observeGpsForNavigation()
        ensureCurrentBikeProfileSeeded()
    }

    private fun ensureCurrentBikeProfileSeeded() {
        val mac = prefs.lastDeviceAddress.trim().uppercase()
        if (mac.isEmpty()) return
        viewModelScope.launch {
            val existing = bikeProfileDao.findByMac(mac)
            if (existing == null) {
                bikeProfileDao.upsert(
                    BikeProfileEntity(
                        macAddress = mac,
                        displayName = prefs.lastDeviceName.ifBlank { "Mon VAE B02N" },
                        odoScaleFactor = prefs.odoScaleFactor,
                        tripScaleFactor = prefs.tripScaleFactor,
                        headlightOffset = prefs.headlightOffset,
                        lastConnectedMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun observeGpsForNavigation() {
        viewModelScope.launch {
            gpsTracker.state.collect { gps ->
                // Évaluer le démarrage / la pause automatique du trajet sur chaque mise à jour GPS
                evaluateAutoTripControl(_telemetry.value, gps)
                if (_activeTrip.value.isRecording) {
                    updateActiveTripMetrics(_telemetry.value, gps)
                }

                val ui = _navigationUi.value
                val activeRoute = ui.route ?: return@collect
                val lat = gps.latitude ?: return@collect
                val lon = gps.longitude ?: return@collect

                val update = RoutingService.computeProjectionUpdate(
                    route = activeRoute,
                    currentLat = lat,
                    currentLon = lon,
                    previousStepIndex = ui.currentStepIndex
                )

                _navigationUi.value = _navigationUi.value.copy(
                    currentStepIndex = update.currentStepIndex,
                    projection = update
                )

                if (_voiceGuidanceEnabled.value) {
                    voicePlanner.onNavigationUpdate(update)?.let { phrase ->
                        voiceGuidance.speak(phrase)
                    }
                }

                syncForegroundService(force = false)

                if (update.isOffRoute && !update.arrived && ui.autoRerouteEnabled) {
                    consecutiveOffRouteCount += 1
                    val now = System.currentTimeMillis()
                    if (consecutiveOffRouteCount >= 2 &&
                        !ui.isRerouting &&
                        !ui.isCalculatingRoute &&
                        now - lastRerouteTimestampMs > 12_000L
                    ) {
                        consecutiveOffRouteCount = 0
                        lastRerouteTimestampMs = now
                        triggerAutoReroute(lat, lon, update.distanceFromRouteMeters?.toInt() ?: 0)
                    }
                } else {
                    consecutiveOffRouteCount = 0
                }
            }
        }
    }

    // --- BLE Scan & Sélection ---

    fun startScan() {
        bleScanner.startScan()
    }

    fun stopScan() {
        bleScanner.stopScan()
    }

    fun selectDevice(address: String, name: String, connectImmediately: Boolean = true) {
        val normalized = address.trim().uppercase()
        if (normalized.isEmpty()) return

        bleScanner.stopScan()
        prefs.lastDeviceAddress = normalized
        prefs.lastDeviceName = name.ifBlank { "VIRVOLT" }
        _selectedDeviceAddress.value = normalized
        _selectedDeviceName.value = prefs.lastDeviceName

        telemetryDecoder.reset()
        _telemetry.value = DecodedTelemetry()

        viewModelScope.launch {
            val existing = bikeProfileDao.findByMac(normalized)
            val now = System.currentTimeMillis()
            if (existing != null) {
                prefs.lastDeviceName = existing.displayName
                _selectedDeviceName.value = existing.displayName
                prefs.odoScaleFactor = existing.odoScaleFactor
                prefs.tripScaleFactor = existing.tripScaleFactor
                prefs.headlightOffset = existing.headlightOffset
                _odoScaleFactor.value = existing.odoScaleFactor
                _tripScaleFactor.value = existing.tripScaleFactor
                _headlightOffset.value = existing.headlightOffset
                telemetryDecoder.updateScales(existing.odoScaleFactor, existing.tripScaleFactor)
                bikeProfileDao.upsert(existing.copy(lastConnectedMs = now))
            } else {
                bikeProfileDao.upsert(
                    BikeProfileEntity(
                        macAddress = normalized,
                        displayName = prefs.lastDeviceName,
                        odoScaleFactor = _odoScaleFactor.value,
                        tripScaleFactor = _tripScaleFactor.value,
                        headlightOffset = _headlightOffset.value,
                        lastConnectedMs = now
                    )
                )
            }
        }

        attachClientForAddress(normalized)
        if (connectImmediately) {
            connect()
        }
    }

    fun switchToBikeProfile(profile: BikeProfileEntity, connectImmediately: Boolean = true) {
        val normalized = profile.macAddress.trim().uppercase()
        if (normalized.isEmpty()) return

        bleScanner.stopScan()
        disconnect()

        prefs.lastDeviceAddress = normalized
        prefs.lastDeviceName = profile.displayName
        prefs.odoScaleFactor = profile.odoScaleFactor
        prefs.tripScaleFactor = profile.tripScaleFactor
        prefs.headlightOffset = profile.headlightOffset

        _selectedDeviceAddress.value = normalized
        _selectedDeviceName.value = profile.displayName
        _odoScaleFactor.value = profile.odoScaleFactor
        _tripScaleFactor.value = profile.tripScaleFactor
        _headlightOffset.value = profile.headlightOffset

        telemetryDecoder.reset()
        telemetryDecoder.updateScales(profile.odoScaleFactor, profile.tripScaleFactor)
        _telemetry.value = DecodedTelemetry()

        viewModelScope.launch {
            bikeProfileDao.upsert(profile.copy(lastConnectedMs = System.currentTimeMillis()))
        }

        attachClientForAddress(normalized)
        if (connectImmediately) {
            connect()
        }
    }

    fun saveBikeProfile(
        macAddress: String,
        displayName: String,
        wheelDiameterInches: Float,
        odoScale: Float = _odoScaleFactor.value,
        tripScale: Float = _tripScaleFactor.value,
        headlightOffset: Int = _headlightOffset.value
    ) {
        val normalized = macAddress.trim().uppercase()
        val cleanName = displayName.trim().ifBlank { "Mon VAE B02N" }
        if (normalized.isEmpty()) return

        viewModelScope.launch {
            val existing = bikeProfileDao.findByMac(normalized)
            val updated = BikeProfileEntity(
                macAddress = normalized,
                displayName = cleanName,
                wheelDiameterInches = wheelDiameterInches.coerceIn(12f, 32f),
                odoScaleFactor = odoScale,
                tripScaleFactor = tripScale,
                headlightOffset = headlightOffset.coerceIn(0, 255),
                lastConnectedMs = existing?.lastConnectedMs ?: System.currentTimeMillis()
            )
            bikeProfileDao.upsert(updated)
            if (normalized.equals(_selectedDeviceAddress.value, ignoreCase = true)) {
                prefs.lastDeviceName = cleanName
                _selectedDeviceName.value = cleanName
            }
            _registerFeedback.value = "Profil vélo « $cleanName » enregistré"
        }
    }

    fun deleteBikeProfile(macAddress: String) {
        val normalized = macAddress.trim().uppercase()
        viewModelScope.launch {
            bikeProfileDao.deleteByMac(normalized)
        }
    }

    /**
     * Traite un QR code scanné sur l'écran du vélo : extrait l'adresse MAC, la mémorise et se connecte
     */
    fun onBikeQrScanned(rawValue: String): Boolean {
        val parsed = BikeQrParser.parse(rawValue)
        if (parsed == null) {
            Log.w(TAG, "QR code non reconnu comme adresse MAC: $rawValue")
            _statusMessage.value = "QR code sans adresse MAC reconnue : \"${rawValue.take(60)}\""
            return false
        }

        Log.i(TAG, "QR code vélo décodé : MAC=${parsed.macAddress}, nom=${parsed.deviceName}")
        _statusMessage.value = "QR scanné : ${parsed.macAddress} — connexion..."
        selectDevice(
            address = parsed.macAddress,
            name = parsed.deviceName,
            connectImmediately = true
        )
        return true
    }

    fun onQrScanFailed(message: String) {
        _statusMessage.value = message
    }

    fun setAutoReconnect(enabled: Boolean) {
        prefs.autoReconnect = enabled
        _autoReconnect.value = enabled
        virvoltClient?.autoReconnectEnabled = enabled
    }

    fun setAutoStartTrip(enabled: Boolean) {
        prefs.autoStartTrip = enabled
        _autoStartTrip.value = enabled
        if (!enabled) {
            tripAutoControl.resetTimers()
        }
    }

    fun setAutoPauseTrip(enabled: Boolean) {
        prefs.autoPauseTrip = enabled
        _autoPauseTrip.value = enabled
        if (!enabled && _activeTrip.value.isRecording && _activeTrip.value.autoPaused) {
            setTripPaused(paused = false, auto = false)
        }
    }

    fun setVoiceGuidanceEnabled(enabled: Boolean) {
        prefs.voiceGuidanceEnabled = enabled
        _voiceGuidanceEnabled.value = enabled
        if (!enabled) {
            voiceGuidance.stopSpeaking()
        }
    }

    fun testVoiceGuidance() {
        voiceGuidance.speak(
            "Guidage vocal Virvolt actif. Dans 150 mètres, tournez à droite sur la piste cyclable."
        )
    }

    private fun attachClientForAddress(address: String) {
        clientObserversJob?.cancel()
        if (address.isBlank()) {
            virvoltClient = null
            _connectionState.value = ConnectionState.DISCONNECTED
            _statusMessage.value = "Aucun vélo appairé — scanne le QR code ou un vélo BLE"
            _rssi.value = null
            return
        }
        val client = app.getOrCreateClient(address)
        virvoltClient = client

        if (client == null) {
            _connectionState.value = ConnectionState.ERROR
            _statusMessage.value = "Bluetooth indisponible ou MAC invalide ($address)"
            _rssi.value = null
            return
        }

        _connectionState.value = client.connectionState.value
        _statusMessage.value = client.statusMessage.value
        _rssi.value = client.rssi.value

        clientObserversJob = viewModelScope.launch {
            launch {
                client.connectionState.collect { state ->
                    _connectionState.value = state
                    syncForegroundService(force = true)
                }
            }
            launch {
                client.statusMessage.collect { msg ->
                    _statusMessage.value = msg
                }
            }
            launch {
                client.rssi.collect { value ->
                    _rssi.value = value
                }
            }
            launch {
                client.telemetryFlow.collect { batch ->
                    batch.forEach { data ->
                        val decoded = telemetryDecoder.onTelemetry(data)
                        _telemetry.value = decoded
                        evaluateAutoTripControl(decoded, gpsState.value)
                        updateActiveTripMetrics(decoded, gpsState.value)
                    }
                }
            }
        }
    }

    // --- Connexion BLE ---

    fun connect() {
        val client = virvoltClient ?: app.getOrCreateClient(_selectedDeviceAddress.value)
            ?.also { attachClientForAddress(_selectedDeviceAddress.value) }

        if (client == null) {
            Log.e(TAG, "Impossible de connecter : aucun vélo sélectionné")
            _statusMessage.value = if (_selectedDeviceAddress.value.isBlank()) {
                "Aucun vélo appairé : utilise « Scanner QR » ou la loupe BLE"
            } else {
                "Erreur : adaptateur Bluetooth non disponible"
            }
            _connectionState.value = ConnectionState.ERROR
            return
        }

        if (connectJob?.isActive == true) {
            Log.i(TAG, "Connexion déjà en cours")
            return
        }

        bleScanner.stopScan()
        connectJob = viewModelScope.launch {
            Log.i(TAG, "Lancement connexion BLE vers ${client.deviceAddress}...")
            client.connect()
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        virvoltClient?.disconnect()
    }

    // --- Réglages table 0x10 & Phare ---

    fun readAllDisplayRegisters() {
        val client = virvoltClient
        if (client == null || !client.isConnected()) {
            _registerFeedback.value = "Connecte d'abord le vélo pour lire la table 0x10"
            return
        }
        if (_isReadingRegisters.value) return

        viewModelScope.launch {
            _isReadingRegisters.value = true
            _registerFeedback.value = "Lecture de la table 0x10 en cours..."
            try {
                val updated = DisplayRegisters.readAll(client)
                _displayRegisters.value = updated
                val readCount = updated.count { it.rawBytes != null }
                _registerFeedback.value = "$readCount / ${updated.size} registres lus sur la table 0x10"
            } catch (e: Exception) {
                Log.e(TAG, "Erreur lecture registres", e)
                _registerFeedback.value = "Erreur lecture : ${e.message}"
            } finally {
                _isReadingRegisters.value = false
            }
        }
    }

    fun readSingleRegister(offset: Int, length: Int = 1) {
        val client = virvoltClient
        if (client == null || !client.isConnected()) {
            _registerFeedback.value = "Vélo non connecté"
            return
        }

        viewModelScope.launch {
            val bytes = client.readDisplayRegister(offset, length)
            if (bytes != null) {
                val hex = bytes.joinToString(" ") { "%02X".format(it) }
                _registerFeedback.value = "READ off=$offset ($length B) -> [$hex]"
                _displayRegisters.value = _displayRegisters.value.map { entry ->
                    if (entry.offset == offset) entry.withBytes(bytes) else entry
                }
            } else {
                _registerFeedback.value = "Échec lecture offset $offset"
            }
        }
    }

    fun writeRegisterByte(offset: Int, value: Int) {
        val client = virvoltClient
        if (client == null || !client.isConnected()) {
            _registerFeedback.value = "Vélo non connecté"
            return
        }
        if (offset !in 0..255 || value !in 0..255) {
            _registerFeedback.value = "Offset ou valeur hors plage (0..255)"
            return
        }

        viewModelScope.launch {
            val ok = client.writeDisplayRegister(offset, byteArrayOf(value.toByte()))
            if (ok) {
                _registerFeedback.value = "WRITE off=$offset val=0x%02X ($value) -> OK".format(value)
                // Relire immédiatement le registre pour confirmer
                val readBack = client.readDisplayRegister(offset, 1)
                if (readBack != null) {
                    _displayRegisters.value = _displayRegisters.value.map { entry ->
                        if (entry.offset == offset) entry.withBytes(readBack) else entry
                    }
                }
            } else {
                _registerFeedback.value = "WRITE off=$offset val=$value -> ÉCHEC / pas d'ACK"
            }
        }
    }

    fun setHeadlightOffset(offset: Int) {
        val clamped = offset.coerceIn(0, 255)
        prefs.headlightOffset = clamped
        _headlightOffset.value = clamped
        syncActiveBikeProfileCalibration()
    }

    fun toggleHeadlight() {
        val nextOn = !_headlightOn.value
        val offset = _headlightOffset.value
        val client = virvoltClient
        if (client == null || !client.isConnected()) {
            _registerFeedback.value = "Connecte le vélo pour tester le phare (offset $offset)"
            return
        }

        viewModelScope.launch {
            val value: Byte = if (nextOn) 0x01 else 0x00
            val ok = client.writeDisplayRegister(offset, byteArrayOf(value))
            if (ok) {
                _headlightOn.value = nextOn
                _registerFeedback.value =
                    "Phare ${if (nextOn) "ON" else "OFF"} envoyé (table 0x10, off=$offset) -> ACK OK"
            } else {
                _registerFeedback.value =
                    "Pas d'ACK pour phare (off=$offset, val=${value.toInt()})"
            }
        }
    }

    fun updateCalibrationScales(odoScale: Float, tripScale: Float) {
        if (odoScale <= 0f || tripScale <= 0f) return
        prefs.odoScaleFactor = odoScale
        prefs.tripScaleFactor = tripScale
        _odoScaleFactor.value = odoScale
        _tripScaleFactor.value = tripScale
        _telemetry.value = telemetryDecoder.updateScales(odoScale, tripScale)
        _registerFeedback.value = "Coefficients mis à jour (ODO=$odoScale, Trip=$tripScale)"
        syncActiveBikeProfileCalibration()
    }

    private fun syncActiveBikeProfileCalibration() {
        val mac = _selectedDeviceAddress.value.trim().uppercase()
        if (mac.isEmpty()) return
        viewModelScope.launch {
            val existing = bikeProfileDao.findByMac(mac)
            if (existing != null) {
                bikeProfileDao.upsert(
                    existing.copy(
                        odoScaleFactor = _odoScaleFactor.value,
                        tripScaleFactor = _tripScaleFactor.value,
                        headlightOffset = _headlightOffset.value
                    )
                )
            }
        }
    }

    // --- Enregistrement de trajet (Room) & Auto-start / Auto-pause ---

    fun startTripRecording(startedAutomatically: Boolean = false) {
        if (_activeTrip.value.isRecording) return

        val now = System.currentTimeMillis()
        val currentOdo = _telemetry.value.rawOdometer
        val currentGpsDist = gpsState.value.gpsDistanceKm

        if (gpsTracker.hasLocationPermission() && !gpsState.value.isTracking) {
            gpsTracker.startTracking()
        }

        tripAutoControl.resetTimers()
        activeMovingMs = 0L
        accumulatedPausedMs = 0L
        lastTripTickMs = now
        activeTripPoints.clear()
        activeTripGpsDistanceKm = 0f
        lastRecordedTripFixTimeMs = 0L
        tripStartCounterRaw = _telemetry.value.rawTripCounter
        activeTripSamples.clear()
        lastSampleElapsedSec = -10L
        tripStartBatteryPercent = _telemetry.value.batteryPercent
        val curGps = gpsState.value
        val curLat = curGps.latitude
        val curLon = curGps.longitude
        if (curGps.isGpsReliableForTrack && curLat != null && curLon != null) {
            val fixTs = if (curGps.lastFixTimeMs > 0L) curGps.lastFixTimeMs else now
            lastRecordedTripFixTimeMs = fixTs
            activeTripPoints.add(
                GpsPoint(
                    latitude = curLat,
                    longitude = curLon,
                    timestampMs = fixTs,
                    altitudeMeters = curGps.altitudeMeters
                )
            )
        }

        _activeTrip.value = ActiveTripState(
            isRecording = true,
            isPaused = false,
            autoPaused = false,
            startedAutomatically = startedAutomatically,
            startTimeMs = now,
            elapsedSec = 0L,
            pausedSec = 0L,
            distanceKm = 0f,
            maxSpeedKmh = 0f,
            avgSpeedKmh = 0f,
            startOdoRaw = currentOdo,
            startGpsDistanceKm = currentGpsDist
        )

        syncForegroundService(force = true)

        tripTimerJob?.cancel()
        tripTimerJob = viewModelScope.launch {
            while (isActive && _activeTrip.value.isRecording) {
                delay(1000L)
                evaluateAutoTripControl(_telemetry.value, gpsState.value)
                updateActiveTripMetrics(_telemetry.value, gpsState.value)
                syncForegroundService(force = false)
            }
        }
    }

    fun toggleTripPause() {
        val trip = _activeTrip.value
        if (!trip.isRecording) return
        tripAutoControl.resetTimers()
        setTripPaused(paused = !trip.isPaused, auto = false)
    }

    private fun setTripPaused(paused: Boolean, auto: Boolean) {
        val trip = _activeTrip.value
        if (!trip.isRecording || trip.isPaused == paused) return
        val now = System.currentTimeMillis()
        val delta = (now - lastTripTickMs).coerceIn(0L, 10_000L)
        if (trip.isPaused) {
            accumulatedPausedMs += delta
        } else {
            activeMovingMs += delta
        }
        lastTripTickMs = now

        _activeTrip.value = trip.copy(
            isPaused = paused,
            autoPaused = paused && auto,
            elapsedSec = activeMovingMs / 1000L,
            pausedSec = accumulatedPausedMs / 1000L
        )
        syncForegroundService(force = true)
    }

    fun stopAndSaveTrip() {
        val current = _activeTrip.value
        if (!current.isRecording) return

        val now = System.currentTimeMillis()
        tripAutoControl.onManualStop(now)
        tripTimerJob?.cancel()
        tripTimerJob = null

        val delta = (now - lastTripTickMs).coerceIn(0L, 10_000L)
        if (!current.isPaused) {
            activeMovingMs += delta
        }

        val durationSec = (activeMovingMs / 1000L).coerceAtLeast(1L)
        val avgSpeed = if (durationSec > 0L) (current.distanceKm / (durationSec / 3600f)) else 0f
        val snapshotPoints = activeTripPoints.toList()
        val elevations = snapshotPoints.mapNotNull { it.altitudeMeters }
        val elevationGainM = if (elevations.size >= 2) {
            GpxCodec.computeElevationGainLoss(elevations).first.toFloat()
        } else {
            0f
        }
        val trackJson = GpxCodec.encodeTrackPoints(snapshotPoints)
        val metricsJson = TripMetricsCodec.encodeSamples(activeTripSamples.toList())
        val startBat = tripStartBatteryPercent
        val endBat = _telemetry.value.batteryPercent

        val entity = TripEntity(
            startTimeMs = current.startTimeMs,
            endTimeMs = now,
            durationSec = durationSec,
            distanceKm = current.distanceKm,
            maxSpeedKmh = current.maxSpeedKmh,
            avgSpeedKmh = avgSpeed,
            startOdoRaw = current.startOdoRaw,
            endOdoRaw = _telemetry.value.rawOdometer,
            deviceAddress = _selectedDeviceAddress.value,
            trackJson = trackJson,
            elevationGainM = elevationGainM,
            startBatteryPercent = startBat,
            endBatteryPercent = endBat,
            metricsJson = metricsJson
        )

        activeMovingMs = 0L
        accumulatedPausedMs = 0L
        lastTripTickMs = 0L
        activeTripPoints.clear()
        activeTripGpsDistanceKm = 0f
        lastRecordedTripFixTimeMs = 0L
        tripStartCounterRaw = null
        activeTripSamples.clear()
        lastSampleElapsedSec = -10L
        tripStartBatteryPercent = null
        _activeTrip.value = ActiveTripState(isRecording = false)
        syncForegroundService(force = true)

        viewModelScope.launch {
            tripDao.insert(entity)
        }
    }

    fun deleteTrip(id: Long) {
        viewModelScope.launch {
            tripDao.deleteById(id)
        }
    }

    fun clearAllTrips() {
        viewModelScope.launch {
            tripDao.deleteAll()
        }
    }

    /**
     * Recalcule la distance et la vitesse moyenne d'un trajet enregistré à partir de son tracé GPS
     * (utile pour corriger un ancien trajet faussé par un delta ODO BLE).
     */
    fun repairTripDistanceFromGpsTrack(trip: TripEntity) {
        val points = GpxCodec.decodeTrackPoints(trip.trackJson)
        if (points.size < 2) return
        var distM = 0.0
        for (i in 1 until points.size) {
            val d = RoutingService.haversineMeters(
                points[i - 1].latitude,
                points[i - 1].longitude,
                points[i].latitude,
                points[i].longitude
            )
            if (d <= 250f) {
                distM += d
            }
        }
        val gpsKm = (distM / 1000.0).toFloat()
        val avgSpeed = if (trip.durationSec > 0L) gpsKm / (trip.durationSec / 3600f) else 0f
        viewModelScope.launch {
            tripDao.update(
                trip.copy(
                    distanceKm = gpsKm,
                    avgSpeedKmh = avgSpeed
                )
            )
        }
    }

    private fun resolveSpeedForAutoControl(decoded: DecodedTelemetry, gps: GpsTrackState): Pair<Float, Boolean> {
        return if (_connectionState.value == ConnectionState.CONNECTED) {
            decoded.speedKmh to true
        } else {
            gps.gpsSpeedKmh to gps.isGpsReliableForTrack
        }
    }

    private fun evaluateAutoTripControl(decoded: DecodedTelemetry, gps: GpsTrackState) {
        val trip = _activeTrip.value
        val (speedKmh, reliable) = resolveSpeedForAutoControl(decoded, gps)
        val action = tripAutoControl.evaluate(
            speedKmh = speedKmh,
            nowMs = System.currentTimeMillis(),
            isRecording = trip.isRecording,
            isPaused = trip.isPaused,
            autoStartEnabled = _autoStartTrip.value,
            autoPauseEnabled = _autoPauseTrip.value,
            speedReliable = reliable
        )
        when (action) {
            TripAutoAction.AUTO_START -> {
                Log.i(TAG, "Démarrage automatique du trajet (vitesse=${"%.1f".format(speedKmh)} km/h)")
                startTripRecording(startedAutomatically = true)
            }
            TripAutoAction.AUTO_PAUSE -> {
                Log.i(TAG, "Pause automatique du trajet (arrêt détecté)")
                setTripPaused(paused = true, auto = true)
            }
            TripAutoAction.AUTO_RESUME -> {
                Log.i(TAG, "Reprise automatique du trajet (vitesse=${"%.1f".format(speedKmh)} km/h)")
                setTripPaused(paused = false, auto = false)
            }
            TripAutoAction.NONE -> Unit
        }
    }

    private fun updateActiveTripMetrics(decoded: DecodedTelemetry, gps: GpsTrackState) {
        val trip = _activeTrip.value
        if (!trip.isRecording) return

        val now = System.currentTimeMillis()
        val delta = (now - lastTripTickMs).coerceIn(0L, 10_000L)
        lastTripTickMs = now
        if (trip.isPaused) {
            accumulatedPausedMs += delta
        } else {
            activeMovingMs += delta
            if (tripStartBatteryPercent == null && decoded.batteryPercent != null) {
                tripStartBatteryPercent = decoded.batteryPercent
            }
            val lat = gps.latitude
            val lon = gps.longitude
            val fixTimeMs = gps.lastFixTimeMs
            if (gps.isGpsReliableForTrack &&
                lat != null &&
                lon != null &&
                fixTimeMs > lastRecordedTripFixTimeMs
            ) {
                val candidate = GpsFixCandidate(
                    provider = gps.provider ?: "gps",
                    latitude = lat,
                    longitude = lon,
                    accuracyMeters = gps.accuracyMeters,
                    altitudeMeters = gps.altitudeMeters,
                    verticalAccuracyMeters = null,
                    speedMps = gps.gpsSpeedKmh / 3.6f,
                    bearingDeg = gps.bearingDeg,
                    timeMs = fixTimeMs,
                    isLiveFix = true
                )
                val lastPt = activeTripPoints.lastOrNull()
                if (GpsFixFilter.shouldAcceptForTrack(candidate, lastPt)) {
                    if (lastPt != null) {
                        val deltaM = RoutingService.haversineMeters(lastPt.latitude, lastPt.longitude, lat, lon)
                        activeTripGpsDistanceKm += deltaM / 1000f
                    }
                    lastRecordedTripFixTimeMs = fixTimeMs
                    activeTripPoints.add(
                        GpsPoint(
                            latitude = lat,
                            longitude = lon,
                            timestampMs = fixTimeMs,
                            altitudeMeters = gps.altitudeMeters
                        )
                    )
                }
            }
        }

        val movingSec = activeMovingMs / 1000L
        val pausedSec = accumulatedPausedMs / 1000L

        val gpsDeltaKm = activeTripGpsDistanceKm
        val hasValidGpsTrack = activeTripPoints.size >= 2 && gpsDeltaKm > 0.02f

        // Priorité à la distance GPS filtrée lorsqu'une trace GPS est disponible
        // (immunise contre un coefficient ODO mal calibré ou un compteur ODO vélo buggé).
        // En secours sans GPS (tunnel / intérieur), on utilise le delta TRIP (0.01 km) puis ODO,
        // borné par une vitesse physique maximale plausible (65 km/h).
        val distanceKm = if (hasValidGpsTrack) {
            gpsDeltaKm
        } else {
            val startTripRaw = tripStartCounterRaw
            val curTripRaw = decoded.rawTripCounter
            val bleTripDeltaKm = if (startTripRaw != null && curTripRaw != null) {
                val rawDelta = (curTripRaw - startTripRaw) and 0xFFFF
                if (rawDelta < 30_000) rawDelta * _tripScaleFactor.value else 0f
            } else {
                0f
            }
            val bleOdoDeltaKm = if (trip.startOdoRaw != null && decoded.rawOdometer != null) {
                ((decoded.rawOdometer - trip.startOdoRaw).coerceAtLeast(0L)) * _odoScaleFactor.value
            } else {
                0f
            }
            val rawFallbackKm = if (bleTripDeltaKm > 0f) bleTripDeltaKm else bleOdoDeltaKm
            val maxPlausibleKm = (movingSec / 3600f) * 65f + 0.25f
            if (rawFallbackKm <= maxPlausibleKm) rawFallbackKm else gpsDeltaKm
        }

        val currentSpeed = if (_connectionState.value == ConnectionState.CONNECTED) {
            decoded.speedKmh
        } else {
            gps.gpsSpeedKmh
        }
        if (!trip.isPaused && movingSec - lastSampleElapsedSec >= 5L) {
            lastSampleElapsedSec = movingSec
            activeTripSamples.add(
                TripMetricSample(
                    elapsedSec = movingSec,
                    speedKmh = currentSpeed,
                    pasLevel = if (_connectionState.value == ConnectionState.CONNECTED) decoded.pasLevel else null,
                    batteryPercent = if (_connectionState.value == ConnectionState.CONNECTED) decoded.batteryPercent else null,
                    altitudeM = gps.altitudeMeters
                )
            )
        }
        val maxSpeed = if (trip.isPaused) trip.maxSpeedKmh else maxOf(trip.maxSpeedKmh, currentSpeed)
        val avgSpeed = if (movingSec > 0L) distanceKm / (movingSec / 3600f) else 0f

        _activeTrip.value = trip.copy(
            elapsedSec = movingSec,
            pausedSec = pausedSec,
            distanceKm = distanceKm,
            maxSpeedKmh = maxSpeed,
            avgSpeedKmh = avgSpeed
        )
    }

    private fun syncForegroundService(force: Boolean) {
        val trip = _activeTrip.value
        val nav = _navigationUi.value
        val connected = _connectionState.value == ConnectionState.CONNECTED

        val shouldRun = trip.isRecording || nav.isProjectingToBike || nav.route != null || connected
        if (!shouldRun) {
            RideForegroundService.stop(app)
            lastForegroundNotifMs = 0L
            return
        }

        val now = System.currentTimeMillis()
        if (!force && RideForegroundService.isRunning && now - lastForegroundNotifMs < 2_000L) {
            return
        }
        lastForegroundNotifMs = now

        val speedKmh = if (connected) _telemetry.value.speedKmh else gpsState.value.gpsSpeedKmh
        val proj = nav.projection
        val title = when {
            nav.isProjectingToBike && proj != null ->
                "Guidage B02N · ${formatNotificationMeters(proj.curStepRetainDistance)}"
            nav.route != null && proj != null ->
                "Navigation vélo · ${formatNotificationMeters(proj.curStepRetainDistance)}"
            trip.isRecording && trip.isPaused ->
                "Trajet vélo · En pause"
            trip.isRecording ->
                "Trajet vélo · ${String.format(Locale.US, "%.2f km", trip.distanceKm)}"
            else ->
                "Virvolt B02N · Connecté"
        }

        val bodyParts = buildList {
            if (proj != null && nav.route != null) {
                add(proj.currentInstruction)
            }
            add(String.format(Locale.US, "%.1f km/h", speedKmh))
            if (trip.isRecording) {
                val mins = trip.elapsedSec / 60L
                val secs = trip.elapsedSec % 60L
                add(String.format(Locale.US, "%.2f km (%02d:%02d)", trip.distanceKm, mins, secs))
            }
            _telemetry.value.batteryPercent?.let { add("Bat $it%") }
        }

        RideForegroundService.startOrUpdate(
            context = app,
            title = title,
            body = bodyParts.joinToString(" · ")
        )
    }

    private fun formatNotificationMeters(meters: Int): String {
        return if (meters >= 1000) {
            String.format(Locale.US, "%.1f km", meters / 1000f)
        } else {
            "$meters m"
        }
    }

    // --- GPS & Navigation + Projection B02N ---

    fun startGpsTracking() {
        gpsTracker.startTracking()
    }

    fun stopGpsTracking() {
        gpsTracker.stopTracking()
    }

    fun clearGpsTrack() {
        gpsTracker.clearTrack()
    }

    fun searchDestinationAddress(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _navigationUi.value = _navigationUi.value.copy(
                suggestions = emptyList(),
                statusMessage = "Saisis au moins 2 caractères pour rechercher une adresse"
            )
            return
        }

        viewModelScope.launch {
            _navigationUi.value = _navigationUi.value.copy(
                isSearching = true,
                statusMessage = "Recherche d'adresse sur OpenStreetMap..."
            )
            val result = RoutingService.searchAddress(trimmed)
            result.fold(
                onSuccess = { places ->
                    _navigationUi.value = _navigationUi.value.copy(
                        isSearching = false,
                        suggestions = places,
                        statusMessage = if (places.isEmpty()) {
                            "Aucun résultat pour \"$trimmed\""
                        } else {
                            "${places.size} adresse(s) trouvée(s) — choisis ta destination"
                        }
                    )
                },
                onFailure = { err ->
                    _navigationUi.value = _navigationUi.value.copy(
                        isSearching = false,
                        statusMessage = "Erreur recherche adresse : ${err.message ?: "vérifie internet"}"
                    )
                }
            )
        }
    }

    fun setCyclingProfile(profile: CyclingProfile) {
        if (_navigationUi.value.selectedProfile == profile) return
        _navigationUi.value = _navigationUi.value.copy(selectedProfile = profile)
        val dest = _navigationUi.value.selectedDestination
        if (dest != null && gpsState.value.latitude != null && gpsState.value.longitude != null) {
            selectDestinationAndComputeRoute(dest)
        }
    }

    fun setAutoRerouteEnabled(enabled: Boolean) {
        _navigationUi.value = _navigationUi.value.copy(autoRerouteEnabled = enabled)
    }

    fun addWaypoint(place: PlaceSuggestion) {
        val current = _navigationUi.value.waypoints
        val updated = (current + place).take(6)
        _navigationUi.value = _navigationUi.value.copy(
            waypoints = updated,
            suggestions = emptyList(),
            statusMessage = "Étape ${updated.size} ajoutée : ${place.shortName}"
        )
        val dest = _navigationUi.value.selectedDestination
        if (dest != null && gpsState.value.latitude != null && gpsState.value.longitude != null) {
            selectDestinationAndComputeRoute(dest)
        }
    }

    fun addWaypointByCoordinates(latitude: Double, longitude: Double) {
        val idx = _navigationUi.value.waypoints.size + 1
        val label = String.format(Locale.US, "Étape %d (%.4f, %.4f)", idx, latitude, longitude)
        addWaypoint(
            PlaceSuggestion(
                displayName = label,
                shortName = label,
                latitude = latitude,
                longitude = longitude
            )
        )
    }

    fun removeWaypoint(index: Int) {
        val current = _navigationUi.value.waypoints
        if (index !in current.indices) return
        val updated = current.toMutableList().apply { removeAt(index) }
        _navigationUi.value = _navigationUi.value.copy(waypoints = updated)
        val dest = _navigationUi.value.selectedDestination
        if (dest != null && gpsState.value.latitude != null && gpsState.value.longitude != null) {
            selectDestinationAndComputeRoute(dest)
        }
    }

    fun clearWaypoints() {
        if (_navigationUi.value.waypoints.isEmpty()) return
        _navigationUi.value = _navigationUi.value.copy(waypoints = emptyList())
        val dest = _navigationUi.value.selectedDestination
        if (dest != null && gpsState.value.latitude != null && gpsState.value.longitude != null) {
            selectDestinationAndComputeRoute(dest)
        }
    }

    fun importGpxRoute(gpxXml: String, fallbackName: String = "Trace GPX") {
        val result = GpxCodec.importGpxToRoute(gpxXml, fallbackName)
        result.fold(
            onSuccess = { route ->
                if (!gpsState.value.isTracking && gpsTracker.hasLocationPermission()) {
                    gpsTracker.startTracking()
                }
                voicePlanner.reset()
                consecutiveOffRouteCount = 0
                val destPlace = PlaceSuggestion(
                    displayName = route.destinationName,
                    shortName = route.destinationName,
                    latitude = route.destinationPoint.latitude,
                    longitude = route.destinationPoint.longitude
                )
                gpsTracker.setTargetWaypoint(
                    route.destinationName,
                    route.destinationPoint.latitude,
                    route.destinationPoint.longitude
                )
                val initialProjection = RoutingService.computeProjectionUpdate(
                    route = route,
                    currentLat = gpsState.value.latitude,
                    currentLon = gpsState.value.longitude,
                    previousStepIndex = 0
                )
                val climbText = route.elevationGainMeters?.let { " · D+ ${it}m" } ?: ""
                _navigationUi.value = _navigationUi.value.copy(
                    selectedDestination = destPlace,
                    waypoints = emptyList(),
                    suggestions = emptyList(),
                    isCalculatingRoute = false,
                    isRerouting = false,
                    route = route,
                    currentStepIndex = initialProjection.currentStepIndex,
                    projection = initialProjection,
                    statusMessage = "GPX chargé : ${route.destinationName} (${String.format(Locale.US, "%.1f km", route.totalDistanceMeters / 1000f)}$climbText · ${route.steps.size} étapes)"
                )
                syncForegroundService(force = true)
            },
            onFailure = { err ->
                _navigationUi.value = _navigationUi.value.copy(
                    statusMessage = "Erreur import GPX : ${err.message ?: "format invalide"}"
                )
            }
        )
    }

    fun buildGpxForTrip(trip: TripEntity): String {
        val points = GpxCodec.decodeTrackPoints(trip.trackJson)
        val label = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date(trip.startTimeMs))
        return GpxCodec.exportTripToGpx(
            name = "Trajet Virvolt $label",
            startTimeMs = trip.startTimeMs,
            points = points,
            distanceKm = trip.distanceKm,
            elevationGainM = trip.elevationGainM
        )
    }

    fun buildGpxForCurrentRoute(): String? {
        val route = _navigationUi.value.route ?: return null
        return GpxCodec.exportRouteToGpx(route)
    }

    fun loadTripAsNavigationRoute(trip: TripEntity): Boolean {
        val points = GpxCodec.decodeTrackPoints(trip.trackJson)
        if (points.size < 2) return false
        val gpx = buildGpxForTrip(trip)
        val label = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE).format(Date(trip.startTimeMs))
        importGpxRoute(gpx, "Trajet $label")
        return true
    }

    fun selectDestinationByCoordinates(latitude: Double, longitude: Double) {
        val label = String.format(Locale.US, "Point carte (%.4f, %.4f)", latitude, longitude)
        selectDestinationAndComputeRoute(
            PlaceSuggestion(
                displayName = label,
                shortName = label,
                latitude = latitude,
                longitude = longitude
            )
        )
    }

    fun selectDestinationAndComputeRoute(place: PlaceSuggestion) {
        if (!gpsState.value.isTracking && gpsTracker.hasLocationPermission()) {
            gpsTracker.startTracking()
        }

        gpsTracker.setTargetWaypoint(place.shortName, place.latitude, place.longitude)
        consecutiveOffRouteCount = 0
        recordDestinationUsage(place)

        val currentLat = gpsState.value.latitude
        val currentLon = gpsState.value.longitude
        if (currentLat == null || currentLon == null) {
            _navigationUi.value = _navigationUi.value.copy(
                selectedDestination = place,
                suggestions = emptyList(),
                statusMessage = "Destination \"${place.shortName}\" sélectionnée — en attente de fix GPS pour calculer l'itinéraire vélo"
            )
            return
        }

        val profile = _navigationUi.value.selectedProfile
        val waypoints = _navigationUi.value.waypoints
        viewModelScope.launch {
            _navigationUi.value = _navigationUi.value.copy(
                selectedDestination = place,
                isCalculatingRoute = true,
                suggestions = emptyList(),
                statusMessage = "Calcul itinéraire ${profile.shortLabel} vers ${place.shortName}..."
            )

            val routeResult = RoutingService.fetchCyclingRoute(
                fromLat = currentLat,
                fromLon = currentLon,
                destination = place,
                profile = profile,
                waypoints = waypoints
            )
            routeResult.fold(
                onSuccess = { route ->
                    voicePlanner.reset()
                    val initialProjection = RoutingService.computeProjectionUpdate(
                        route = route,
                        currentLat = currentLat,
                        currentLon = currentLon,
                        previousStepIndex = 0
                    )
                    val climbText = route.elevationGainMeters?.let { " · D+ ${it}m" } ?: ""
                    _navigationUi.value = _navigationUi.value.copy(
                        isCalculatingRoute = false,
                        route = route,
                        currentStepIndex = initialProjection.currentStepIndex,
                        projection = initialProjection,
                        statusMessage = "${route.engineName} : ${route.steps.size} étapes (${String.format(Locale.US, "%.1f km", route.totalDistanceMeters / 1000f)}$climbText)"
                    )
                    syncForegroundService(force = true)
                },
                onFailure = { err ->
                    _navigationUi.value = _navigationUi.value.copy(
                        isCalculatingRoute = false,
                        statusMessage = "Erreur calcul itinéraire : ${err.message}"
                    )
                }
            )
        }
    }

    private fun triggerAutoReroute(fromLat: Double, fromLon: Double, offRouteMeters: Int) {
        val destination = _navigationUi.value.selectedDestination ?: return
        val profile = _navigationUi.value.selectedProfile

        rerouteJob?.cancel()
        rerouteJob = viewModelScope.launch {
            Log.i(TAG, "Hors itinéraire (${offRouteMeters}m) -> recalcul automatique (${profile.shortLabel})")
            if (_voiceGuidanceEnabled.value) {
                voiceGuidance.speak("Hors itinéraire, recalcul en cours.")
            }
            _navigationUi.value = _navigationUi.value.copy(
                isRerouting = true,
                statusMessage = "Hors itinéraire (${offRouteMeters} m) — recalcul ${profile.shortLabel}..."
            )

            val routeResult = RoutingService.fetchCyclingRoute(
                fromLat = fromLat,
                fromLon = fromLon,
                destination = destination,
                profile = profile,
                waypoints = _navigationUi.value.waypoints
            )
            routeResult.fold(
                onSuccess = { newRoute ->
                    voicePlanner.reset()
                    val proj = RoutingService.computeProjectionUpdate(
                        route = newRoute,
                        currentLat = fromLat,
                        currentLon = fromLon,
                        previousStepIndex = 0
                    )
                    val newCount = _navigationUi.value.rerouteCount + 1
                    _navigationUi.value = _navigationUi.value.copy(
                        isRerouting = false,
                        route = newRoute,
                        currentStepIndex = proj.currentStepIndex,
                        projection = proj,
                        rerouteCount = newCount,
                        statusMessage = "Itinéraire recalculé (#$newCount · ${newRoute.engineName})"
                    )
                    if (_voiceGuidanceEnabled.value) {
                        voiceGuidance.speak("Nouvel itinéraire calculé.")
                    }
                    syncForegroundService(force = true)
                    // Pousser immédiatement la nouvelle direction sur l'écran B02N si projection active
                    val client = virvoltClient
                    if (_navigationUi.value.isProjectingToBike && client != null && client.isConnected()) {
                        client.sendNavigationProjectionUpdate(
                            curStepRetainDistanceM = proj.curStepRetainDistance,
                            curIconType = proj.curIconType,
                            nextStepDistanceM = proj.nextStepDistance,
                            nextIconType = proj.nextIconType,
                            nextNextStepDistanceM = proj.nextNextStepDistance,
                            nextNextIconType = proj.nextNextIconType,
                            pathRetainDistanceM = proj.pathRetainDistance
                        )
                    }
                },
                onFailure = { err ->
                    Log.w(TAG, "Échec recalcul automatique : ${err.message}")
                    _navigationUi.value = _navigationUi.value.copy(
                        isRerouting = false,
                        statusMessage = "Recalcul impossible (${err.message ?: "réseau"}) — reprise au prochain signal"
                    )
                }
            )
        }
    }

    fun startBikeNavigationProjection() {
        val route = _navigationUi.value.route
        if (route == null) {
            _navigationUi.value = _navigationUi.value.copy(
                statusMessage = "Choisis d'abord une destination pour calculer l'itinéraire"
            )
            return
        }
        val client = virvoltClient
        if (client == null || !client.isConnected()) {
            _navigationUi.value = _navigationUi.value.copy(
                statusMessage = "Connecte d'abord le vélo en BLE pour projeter sur l'écran B02N"
            )
            return
        }

        if (!gpsState.value.isTracking && gpsTracker.hasLocationPermission()) {
            gpsTracker.startTracking()
        }

        navigationProjectionJob?.cancel()
        navigationProjectionJob = viewModelScope.launch {
            val started = client.startNavigationProjection()
            if (!started) {
                _navigationUi.value = _navigationUi.value.copy(
                    isProjectingToBike = false,
                    statusMessage = "Impossible d'envoyer START navigation au B02N"
                )
                return@launch
            }

            voicePlanner.reset()
            _navigationUi.value = _navigationUi.value.copy(
                isProjectingToBike = true,
                statusMessage = "Projection active sur l'écran B02N !"
            )
            syncForegroundService(force = true)
            if (_voiceGuidanceEnabled.value) {
                voiceGuidance.speak("Guidage vélo démarré vers ${route.destinationName}.")
            }

            delay(250L)

            while (isActive && _navigationUi.value.isProjectingToBike && client.isConnected()) {
                val activeRoute = _navigationUi.value.route ?: break
                val gps = gpsState.value
                val update = RoutingService.computeProjectionUpdate(
                    route = activeRoute,
                    currentLat = gps.latitude,
                    currentLon = gps.longitude,
                    previousStepIndex = _navigationUi.value.currentStepIndex
                )
                _navigationUi.value = _navigationUi.value.copy(
                    currentStepIndex = update.currentStepIndex,
                    projection = update
                )

                client.sendNavigationProjectionUpdate(
                    curStepRetainDistanceM = update.curStepRetainDistance,
                    curIconType = update.curIconType,
                    nextStepDistanceM = update.nextStepDistance,
                    nextIconType = update.nextIconType,
                    nextNextStepDistanceM = update.nextNextStepDistance,
                    nextNextIconType = update.nextNextIconType,
                    pathRetainDistanceM = update.pathRetainDistance
                )

                if (update.arrived) {
                    _navigationUi.value = _navigationUi.value.copy(
                        statusMessage = "Arrivé à ${activeRoute.destinationName} !"
                    )
                    delay(3000L)
                    stopBikeNavigationProjection()
                    break
                }

                delay(1500L)
            }
        }
    }

    fun stepNavigationPreview(delta: Int) {
        val route = _navigationUi.value.route ?: return
        val maxIdx = (route.steps.lastIndex - 1).coerceAtLeast(0)
        val nextIdx = (_navigationUi.value.currentStepIndex + delta).coerceIn(0, maxIdx)
        val update = RoutingService.computeProjectionUpdate(
            route = route,
            currentLat = null,
            currentLon = null,
            previousStepIndex = nextIdx
        )
        _navigationUi.value = _navigationUi.value.copy(
            currentStepIndex = nextIdx,
            projection = update
        )
        val client = virvoltClient
        if (_navigationUi.value.isProjectingToBike && client != null && client.isConnected()) {
            viewModelScope.launch {
                client.sendNavigationProjectionUpdate(
                    curStepRetainDistanceM = update.curStepRetainDistance,
                    curIconType = update.curIconType,
                    nextStepDistanceM = update.nextStepDistance,
                    nextIconType = update.nextIconType,
                    nextNextStepDistanceM = update.nextNextStepDistance,
                    nextNextIconType = update.nextNextIconType,
                    pathRetainDistanceM = update.pathRetainDistance
                )
            }
        }
    }

    /**
     * Envoie une séquence de test directe sur l'écran B02N (droite 150m -> gauche 400m -> total 1200m)
     */
    fun sendTestNavigationToBike() {
        val client = virvoltClient
        if (client == null || !client.isConnected()) {
            _navigationUi.value = _navigationUi.value.copy(
                statusMessage = "Connecte d'abord le vélo en BLE pour tester la projection B02N"
            )
            return
        }

        navigationProjectionJob?.cancel()
        viewModelScope.launch {
            val started = client.startNavigationProjection()
            delay(250L)
            val sent = client.sendNavigationProjectionUpdate(
                curStepRetainDistanceM = 150,
                curIconType = B02nNavIcon.RIGHT,
                nextStepDistanceM = 400,
                nextIconType = B02nNavIcon.LEFT,
                nextNextStepDistanceM = 650,
                nextNextIconType = B02nNavIcon.ARRIVE,
                pathRetainDistanceM = 1200
            )
            _navigationUi.value = _navigationUi.value.copy(
                isProjectingToBike = started && sent,
                statusMessage = if (started && sent) {
                    "Test envoyé au B02N : Tourner à droite dans 150 m (total 1.2 km)"
                } else {
                    "Échec d'envoi du test navigation vers le B02N"
                }
            )
        }
    }

    fun stopBikeNavigationProjection() {
        navigationProjectionJob?.cancel()
        navigationProjectionJob = null
        voiceGuidance.stopSpeaking()
        val client = virvoltClient
        _navigationUi.value = _navigationUi.value.copy(
            isProjectingToBike = false,
            statusMessage = "Projection navigation arrêtée"
        )
        syncForegroundService(force = true)
        if (client != null && client.isConnected()) {
            viewModelScope.launch {
                client.stopNavigationProjection()
            }
        }
    }

    fun clearRoute() {
        rerouteJob?.cancel()
        rerouteJob = null
        consecutiveOffRouteCount = 0
        voicePlanner.reset()
        stopBikeNavigationProjection()
        gpsTracker.clearTargetWaypoint()
        _navigationUi.value = NavigationUiState(
            selectedProfile = _navigationUi.value.selectedProfile,
            autoRerouteEnabled = _navigationUi.value.autoRerouteEnabled
        )
        syncForegroundService(force = true)
    }

    // --- Historique & Favoris de destinations (Room) ---

    fun navigateToSavedDestination(destination: SavedDestinationEntity) {
        selectDestinationAndComputeRoute(
            PlaceSuggestion(
                displayName = destination.address,
                shortName = destination.label,
                latitude = destination.latitude,
                longitude = destination.longitude
            )
        )
    }

    fun saveFavoriteDestination(
        label: String,
        address: String,
        latitude: Double,
        longitude: Double
    ) {
        val cleanLabel = label.trim()
        if (cleanLabel.isEmpty()) return
        val cleanAddress = address.trim().ifEmpty {
            String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
        }

        viewModelScope.launch {
            val delta = 0.00045 // ~50 m
            val existingFav = destinationDao.findNearby(
                minLat = latitude - delta,
                maxLat = latitude + delta,
                minLon = longitude - delta,
                maxLon = longitude + delta,
                isFavorite = true
            )
            val now = System.currentTimeMillis()
            if (existingFav != null) {
                destinationDao.update(
                    existingFav.copy(
                        label = cleanLabel,
                        address = cleanAddress,
                        lastUsedMs = now
                    )
                )
            } else {
                destinationDao.insert(
                    SavedDestinationEntity(
                        label = cleanLabel,
                        address = cleanAddress,
                        latitude = latitude,
                        longitude = longitude,
                        isFavorite = true,
                        lastUsedMs = now,
                        useCount = 1
                    )
                )
            }
            _navigationUi.value = _navigationUi.value.copy(
                statusMessage = "Favori « $cleanLabel » enregistré"
            )
        }
    }

    fun renameFavoriteDestination(id: Long, newLabel: String) {
        val cleanLabel = newLabel.trim()
        if (cleanLabel.isEmpty()) return
        viewModelScope.launch {
            val existing = destinationDao.findById(id) ?: return@launch
            destinationDao.update(existing.copy(label = cleanLabel))
        }
    }

    fun deleteSavedDestination(id: Long) {
        viewModelScope.launch {
            destinationDao.deleteById(id)
        }
    }

    fun clearDestinationHistory() {
        viewModelScope.launch {
            destinationDao.clearHistory()
        }
    }

    // --- Sauvegarde / Restauration locale JSON ---

    suspend fun exportBackupJson(): String {
        val bikes = bikeProfileDao.getAll()
        val dests = destinationDao.getAll()
        val allTrips = tripDao.getAll()
        return BackupCodec.encode(
            bikeProfiles = bikes,
            destinations = dests,
            trips = allTrips
        )
    }

    suspend fun importBackupJson(rawJson: String): Result<BackupRestoreSummary> {
        val decoded = BackupCodec.decode(rawJson).getOrElse { return Result.failure(it) }
        var bikesCount = 0
        var destsCount = 0
        var tripsCount = 0

        decoded.bikeProfiles.forEach { bp ->
            val mac = bp.macAddress.trim().uppercase()
            if (mac.isNotEmpty()) {
                bikeProfileDao.upsert(
                    BikeProfileEntity(
                        macAddress = mac,
                        displayName = bp.displayName.ifBlank { "Mon VAE B02N" },
                        wheelDiameterInches = bp.wheelDiameterInches,
                        odoScaleFactor = bp.odoScaleFactor,
                        tripScaleFactor = bp.tripScaleFactor,
                        headlightOffset = bp.headlightOffset,
                        lastConnectedMs = bp.lastConnectedMs
                    )
                )
                bikesCount += 1
            }
        }

        val delta = 0.00045
        decoded.destinations.forEach { d ->
            val existing = destinationDao.findNearby(
                minLat = d.latitude - delta,
                maxLat = d.latitude + delta,
                minLon = d.longitude - delta,
                maxLon = d.longitude + delta,
                isFavorite = d.isFavorite
            )
            if (existing == null) {
                destinationDao.insert(
                    SavedDestinationEntity(
                        label = d.label,
                        address = d.address,
                        latitude = d.latitude,
                        longitude = d.longitude,
                        isFavorite = d.isFavorite,
                        lastUsedMs = d.lastUsedMs,
                        useCount = d.useCount
                    )
                )
                destsCount += 1
            }
        }

        val existingTrips = tripDao.getAll()
        val existingTripKeys = existingTrips.map { "${it.startTimeMs}_${it.deviceAddress.uppercase()}" }.toSet()
        decoded.trips.forEach { t ->
            val key = "${t.startTimeMs}_${t.deviceAddress.uppercase()}"
            if (key !in existingTripKeys) {
                tripDao.insert(
                    TripEntity(
                        startTimeMs = t.startTimeMs,
                        endTimeMs = t.endTimeMs,
                        durationSec = t.durationSec,
                        distanceKm = t.distanceKm,
                        maxSpeedKmh = t.maxSpeedKmh,
                        avgSpeedKmh = t.avgSpeedKmh,
                        startOdoRaw = t.startOdoRaw,
                        endOdoRaw = t.endOdoRaw,
                        deviceAddress = t.deviceAddress,
                        trackJson = t.trackJson,
                        elevationGainM = t.elevationGainM,
                        startBatteryPercent = t.startBatteryPercent,
                        endBatteryPercent = t.endBatteryPercent,
                        metricsJson = t.metricsJson
                    )
                )
                tripsCount += 1
            }
        }

        val summary = BackupRestoreSummary(
            bikesImported = bikesCount,
            destinationsImported = destsCount,
            tripsImported = tripsCount
        )
        _registerFeedback.value =
            "Sauvegarde restaurée : $bikesCount vélo(s), $destsCount destination(s), $tripsCount trajet(s)"
        return Result.success(summary)
    }

    private fun recordDestinationUsage(place: PlaceSuggestion) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val delta = 0.00045 // ~50 m

            // Si c'est déjà un favori, mettre à jour sa date et son compteur
            val existingFav = destinationDao.findNearby(
                minLat = place.latitude - delta,
                maxLat = place.latitude + delta,
                minLon = place.longitude - delta,
                maxLon = place.longitude + delta,
                isFavorite = true
            )
            if (existingFav != null) {
                destinationDao.update(
                    existingFav.copy(
                        lastUsedMs = now,
                        useCount = existingFav.useCount + 1
                    )
                )
            }

            // Mettre à jour ou insérer dans l'historique récent
            val existingHist = destinationDao.findNearby(
                minLat = place.latitude - delta,
                maxLat = place.latitude + delta,
                minLon = place.longitude - delta,
                maxLon = place.longitude + delta,
                isFavorite = false
            )
            if (existingHist != null) {
                destinationDao.update(
                    existingHist.copy(
                        label = place.shortName,
                        address = place.displayName,
                        lastUsedMs = now,
                        useCount = existingHist.useCount + 1
                    )
                )
            } else {
                destinationDao.insert(
                    SavedDestinationEntity(
                        label = place.shortName,
                        address = place.displayName,
                        latitude = place.latitude,
                        longitude = place.longitude,
                        isFavorite = false,
                        lastUsedMs = now,
                        useCount = 1
                    )
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        tripTimerJob?.cancel()
        navigationProjectionJob?.cancel()
        rerouteJob?.cancel()
        voiceGuidance.shutdown()
        RideForegroundService.stop(app)
        bleScanner.stopScan()
        gpsTracker.stopTracking()
        disconnect()
    }
}
