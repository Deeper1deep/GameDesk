package com.deeper.gamedesk.data

import android.content.Context
import com.deeper.gamedesk.alarm.SessionAlarmCoordinator
import com.deeper.gamedesk.alarm.SessionAlarmScheduler
import com.deeper.gamedesk.alarm.SessionNotifications
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.AuthenticationRepository
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.auth.PinLockout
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
import com.deeper.gamedesk.data.repo.StaffRepository
import com.deeper.gamedesk.data.repo.StationRepository
import com.deeper.gamedesk.data.repo.SupplierRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Wires the app together by hand: one database, one clock, one instance of each repository. */
class AppContainer(context: Context) {
    /** Application context, for file pickers and the content resolver. */
    val appContext: Context = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val time: TimeSource = SystemTimeSource(context)
    val database: GameDeskDatabase = GameDeskDatabase.create(context)

    /**
     * The live sign-in state every protected repository checks. Wired into
     * all of them here — a repository constructed without it (tests only)
     * behaves as legacy mode, so this wiring is the enforcement.
     */
    val auth = AuthSessionProvider(database)
    private val audit = AuditLogger(database.auditDao(), time, auth)

    /** Shared PIN lockout: lock screen, activation and owner recovery share it. */
    val pinLockout = PinLockout(
        context.getSharedPreferences("pin_lockout", Context.MODE_PRIVATE),
        time,
    )
    private val credentials = CredentialService()

    val settings = SettingsRepository(database, audit, auth)
    val stations = StationRepository(database, time, audit)
    val customers = CustomerRepository(database, time, audit)
    val suppliers = SupplierRepository(database, time, audit)
    val sessions = SessionRepository(database, time, audit, auth)
    val payments = PaymentRepository(database, time, audit)
    val products = ProductRepository(database, audit, auth)
    val sales = SalesRepository(database, time, audit, auth)
    val expenses = ExpenseRepository(database, time, audit, auth)
    val reports = ReportRepository(database, auth)
    val closings = DailyClosingRepository(database, time, audit, reports, auth)
    val backup = BackupRepository(database, time, audit, auth)
    val staff = StaffRepository(database, time, audit, credentials, auth)
    val authentication = AuthenticationRepository(
        database, time, audit, credentials, settings, auth, pinLockout,
    )

    /** Starts the work that must run while the app process is alive (time-up alarms). */
    fun start() {
        // Cold start in staff mode ends the previous process's session
        // (APP_RESTART) and requires a fresh sign-in; in legacy mode this
        // only refreshes the mode. The in-memory state starts signed out
        // either way, so nothing is ever auto-authenticated.
        appScope.launch { authentication.onColdStart() }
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
