package com.deeper.gamedesk.data.repo

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.BuiltInRoles
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.auth.PhoneNumbers
import com.deeper.gamedesk.data.auth.SessionEndReason
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffRole
import kotlinx.coroutines.flow.Flow

/** What the owner types in the add/edit employee form. The passcode travels separately. */
data class StaffDraft(
    val name: String,
    val phone: String,
    val roleId: Long,
)

/**
 * Employee account management. Every operation requires MANAGE_STAFF at this
 * boundary (legacy mode is the implicit owner, as everywhere else); hiding the
 * screen is only presentation. Staff are deactivated, never deleted, so their
 * history and audit attribution survive, and the last active owner can never
 * be deactivated or demoted — staff mode must always keep a way in.
 */
class StaffRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val credentials: CredentialService,
    private val auth: AuthSessionProvider? = null,
) {
    private val staffDao = db.staffDao()
    private val roleDao = db.staffRoleDao()
    private val sessionDao = db.staffSessionDao()

    fun observeAll(): Flow<List<Staff>> = staffDao.observeAll()

    fun observeRoles(): Flow<List<StaffRole>> = roleDao.observeAll()

    suspend fun get(id: Long): Staff? = staffDao.get(id)

    suspend fun roles(): List<StaffRole> = roleDao.all()

    suspend fun create(draft: StaffDraft, passcode: String): Outcome<Long> {
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        validateDraft(draft)?.let { return Outcome.Fail(it) }
        validatePasscode(draft, passcode)?.let { return Outcome.Fail(it) }
        val role = roleDao.get(draft.roleId) ?: return Outcome.Fail(FailReason.INVALID_INPUT)
        val normalized = PhoneNumbers.normalize(draft.phone)
        if (staffDao.byNormalizedPhone(normalized) != null) {
            return Outcome.Fail(FailReason.DUPLICATE_PHONE)
        }
        val material = credentials.create(passcode)
        val now = time.wallMillis()
        return try {
            db.withTransaction<Outcome<Long>> {
                val id = staffDao.insert(
                    Staff(
                        name = draft.name.trim(),
                        phone = draft.phone.trim(),
                        normalizedPhone = normalized,
                        roleId = role.id,
                        credentialSalt = material.salt,
                        credentialHash = material.hash,
                        credentialVersion = material.version,
                        isActive = true,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                audit.log(AuditAction.STAFF_CREATED, "staff", id, "name=${draft.name.trim()}; role=${role.roleType}")
                Outcome.Ok(id)
            }
        } catch (conflict: SQLiteConstraintException) {
            // The unique normalizedPhone index caught a race the pre-check missed.
            Outcome.Fail(FailReason.DUPLICATE_PHONE)
        }
    }

    /** Edits name, phone and role. Never touches the credential or history. */
    suspend fun update(id: Long, draft: StaffDraft): Outcome<Unit> {
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        validateDraft(draft)?.let { return Outcome.Fail(it) }
        val role = roleDao.get(draft.roleId) ?: return Outcome.Fail(FailReason.INVALID_INPUT)
        val normalized = PhoneNumbers.normalize(draft.phone)
        val existing = staffDao.byNormalizedPhone(normalized)
        if (existing != null && existing.id != id) return Outcome.Fail(FailReason.DUPLICATE_PHONE)
        return try {
            val outcome = db.withTransaction<Outcome<Unit>> {
                val old = staffDao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
                // Demoting the only active owner would strand staff mode with no way in.
                if (old.isActive && isOwnerRole(old.roleId) && !isOwnerRole(role.id) &&
                    staffDao.countActiveWithRole(old.roleId) <= 1
                ) {
                    return@withTransaction Outcome.Fail(FailReason.LAST_OWNER)
                }
                staffDao.update(
                    old.copy(
                        name = draft.name.trim(),
                        phone = draft.phone.trim(),
                        normalizedPhone = normalized,
                        roleId = role.id,
                        updatedAt = time.wallMillis(),
                    ),
                )
                audit.log(
                    AuditAction.STAFF_UPDATED, "staff", id,
                    "name=${draft.name.trim()}; role=${role.roleType}",
                )
                Outcome.Ok(Unit)
            }
            if (outcome is Outcome.Ok) refreshSelfIfNeeded(id)
            outcome
        } catch (conflict: SQLiteConstraintException) {
            Outcome.Fail(FailReason.DUPLICATE_PHONE)
        }
    }

    /**
     * Sets a new passcode with a fresh salt; the old one stops working at once
     * and is never revealed. Also the path that gives imported staff (no
     * credential) their first usable passcode.
     */
    suspend fun resetPasscode(id: Long, passcode: String): Outcome<Unit> {
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        val staff = staffDao.get(id) ?: return Outcome.Fail(FailReason.NOT_FOUND)
        if (!credentials.isValidPasscode(passcode) ||
            PhoneNumbers.normalize(passcode) == staff.normalizedPhone
        ) {
            return Outcome.Fail(FailReason.INVALID_PASSCODE)
        }
        val material = credentials.create(passcode)
        return db.withTransaction<Outcome<Unit>> {
            val current = staffDao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            staffDao.update(
                current.copy(
                    credentialSalt = material.salt,
                    credentialHash = material.hash,
                    credentialVersion = material.version,
                    updatedAt = time.wallMillis(),
                ),
            )
            audit.log(AuditAction.STAFF_CREDENTIAL_RESET, "staff", id, "name=${current.name}")
            Outcome.Ok(Unit)
        }
    }

    /**
     * Deactivates an account: it can no longer sign in, its active session (if
     * any) ends in the same transaction, and all history stays. The last
     * active owner cannot be deactivated.
     */
    suspend fun deactivate(id: Long): Outcome<Unit> {
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        val outcome = db.withTransaction<Outcome<Unit>> {
            val staff = staffDao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (!staff.isActive) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            if (isOwnerRole(staff.roleId) && staffDao.countActiveWithRole(staff.roleId) <= 1) {
                return@withTransaction Outcome.Fail(FailReason.LAST_OWNER)
            }
            val now = time.wallMillis()
            staffDao.update(staff.copy(isActive = false, deactivatedAt = now, updatedAt = now))
            sessionDao.endActiveForStaff(id, now, SessionEndReason.DEACTIVATED.name)
            audit.log(AuditAction.STAFF_DEACTIVATED, "staff", id, "name=${staff.name}")
            Outcome.Ok(Unit)
        }
        // Deactivating yourself (another owner remains) signs you out at once.
        if (outcome is Outcome.Ok && auth?.state?.value?.staffId == id) auth.clearSession()
        return outcome
    }

    /** Reactivates an account with its identity and history intact. */
    suspend fun reactivate(id: Long): Outcome<Unit> {
        if (!auth.allowed(AppPermission.MANAGE_STAFF)) return Outcome.Fail(FailReason.UNAUTHORIZED)
        return db.withTransaction<Outcome<Unit>> {
            val staff = staffDao.get(id) ?: return@withTransaction Outcome.Fail(FailReason.NOT_FOUND)
            if (staff.isActive) return@withTransaction Outcome.Fail(FailReason.INVALID_STATE)
            staffDao.update(
                staff.copy(isActive = true, deactivatedAt = null, updatedAt = time.wallMillis()),
            )
            audit.log(AuditAction.STAFF_REACTIVATED, "staff", id, "name=${staff.name}")
            Outcome.Ok(Unit)
        }
    }

    private fun validateDraft(draft: StaffDraft): FailReason? = when {
        draft.name.isBlank() -> FailReason.INVALID_INPUT
        !PhoneNumbers.isValid(draft.phone) -> FailReason.INVALID_PHONE
        else -> null
    }

    private fun validatePasscode(draft: StaffDraft, passcode: String): FailReason? = when {
        !credentials.isValidPasscode(passcode) -> FailReason.INVALID_PASSCODE
        // The passcode must not be the phone number it signs in with.
        PhoneNumbers.normalize(passcode) == PhoneNumbers.normalize(draft.phone) ->
            FailReason.INVALID_PASSCODE
        else -> null
    }

    /** Owner-ness is by role type, so a restored roles table keeps the guard correct. */
    private suspend fun isOwnerRole(roleId: Long): Boolean =
        roleDao.get(roleId)?.roleType == BuiltInRoles.OWNER_TYPE

    /** If the edited account is the signed-in one, the UI snapshot follows the edit. */
    private suspend fun refreshSelfIfNeeded(id: Long) {
        val provider = auth ?: return
        if (provider.state.value.staffId != id) return
        val staff = staffDao.get(id) ?: return
        val role = roleDao.get(staff.roleId) ?: return
        val current = provider.state.value
        provider.beginSession(staff, role, current.sessionId ?: return, current.signedInAtWall ?: time.wallMillis())
    }
}
