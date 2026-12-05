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
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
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
                        )
                    }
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
