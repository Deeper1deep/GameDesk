package com.deeper.gamedesk.data.backup

import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Encrypted backup restore through the real repository pipeline: the
 * envelope wraps the current v5 payload unchanged, authentication completes
 * before anything is restored, and legacy plain backups keep working.
 */
@RunWith(RobolectricTestRunner::class)
class EncryptedBackupRestoreTest {

    private lateinit var h: StaffHarness
    private lateinit var backup: BackupRepository

    @Before
    fun setUp() {
        h = StaffHarness()
        backup = BackupRepository(h.db, h.time, h.audit, h.auth)
    }

    @After
    fun tearDown() = h.close()

    private suspend fun exportEncrypted(password: String = "backup secret"): ByteArray {
        val out = ByteArrayOutputStream()
        backup.exportEncryptedTo(out, password.toCharArray()).value()
        return out.toByteArray()
    }

    private suspend fun staffNames(): List<String> =
        h.db.staffDao().all().map { it.name }.sorted()

    @Test
    fun encryptedRoundTripPreservesStaffRolesPermissionsAndOverrides(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val cashierId = h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        h.staff.setStaffOverride(cashierId, AppPermission.APPLY_DISCOUNT, true).value()
        h.staff.setRolePermission(
            StaffHarness.CASHIER_ROLE, AppPermission.RECORD_EXPENSE, true,
        ).value()

        val envelope = exportEncrypted()
        assertTrue(EncryptedBackup.isEncrypted(envelope))

        // Change the shop after the backup: restore must roll this back.
        h.createStaff("زائد", StaffHarness.MANAGER_PHONE, StaffHarness.MANAGER_ROLE)
        assertEquals(3, staffNames().size)

        val inspected = backup.inspectImport(ByteArrayInputStream(envelope))
        assertTrue(inspected is BackupImportSource.Encrypted)
        backup.importEncrypted(
            (inspected as BackupImportSource.Encrypted).bytes,
            "backup secret".toCharArray(),
        ).value()

        assertEquals(listOf("المالك", "كاشير"), staffNames())
        val overrides = h.db.staffPermissionOverrideDao().all()
        assertEquals(1, overrides.size)
        assertEquals(AppPermission.APPLY_DISCOUNT.name, overrides.single().permissionId)
        assertTrue(overrides.single().isGranted)
        assertEquals(
            true,
            h.db.rolePermissionDao().isGranted(
                StaffHarness.CASHIER_ROLE, AppPermission.RECORD_EXPENSE.name,
            ),
        )
        assertEquals(3, h.db.staffRoleDao().all().size)
        assertEquals(3 * AppPermission.entries.size, h.db.rolePermissionDao().all().size)
    }

    @Test
    fun wrongPasswordRestoreLeavesDatabaseUnchanged(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val envelope = exportEncrypted()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        val before = staffNames()

        assertEquals(
            FailReason.BACKUP_WRONG_PASSWORD,
            backup.importEncrypted(envelope, "not the password".toCharArray()).failureReason(),
        )
        assertEquals(before, staffNames())
    }

