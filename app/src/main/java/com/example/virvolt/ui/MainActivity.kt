package com.example.virvolt.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.example.virvolt.VirvoltApplication
import com.example.virvolt.ui.navigation.AppNavigation
import com.example.virvolt.utils.VirvoltViewModel
import com.example.virvolt.utils.VirvoltViewModelFactory
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Activité principale de l'application Virvolt 900 B02N
 */
class MainActivity : ComponentActivity() {

    private lateinit var viewModel: VirvoltViewModel

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.values.all { it }
        Log.d("MainActivity", "Permissions accordées: $allGranted ($permissions)")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestRequiredPermissions()

        val app = application as VirvoltApplication
        val factory = VirvoltViewModelFactory(app)
        viewModel = ViewModelProvider(this, factory)[VirvoltViewModel::class.java]

        val virvoltDarkColors = darkColorScheme(
            primary = Color(0xFF38BDF8),
            secondary = Color(0xFF4ADE80),
            tertiary = Color(0xFFFBBF24),
            background = Color(0xFF0F172A),
            surface = Color(0xFF1E293B),
            surfaceVariant = Color(0xFF334155),
            onPrimary = Color(0xFF0F172A),
            onBackground = Color(0xFFF8FAFC),
            onSurface = Color(0xFFF8FAFC)
        )

        setContent {
            MaterialTheme(colorScheme = virvoltDarkColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppNavigation(
                        viewModel = viewModel,
                        onRequestPermissions = { requestRequiredPermissions() },
                        onScanQrCode = { onSuccess -> launchBikeQrScanner(onSuccess) }
                    )
                }
            }
        }
    }

    private fun launchBikeQrScanner(onMacFoundAndConnecting: () -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()

        val scanner = GmsBarcodeScanning.getClient(this, options)
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val rawValue = barcode.rawValue
                if (rawValue != null && viewModel.onBikeQrScanned(rawValue)) {
                    onMacFoundAndConnecting()
                }
            }
            .addOnCanceledListener {
                Log.d("MainActivity", "Scan QR annulé par l'utilisateur")
            }
            .addOnFailureListener { e ->
                Log.e("MainActivity", "Échec du scanner QR Google", e)
                viewModel.onQrScanFailed(
                    "Scanner QR indisponible (${e.localizedMessage ?: "Play Services requis"})"
                )
            }
    }

    private fun requestRequiredPermissions() {
        val requiredPermissions = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }

        val missingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            permissionsLauncher.launch(missingPermissions.toTypedArray())
        }
    }
}
