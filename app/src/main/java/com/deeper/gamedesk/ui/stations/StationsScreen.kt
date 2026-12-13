package com.deeper.gamedesk.ui.stations

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.common.CenteredContent
import com.deeper.gamedesk.ui.common.appViewModel
import com.deeper.gamedesk.ui.session.StartSessionDialog
import com.deeper.gamedesk.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface EditTarget {
    data object New : EditTarget

    data class Existing(val station: Station) : EditTarget
}

/**
 * The Devices tab. Its front page has one card per device type that has an active device; a card
 * opens the list of that type, where every device can be edited, archived and used to start a
 * session, and new devices are added. The back button (and the system back) returns to the types.
 * Pictures on the cards can be changed from the card. Archived devices are hidden, as before.
 */
@Composable
fun StationsScreen(
    viewModel: StationsViewModel = appViewModel { StationsViewModel(it) },
    sessionViewModel: StationSessionViewModel = appViewModel { StationSessionViewModel(it) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val customers by sessionViewModel.customers.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val images = rememberDeviceImages()

    var editing by remember { mutableStateOf<EditTarget?>(null) }
    // A failed save is explained inside the open form, where the person is looking; a message
    // that arrives with no form open goes to the snackbar.
    var saveError by remember { mutableStateOf<String?>(null) }
    var selectedType by rememberSaveable { mutableStateOf<StationType?>(null) }
    var startForStationId by remember { mutableStateOf<Long?>(null) }
    var pickingFor by rememberSaveable { mutableStateOf<StationType?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect {
            val text = context.getString(it.resId)
            if (editing != null) saveError = text else snackbar.showSnackbar(text)
        }
    }
    LaunchedEffect(sessionViewModel) {
        sessionViewModel.messages.collect { snackbar.showSnackbar(context.getString(it.resId)) }
    }

    // The list comes from the local database in a blink, but the first emission is an empty
    // placeholder: until a moment has passed an empty list shows a loading state.
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(700)
        settled = true
    }

    BackHandler(enabled = selectedType != null) { selectedType = null }

    // The system photo picker. The picked image is copied into the app's own storage.
    val photoFailed = stringResource(R.string.stations_photo_failed)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val type = pickingFor
        pickingFor = null
        if (uri != null && type != null) {
            scope.launch {
                if (!images.save(type, uri)) snackbar.showSnackbar(photoFailed)
            }
        }
    }

    // Notifications are only needed for the "time is up" alert, so they are requested once, the
    // first time a session with a planned duration is started. Refusing never blocks the session.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var askedForNotifications by rememberSaveable { mutableStateOf(false) }
    fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !askedForNotifications &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askedForNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun openForm(target: EditTarget) {
        saveError = null
        editing = target
    }

    val symbol = state.currencySymbol.ifBlank { stringResource(R.string.default_currency_symbol) }

    CenteredContent {
        val type = selectedType
        if (type == null) {
            StationTypesContent(
                stations = state.stations,
                settled = settled,
                images = images,
                onOpenType = { selectedType = it },
                onChangePhoto = {
                    pickingFor = it
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onResetPhoto = { images.reset(it) },
                onAddStation = { openForm(EditTarget.New) },
            )
        } else {
            StationTypeDevicesContent(
                type = type,
                stations = state.stations,
                symbol = symbol,
                settled = settled,
                onBack = { selectedType = null },
                onEdit = { openForm(EditTarget.Existing(it)) },
                onStart = { startForStationId = it.id },
                onAddStation = { openForm(EditTarget.New) },
            )
        }
        ExtendedFloatingActionButton(
            onClick = { openForm(EditTarget.New) },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(Spacing.lg),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.action_add_station)) },
        )
        SnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }

    when (val target = editing) {
        null -> Unit
        is EditTarget.New -> StationEditDialog(
            station = null,
            suggestedNumber = (state.stations.maxOfOrNull { it.number } ?: 0) + 1,
            defaultHourlyRate = state.defaultHourlyRateMinor?.let { Money(it) },
            onSave = { draft ->
                saveError = null
                viewModel.add(draft) { editing = null }
            },
            onArchive = null,
            onDismiss = { editing = null },
            symbol = symbol,
            errorMessage = saveError,
            initialType = selectedType,
        )
        is EditTarget.Existing -> StationEditDialog(
            station = target.station,
            suggestedNumber = target.station.number,
            onSave = { draft ->
                saveError = null
                viewModel.update(target.station.id, draft) { editing = null }
            },
            onArchive = {
                saveError = null
                viewModel.archive(target.station.id) { editing = null }
            },
            onDismiss = { editing = null },
            symbol = symbol,
            errorMessage = saveError,
        )
    }

    val startStation = state.stations.firstOrNull { it.id == startForStationId }
    if (startStation != null) {
        StartSessionDialog(
            stationName = startStation.name,
            customers = customers,
            onConfirm = { customerId, name, plannedMinutes ->
                if (plannedMinutes != null) askForNotificationsOnce()
                sessionViewModel.start(startStation.id, customerId, name, plannedMinutes)
                startForStationId = null
            },
            onDismiss = { startForStationId = null },
        )
    }
}
