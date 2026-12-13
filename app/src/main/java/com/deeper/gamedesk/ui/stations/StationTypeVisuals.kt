package com.deeper.gamedesk.ui.stations

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.theme.GameDeskTokens

/**
 * The owner's own photos that ship with the app (see ASSETS.md). A type that is not in this map
 * (PS3, OTHER) has no bundled photo and gets a placeholder drawn in code. A photo the owner picks
 * in the app takes priority over these.
 */
val BuiltInDeviceImages: Map<StationType, Int> = mapOf(
    StationType.PS5 to R.drawable.gd_device_ps5,
    StationType.PS4 to R.drawable.gd_device_ps4,
    StationType.XBOX to R.drawable.gd_device_xbox,
    StationType.PC to R.drawable.gd_device_pc,
)

/** The theme's colour for an accent family: readable as text on every surface of both themes. */
@Composable
fun TypeAccent.color(): Color {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    return when (this) {
        TypeAccent.BLUE -> tokens.info
        TypeAccent.PURPLE -> tokens.accentText
        TypeAccent.GREEN -> tokens.success
        TypeAccent.TEAL -> scheme.secondary
        TypeAccent.NEUTRAL -> scheme.onSurfaceVariant
    }
}
