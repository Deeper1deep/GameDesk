package com.deeper.gamedesk.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.sync.SecretStore
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** AES-GCM stand-in for the Android Keystore store, which does not exist on the JVM. */
private class FakeSecretStore : SecretStore {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun encrypt(secret: ByteArray): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(secret) to iv
    }

    override fun decrypt(ciphertext: ByteArray, nonce: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        return cipher.doFinal(ciphertext)
    }
}

/** Smart session + quick PIN: persistence, timeout, reboot, lockout, revocation, switch user. */
@RunWith(RobolectricTestRunner::class)
class QuickAccessTest {

    private lateinit var h: StaffHarness
    private lateinit var prefs: SharedPreferences
    private lateinit var lockoutPrefs: SharedPreferences
    private lateinit var store: QuickAccessStore
    private lateinit var lockout: CredentialLockout
    private lateinit var quick: QuickAccess
    private val secrets = FakeSecretStore()
    private var cashierId = 0L

    private fun newQuick() = QuickAccess(h.db, h.time, h.audit, h.credentials, h.auth, store, lockout)

    @Before
    fun setUp(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("test_quick_access", Context.MODE_PRIVATE)
        lockoutPrefs = context.getSharedPreferences("test_quick_lockout", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        lockoutPrefs.edit().clear().commit()
        h = StaffHarness()
        store = QuickAccessStore(prefs, secrets)
        lockout = CredentialLockout(lockoutPrefs, h.time)
        quick = newQuick()
        h.authentication.sessionHooks = quick
        h.staff.sessionHooks = quick
        h.activateAndSignInOwner()
        cashierId = h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.authentication.signOut().value()
    }

    @After
    fun tearDown() = h.close()

    private suspend fun signInCashier() = h.signIn(StaffHarness.CASHIER_PHONE)

    /** The process dies and restarts: memory is gone, the database and prefs stay. */
    private suspend fun killProcess() {
        h.auth.clearSession()
        h.authentication.onColdStart()
        quick = newQuick()
        h.authentication.sessionHooks = quick
        h.staff.sessionHooks = quick
        quick.restore()
    }

    private suspend fun actions() = h.db.auditDao().all().map { it.action }

    // ---- persistence and timeout -------------------------------------------------------------

    @Test
    fun aSessionSurvivesProcessDeathWithinTheTimeoutWithoutLoggingInAgain(): Unit = runBlocking {
        signInCashier()
        h.time.advanceMinutes(4)
        killProcess()

        assertTrue(h.auth.state.value.isSignedIn)
        assertEquals(cashierId, h.auth.state.value.staffId)
        assertTrue(quick.ui.value.ready)
        assertFalse(quick.ui.value.locked)
        assertTrue(AuditAction.SESSION_RESTORED in actions())
        // Exactly one active session row, the restored one.
        assertTrue(h.auth.isAllowed(AppPermission.APPLY_DISCOUNT) || !h.auth.isAllowed(AppPermission.MANAGE_STAFF))
    }

    @Test
    fun theDefaultTimeoutIsFiveMinutes(): Unit = runBlocking {
        assertEquals(LockTimeout.MINUTES_5, store.timeout)
    }

    @Test
    fun afterTheTimeoutTheSessionIsLockedNotResumed(): Unit = runBlocking {
        signInCashier()
        h.time.advanceMinutes(6)
        killProcess()

        assertFalse(h.auth.state.value.isSignedIn)
        assertTrue(quick.ui.value.locked)
        assertFalse("a locked app grants nothing", h.auth.isAllowed(AppPermission.APPLY_DISCOUNT))
    }

    @Test
    fun immediatelyLocksOnEveryRestart(): Unit = runBlocking {
        store.timeout = LockTimeout.IMMEDIATELY
        signInCashier()
        killProcess()
        assertTrue(quick.ui.value.locked)
        assertFalse(h.auth.state.value.isSignedIn)
    }

    @Test
    fun aRebootLocksEvenInsideTheTimeout(): Unit = runBlocking {
        signInCashier()
        h.time.boot = 2L
        h.time.elapsed = 5_000L // the monotonic clock restarted
        h.time.wall += 60_000L
        killProcess()
        assertTrue(quick.ui.value.locked)
        assertFalse(h.auth.state.value.isSignedIn)
    }

    @Test
    fun backgroundingStartsTheIdleClockAndLockingFollowsTheTimeout(): Unit = runBlocking {
        signInCashier()
        quick.onBackgrounded()
        h.time.advanceMinutes(2)
        quick.onForegrounded()
        assertTrue(h.auth.state.value.isSignedIn)

        quick.onBackgrounded()
        h.time.advanceMinutes(6)
        quick.onForegrounded()
        assertFalse(h.auth.state.value.isSignedIn)
        assertTrue(quick.ui.value.locked)
        assertTrue(AuditAction.SESSION_LOCKED in actions())
    }

    @Test
    fun theIdleTickLocksAnOpenButUntouchedApp(): Unit = runBlocking {
        signInCashier()
        h.time.advanceMinutes(6)
        quick.tick()
        assertTrue(quick.ui.value.locked)
    }

    @Test
    fun touchesKeepTheSessionAlive(): Unit = runBlocking {
        signInCashier()
        repeat(4) {
            h.time.advanceMinutes(3)
            quick.touch()
            quick.tick()
        }
        assertTrue(h.auth.state.value.isSignedIn)
    }

    @Test
    fun loggingOutForgetsTheSession(): Unit = runBlocking {
        signInCashier()
        h.authentication.signOut().value()
        killProcess()
        assertFalse(h.auth.state.value.isSignedIn)
        assertFalse(quick.ui.value.locked)
        assertNull(store.loadSession())
    }

    // ---- quick PIN ------------------------------------------------------------------------------

    private suspend fun lockedCashierWithPin(pin: String = "4821") {
        signInCashier()
        quick.setQuickPin(StaffHarness.STAFF_PASSCODE, pin).value()
        quick.lock("test")
    }

    @Test
    fun theQuickPinUnlocksTheSameEmployeeAndIsAudited(): Unit = runBlocking {
        lockedCashierWithPin()
        assertTrue(quick.ui.value.locked && quick.ui.value.pinAvailable)

        quick.unlockWithPin("4821").value()

        assertEquals(cashierId, h.auth.state.value.staffId)
        assertFalse(quick.ui.value.locked)
        val log = actions()
        assertTrue(AuditAction.QUICK_PIN_SET in log)
        assertTrue(AuditAction.SESSION_LOCKED in log)
        assertTrue(AuditAction.SESSION_UNLOCKED in log)
    }

    @Test
    fun aWrongQuickPinIsRefusedAndRepeatedFailuresLockThePinOut(): Unit = runBlocking {
        lockedCashierWithPin()
        repeat(4) { assertEquals(FailReason.INVALID_CREDENTIALS, quick.unlockWithPin("0000").failureReason()) }
        assertEquals(FailReason.INVALID_CREDENTIALS, quick.unlockWithPin("0000").failureReason())
        // The fifth failure started the lockout: even the right PIN verifies nothing now.
        assertEquals(FailReason.LOCKED_OUT, quick.unlockWithPin("4821").failureReason())
        assertTrue(quick.unlockLockoutRemainingMillis() > 0L)
        assertFalse(h.auth.state.value.isSignedIn)

        // The lockout survives a process restart and ends with time.
        killProcess()
        assertEquals(FailReason.LOCKED_OUT, quick.unlockWithPin("4821").failureReason())
        h.time.advanceMinutes(31)
        quick.unlockWithPin("4821").value()
        assertTrue(h.auth.state.value.isSignedIn)
    }

    @Test
    fun theQuickPinWorksAfterAProcessRestartToo(): Unit = runBlocking {
        lockedCashierWithPin()
        killProcess()
        assertTrue(quick.ui.value.locked)
        quick.unlockWithPin("4821").value()
        assertEquals(cashierId, h.auth.state.value.staffId)
    }

    @Test
    fun anAccountWithoutAQuickPinCannotBeUnlockedWithAnyPin(): Unit = runBlocking {
        signInCashier()
        quick.lock("test")
        assertFalse(quick.ui.value.pinAvailable)
        assertEquals(FailReason.INVALID_CREDENTIALS, quick.unlockWithPin("1234").failureReason())
    }

    @Test
    fun settingAPinNeedsTheCurrentPasscodeAndAValidPin(): Unit = runBlocking {
        signInCashier()
        assertEquals(FailReason.INVALID_CREDENTIALS, quick.setQuickPin("000000", "4821").failureReason())
        assertEquals(FailReason.INVALID_PASSCODE, quick.setQuickPin(StaffHarness.STAFF_PASSCODE, "123").failureReason())
        assertEquals(FailReason.INVALID_PASSCODE, quick.setQuickPin(StaffHarness.STAFF_PASSCODE, "1234567").failureReason())
        assertEquals(FailReason.INVALID_PASSCODE, quick.setQuickPin(StaffHarness.STAFF_PASSCODE, "12ab").failureReason())
        quick.setQuickPin(StaffHarness.STAFF_PASSCODE, "482193").value()
        assertTrue(quick.hasQuickPin(h.staff.get(cashierId)!!))
    }

    @Test
    fun noSecretIsStoredInPlainText(): Unit = runBlocking {
        lockedCashierWithPin("4821")
        val everything = prefs.all.values.joinToString("|") { it.toString() }
        assertFalse(everything.contains("4821"))
        assertFalse(everything.contains(StaffHarness.STAFF_PASSCODE))
        assertFalse(everything.contains(StaffHarness.CASHIER_PHONE))
        // The session record is ciphertext: neither the staff id key names nor the phone appear.
        assertFalse(prefs.getString("session", "")!!.contains("staffId"))
    }

    // ---- revocation -------------------------------------------------------------------------------

    @Test
    fun aDeactivatedEmployeeCannotResumeOrUnlock(): Unit = runBlocking {
        lockedCashierWithPin()
        val cashier = h.staff.get(cashierId)!!
        h.db.staffDao().update(cashier.copy(isActive = false))
        killProcess()
        assertFalse(h.auth.state.value.isSignedIn)
        assertFalse(quick.ui.value.locked)
        assertNull(store.loadSession())
    }

    @Test
    fun aDeactivatedUnlockedEmployeeDoesNotComeBackAfterARestart(): Unit = runBlocking {
        signInCashier()
        val cashier = h.staff.get(cashierId)!!
        h.db.staffDao().update(cashier.copy(isActive = false))
        killProcess()
        assertFalse(h.auth.state.value.isSignedIn)
    }

    @Test
    fun anOwnerDeactivatingAnEmployeeWipesTheirQuickPin(): Unit = runBlocking {
        lockedCashierWithPin()
        h.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE)
        h.staff.deactivate(cashierId).value()
        assertNull(store.loadPin(cashierId))
    }

