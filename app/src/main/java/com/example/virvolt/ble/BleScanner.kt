package com.example.virvolt.ble

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

data class ScannedBleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val isVirvoltCandidate: Boolean,
    val lastSeenMs: Long
)

/**
 * Scanner BLE pour découvrir les écrans Virvolt B02N (nom "VIRVOLT" ou service NUS)
 */
class BleScanner(private val context: Context) {

    companion object {
        private const val TAG = "BleScanner"
        private val NUS_PARCEL_UUID = ParcelUuid(UUID.fromString(VirvoltClient.NUS_SERVICE_UUID))
    }

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var stopJob: Job? = null
    private var activeScanner: BluetoothLeScanner? = null

    private val discoveredMap = LinkedHashMap<String, ScannedBleDevice>()

    private val _devices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val devices: StateFlow<List<ScannedBleDevice>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanError = MutableStateFlow<String?>(null)
    val scanError: StateFlow<String?> = _scanError.asStateFlow()

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "Scan BLE échoué (code=$errorCode)")
            _scanError.value = "Échec du scan BLE (code $errorCode)"
            _isScanning.value = false
        }
    }

    fun startScan(timeoutMs: Long = 12_000L) {
        if (_isScanning.value) return

        if (!hasScanPermission()) {
            _scanError.value = "Permission de scan Bluetooth / Localisation manquante"
            return
        }

        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _scanError.value = "Active le Bluetooth avant de lancer le scan"
            return
        }

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            _scanError.value = "Scanner BLE indisponible sur cet appareil"
            return
        }

        discoveredMap.clear()
        _devices.value = emptyList()
        _scanError.value = null

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scanner.startScan(null, settings, scanCallback)
            activeScanner = scanner
            _isScanning.value = true
            Log.i(TAG, "Scan BLE démarré (${timeoutMs} ms)")

            stopJob?.cancel()
            stopJob = scope.launch {
                delay(timeoutMs)
                stopScan()
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException lors de startScan", e)
            _scanError.value = "Permission Bluetooth refusée"
            _isScanning.value = false
        } catch (e: Exception) {
            Log.e(TAG, "Erreur démarrage scan BLE", e)
            _scanError.value = "Erreur scan : ${e.message ?: e.javaClass.simpleName}"
            _isScanning.value = false
        }
    }

    fun stopScan() {
        stopJob?.cancel()
        stopJob = null
        if (!_isScanning.value) return

        try {
            activeScanner?.stopScan(scanCallback)
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException lors de stopScan", e)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur arrêt scan", e)
        } finally {
            activeScanner = null
            _isScanning.value = false
            Log.i(TAG, "Scan BLE arrêté (${discoveredMap.size} appareil(s))")
        }
    }

    private fun handleResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address ?: return
        val advertisedName = result.scanRecord?.deviceName
        val deviceName = try {
            device.name
        } catch (_: SecurityException) {
            null
        }
        val name = (advertisedName ?: deviceName)?.takeIf { it.isNotBlank() } ?: "Appareil inconnu"
        val serviceUuids = result.scanRecord?.serviceUuids.orEmpty()
        val hasNus = serviceUuids.any { it == NUS_PARCEL_UUID }
        val isCandidate = hasNus ||
            name.contains("VIRVOLT", ignoreCase = true) ||
            name.contains("B02", ignoreCase = true) ||
            name.contains("HUIYE", ignoreCase = true) ||
            address.equals(VirvoltClient.DEVICE_ADDRESS, ignoreCase = true)

        discoveredMap[address] = ScannedBleDevice(
            address = address,
            name = name,
            rssi = result.rssi,
            isVirvoltCandidate = isCandidate,
            lastSeenMs = System.currentTimeMillis()
        )

        _devices.value = discoveredMap.values.sortedWith(
            compareByDescending<ScannedBleDevice> { it.isVirvoltCandidate }
                .thenByDescending { it.rssi }
        )
    }

    private fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
    }
}
