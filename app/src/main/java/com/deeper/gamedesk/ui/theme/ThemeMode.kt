package com.deeper.gamedesk.ui.theme

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the user picked in Settings: always light, always dark, or follow the device. */
enum class ThemeMode { LIGHT, DARK, SYSTEM }

/**
 * The theme choice lives in SharedPreferences rather than the Room settings row so
 * that adding it needs no database migration. DARK is the default, which is what
 * the app looked like before the choice existed.
 */
object ThemePreference {
    private const val PREFS = "gamedesk_theme"
    private const val KEY = "theme_mode"

    private val _mode = MutableStateFlow(ThemeMode.DARK)
    val mode: StateFlow<ThemeMode> = _mode

    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)
        _mode.value = raw?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: ThemeMode.DARK
        loaded = true
    }

    fun set(context: Context, mode: ThemeMode) {
        _mode.value = mode
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, mode.name)
            .apply()
    }
}