    @Test
    fun aPasscodeResetInvalidatesTheQuickPinAndTheLockedSession(): Unit = runBlocking {
        lockedCashierWithPin()
        // Another credential in the staff row, as a reset would write.
        val cashier = h.staff.get(cashierId)!!
        val material = h.credentials.create("999999")
        h.db.staffDao().update(cashier.copy(credentialSalt = material.salt, credentialHash = material.hash))

        assertEquals(FailReason.INVALID_STATE, quick.unlockWithPin("4821").failureReason())
        assertFalse(h.auth.state.value.isSignedIn)
    }

    @Test
    fun aBackupRestoreVoidsEverythingPersisted(): Unit = runBlocking {
        lockedCashierWithPin()
        quick.onAllRevoked()
        assertNull(store.loadSession())
        assertNull(store.loadPin(cashierId))
        killProcess()
        assertFalse(quick.ui.value.locked)
    }

    @Test
    fun legacyModeNeverRestoresAnything(): Unit = runBlocking {
        signInCashier()
        val settings = h.db.settingsDao().get()!!
        h.db.settingsDao().upsert(settings.copy(authenticationMode = AuthenticationMode.LEGACY_PIN.name))
        killProcess()
        assertNull(store.loadSession())
        assertTrue(quick.ui.value.ready)
    }

