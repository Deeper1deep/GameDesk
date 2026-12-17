package com.deeper.gamedesk.data.backup

import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthenticationMode
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.testutil.StaffHarness
import com.deeper.gamedesk.testutil.failureReason
import com.deeper.gamedesk.testutil.value
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Backup format v5 staff sections: identity travels, credentials and sessions
 * never do, the device mode never changes on restore, and a staff-mode device
 * refuses an ownerless backup.
 */
@RunWith(RobolectricTestRunner::class)
class BackupStaffCompatibilityTest {

    private lateinit var h: StaffHarness
    private lateinit var backup: BackupRepository

    @Before
    fun setUp() {
        h = StaffHarness()
        backup = BackupRepository(h.db, h.time, h.audit, h.auth)
    }

    @After
    fun tearDown() = h.close()

    private suspend fun exportText(): String {
        val out = ByteArrayOutputStream()
        backup.exportTo(out).value()
        return out.toString(Charsets.UTF_8.name())
    }

    /** A genuine v4 file forged from the current export, checksummed over the v4 field list. */
    private fun asV4(json: String): String {
        val root = JSONObject(json)
        root.remove("staff")
        root.remove("roles")
        root.remove("rolePermissions")
        root.remove("staffPermissionOverrides")
        root.put("formatVersion", 4)
        root.remove("checksum")
        val v4Fields = listOf(
            "app", "formatVersion", "exportedAtWall", "settings", "stations", "customers",
            "suppliers", "supplier_purchases", "supplier_purchase_items", "supplier_payments",
            "sessions", "sessionPauses", "sessionItems", "products", "sales",
            "saleItems", "payments", "expenses", "dailyClosings", "operators", "auditEvents",
        )
        root.put("checksum", backup.computeChecksum(v4Fields.map { it to root.get(it) }.asSequence()))
        return root.toString()
    }

