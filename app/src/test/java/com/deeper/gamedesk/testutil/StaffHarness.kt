package com.deeper.gamedesk.testutil

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.AuthenticationRepository
import com.deeper.gamedesk.data.auth.BuiltInRoles
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.Outcome
import com.deeper.gamedesk.data.repo.SettingsRepository
import com.deeper.gamedesk.data.repo.StaffDraft
import com.deeper.gamedesk.data.repo.StaffRepository
import org.junit.Assert.assertTrue

/**
 * Staff-accounts test harness: in-memory Room seeded exactly like a fresh
 * install (SEED_CALLBACK), fake clock, low-cost credentials, and every
 * repository wired with the real [AuthSessionProvider] the way AppContainer
 * wires production.
 */
class StaffHarness {
    val db: GameDeskDatabase = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        GameDeskDatabase::class.java,
    ).allowMainThreadQueries()
        .addCallback(GameDeskDatabase.SEED_CALLBACK)
        .build()

    val time = FakeTimeSource()
    val auth = AuthSessionProvider(db)
    val audit = AuditLogger(db.auditDao(), time, auth)
    val credentials = CredentialService(iterations = 1_000)
    val settings = SettingsRepository(db, audit, auth)
    val staff = StaffRepository(db, time, audit, credentials, auth)
    val authentication = AuthenticationRepository(
        db, time, audit, credentials, settings, auth,
    )

    fun close() = db.close()

    /** Sets the shared PIN, activates staff mode and signs the owner in. Returns the owner id. */
    suspend fun activateAndSignInOwner(
        pin: String = OWNER_PIN,
        phone: String = OWNER_PHONE,
        passcode: String = OWNER_PASSCODE,
    ): Long {
        settings.setPin(null, pin).value()
        val ownerId = authentication.activate(pin, "المالك", phone, passcode).value()
        authentication.signIn(phone, passcode).value()
        return ownerId
    }

    /** Creates a staff member (as the signed-in owner) and returns its id. */
    suspend fun createStaff(
        name: String,
        phone: String,
        roleId: Long,
        passcode: String = STAFF_PASSCODE,
    ): Long = staff.create(StaffDraft(name, phone, roleId), passcode).value()

    suspend fun signIn(phone: String, passcode: String = STAFF_PASSCODE) {
        authentication.signIn(phone, passcode).value()
    }

    companion object {
        const val OWNER_PIN = "1234"
        const val OWNER_PHONE = "01001234567"
        const val OWNER_PASSCODE = "654321"
        const val MANAGER_PHONE = "01112345678"
        const val CASHIER_PHONE = "01223456789"
        const val STAFF_PASSCODE = "123456"
        val OWNER_ROLE = BuiltInRoles.OWNER_ID
        val MANAGER_ROLE = BuiltInRoles.MANAGER_ID
        val CASHIER_ROLE = BuiltInRoles.CASHIER_ID
    }
}

fun <T> Outcome<T>.value(): T {
    assertTrue("expected Ok but was $this", this is Outcome.Ok)
    return (this as Outcome.Ok).value
}

fun Outcome<*>.failureReason(): com.deeper.gamedesk.data.repo.FailReason {
    assertTrue("expected Fail but was $this", this is Outcome.Fail)
    return (this as Outcome.Fail).reason
}
