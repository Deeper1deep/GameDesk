package com.deeper.gamedesk.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/**
 * Arabic letters must never get extra letter spacing: it breaks the joining between letters.
 */
private fun TextStyle.arabic(): TextStyle = copy(letterSpacing = 0.sp)

private val base = Typography()

val GameDeskTypography = Typography(
    displayLarge = base.displayLarge.arabic(),
    displayMedium = base.displayMedium.arabic(),
    displaySmall = base.displaySmall.arabic(),
    headlineLarge = base.headlineLarge.arabic(),
    headlineMedium = base.headlineMedium.arabic(),
    headlineSmall = base.headlineSmall.arabic(),
    titleLarge = base.titleLarge.arabic(),
    titleMedium = base.titleMedium.arabic(),
    titleSmall = base.titleSmall.arabic(),
    bodyLarge = base.bodyLarge.arabic(),
    bodyMedium = base.bodyMedium.arabic(),
    bodySmall = base.bodySmall.arabic(),
    labelLarge = base.labelLarge.arabic(),
    labelMedium = base.labelMedium.arabic(),
    labelSmall = base.labelSmall.arabic(),
)
