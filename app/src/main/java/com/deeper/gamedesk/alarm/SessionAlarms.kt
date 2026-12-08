package com.deeper.gamedesk.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.deeper.gamedesk.billing.SessionClock
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.clockState
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.StationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Sets one system alarm per running timed session. Alarms use the monotonic clock, so changing
 * the phone's date or time does not move them. Exact when the owner allowed exact alarms,
 * otherwise "as soon as the system allows" (it can slip a few minutes in deep sleep).
 */
class SessionAlarmScheduler(
    private val context: Context,
    private val time: TimeSource,
) {
    private val alarmManager: AlarmManager = context.getSystemService(AlarmManager::class.java)

    fun schedule(sessionId: Long, stationName: String, remainingMillis: Long) {
        val pending = pendingIntent(sessionId, stationName, create = true) ?: return
        val triggerAt = time.elapsedMillis() + remainingMillis
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (exactAllowed) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pending)
        }
    }

    fun cancel(sessionId: Long) {
        pendingIntent(sessionId, "", create = false)?.let { alarmManager.cancel(it) }
    }

    private fun pendingIntent(sessionId: Long, stationName: String, create: Boolean): PendingIntent? {
        val intent = Intent(context, SessionAlarmReceiver::class.java)
            .putExtra(SessionAlarmReceiver.EXTRA_SESSION_ID, sessionId)
            .putExtra(SessionAlarmReceiver.EXTRA_STATION_NAME, stationName)
        val mode = if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        return PendingIntent.getBroadcast(context, sessionId.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or mode)
    }
}

/**
 * Keeps the alarms in step with the database: whenever any session changes (started, paused,
 * resumed, finished, stopped) the alarms are recomputed from the stored timestamps. Alarms do not
 * survive a phone restart, so they are set again the next time the app starts.
 */
class SessionAlarmCoordinator(
    private val scope: CoroutineScope,
    private val sessions: SessionRepository,
    private val stations: StationRepository,
    private val scheduler: SessionAlarmScheduler,
    private val time: TimeSource,
) {
    private val scheduled = mutableSetOf<Long>()

    fun start() {
        scope.launch {
            combine(sessions.observeOpen(), stations.observeActive()) { open, all -> open to all }
                .collect { (open, all) ->
                    val names = all.associate { it.id to it.name }
                    val wanted = mutableSetOf<Long>()
                    for (session in open) {
                        val planned = session.plannedMillis ?: continue
                        if (session.status != SessionStatus.RUNNING) continue
                        val remaining = planned - SessionClock.activeMillis(session.clockState(), time)
                        if (remaining <= 0) continue // already over: the screen shows it, no new alert
                        scheduler.schedule(session.id, names[session.stationId].orEmpty(), remaining)
                        wanted += session.id
                    }
                    (scheduled - wanted).forEach { scheduler.cancel(it) }
                    scheduled.clear()
                    scheduled += wanted
                }
        }
    }
}
