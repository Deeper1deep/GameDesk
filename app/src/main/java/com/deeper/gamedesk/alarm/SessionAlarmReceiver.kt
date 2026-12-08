package com.deeper.gamedesk.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.deeper.gamedesk.GameDeskApp
import com.deeper.gamedesk.billing.SessionClock
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.clockState
import com.deeper.gamedesk.data.repo.Outcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Runs when a session's planned time ends, even if the app is closed. */
class SessionAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getLongExtra(EXTRA_SESSION_ID, -1L)
        if (sessionId < 0) return
        val stationName = intent.getStringExtra(EXTRA_STATION_NAME).orEmpty()
        val appContext = context.applicationContext
        val container = (appContext as GameDeskApp).container
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                val session = container.sessions.get(sessionId) ?: return@launch
                val planned = session.plannedMillis ?: return@launch

                // Two valid cases: still running at the planned end, or the open screen already
                // stopped it a moment ago (paused with exactly the planned time). Anything else is
                // an old alarm for a session that was paused early, finished or changed: ignore it.
                val running = session.status == SessionStatus.RUNNING
                val stoppedAtEnd = session.status == SessionStatus.PAUSED &&
                    session.accumulatedMillis >= planned - TOLERANCE_MILLIS
                if (!running && !stoppedAtEnd) return@launch

                if (running) {
                    val active = SessionClock.activeMillis(session.clockState(), container.time)
                    if (active < planned - TOLERANCE_MILLIS) return@launch
                }

                val stopped = stoppedAtEnd ||
                    (container.sessions.autoStopIfDue(sessionId) as? Outcome.Ok)?.value == true
                SessionNotifications.postTimeUp(appContext, sessionId, stationName, stopped)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_STATION_NAME = "station_name"
        private const val TOLERANCE_MILLIS = 2_000L
    }
}
