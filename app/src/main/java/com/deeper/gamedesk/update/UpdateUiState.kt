package com.deeper.gamedesk.update

/**
 * What the update card shows. Kept as a plain state machine so every transition can be tested
 * without a screen, a network or a file.
 */
sealed interface UpdateUiState {
    /** Nothing checked yet in this visit. */
    data object Idle : UpdateUiState

    /** Asking latest.json. */
    data object Checking : UpdateUiState

    /** The installed build is the newest published one. */
    data object UpToDate : UpdateUiState

    /** A newer build exists and can be downloaded. */
    data class Available(val info: UpdateInfo) : UpdateUiState

    /** Downloading the newer build; [percent] runs 0..100. */
    data class Downloading(val info: UpdateInfo, val percent: Int) : UpdateUiState

    /** Downloaded; [apkPath] is the file handed to Android's installer. */
    data class Ready(val info: UpdateInfo, val apkPath: String) : UpdateUiState

    /** The check could not answer. */
    data class Failed(val reason: FailureReason) : UpdateUiState

    /** The download could not finish. */
    data class DownloadFailed(val reason: DownloadFailure) : UpdateUiState
}

/** Everything that can move [UpdateUiState]. */
sealed interface UpdateEvent {
    data object CheckStarted : UpdateEvent
    data class CheckFinished(val result: UpdateResult) : UpdateEvent
    data object DownloadStarted : UpdateEvent
    data class DownloadProgress(val percent: Int) : UpdateEvent
    data class DownloadFinished(val apkPath: String) : UpdateEvent
    data class DownloadFailed(val reason: DownloadFailure) : UpdateEvent
}

/**
 * The one place a state change happens. Events that do not belong to the current state are
 * ignored, so a late progress callback after a failure cannot put the card back into downloading.
 */
fun reduce(state: UpdateUiState, event: UpdateEvent): UpdateUiState = when (event) {
    UpdateEvent.CheckStarted -> UpdateUiState.Checking

    is UpdateEvent.CheckFinished -> when (val result = event.result) {
        is UpdateResult.UpToDate -> UpdateUiState.UpToDate
        is UpdateResult.Available -> UpdateUiState.Available(result.info)
        is UpdateResult.Failed -> UpdateUiState.Failed(result.reason)
    }

    UpdateEvent.DownloadStarted ->
        (state as? UpdateUiState.Available)?.let { UpdateUiState.Downloading(it.info, 0) } ?: state

    is UpdateEvent.DownloadProgress ->
        (state as? UpdateUiState.Downloading)?.copy(percent = event.percent.coerceIn(0, 100)) ?: state

    is UpdateEvent.DownloadFinished ->
        (state as? UpdateUiState.Downloading)?.let { UpdateUiState.Ready(it.info, event.apkPath) } ?: state

    is UpdateEvent.DownloadFailed ->
        if (state is UpdateUiState.Downloading) UpdateUiState.DownloadFailed(event.reason) else state
}
