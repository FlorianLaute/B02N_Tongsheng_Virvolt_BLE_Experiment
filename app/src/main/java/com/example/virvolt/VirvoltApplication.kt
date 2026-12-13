package com.example.virvolt

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.util.Log
import com.example.virvolt.ble.BleScanner
import com.example.virvolt.ble.VirvoltClient
import com.example.virvolt.data.local.DevicePreferences
import com.example.virvolt.data.local.VirvoltDatabase
import com.example.virvolt.navigation.GpsLocationTracker
import org.osmdroid.config.Configuration
import java.io.File

/**
 * Application principale B02N / Virvolt 900 BLE
 */
class VirvoltApplication : Application() {

    /**
     * Clé AES-128 BFIOT injectée au build depuis local.properties (`bfiot.aesKey=...`)
     * ou la variable d'environnement `BFIOT_AES_KEY` (16 caractères ASCII ou 32 caractères hex).
     */
    val aesKey: ByteArray by lazy { parseAesKey(BuildConfig.BFIOT_AES_KEY) }

    lateinit var devicePreferences: DevicePreferences
        private set

    lateinit var database: VirvoltDatabase
        private set

    lateinit var bleScanner: BleScanner
        private set

    lateinit var gpsTracker: GpsLocationTracker
        private set

    private var virvoltClient: VirvoltClient? = null

    override fun onCreate() {
        super.onCreate()
        val osmConfig = Configuration.getInstance()
        osmConfig.load(this, getSharedPreferences("osmdroid_prefs", MODE_PRIVATE))
        // User-Agent conforme aux règles OSM (les serveurs OSM bloquent com.example.*)
        osmConfig.userAgentValue =
            "B02N-Virvolt-BLE-Navigator/1.0 (+https://github.com/FlorianLaute/B02N_Tongsheng_Virvolt_BLE_Experiment)"
        val osmBase = File(cacheDir, "osmdroid").apply { mkdirs() }
        val osmTiles = File(osmBase, "tiles_v2").apply { mkdirs() }
        osmConfig.osmdroidBasePath = osmBase
        osmConfig.osmdroidTileCache = osmTiles

        devicePreferences = DevicePreferences(this)
        database = VirvoltDatabase.getInstance(this)
        bleScanner = BleScanner(this)
        gpsTracker = GpsLocationTracker(this)
        Log.d("VirvoltApplication", "Application démarrée (clé AES présente: ${aesKey.size == 16})")
    }

    /**
     * Retourne ou crée le VirvoltClient pour l'adresse MAC demandée
     */
    fun getOrCreateClient(address: String): VirvoltClient? {
        val normalized = address.trim().uppercase()
        if (normalized.isEmpty()) return null

        val current = virvoltClient
        if (current != null && current.deviceAddress.equals(normalized, ignoreCase = true)) {
            current.autoReconnectEnabled = devicePreferences.autoReconnect
            return current
        }

        val bluetoothManager = getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bluetoothManager?.adapter ?: return null
        val device = try {
            adapter.getRemoteDevice(normalized)
        } catch (e: IllegalArgumentException) {
            Log.e("VirvoltApplication", "Adresse MAC invalide: $normalized", e)
            return null
        }

        return getClient(device)
    }

    /**
     * Get or create VirvoltClient
     */
    fun getClient(device: BluetoothDevice): VirvoltClient {
        val current = virvoltClient
        if (current != null && !current.deviceAddress.equals(device.address, ignoreCase = true)) {
            current.disconnect()
            virvoltClient = null
        }
        if (virvoltClient == null) {
            virvoltClient = VirvoltClient(
                bluetoothDevice = device,
                context = applicationContext,
                aesKey = aesKey,
                autoReconnectEnabled = devicePreferences.autoReconnect
            )
        }
        return virvoltClient!!
    }

    companion object {
        fun parseAesKey(raw: String): ByteArray {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) return ByteArray(0)

            // Format hexadécimal 32 caractères (ex: 32435444...)
            val hexOnly = cleaned.replace(":", "").replace(" ", "")
            if (hexOnly.length == 32 && hexOnly.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return ByteArray(16) { i ->
                    hexOnly.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
            }

            // Format ASCII 16 caractères
            val ascii = cleaned.toByteArray(Charsets.UTF_8)
            return if (ascii.size == 16) ascii else ByteArray(0)
        }
    }
}
