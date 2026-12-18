package com.deeper.gamedesk.data.auth

/**
 * The central catalogue of sensitive operations a role can be granted. The enum
 * name is the stable permission identifier stored in `role_permissions`; never
 * rename a constant once released. Ordinary work that is not listed here
 * (running sessions, selling, taking payments) keeps its existing access for
 * every role — a cashier with none of these can still run the shop floor.
 */
enum class AppPermission {
    APPLY_DISCOUNT,
    VOID_SALE,
    RECORD_EXPENSE,
    VIEW_REPORTS,
    DAY_CLOSING,
    BACKUP_EXPORT,
    BACKUP_IMPORT,
    MANAGE_STAFF,
    MANAGE_PRODUCTS,

    /** Add, edit and archive stations/devices (everything except pricing fields). */
    MANAGE_STATIONS,

    /** Change a station's hourly rate, rounding policy or minimum charge. */
    MANAGE_STATION_PRICING,

    /** Add, edit, archive and delete suppliers. */
    MANAGE_SUPPLIERS,

    /** Record supplier purchases and supplier payments (money owed to / paid to suppliers). */
    SUPPLIER_TRANSACTIONS,
}

/**
 * Which authentication system gates the app, stored by name in
 * `shop_settings.authenticationMode`. Existing shops stay in [LEGACY_PIN]
 * after upgrading; [STAFF_ACCOUNTS] begins only through the explicit owner
 * activation flow and never silently reverts.
 */
enum class AuthenticationMode {
    LEGACY_PIN,
    STAFF_ACCOUNTS,
    ;

    companion object {
        /** Unknown or missing values read as the legacy mode: never lock a shop out on a bad value. */
        fun fromStored(value: String?): AuthenticationMode =
            entries.firstOrNull { it.name == value } ?: LEGACY_PIN
    }
}

/** Why a staff session ended, stored by name in `staff_sessions.endReason`. */
enum class SessionEndReason {
    LOGOUT,
    DEACTIVATED,
    SESSION_REPLACED,
    RECOVERY,
    APP_RESTART,

    /** The session was locked (idle timeout, reboot, explicit lock); it resumes only with the quick PIN. */
    LOCKED,

    /** The employee chose "Switch user". */
    SWITCHED,
}

/**
 * The three built-in roles, seeded with fixed ids so the matrix, backups and
 * tests can rely on them. [roleType] is the stable identifier; [arabicName] is
 * only the label stored in the roles table and shown to the owner.
 */
object BuiltInRoles {
    const val OWNER_ID = 1L
    const val MANAGER_ID = 2L
    const val CASHIER_ID = 3L

    const val OWNER_TYPE = "OWNER"
    const val MANAGER_TYPE = "MANAGER"
    const val CASHIER_TYPE = "CASHIER"

    data class Seed(val id: Long, val name: String, val roleType: String)

    val ALL: List<Seed> = listOf(
        Seed(OWNER_ID, "المالك", OWNER_TYPE),
        Seed(MANAGER_ID, "المدير", MANAGER_TYPE),
        Seed(CASHIER_ID, "الكاشير", CASHIER_TYPE),
    )

    fun typeOf(roleId: Long): String? = ALL.firstOrNull { it.id == roleId }?.roleType
}

/**
 * The seeded permission matrix: owner everything, manager the ten operational
 * permissions (not backup export/import, not staff management), cashier none
 * of them. These are only the seed values — the rows in
 * `role_permissions` are the source of truth at runtime, so the matrix can be
 * edited in the database without a code change. A missing row means denied.
 */
object PermissionMatrix {
    /** Permissions that did not exist when backup format v5 was written (see BackupRepository). */
    val ADDED_AFTER_BACKUP_V5: List<AppPermission> = listOf(
        AppPermission.MANAGE_STATIONS,
        AppPermission.MANAGE_STATION_PRICING,
        AppPermission.MANAGE_SUPPLIERS,
        AppPermission.SUPPLIER_TRANSACTIONS,
    )

    val DEFAULTS: Map<Long, Set<AppPermission>> = mapOf(
        BuiltInRoles.OWNER_ID to AppPermission.entries.toSet(),
        BuiltInRoles.MANAGER_ID to setOf(
            AppPermission.APPLY_DISCOUNT,
            AppPermission.VOID_SALE,
            AppPermission.RECORD_EXPENSE,
            AppPermission.VIEW_REPORTS,
            AppPermission.DAY_CLOSING,
            AppPermission.MANAGE_PRODUCTS,
            AppPermission.MANAGE_STATIONS,
            AppPermission.MANAGE_STATION_PRICING,
            AppPermission.MANAGE_SUPPLIERS,
            AppPermission.SUPPLIER_TRANSACTIONS,
        ),
        BuiltInRoles.CASHIER_ID to emptySet(),
    )

    fun isGrantedByDefault(roleId: Long, permission: AppPermission): Boolean =
        permission in DEFAULTS[roleId].orEmpty()
}

/**
 * INSERT OR IGNORE statements that seed the built-in roles and every
 * permission row (3 roles x every [AppPermission]). The same statements run in MIGRATION_8_9, in the database
 * onCreate callback (fresh installs never run the migration), and after a
 * backup restore that predates staff data. OR IGNORE makes every run safe:
 * existing rows — including an edited matrix — are never overwritten.
 * Seeded timestamps are 0: the built-in roles predate any shop data.
 */
object StaffSeed {
    fun statements(): List<String> {
        val statements = mutableListOf<String>()
        BuiltInRoles.ALL.forEach { role ->
            statements += "INSERT OR IGNORE INTO `roles` (`id`, `name`, `roleType`, `isSystemRole`, `createdAt`, `updatedAt`) " +
                "VALUES (${role.id}, '${role.name}', '${role.roleType}', 1, 0, 0)"
        }
        BuiltInRoles.ALL.forEach { role ->
            AppPermission.entries.forEach { permission ->
                val granted = if (PermissionMatrix.isGrantedByDefault(role.id, permission)) 1 else 0
                statements += "INSERT OR IGNORE INTO `role_permissions` (`roleId`, `permissionId`, `isGranted`) " +
                    "VALUES (${role.id}, '${permission.name}', $granted)"
            }
        }
        return statements
    }
}
