package com.deeper.gamedesk.data

import android.content.Context
import com.deeper.gamedesk.alarm.SessionAlarmCoordinator
import com.deeper.gamedesk.alarm.SessionAlarmScheduler
import com.deeper.gamedesk.alarm.SessionNotifications
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.backup.BackupRepository
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.CustomerRepository
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.ExpenseRepository
import com.deeper.gamedesk.data.repo.PaymentRepository
import com.deeper.gamedesk.data.repo.ProductRepository
import com.deeper.gamedesk.data.repo.ReportRepository
import com.deeper.gamedesk.data.repo.SalesRepository
import com.deeper.gamedesk.data.repo.SessionRepository
import com.deeper.gamedesk.data.repo.SettingsRepository
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.data.repo.SupplierRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Wires the app together by hand: one database, one clock, one instance of each repository. */
class AppContainer(context: Context) {
    /** Application context, for file pickers and the content resolver. */
    val appContext: Context = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val time: TimeSource = SystemTimeSource(context)
    val database: GameDeskDatabase = GameDeskDatabase.create(context)
    private val audit = AuditLogger(database.auditDao(), time)

    val settings = SettingsRepository(database, audit)
    val stations = StationRepository(database, time, audit)
    val customers = CustomerRepository(database, time, audit)
    val suppliers = SupplierRepository(database, time, audit)
    val sessions = SessionRepository(database, time, audit)
    val payments = PaymentRepository(database, time, audit)
    val products = ProductRepository(database, audit)
    val sales = SalesRepository(database, time, audit)
    val expenses = ExpenseRepository(database, time, audit)
    val reports = ReportRepository(database)
    val closings = DailyClosingRepository(database, time, audit, reports)
    val backup = BackupRepository(database, time, audit)

    /** Starts the work that must run while the app process is alive (time-up alarms). */
    fun start() {
        SessionNotifications.createChannel(appContext)
        SessionAlarmCoordinator(
            scope = appScope,
            sessions = sessions,
            stations = stations,
            scheduler = SessionAlarmScheduler(appContext, time),
            time = time,
        ).start()
    }
}
