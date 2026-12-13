package com.example.virvolt.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.virvolt.models.TelemetryData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Client BLE natif pour le contrôleur Virvolt 900 B02N (protocole BFIOT sur Nordic UART Service)
 */
class VirvoltClient(
    private val bluetoothDevice: BluetoothDevice,
    private val lifecycleOwner: LifecycleOwner,
    private val aesKey: ByteArray,
    @Volatile var autoReconnectEnabled: Boolean = true
) {

    companion object {
        private const val TAG = "VirvoltClient"

        const val NUS_SERVICE_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
        const val RX_CHAR_UUID = "6e400002-b5a3-f393-e0a9-e50e24dcca9e" // Write (app -> écran)
        const val TX_CHAR_UUID = "6e400003-b5a3-f393-e0a9-e50e24dcca9e" // Notify (écran -> app)
        private const val CCCD_UUID = "00002902-0000-1000-8000-00805f9b34fb"

        const val DEVICE_ADDRESS = ""

        const val INIT_DELAY_MS = 500L
        const val KEEPALIVE_INTERVAL_MS = 4000L
        private const val GATT_TIMEOUT_MS = 10_000L
        private const val RESPONSE_TIMEOUT_MS = 5_000L
        private const val MAX_RECONNECT_ATTEMPTS = 5

        private const val FRAME_HEADER_0: Byte = 0x55
        private const val FRAME_HEADER_1: Byte = 0xAA.toByte()
        private const val SRC_APP: Byte = 0x11
        const val DST_DISPLAY: Byte = 0x10

        const val CMD_READ: Byte = 0x01
        const val CMD_WRITE: Byte = 0x02
        const val CMD_READ_RESP: Byte = 0x04
        const val CMD_WRITE_RESP: Byte = 0x05
        const val CMD_NOTIFY_DATA: Byte = 0x06
        const val CMD_AUTH: Byte = 0x20

        private const val OFFSET_CHALLENGE = 0
        const val OFFSET_ENABLE_REPORT = 50
        const val OFFSET_TIME = 62
    }

    private class ParsedFrame(
        val src: Byte,
        val dst: Byte,
        val cmd: Byte,
        val offset: Int,
        val payload: ByteArray
    )

    val deviceAddress: String
        get() = bluetoothDevice.address

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _statusMessage = MutableStateFlow("Déconnecté (${bluetoothDevice.address})")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _rssi = MutableStateFlow<Int?>(null)
    val rssi: StateFlow<Int?> = _rssi.asStateFlow()

    private val _telemetryFlow = MutableSharedFlow<List<TelemetryData>>(
        replay = 0,
        extraBufferCapacity = 64
    )
    val telemetryFlow = _telemetryFlow.asSharedFlow()

    private var gattServer: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null // App -> Écran (write)
    private var txCharacteristic: BluetoothGattCharacteristic? = null // Écran -> App (notify)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val writeMutex = Mutex()
    private val requestMutex = Mutex()
    private val rxBufferLock = Any()
    private val rxBuffer = ByteArrayOutputStream()

    private var keepaliveJob: Job? = null
    private var reconnectJob: Job? = null
    private var navSequence: Int = 0

    @Volatile
    private var userRequestedDisconnect = false

    @Volatile
    private var servicesDiscoveredDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var descriptorWriteDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var characteristicWriteDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var expectedResponseCmd: Byte? = null

    @Volatile
    private var expectedResponseOffset: Int? = null

    @Volatile
    private var pendingResponseDeferred: CompletableDeferred<ParsedFrame>? = null

    init {
        Log.d(TAG, "Initialisation du client Virvolt (${bluetoothDevice.address})")
    }

    /**
     * Connexion, activation des notifications TX, authentification AES-128 et démarrage du keepalive
     */
    suspend fun connect(): Boolean {
        if (_connectionState.value == ConnectionState.CONNECTED) {
            return true
        }
        if (_connectionState.value == ConnectionState.CONNECTING) {
            Log.i(TAG, "Connexion déjà en cours")
            return false
        }

        userRequestedDisconnect = false
        reconnectJob?.cancel()
        reconnectJob = null

        return connectInternal()
    }

    private suspend fun connectInternal(): Boolean {
        return try {
            Log.i(TAG, "Connexion au Virvolt (${bluetoothDevice.address}) en cours...")
            _statusMessage.value = "Vérification Bluetooth..."

            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                Log.e(TAG, "Lifecycle non prêt")
                _statusMessage.value = "Erreur : Lifecycle non prêt"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            val context = (lifecycleOwner as? Context)?.applicationContext ?: run {
                Log.e(TAG, "Contexte indisponible depuis LifecycleOwner")
                _statusMessage.value = "Erreur : contexte indisponible"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            if (!hasBluetoothConnectPermission(context)) {
                Log.e(TAG, "Permission BLUETOOTH_CONNECT manquante")
                _statusMessage.value = "Permission BLUETOOTH_CONNECT refusée"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val bluetoothAdapter = bluetoothManager?.adapter
            if (bluetoothAdapter == null) {
                Log.e(TAG, "BluetoothManager / BluetoothAdapter non disponible")
                _statusMessage.value = "Bluetooth non disponible sur cet appareil"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            if (!bluetoothAdapter.isEnabled) {
                Log.e(TAG, "Bluetooth non activé")
                _statusMessage.value = "Bluetooth désactivé : active-le puis réessaie"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            cleanupGattOnly()
            _connectionState.value = ConnectionState.CONNECTING
            _statusMessage.value = "Connexion GATT à ${bluetoothDevice.address}..."

            val discoveryReady = CompletableDeferred<Boolean>()
            servicesDiscoveredDeferred = discoveryReady

            val gatt = try {
                bluetoothDevice.connectGatt(
                    context,
                    false,
                    createGattCallback(),
                    BluetoothDevice.TRANSPORT_LE
                )
            } catch (e: SecurityException) {
                Log.e(TAG, "Permission Bluetooth refusée lors de connectGatt", e)
                _statusMessage.value = "Permission Bluetooth refusée"
                null
            }

            if (gatt == null) {
                Log.e(TAG, "Échec création BluetoothGatt")
                _statusMessage.value = "Échec d'ouverture GATT"
                _connectionState.value = ConnectionState.ERROR
                return false
            }
            gattServer = gatt

            val servicesFound = withTimeoutOrNull(GATT_TIMEOUT_MS) { discoveryReady.await() }
            if (servicesFound == null) {
                Log.e(TAG, "Timeout GATT (${GATT_TIMEOUT_MS} ms) pour ${bluetoothDevice.address}")
                cleanupGattOnly()
                _statusMessage.value = "Timeout (10s) : vélo introuvable ou éteint (${bluetoothDevice.address})"
                _connectionState.value = ConnectionState.ERROR
                return false
            }
            if (!servicesFound || rxCharacteristic == null || txCharacteristic == null) {
                Log.e(TAG, "Services ou caractéristiques NUS introuvables")
                val reason = _statusMessage.value
                cleanupGattOnly()
                _statusMessage.value = if (reason.startsWith("GATT")) reason else "Services NUS introuvables sur le vélo"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            _statusMessage.value = "Activation des notifications TX..."
            val txChar = txCharacteristic!!
            if (!enableNotifications(gatt, txChar)) {
                Log.e(TAG, "Impossible d'activer les notifications sur TX")
                cleanupGattOnly()
                _statusMessage.value = "Échec activation notifications BLE (CCCD)"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            // Délai d'initialisation requis par l'écran B02N (~500 ms)
            _statusMessage.value = "Initialisation écran B02N..."
            delay(INIT_DELAY_MS)

            _statusMessage.value = "Authentification AES-128..."
            if (aesKey.size != 16) {
                Log.e(TAG, "Clé AES BFIOT absente ou invalide (${aesKey.size} octets)")
                cleanupGattOnly()
                _statusMessage.value = "Clé AES manquante : configure bfiot.aesKey dans local.properties"
                _connectionState.value = ConnectionState.ERROR
                return false
            }
            if (!authenticate()) {
                Log.e(TAG, "Échec de l'authentification AES-128")
                cleanupGattOnly()
                _statusMessage.value = "Échec authentification AES-128"
                _connectionState.value = ConnectionState.ERROR
                return false
            }

            // Activer la remontée de télémétrie périodique (offset 50 = 1)
            _statusMessage.value = "Activation de la télémétrie..."
            setTelemetryEnabled(true)

            // Démarrer le keepalive (écriture de l'heure toutes les 4 s)
            startKeepalive()

            _connectionState.value = ConnectionState.CONNECTED
            _statusMessage.value = "Connecté et authentifié (${bluetoothDevice.address})"
            Log.i(TAG, "Connecté et authentifié !")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Erreur connexion", e)
            cleanupGattOnly()
            _statusMessage.value = "Erreur connexion : ${e.message ?: e.javaClass.simpleName}"
            _connectionState.value = ConnectionState.ERROR
            false
        }
    }

    /**
     * Lecture sécurisée d'un registre sur la table ÉCRAN (DST = 0x10 uniquement, cf. §5 & §13)
     */
    suspend fun readDisplayRegister(offset: Int, length: Int): ByteArray? {
        if (!isConnected()) return null
        if (offset !in 0..255 || length !in 1..64) return null

        val frame = buildFrame(
            dst = DST_DISPLAY,
            cmd = CMD_READ,
            offset = offset,
            payload = byteArrayOf(length.toByte())
        )
        val resp = sendAndAwaitResponse(frame, CMD_READ_RESP, offset)
        return resp?.payload
    }

    /**
     * Écriture sécurisée d'un registre sur la table ÉCRAN (DST = 0x10 uniquement)
     */
    suspend fun writeDisplayRegister(offset: Int, payload: ByteArray): Boolean {
        if (!isConnected()) return false
        if (offset !in 0..255 || payload.isEmpty()) return false

        val frame = buildFrame(
            dst = DST_DISPLAY,
            cmd = CMD_WRITE,
            offset = offset,
            payload = payload
        )
        val resp = sendAndAwaitResponse(frame, CMD_WRITE_RESP, offset)
        return resp?.payload?.firstOrNull() == 0x00.toByte()
    }

    /**
     * Démarre le mode projection navigation sur l'écran B02N (DST=0xF1, CMD=0x03, payload=[1, 1])
     */
    suspend fun startNavigationProjection(): Boolean {
        if (!isConnected()) return false
        navSequence = 1
        val payload = B02nNavigationProtocol.buildStartPayload(navSequence)
        val frame = B02nNavigationProtocol.buildFrame(payload)
        Log.i(TAG, "Projection navigation B02N START (${frame.size}B)")
        return writeFrame(frame)
    }

    /**
     * Envoie une mise à jour de guidage turn-by-turn vers l'écran B02N (DST=0xF1, CMD=0x03, 18 octets)
     */
    suspend fun sendNavigationProjectionUpdate(
        curStepRetainDistanceM: Int,
        curIconType: Int,
        nextStepDistanceM: Int,
        nextIconType: Int,
        nextNextStepDistanceM: Int,
        nextNextIconType: Int,
        pathRetainDistanceM: Int
    ): Boolean {
        if (!isConnected()) return false
        navSequence = (navSequence + 1) and 0xFF
        val payload = B02nNavigationProtocol.buildUpdatePayload(
            seq = navSequence,
            curStepRetainDistanceM = curStepRetainDistanceM,
            curIconType = curIconType,
            nextStepDistanceM = nextStepDistanceM,
            nextIconType = nextIconType,
            nextNextStepDistanceM = nextNextStepDistanceM,
            nextNextIconType = nextNextIconType,
            pathRetainDistanceM = pathRetainDistanceM
        )
        val frame = B02nNavigationProtocol.buildFrame(payload)
        return writeFrame(frame)
    }

    /**
     * Quitte le mode projection navigation sur l'écran B02N (DST=0xF1, CMD=0x03, payload=[seq, 3])
     */
    suspend fun stopNavigationProjection(): Boolean {
        if (!isConnected()) return false
        navSequence = (navSequence + 1) and 0xFF
        val payload = B02nNavigationProtocol.buildStopPayload(navSequence)
        val frame = B02nNavigationProtocol.buildFrame(payload)
        navSequence = 0
        Log.i(TAG, "Projection navigation B02N STOP (${frame.size}B)")
        return writeFrame(frame)
    }

    /**
     * Active ou désactive le rapport de télémétrie push (offset 50)
     */
    suspend fun setTelemetryEnabled(enabled: Boolean): Boolean {
        val frame = buildFrame(
            dst = DST_DISPLAY,
            cmd = CMD_WRITE,
            offset = OFFSET_ENABLE_REPORT,
            payload = byteArrayOf(if (enabled) 0x01 else 0x00)
        )
        val resp = sendAndAwaitResponse(frame, CMD_WRITE_RESP, OFFSET_ENABLE_REPORT)
        val ok = resp?.payload?.firstOrNull() == 0x00.toByte()
        if (!ok) {
            Log.w(TAG, "Réponse inattendue pour enableReport=$enabled")
        }
        return ok
    }

    private fun createGattCallback(): BluetoothGattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "GATT connecté (status=$status), découverte des services...")
                    _statusMessage.value = "GATT connecté, découverte des services..."
                    try {
                        if (!gatt.discoverServices()) {
                            servicesDiscoveredDeferred?.complete(false)
                        }
                    } catch (e: SecurityException) {
                        Log.e(TAG, "Permission manquante pour discoverServices", e)
                        servicesDiscoveredDeferred?.complete(false)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.i(TAG, "GATT déconnecté (status=$status)")
                    val wasConnected = _connectionState.value == ConnectionState.CONNECTED
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        _statusMessage.value = "GATT déconnecté (status=$status)"
                    }
                    servicesDiscoveredDeferred?.complete(false)

                    if (_connectionState.value != ConnectionState.DISCONNECTING &&
                        _connectionState.value != ConnectionState.DISCONNECTED
                    ) {
                        cleanupGattOnly()
                        _connectionState.value = ConnectionState.DISCONNECTED
                        if (wasConnected && autoReconnectEnabled && !userRequestedDisconnect) {
                            scheduleAutoReconnect()
                        }
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val found = discoverNusCharacteristics(gatt)
                servicesDiscoveredDeferred?.complete(found)
            } else {
                Log.e(TAG, "Échec découverte services GATT: status=$status")
                servicesDiscoveredDeferred?.complete(false)
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (descriptor.uuid.toString().equals(CCCD_UUID, ignoreCase = true)) {
                descriptorWriteDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            characteristicWriteDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                _rssi.value = rssi
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid.toString().equals(TX_CHAR_UUID, ignoreCase = true)) {
                onRawBytesReceived(value)
            }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                characteristic?.uuid?.toString().equals(TX_CHAR_UUID, ignoreCase = true)
            ) {
                val data = characteristic?.value ?: return
                onRawBytesReceived(data)
            }
        }
    }

    private fun scheduleAutoReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val delaysMs = longArrayOf(3_000L, 5_000L, 8_000L, 10_000L, 12_000L)
            for (attempt in 1..MAX_RECONNECT_ATTEMPTS) {
                if (userRequestedDisconnect || !autoReconnectEnabled || !isActive) break
                _statusMessage.value = "Lien perdu — reconnexion auto ($attempt/$MAX_RECONNECT_ATTEMPTS)..."
                delay(delaysMs[(attempt - 1).coerceAtMost(delaysMs.lastIndex)])
                if (userRequestedDisconnect || !autoReconnectEnabled || !isActive) break
                if (connectInternal()) {
                    Log.i(TAG, "Reconnexion auto réussie à la tentative $attempt")
                    return@launch
                }
            }
            if (!userRequestedDisconnect) {
                _statusMessage.value = "Reconnexion auto interrompue (vélo hors portée ?)"
            }
        }
    }

    /**
     * Localise le service NUS et ses caractéristiques RX (write) et TX (notify)
     */
    private fun discoverNusCharacteristics(gatt: BluetoothGatt): Boolean {
        val nusService = gatt.getService(UUID.fromString(NUS_SERVICE_UUID))
        if (nusService == null) {
            Log.e(TAG, "Service NUS ($NUS_SERVICE_UUID) non trouvé")
            return false
        }

        rxCharacteristic = nusService.getCharacteristic(UUID.fromString(RX_CHAR_UUID))
        txCharacteristic = nusService.getCharacteristic(UUID.fromString(TX_CHAR_UUID))

        Log.i(TAG, "NUS découvert: RX=${rxCharacteristic != null}, TX=${txCharacteristic != null}")
        return rxCharacteristic != null && txCharacteristic != null
    }

    /**
     * Active les notifications BLE sur la caractéristique TX via son descripteur CCCD
     */
    private suspend fun enableNotifications(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ): Boolean {
        return try {
            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                Log.e(TAG, "setCharacteristicNotification a retourné false")
                return false
            }

            val cccd = characteristic.getDescriptor(UUID.fromString(CCCD_UUID))
            if (cccd == null) {
                Log.e(TAG, "Descripteur CCCD introuvable sur TX")
                return false
            }

            val writeReady = CompletableDeferred<Boolean>()
            descriptorWriteDeferred = writeReady

            val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(
                    cccd,
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(cccd)
                }
            }

            if (!initiated) {
                Log.e(TAG, "Échec initiation écriture CCCD")
                descriptorWriteDeferred = null
                return false
            }

            val success = withTimeoutOrNull(GATT_TIMEOUT_MS) { writeReady.await() } ?: false
            descriptorWriteDeferred = null
            success
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission manquante lors de enableNotifications", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "Erreur enableNotifications", e)
            false
        }
    }

    /**
     * Authentification BFIOT AES-128-ECB (cf. protocole §6)
     */
    private suspend fun authenticate(): Boolean {
        if (aesKey.size != 16) {
            Log.e(TAG, "Clé AES invalide: ${aesKey.size} octets (16 attendus)")
            return false
        }

        // Étape 1 : lire le challenge (4 octets à l'offset 0 de la table 0x10)
        val challengeFrame = buildFrame(
            dst = DST_DISPLAY,
            cmd = CMD_READ,
            offset = OFFSET_CHALLENGE,
            payload = byteArrayOf(0x04)
        )
        val challengeResp = sendAndAwaitResponse(challengeFrame, CMD_READ_RESP, OFFSET_CHALLENGE)
        if (challengeResp == null || challengeResp.payload.size < 4) {
            Log.e(TAG, "Challenge non reçu ou invalide")
            return false
        }

        // Étape 2 : chiffrer challenge(4) + 12 zéros en AES-128-ECB sans padding
        val plaintext = ByteArray(16)
        System.arraycopy(challengeResp.payload, 0, plaintext, 0, 4)

        val ciphertext = try {
            @SuppressLint("GetInstance") // Imposé par le protocole matériel BFIOT B02N (§6)
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"))
            cipher.doFinal(plaintext)
        } catch (e: Exception) {
            Log.e(TAG, "Erreur chiffrement AES", e)
            return false
        }

        val authFrame = buildFrame(
            dst = DST_DISPLAY,
            cmd = CMD_AUTH,
            offset = OFFSET_CHALLENGE,
            payload = ciphertext
        )
        val authResp = sendAndAwaitResponse(authFrame, CMD_AUTH, null)
        val authenticated = authResp?.payload?.firstOrNull() == 0x00.toByte()
        Log.i(TAG, "Résultat authentification: $authenticated")
        return authenticated
    }

    /**
     * Démarre le keepalive (écriture de l'heure Unix toutes les 4 s + lecture RSSI)
     */
    private fun startKeepalive() {
        keepaliveJob?.cancel()
        keepaliveJob = scope.launch {
            while (isActive) {
                try {
                    val currentTime = System.currentTimeMillis() / 1000L
                    writeHour(currentTime)
                    try {
                        gattServer?.readRemoteRssi()
                    } catch (_: SecurityException) {
                        // Ignorer si non autorisé
                    }
                    delay(KEEPALIVE_INTERVAL_MS)
                } catch (e: Exception) {
                    if (isActive) {
                        Log.e(TAG, "Erreur keepalive", e)
                    }
                    break
                }
            }
        }
    }

    /**
     * Écrire l'heure Unix sur 4 octets en little-endian (offset 62)
     */
    private suspend fun writeHour(unixTime: Long) {
        val bytes = ByteBuffer.allocate(4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(unixTime.toInt())
            .array()

        val frame = buildFrame(
            dst = DST_DISPLAY,
            cmd = CMD_WRITE,
            offset = OFFSET_TIME,
            payload = bytes
        )

        if (!writeFrame(frame)) {
            Log.w(TAG, "Échec écriture heure (keepalive)")
        }
    }

    /**
     * Envoie une trame et attend une réponse sérialisée correspondant à [expectedCmd] (et [expectedOffset] si non nul)
     */
    private suspend fun sendAndAwaitResponse(
        frame: ByteArray,
        expectedCmd: Byte,
        expectedOffset: Int?
    ): ParsedFrame? = requestMutex.withLock {
        val deferred = CompletableDeferred<ParsedFrame>()
        expectedResponseCmd = expectedCmd
        expectedResponseOffset = expectedOffset
        pendingResponseDeferred = deferred

        if (!writeFrame(frame)) {
            expectedResponseCmd = null
            expectedResponseOffset = null
            pendingResponseDeferred = null
            return@withLock null
        }

        val response = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { deferred.await() }
        if (pendingResponseDeferred === deferred) {
            expectedResponseCmd = null
            expectedResponseOffset = null
            pendingResponseDeferred = null
        }
        return@withLock response
    }

    /**
     * Écrit une trame sur la caractéristique RX en sérialisant tous les accès GATT (§13)
     */
    private suspend fun writeFrame(frame: ByteArray): Boolean = writeMutex.withLock {
        val gatt = gattServer ?: return@withLock false
        val char = rxCharacteristic ?: return@withLock false

        return@withLock try {
            val writeType =
                if (char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                }

            val writeReady = CompletableDeferred<Boolean>()
            characteristicWriteDeferred = writeReady

            val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(char, frame, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    char.writeType = writeType
                    char.value = frame
                    gatt.writeCharacteristic(char)
                }
            }

            if (!initiated) {
                Log.e(TAG, "Échec initiation écriture GATT")
                characteristicWriteDeferred = null
                return@withLock false
            }

            val result = withTimeoutOrNull(RESPONSE_TIMEOUT_MS) { writeReady.await() } ?: false
            characteristicWriteDeferred = null
            result
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission manquante lors de writeCharacteristic", e)
            characteristicWriteDeferred = null
            false
        } catch (e: Exception) {
            Log.e(TAG, "Erreur écriture GATT", e)
            characteristicWriteDeferred = null
            false
        }
    }

    /**
     * Construit une trame BFIOT : 55 AA | LEN | SRC(0x11) | DST | CMD | OFF | PAYLOAD | CS_LO CS_HI
     */
    internal fun buildFrame(dst: Byte, cmd: Byte, offset: Int, payload: ByteArray): ByteArray {
        val len = payload.size.toByte()
        val body = byteArrayOf(len, SRC_APP, dst, cmd, offset.toByte()) + payload
        val checksum = calculateChecksum(body)
        val csLo = (checksum and 0xFF).toByte()
        val csHi = ((checksum shr 8) and 0xFF).toByte()

        return byteArrayOf(FRAME_HEADER_0, FRAME_HEADER_1) + body + byteArrayOf(csLo, csHi)
    }

    /**
     * Checksum 16 bits BFIOT : 0xFFFF XOR (somme(LEN..PAYLOAD) AND 0xFFFF)
     */
    internal fun calculateChecksum(body: ByteArray): Int {
        var sum = 0
        for (byte in body) {
            sum += byte.toInt() and 0xFF
        }
        return 0xFFFF xor (sum and 0xFFFF)
    }

    /**
     * Bufferise les octets reçus sur TX et recompose les trames complètes (en-tête 55 AA + LEN + CS)
     */
    private fun onRawBytesReceived(chunk: ByteArray) {
        if (chunk.isEmpty()) return

        val completedFrames = mutableListOf<ParsedFrame>()

        synchronized(rxBufferLock) {
            rxBuffer.write(chunk)
            val bytes = rxBuffer.toByteArray()
            var index = 0

            while (index < bytes.size) {
                if (bytes[index] != FRAME_HEADER_0) {
                    index++
                    continue
                }
                if (index + 1 >= bytes.size) {
                    break
                }
                if (bytes[index + 1] != FRAME_HEADER_1) {
                    index++
                    continue
                }

                if (index + 3 > bytes.size) {
                    break
                }

                val payloadLen = bytes[index + 2].toInt() and 0xFF
                val frameLen = payloadLen + 9

                if (index + frameLen > bytes.size) {
                    break
                }

                val body = bytes.copyOfRange(index + 2, index + 7 + payloadLen)
                val expectedCs = calculateChecksum(body)
                val receivedCs =
                    (bytes[index + 7 + payloadLen].toInt() and 0xFF) or
                        ((bytes[index + 8 + payloadLen].toInt() and 0xFF) shl 8)

                if (expectedCs != receivedCs) {
                    Log.w(TAG, "Checksum invalide (attendu=0x%04X, reçu=0x%04X)".format(expectedCs, receivedCs))
                    index += 2
                    continue
                }

                completedFrames.add(
                    ParsedFrame(
                        src = bytes[index + 3],
                        dst = bytes[index + 4],
                        cmd = bytes[index + 5],
                        offset = bytes[index + 6].toInt() and 0xFF,
                        payload = bytes.copyOfRange(index + 7, index + 7 + payloadLen)
                    )
                )
                index += frameLen
            }

            val remaining = if (index < bytes.size) bytes.copyOfRange(index, bytes.size) else ByteArray(0)
            rxBuffer.reset()
            if (remaining.isNotEmpty()) {
                rxBuffer.write(remaining)
            }
        }

        completedFrames.forEach { handleFrame(it) }
    }

    /**
     * Traite une trame BFIOT décodée et validée
     */
    private fun handleFrame(frame: ParsedFrame) {
        Log.d(
            TAG,
            "Trame reçue: src=0x%02X dst=0x%02X cmd=0x%02X off=%d len=%d".format(
                frame.src, frame.dst, frame.cmd, frame.offset, frame.payload.size
            )
        )

        val offsetMatches = expectedResponseOffset == null || expectedResponseOffset == frame.offset
        if (expectedResponseCmd == frame.cmd && offsetMatches) {
            pendingResponseDeferred?.complete(frame)
        }

        when (frame.cmd) {
            CMD_READ_RESP -> Log.d(TAG, "Réponse lecture reçue (offset=${frame.offset}, len=${frame.payload.size})")
            CMD_WRITE_RESP -> Log.d(TAG, "Accusé écriture reçu (offset=${frame.offset})")
            CMD_NOTIFY_DATA -> {
                // Protocole §8 : le champ OFF sert d'IDENTIFIANT d'enregistrement (id=1, id=9, etc.)
                val telemetryData = TelemetryData(
                    id = frame.offset,
                    data = frame.payload,
                    timestamp = System.currentTimeMillis(),
                    parsing = null
                )
                _telemetryFlow.tryEmit(listOf(telemetryData))
            }
            CMD_AUTH -> Log.d(TAG, "Réponse AUTH reçue")
            else -> Log.d(TAG, "Commande inconnue: 0x%02X".format(frame.cmd))
        }
    }

    /**
     * Arrêt propre de la connexion BLE (annule aussi la reconnexion auto)
     */
    fun disconnect() {
        userRequestedDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null

        if (_connectionState.value == ConnectionState.DISCONNECTING) return
        Log.i(TAG, "Déconnexion...")

        _connectionState.value = ConnectionState.DISCONNECTING
        cleanupGattOnly()
        _connectionState.value = ConnectionState.DISCONNECTED
        _statusMessage.value = "Déconnecté"
    }

    private fun cleanupGattOnly() {
        keepaliveJob?.cancel()
        keepaliveJob = null

        servicesDiscoveredDeferred?.complete(false)
        servicesDiscoveredDeferred = null
        descriptorWriteDeferred?.complete(false)
        descriptorWriteDeferred = null
        characteristicWriteDeferred?.complete(false)
        characteristicWriteDeferred = null
        expectedResponseCmd = null
        expectedResponseOffset = null
        pendingResponseDeferred?.cancel()
        pendingResponseDeferred = null
        _rssi.value = null

        synchronized(rxBufferLock) {
            rxBuffer.reset()
        }

        val gatt = gattServer
        gattServer = null
        rxCharacteristic = null
        txCharacteristic = null

        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission manquante lors de disconnect/close", e)
        } catch (e: Exception) {
            Log.e(TAG, "Erreur déconnexion", e)
        }
    }

    /**
     * Indique si le client est actuellement connecté et authentifié
     */
    fun isConnected(): Boolean = _connectionState.value == ConnectionState.CONNECTED

    private fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}

/**
 * État de connexion
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING,
    ERROR
}