    @Test
    fun tamperedRestoreLeavesDatabaseUnchanged(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val envelope = exportEncrypted()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        val before = staffNames()

        val tampered = envelope.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 1).toByte()
        assertEquals(
            FailReason.BACKUP_WRONG_PASSWORD,
            backup.importEncrypted(tampered, "backup secret".toCharArray()).failureReason(),
        )
        assertEquals(before, staffNames())
    }

    @Test
    fun legacyPlainImportNeedsNoPassword(): Unit = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        val out = ByteArrayOutputStream()
        backup.exportTo(out).value()
        val plain = out.toByteArray()

        val inspected = backup.inspectImport(ByteArrayInputStream(plain))
        assertTrue(inspected is BackupImportSource.Plain)
        backup.importPlain((inspected as BackupImportSource.Plain).bytes).value()
        assertEquals(listOf("المالك", "كاشير"), staffNames())

        // A restore ends the staff session by design (restored staff are
        // credential-less): the owner recovers with the preserved shared PIN
        // and signs in again before the next import.
        h.authentication.recoverOwner(
            StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PIN, StaffHarness.OWNER_PASSCODE,
        ).value()
        h.authentication.signIn(StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PASSCODE).value()

        // The original stream entry point keeps working for plain files too.
        backup.importStream(ByteArrayInputStream(plain)).value()
        assertEquals(listOf("المالك", "كاشير"), staffNames())
    }

    @Test
    fun genuineV3PlainBackupStillImports(): Unit = runBlocking {
        // Legacy mode device, current export forged down to a genuine v3
        // document (no supplier or staff sections), checksummed over the
        // v3 field list exactly as a v3-era export would have been.
        val out = ByteArrayOutputStream()
        backup.exportTo(out).value()
        val root = JSONObject(out.toString(Charsets.UTF_8.name()))
        listOf(
            "suppliers", "supplier_purchases", "supplier_purchase_items",
            "supplier_payments", "staff", "roles", "rolePermissions",
            "staffPermissionOverrides",
        ).forEach { root.remove(it) }
        root.put("formatVersion", 3)
        root.remove("checksum")
        val v3Fields = listOf(
            "app", "formatVersion", "exportedAtWall", "settings", "stations", "customers",
            "sessions", "sessionPauses", "sessionItems", "products", "sales",
            "saleItems", "payments", "expenses", "dailyClosings", "operators", "auditEvents",
        )
        root.put("checksum", backup.computeChecksum(v3Fields.map { it to root.get(it) }.asSequence()))

        val inspected = backup.inspectImport(
            ByteArrayInputStream(root.toString().toByteArray(Charsets.UTF_8)),
        )
        assertTrue(inspected is BackupImportSource.Plain)
        backup.importPlain((inspected as BackupImportSource.Plain).bytes).value()
    }

    @Test
    fun importStreamRefusesEncryptedFileInsteadOfJsonParsingIt(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val envelope = exportEncrypted()
        assertEquals(
            FailReason.BACKUP_PASSWORD_REQUIRED,
            backup.importStream(ByteArrayInputStream(envelope)).failureReason(),
        )
    }

    @Test
    fun inspectRejectsUnsupportedAndCorruptEnvelopes(): Unit = runBlocking {
        h.activateAndSignInOwner()
        val envelope = exportEncrypted()

        val unsupported = envelope.copyOf().also { it[8] = 2 }
        val unsupportedResult = backup.inspectImport(ByteArrayInputStream(unsupported))
        assertTrue(unsupportedResult is BackupImportSource.Failed)
        assertEquals(
            FailReason.BACKUP_UNSUPPORTED,
            (unsupportedResult as BackupImportSource.Failed).reason,
        )

        val corrupt = envelope.copyOfRange(0, envelope.size - 4)
        val corruptResult = backup.inspectImport(ByteArrayInputStream(corrupt))
        assertTrue(corruptResult is BackupImportSource.Failed)
        assertEquals(
            FailReason.BACKUP_CORRUPT,
            (corruptResult as BackupImportSource.Failed).reason,
        )
    }

    @Test
    fun databaseVersionIsElevenAfterOpeningCashMigration() {
        val version = h.db.openHelper.readableDatabase
            .query("PRAGMA user_version", emptyArray())
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
        assertEquals(11, version)
    }

    @Test
    fun cancellationPropagatesFromEncryptedExport() {
        // Deterministic: an already-cancelled context must surface
        // CancellationException, never an Outcome.Fail or a written file.
        val out = ByteArrayOutputStream()
        try {
            runBlocking {
                val cancelled = Job().apply { cancel() }
                withContext(cancelled) {
                    backup.exportEncryptedTo(out, "backup secret".toCharArray())
                }
            }
            fail("expected CancellationException")
        } catch (expected: CancellationException) {
            // Expected.
        }
        assertEquals(0, out.size())
    }
}

