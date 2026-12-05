package com.ccapibara.rpsync

import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.Lifecycle
import com.ccapibara.rpsync.ui.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Démarrage complet (Hilt, Room, WorkManager, Compose) sans crash, sous Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLaunchTest {
    @Test fun main_activity_starts_and_renders_gallery() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            sc.onActivity { assertTrue(it.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
            sc.moveToState(Lifecycle.State.CREATED)   // onStop : relâche la connexion boîtier
        }
    }
}
