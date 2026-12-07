package com.deeper.gamedesk

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.deeper.gamedesk.ui.navigation.AppRoot
import com.deeper.gamedesk.ui.theme.GameDeskTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GameDeskTheme {
                AppRoot()
            }
        }
    }
}
