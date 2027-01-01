package com.example.davemaps

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme

class MainActivity : ComponentActivity() {
    private val askLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Nav.start() }
    private var askedBefore = false
    private val pickPrivate = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Nav.loadPrivate {
            val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            require(bytes.size < 1_000_000) { "That file is too big to be a private places file" }
            bytes.decodeToString()
        }
    }
    private val ui = Ui(::fixTrouble, { pickPrivate.launch(arrayOf("*/*")) }, ::browse)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(SystemBarStyle.dark(clear), SystemBarStyle.dark(clear))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Nav.open(this)
        onBackPressedDispatcher.addCallback(this) { if (!ui.back()) moveTaskToBack(true) }
        setContent { MaterialTheme { ui.Device() } }
        if (savedInstanceState == null && !Nav.hasPermission) fixTrouble()
    }

    override fun onStart() {
        super.onStart()
        Nav.start()
    }

    override fun onStop() {
        Nav.stop()
        super.onStop()
    }

    /** Opens whatever the driver needs to put right before the GPS can work. */
    private fun fixTrouble() {
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        when {
            Nav.hasPermission -> open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            // After two refusals Android stops showing its question, so go to the settings page instead.
            askedBefore && !shouldShowRequestPermissionRationale(fine) ->
                open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            else -> {
                askedBefore = true
                askLocation.launch(arrayOf(fine, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        }
    }

    /** Hands a web address to the phone's browser. This app has no internet access of its own. */
    private fun browse(address: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No web browser found on this phone", Toast.LENGTH_LONG).show()
        }
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
