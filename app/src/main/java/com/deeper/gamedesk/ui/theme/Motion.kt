package com.deeper.gamedesk.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Short, unobtrusive transitions. Nothing here loops, and nothing touches a live timer. */
object Motion {
    const val FAST_MS = 120
    const val STANDARD_MS = 200

    /** The animation to use, or an instant jump when the person turned animations off. */
    fun <T> spec(reduced: Boolean, durationMs: Int = STANDARD_MS): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(durationMs)
}

/** True when the system animation scale is set to zero ("remove animations"). */
@Composable
fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}
