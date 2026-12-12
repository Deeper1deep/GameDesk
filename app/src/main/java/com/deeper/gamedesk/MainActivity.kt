package com.deeper.gamedesk

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.data.auth.AuthenticationMode
import com.deeper.gamedesk.ui.navigation.AppRoot
import com.deeper.gamedesk.ui.settings.LockScreen
import com.deeper.gamedesk.ui.staff.StaffSignInScreen
import com.deeper.gamedesk.ui.theme.GameDeskTheme
import com.deeper.gamedesk.ui.theme.ThemeMode
import com.deeper.gamedesk.ui.theme.ThemePreference

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as GameDeskApp).container
        ThemePreference.load(this)
        setContent {
            val settings by container.settings.observe().collectAsStateWithLifecycle(null)
            val auth by container.auth.state.collectAsStateWithLifecycle()
            val syncConfig by container.sync.config.collectAsStateWithLifecycle()
            // Locked once per process start when a PIN is set; unlock is kept in memory only.
            var unlocked by remember { mutableStateOf(false) }
            val themeMode by ThemePreference.mode.collectAsStateWithLifecycle()
            val darkTheme = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            GameDeskTheme(darkTheme = darkTheme) {
                val s = settings
                when {
                    // Blank background while the settings row loads, so a set PIN never flashes the app.
                    s == null -> Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                    // Staff mode: individual sign-in gates the app; the shared
                    // PIN never opens ordinary screens (recovery only).
                    AuthenticationMode.fromStored(s.authenticationMode) ==
                        AuthenticationMode.STAFF_ACCOUNTS && !auth.isSignedIn ->
                        StaffSignInScreen()
                    s.pinHash != null && !unlocked &&
                        AuthenticationMode.fromStored(s.authenticationMode) ==
                        AuthenticationMode.LEGACY_PIN ->
                        LockScreen(onUnlocked = { unlocked = true })
                    else -> AppRoot(auth = auth, mirrorNotice = syncConfig?.authorityRole == "MIRROR")
                }
            }
        }
    }
}