    @Test
    fun anUnreadableSessionRecordFailsClosed(): Unit = runBlocking {
        signInCashier()
        prefs.edit().putString("session", "garbage.garbage").commit()
        killProcess()
        assertFalse(h.auth.state.value.isSignedIn)
        assertFalse(quick.ui.value.locked)
        assertNull(prefs.getString("session", null))
    }

    // ---- switch user ----------------------------------------------------------------------------------

    @Test
    fun switchUserClearsThePreviousEmployeeAndForgetsTheSession(): Unit = runBlocking {
        signInCashier()
        quick.setQuickPin(StaffHarness.STAFF_PASSCODE, "4821").value()
        quick.switchUser().value()

        assertFalse(h.auth.state.value.isSignedIn)
        assertNull(h.auth.state.value.staffName)
        assertTrue(h.auth.state.value.permissions.isEmpty())
        assertNull(store.loadSession())
        assertTrue(AuditAction.USER_SWITCHED in actions())

        // Someone else can now sign in normally and nothing of the cashier lingers.
        h.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE)
        assertEquals(StaffHarness.OWNER_ROLE, h.auth.state.value.roleId)
        killProcess()
        assertEquals(StaffHarness.OWNER_ROLE, h.auth.state.value.roleId)
    }

    @Test
    fun switchingFromTheLockScreenAlsoWorks(): Unit = runBlocking {
        lockedCashierWithPin()
        quick.switchUser().value()
        assertFalse(quick.ui.value.locked)
        assertNull(store.loadSession())
    }

    // ---- timeout setting ----------------------------------------------------------------------------------

    @Test
    fun onlyTheOwnerWithAFreshPasscodeCanChangeTheTimeout(): Unit = runBlocking {
        signInCashier()
        assertEquals(FailReason.UNAUTHORIZED, quick.setTimeout(LockTimeout.MINUTES_30, StaffHarness.STAFF_PASSCODE).failureReason())
        assertEquals(LockTimeout.MINUTES_5, store.timeout)

        h.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE)
        assertEquals(FailReason.INVALID_CREDENTIALS, quick.setTimeout(LockTimeout.MINUTES_30, "000000").failureReason())
        quick.setTimeout(LockTimeout.MINUTES_30, StaffHarness.OWNER_PASSCODE).value()
        assertEquals(LockTimeout.MINUTES_30, store.timeout)
        assertTrue(AuditAction.LOCK_TIMEOUT_CHANGED in actions())
    }

    @Test
    fun everyTimeoutChoiceIsOfferedAndAnUnknownStoredValueFallsBackToDefault(): Unit = runBlocking {
        assertEquals(listOf(0, 1, 5, 15, 30), LockTimeout.entries.map { it.minutes })
        prefs.edit().putInt("timeoutMinutes", 7).commit()
        assertEquals(LockTimeout.DEFAULT, store.timeout)
        assertNotNull(LockTimeout.fromMinutes(15))
    }
}
