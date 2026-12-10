package com.deeper.gamedesk.update

import org.junit.Assert.assertEquals
import org.junit.Test

/** The state machine behind the update card: progress, completion and every error path. */
class UpdateFlowTest {

    private val info = UpdateInfo(
        versionName = "0.2.1",
        versionCode = 3,
        apkUrl = "https://example.test/GameDesk-0.2.1.apk",
    )

    @Test
    fun checkStartsFromIdle() {
        assertEquals(UpdateUiState.Checking, reduce(UpdateUiState.Idle, UpdateEvent.CheckStarted))
    }

    @Test
    fun newerReleaseBecomesAvailable() {
        val state = reduce(UpdateUiState.Checking, UpdateEvent.CheckFinished(UpdateResult.Available(info)))
        assertEquals(UpdateUiState.Available(info), state)
    }

    @Test
    fun currentReleaseBecomesUpToDate() {
        assertEquals(UpdateUiState.UpToDate, reduce(UpdateUiState.Checking, UpdateEvent.CheckFinished(UpdateResult.UpToDate)))
    }

    @Test
    fun failedCheckKeepsItsReason() {
        val state = reduce(UpdateUiState.Checking, UpdateEvent.CheckFinished(UpdateResult.Failed(FailureReason.MALFORMED)))
        assertEquals(UpdateUiState.Failed(FailureReason.MALFORMED), state)
    }

    @Test
    fun downloadStartsFromAvailableOnly() {
        val started = reduce(UpdateUiState.Available(info), UpdateEvent.DownloadStarted)
        assertEquals(UpdateUiState.Downloading(info, 0), started)
        assertEquals(UpdateUiState.UpToDate, reduce(UpdateUiState.UpToDate, UpdateEvent.DownloadStarted))
    }

    @Test
    fun progressMovesAndIsClamped() {
        var state = reduce(UpdateUiState.Available(info), UpdateEvent.DownloadStarted)
        state = reduce(state, UpdateEvent.DownloadProgress(42))
        assertEquals(UpdateUiState.Downloading(info, 42), state)
        state = reduce(state, UpdateEvent.DownloadProgress(180))
        assertEquals(UpdateUiState.Downloading(info, 100), state)
        state = reduce(state, UpdateEvent.DownloadProgress(-5))
        assertEquals(UpdateUiState.Downloading(info, 0), state)
    }

    @Test
    fun finishedDownloadBecomesReady() {
        var state = reduce(UpdateUiState.Available(info), UpdateEvent.DownloadStarted)
        state = reduce(state, UpdateEvent.DownloadProgress(100))
        state = reduce(state, UpdateEvent.DownloadFinished("/cache/updates/GameDesk-0.2.1.apk"))
        assertEquals(UpdateUiState.Ready(info, "/cache/updates/GameDesk-0.2.1.apk"), state)
    }

    @Test
    fun interruptedDownloadReportsTheReason() {
        val state = reduce(UpdateUiState.Available(info), UpdateEvent.DownloadStarted)
        val failed = reduce(state, UpdateEvent.DownloadFailed(DownloadFailure.NETWORK))
        assertEquals(UpdateUiState.DownloadFailed(DownloadFailure.NETWORK), failed)
    }

    @Test
    fun storageFailureIsReported() {
        val state = reduce(UpdateUiState.Available(info), UpdateEvent.DownloadStarted)
        assertEquals(
            UpdateUiState.DownloadFailed(DownloadFailure.STORAGE),
            reduce(state, UpdateEvent.DownloadFailed(DownloadFailure.STORAGE)),
        )
    }

    @Test
    fun lateProgressAfterFailureIsIgnored() {
        val failed = reduce(
            reduce(UpdateUiState.Available(info), UpdateEvent.DownloadStarted),
            UpdateEvent.DownloadFailed(DownloadFailure.TIMEOUT),
        )
        assertEquals(UpdateUiState.DownloadFailed(DownloadFailure.TIMEOUT), failed)
        val after = reduce(reduce(failed, UpdateEvent.DownloadStarted), UpdateEvent.DownloadProgress(60))
        assertEquals(UpdateUiState.DownloadFailed(DownloadFailure.TIMEOUT), after)
    }

    @Test
    fun retryAfterFailureChecksAgain() {
        val failed = UpdateUiState.Failed(FailureReason.NETWORK)
        assertEquals(UpdateUiState.Checking, reduce(failed, UpdateEvent.CheckStarted))
    }
}