    @Test
    fun exportCarriesStaffIdentityButNoCredentialMaterialOrSessions() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        val json = exportText()
        val root = JSONObject(json)
        assertEquals(6, root.getInt("formatVersion"))
        assertEquals(2, root.getJSONArray("staff").length())
        assertEquals(3, root.getJSONArray("roles").length())
        assertEquals(3 * AppPermission.entries.size, root.getJSONArray("rolePermissions").length())
        assertEquals(
            "STAFF_ACCOUNTS",
            root.getJSONObject("settings").getString("authenticationMode"),
        )
        // Parsed checks, not substrings: a six-digit passcode can occur
        // inside a timestamp or the checksum by chance.
        assertFalse(root.has("staffSessions"))
        val staffArray = root.getJSONArray("staff")
        for (i in 0 until staffArray.length()) {
            val member = staffArray.getJSONObject(i)
            assertFalse(member.has("credentialSalt"))
            assertFalse(member.has("credentialHash"))
            assertFalse(member.has("credentialVersion"))
            val keys = member.keys()
            while (keys.hasNext()) {
                assertFalse(member.opt(keys.next())?.toString() == StaffHarness.OWNER_PASSCODE)
            }
        }
    }

    @Test
    fun roundTripRestoresStaffWithoutCredentials() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        val cashierId = h.createStaff(
            "كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE,
        )
        val json = exportText()
        backup.importJson(json).value()
        // Device was staff mode and stays staff mode; session cleared.
        assertEquals(AuthenticationMode.STAFF_ACCOUNTS, h.auth.mode())
        assertFalse(h.auth.state.value.isSignedIn)
        val owner = h.staff.get(ownerId)!!
        assertEquals(StaffHarness.OWNER_PHONE, owner.normalizedPhone)
        assertEquals(CredentialService.NO_CREDENTIAL_VERSION, owner.credentialVersion)
        assertTrue(owner.credentialSalt.isEmpty())
        assertTrue(owner.credentialHash.isEmpty())
        assertEquals(
            CredentialService.NO_CREDENTIAL_VERSION,
            h.staff.get(cashierId)!!.credentialVersion,
        )
        // Imported staff cannot sign in until reset/recovery.
        assertEquals(
            FailReason.INVALID_CREDENTIALS,
            h.authentication.signIn(StaffHarness.CASHIER_PHONE, StaffHarness.STAFF_PASSCODE)
                .failureReason(),
        )
        // Owner recovers with the preserved shared PIN, then resets the cashier.
        h.authentication.recoverOwner(
            StaffHarness.OWNER_PHONE, StaffHarness.OWNER_PIN, "112233",
        ).value()
        h.authentication.signIn(StaffHarness.OWNER_PHONE, "112233").value()
        h.staff.resetPasscode(cashierId, "999888").value()
        h.signIn(StaffHarness.CASHIER_PHONE, "999888")
    }

    @Test
    fun importDoesNotActivateStaffModeOnLegacyDevice() = runBlocking {
        h.activateAndSignInOwner()
        val json = exportText()
        // A second, legacy device.
        val legacy = StaffHarness()
        try {
            val legacyBackup = BackupRepository(legacy.db, legacy.time, legacy.audit, legacy.auth)
            legacyBackup.importJson(json).value()
            assertEquals(AuthenticationMode.LEGACY_PIN, legacy.auth.mode())
            assertEquals(1, legacy.db.backupDao().allStaff().size)
            // Activation adopts the imported owner instead of duplicating.
            val ownerId = legacy.authentication.activate(
                null, "المالك", StaffHarness.OWNER_PHONE, "112233",
            ).value()
            assertEquals(1, legacy.db.backupDao().allStaff().size)
            assertEquals(ownerId, legacy.db.backupDao().allStaff().single().id)
            legacy.authentication.signIn(StaffHarness.OWNER_PHONE, "112233").value()
        } finally {
            legacy.close()
        }
    }

    @Test
    fun v4BackupStillImportsOnLegacyDevice() = runBlocking {
        h.activateAndSignInOwner()
        val v4 = asV4(exportText())
        val legacy = StaffHarness()
        try {
            val legacyBackup = BackupRepository(legacy.db, legacy.time, legacy.audit, legacy.auth)
            legacyBackup.importJson(v4).value()
            assertEquals(AuthenticationMode.LEGACY_PIN, legacy.auth.mode())
            assertTrue(legacy.db.backupDao().allStaff().isEmpty())
            // Built-in roles/matrix re-seeded so activation remains possible.
            assertEquals(3, legacy.db.backupDao().allRoles().size)
            assertEquals(3 * AppPermission.entries.size, legacy.db.backupDao().allRolePermissions().size)
        } finally {
            legacy.close()
        }
    }

    @Test
    fun staffModeDeviceRejectsOwnerlessBackup() = runBlocking {
        h.activateAndSignInOwner()
        val v4 = asV4(exportText())
        // v4 has no staff at all: importing it would strand the shop.
        assertEquals(FailReason.INVALID_BACKUP, backup.importJson(v4).failureReason())
        // Nothing was touched: owner still there and signed in.
        assertEquals(1, h.db.backupDao().allStaff().size)
        assertTrue(h.auth.state.value.isSignedIn)
    }

    @Test
    fun duplicatePhoneInBackupIsRejected() = runBlocking {
        h.activateAndSignInOwner()
        h.createStaff("كاشير", StaffHarness.CASHIER_PHONE, StaffHarness.CASHIER_ROLE)
        val root = JSONObject(exportText())
        val staffArray = root.getJSONArray("staff")
        val cashier = staffArray.getJSONObject(1)
        cashier.put("phone", StaffHarness.OWNER_PHONE)
        cashier.put("normalizedPhone", StaffHarness.OWNER_PHONE)
        // Re-checksum so only the duplicate-phone validation can reject it.
        root.remove("checksum")
        val fields = listOf(
            "app", "formatVersion", "exportedAtWall", "settings", "stations", "customers",
            "suppliers", "supplier_purchases", "supplier_purchase_items", "supplier_payments",
            "staff", "roles", "rolePermissions", "staffPermissionOverrides",
            "sessions", "sessionPauses", "sessionItems", "products", "sales",
            "saleItems", "payments", "expenses", "dailyClosings", "dayOpenings",
            "operators", "auditEvents",
        )
        root.put("checksum", backup.computeChecksum(fields.map { it to root.get(it) }.asSequence()))
        assertEquals(
            FailReason.INVALID_BACKUP,
            backup.importJson(root.toString()).failureReason(),
        )
    }

    @Test
    fun auditActorSurvivesRoundTrip() = runBlocking {
        val ownerId = h.activateAndSignInOwner()
        val json = exportText()
        backup.importJson(json).value()
        val signIn = h.db.auditDao().all().first { it.action == "STAFF_SIGNED_IN" }
        assertEquals(ownerId, signIn.actorStaffId)
    }
}
