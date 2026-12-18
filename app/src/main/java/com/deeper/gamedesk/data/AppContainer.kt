package com.deeper.gamedesk.data

import android.content.Context
import com.deeper.gamedesk.alarm.SessionAlarmCoordinator
import com.deeper.gamedesk.alarm.SessionAlarmScheduler
import com.deeper.gamedesk.alarm.SessionNotifications
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.AuthenticationRepository
import com.deeper.gamedesk.data.auth.CredentialLockout
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.auth.PinLockout
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.backup.BackupRepository
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.CustomerRepository
import com.deeper.gamedesk.data.repo.DailyClosingRepository
import com.deeper.gamedesk.data.repo.DayOpeningRepository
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
import com.deeper.gamedesk.data.auth.QuickAccess
import com.deeper.gamedesk.data.auth.QuickAccessStore
import com.deeper.gamedesk.data.sync.KeystoreSecretStore
import com.deeper.gamedesk.data.sync.SyncManager
import com.deeper.gamedesk.data.sync.SyncRoleProvider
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

    /**
     * Device role for sync: wired into every mutating repository so a
     * read-only mirror cannot write business data even if a screen offers
     * the action. A repository constructed without it (tests only) behaves
     * as an unconfigured device.
     */
    val syncRole = SyncRoleProvider(database)
    private val audit = AuditLogger(database.auditDao(), time, auth)

    /** Shared PIN lockout: lock screen, activation and owner recovery share it. */
    val pinLockout = PinLockout(
        context.getSharedPreferences("pin_lockout", Context.MODE_PRIVATE),
        time,
    )
    /** Persistent progressive throttle for employee passcodes and quick PINs. */
    val credentialLockout = CredentialLockout(
        context.getSharedPreferences("credential_lockout", Context.MODE_PRIVATE),
        time,
    )
    private val credentials = CredentialService()

    val settings = SettingsRepository(database, audit, auth, syncRole)
    val stations = StationRepository(database, time, audit, syncRole, auth)
    val customers = CustomerRepository(database, time, audit, syncRole)
    val suppliers = SupplierRepository(database, time, audit, syncRole, auth)
    val sessions = SessionRepository(database, time, audit, auth, syncRole)
    val payments = PaymentRepository(database, time, audit, syncRole)
    val products = ProductRepository(database, audit, auth, syncRole)
    val sales = SalesRepository(database, time, audit, auth, syncRole)
    val expenses = ExpenseRepository(database, time, audit, auth, syncRole)
    val reports = ReportRepository(database, auth)
    val closings = DailyClosingRepository(database, time, audit, reports, auth, syncRole)
    val dayOpenings = DayOpeningRepository(database, time, audit, auth, syncRole)
    val backup = BackupRepository(database, time, audit, auth, syncRole)
    val staff = StaffRepository(database, time, audit, credentials, auth, syncRole)
    val authentication = AuthenticationRepository(
        database, time, audit, credentials, settings, auth, pinLockout, syncRole, credentialLockout,
    )

    /**
     * Smart session + quick PIN. The session record is encrypted with a non-extractable Keystore
     * key; quick-PIN verifiers are salted hashes. Nothing here is a second login system.
     */
    val quickAccess = QuickAccess(
        database, time, audit, credentials, auth,
        QuickAccessStore(
            context.getSharedPreferences("quick_access", Context.MODE_PRIVATE),
            KeystoreSecretStore("gamedesk_quick_session"),
        ),
        credentialLockout,
    ).also { hooks ->
        authentication.sessionHooks = hooks
        staff.sessionHooks = hooks
        backup.sessionHooks = hooks
    }

    /** Optional same-Wi-Fi sync: primary hosts snapshots, mirror is read-only. */
    val sync = SyncManager(
        context = appContext,
        db = database,
        time = time,
        audit = audit,
        roleProvider = syncRole,
        secretStore = KeystoreSecretStore(),
        scope = appScope,
    )

    /** Starts the work that must run while the app process is alive (time-up alarms). */
    fun start() {
        // Cold start in staff mode ends the previous process's session
        // (APP_RESTART) and requires a fresh sign-in; in legacy mode this
        // only refreshes the mode. The in-memory state starts signed out
        // either way, so nothing is ever auto-authenticated.
        appScope.launch {
            authentication.onColdStart()
            quickAccess.restore()
        }
        // An enabled primary hosts its snapshot server while the process
        // lives; a mirror or unconfigured device starts nothing.
        appScope.launch { sync.startIfEnabled() }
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

