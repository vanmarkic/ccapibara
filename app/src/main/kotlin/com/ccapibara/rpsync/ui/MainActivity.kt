package com.ccapibara.rpsync.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.ccapibara.rpsync.ui.debug.DebugScreen
import com.ccapibara.rpsync.ui.gallery.GalleryScreen
import com.ccapibara.rpsync.ui.settings.SettingsScreen
import com.ccapibara.rpsync.ui.status.StatusScreen
import com.ccapibara.rpsync.ui.theme.RpSyncTheme
import com.ccapibara.rpsync.ui.viewer.ViewerScreen
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @javax.inject.Inject lateinit var usb: com.ccapibara.rpsync.data.usb.UsbConnection
    @javax.inject.Inject lateinit var signatureSync: com.ccapibara.rpsync.data.backup.SignatureSync

    /** Retour au premier plan : récupérer la signature éventuellement modifiée sur le Mac. */
    override fun onStart() { super.onStart(); signatureSync.pullSoon() }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); handleUsb(intent) }

    /** Appareil branché en USB-C : l'intent système porte le périphérique (autorisation déjà accordée par ce biais). */
    private fun handleUsb(i: android.content.Intent?) {
        if (i?.action != android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        androidx.core.content.IntentCompat.getParcelableExtra(i, android.hardware.usb.UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
            ?.let(usb::onAttached)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleUsb(intent)
        // notifications (progression) + localisation (seul moyen d'identifier le Wi-Fi courant pour retrouver l'appareil)
        permissions.launch(listOfNotNull(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).toTypedArray())
        val start = if (intent?.getStringExtra("route") == "status") "status" else "gallery"
        setContent {
            RpSyncTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "gallery") {
                    composable("gallery") {
                        GalleryScreen(
                            openViewer = { uid -> nav.navigate("viewer/${android.net.Uri.encode(uid)}") },
                            openStatus = { nav.navigate("status") },
                            openSettings = { nav.navigate("settings") },
                            openSignature = { nav.navigate("signature") },
                        )
                    }
                    composable("signature") { com.ccapibara.rpsync.ui.signature.SignatureScreen(onBack = { nav.popBackStack() }) }
                    composable("viewer/{uid}", arguments = listOf(navArgument("uid") { type = NavType.StringType })) {
                        ViewerScreen(it.arguments?.getString("uid") ?: "", onBack = { nav.popBackStack() })
                    }
                    composable("status") { StatusScreen(onBack = { nav.popBackStack() }) }
                    composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }, openDebug = { nav.navigate("debug") }) }
                    composable("debug") { DebugScreen(onBack = { nav.popBackStack() }) }
                }
                if (start == "status") androidx.compose.runtime.LaunchedEffect(Unit) { nav.navigate("status") }
            }
        }
    }
}
