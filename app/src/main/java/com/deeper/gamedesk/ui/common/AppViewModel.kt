package com.deeper.gamedesk.ui.common

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.deeper.gamedesk.GameDeskApp
import com.deeper.gamedesk.data.AppContainer

/**
 * Creates (or restores) a ViewModel that receives the app's [AppContainer].
 *
 * [key] scopes the ViewModel to the arguments its screen was opened with. Without a
 * key the ViewModel store keys by class alone, so a screen that takes an id keeps the
 * FIRST id it was built with for the whole life of the activity: opening a second
 * record would read, and write, the first one.
 */
@Composable
inline fun <reified VM : ViewModel> appViewModel(
    key: String? = null,
    crossinline create: (AppContainer) -> VM,
): VM =
    viewModel(
        key = key,
        factory = viewModelFactory {
            initializer { create((this[APPLICATION_KEY] as GameDeskApp).container) }
        },
    )
