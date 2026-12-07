package com.deeper.gamedesk.data

import android.content.Context
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.SettingsRepository
import com.deeper.gamedesk.data.repo.StationRepository

/** Wires the app together by hand: one database, one clock, one instance of each repository. */
class AppContainer(context: Context) {
    val time: TimeSource = SystemTimeSource(context)
    val database: GameDeskDatabase = GameDeskDatabase.create(context)
    private val audit = AuditLogger(database.auditDao(), time)

    val settings = SettingsRepository(database.settingsDao())
    val stations = StationRepository(database, time, audit)
    val sessions = SessionRepository(database, time, audit)
    val payments = PaymentRepository(database, time, audit)
}
