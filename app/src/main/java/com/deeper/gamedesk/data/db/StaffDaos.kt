package com.deeper.gamedesk.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface StaffRoleDao {
    @Query("SELECT * FROM roles ORDER BY id")
    fun observeAll(): Flow<List<StaffRole>>

    @Query("SELECT * FROM roles ORDER BY id")
    suspend fun all(): List<StaffRole>

    @Query("SELECT * FROM roles WHERE id = :id")
    suspend fun get(id: Long): StaffRole?

    @Query("SELECT * FROM roles WHERE roleType = :roleType")
    suspend fun byType(roleType: String): StaffRole?

    /** Re-seeding after a restore: existing roles (from the file) always win. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(roles: List<StaffRole>)
}

@Dao
interface StaffDao {
    @Insert
    suspend fun insert(staff: Staff): Long

    @Update
    suspend fun update(staff: Staff)

    @Query("SELECT * FROM staff WHERE id = :id")
    suspend fun get(id: Long): Staff?

    @Query("SELECT * FROM staff WHERE normalizedPhone = :normalizedPhone")
    suspend fun byNormalizedPhone(normalizedPhone: String): Staff?

    /** Every staff member, active first then by name, for the management screen. */
    @Query("SELECT * FROM staff ORDER BY isActive DESC, name")
    fun observeAll(): Flow<List<Staff>>

    @Query("SELECT * FROM staff ORDER BY id")
    suspend fun all(): List<Staff>

    /** Active staff holding [roleId]; the last-owner guard counts owners with this. */
    @Query("SELECT COUNT(*) FROM staff WHERE roleId = :roleId AND isActive = 1")
    suspend fun countActiveWithRole(roleId: Long): Int

    @Query("SELECT * FROM staff WHERE roleId = :roleId AND isActive = 1 ORDER BY id")
    suspend fun activeWithRole(roleId: Long): List<Staff>
}

@Dao
interface RolePermissionDao {
    /** The explicit grant for one cell of the matrix; null means no row, which means denied. */
    @Query("SELECT isGranted FROM role_permissions WHERE roleId = :roleId AND permissionId = :permissionId")
    suspend fun isGranted(roleId: Long, permissionId: String): Boolean?

    @Query("SELECT * FROM role_permissions WHERE roleId = :roleId")
    suspend fun forRole(roleId: Long): List<RolePermission>

    @Query("SELECT * FROM role_permissions ORDER BY roleId, permissionId")
    suspend fun all(): List<RolePermission>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(rows: List<RolePermission>)

    /** Owner editing a role default (manager/cashier): insert or replace one cell. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: RolePermission)

    /** Live matrix for the role-permissions screen and UI permission state. */
    @Query("SELECT * FROM role_permissions ORDER BY roleId, permissionId")
    fun observeAll(): Flow<List<RolePermission>>
}

@Dao
interface StaffPermissionOverrideDao {
    /** The override for one cell; null means no override, so the role default decides. */
    @Query(
        "SELECT isGranted FROM staff_permission_overrides " +
            "WHERE staffId = :staffId AND permissionId = :permissionId",
    )
    suspend fun isGranted(staffId: Long, permissionId: String): Boolean?

    @Query("SELECT * FROM staff_permission_overrides WHERE staffId = :staffId")
    suspend fun forStaff(staffId: Long): List<StaffPermissionOverride>

    @Query("SELECT * FROM staff_permission_overrides ORDER BY staffId, permissionId")
    suspend fun all(): List<StaffPermissionOverride>

    @Query("SELECT * FROM staff_permission_overrides ORDER BY staffId, permissionId")
    fun observeAll(): Flow<List<StaffPermissionOverride>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: StaffPermissionOverride)

    /** Clears one override: that permission falls back to the role default. */
    @Query(
        "DELETE FROM staff_permission_overrides " +
            "WHERE staffId = :staffId AND permissionId = :permissionId",
    )
    suspend fun delete(staffId: Long, permissionId: String): Int

    /** Clears every override of one employee (reset to role permissions). */
    @Query("DELETE FROM staff_permission_overrides WHERE staffId = :staffId")
    suspend fun deleteForStaff(staffId: Long): Int
}

@Dao
interface StaffSessionDao {
    @Insert
    suspend fun insert(session: StaffSession): Long

    /** Bulk re-insert with original ids; used to preserve local sessions across a sync apply. */
    @Insert
    suspend fun insertAll(sessions: List<StaffSession>)

    @Update
    suspend fun update(session: StaffSession)

    @Query("SELECT * FROM staff_sessions WHERE id = :id")
    suspend fun get(id: Long): StaffSession?

    /** The one active session, if any. Newest first so a corrupt double-active state reads the latest. */
    @Query("SELECT * FROM staff_sessions WHERE endedAt IS NULL ORDER BY id DESC LIMIT 1")
    suspend fun active(): StaffSession?

    @Query("SELECT * FROM staff_sessions WHERE endedAt IS NULL")
    suspend fun allActive(): List<StaffSession>

    @Query("SELECT * FROM staff_sessions ORDER BY id DESC")
    suspend fun all(): List<StaffSession>

    /** Ends every active session at once; returns how many were ended. */
    @Query("UPDATE staff_sessions SET endedAt = :endedAt, endReason = :reason WHERE endedAt IS NULL")
    suspend fun endAllActive(endedAt: Long, reason: String): Int

    /** Ends the active session of one staff member (deactivation); returns how many were ended. */
    @Query(
        "UPDATE staff_sessions SET endedAt = :endedAt, endReason = :reason " +
            "WHERE staffId = :staffId AND endedAt IS NULL",
    )
    suspend fun endActiveForStaff(staffId: Long, endedAt: Long, reason: String): Int
}
