package com.deeper.gamedesk.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object Sizes {
    /** Minimum height of a primary action: big, easy targets during a busy shift. */
    val primaryButtonHeight = 52.dp

    /** Height of buttons that sit inside dialogs, sheets and rows. Still a 48dp touch target. */
    val compactButtonHeight = 48.dp
    val minTouchTarget = 48.dp

    val iconSm = 18.dp
    val iconMd = 24.dp
    val emptyStateBadge = 72.dp
    val logo = 44.dp
    val statusDot = 8.dp

    /** Content never stretches wider than this, so tablets and landscape stay readable. */

    val maxContentWidth = 840.dp
}

/** One consistent shape language: soft but restrained corners, pills for status only. */
val GameDeskShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

enum class WindowClass { COMPACT, MEDIUM, EXPANDED }

/** Phone portrait is compact, large phones and small tablets medium, tablets expanded. */
fun windowClassFor(widthDp: Int): WindowClass = when {
    widthDp < 600 -> WindowClass.COMPACT
    widthDp < 840 -> WindowClass.MEDIUM
    else -> WindowClass.EXPANDED
}

@Composable
fun rememberWindowClass(): WindowClass = windowClassFor(LocalConfiguration.current.screenWidthDp)
