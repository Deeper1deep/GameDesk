package com.deeper.gamedesk.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deeper.gamedesk.data.repo.Outcome
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Shared plumbing of the screens that change data: a one-off message channel for the snackbar
 * and a guard that ignores repeated taps while an action is still running. The database rules
 * (state checks, idempotency keys) remain the real protection against duplicates.
 */
abstract class ActionViewModel : ViewModel() {
    private val messageChannel = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = messageChannel.receiveAsFlow()

    private var busy = false

    protected fun guarded(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    /** Shows a one-off confirmation or info message in the snackbar. */
    protected suspend fun notify(resId: Int) = messageChannel.send(UiMessage(resId))

    /** Reports a failure to the user, or calls [onOk] when the change was really saved. */
    protected suspend fun handle(outcome: Outcome<*>, onOk: () -> Unit = {}) {
        when (outcome) {
            is Outcome.Ok -> onOk()
            is Outcome.Fail -> messageChannel.send(UiMessage(outcome.reason.messageRes()))
        }
    }
}
