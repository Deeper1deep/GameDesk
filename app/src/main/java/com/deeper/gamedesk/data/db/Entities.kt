package com.deeper.gamedesk.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.deeper.gamedesk.billing.ClockMark
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.billing.PricingConfig
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionClockState
import com.deeper.gamedesk.billing.SessionStatus

// Enums are stored by NAME (Room's default). Never rename a constant once released.

enum class StationType { PS3, PS4, PS5, XBOX, PC, OTHER }

enum class StationStatus { AVAILABLE, MAINTENANCE }

enum class PaymentMethod { CASH, WALLET, CARD, BANK_TRANSFER, OTHER }

enum class ExpenseCategory { ELECTRICITY, RENT, MAINTENANCE, PURCHASES, SALARIES, OTHER }

enum class SaleStatus { COMPLETED, VOIDED }

enum class Role { OWNER, EMPLOYEE }

/** A regular customer of the shop. Points are earned by paying, never bought. */
@Entity(tableName = "customers", indices = [Index("active")])
data class Customer(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Null means no phone was given. */
    val phone: String? = null,
    val note: String? = null,
    /** Loyalty points balance. Never negative; spending clamps at zero (see Loyalty). */
    val points: Int = 0,
    /** Archived customers are hidden but keep all their history and points. Never deleted. */
    val active: Boolean = true,
    val createdAtWall: Long,
)

/**
 * A supplier the shop buys stock from. Archived suppliers are hidden from the
 * list and pickers but keep all their purchase and payment history. A supplier
 * with any purchase or payment history is never physically deleted (see
 * [SupplierRepository.delete]); one with no history may be deleted.
 */
@Entity(tableName = "suppliers", indices = [Index("isArchived")])
data class Supplier(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val phone: String? = null,
    val address: String? = null,
    val notes: String? = null,
    /** Archived suppliers are hidden but keep all their history. */
    val isArchived: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * One purchase from a supplier: a historical financial record, never silently
 * deleted. [totalAmount] is the sum of the item line totals, computed at creation,
 * never typed in. [paidAmount] is the running total paid against the purchase —
 * what was paid at creation (0..totalAmount) plus every later purchase-linked
 * [SupplierPayment]; the rest stays as debt on the supplier until it reaches
 * [totalAmount]. It must therefore never be added to the linked payments again
 * when computing what is still owed.
 */
@Entity(
    tableName = "supplier_purchases",
    foreignKeys = [
        ForeignKey(
            entity = Supplier::class,
            parentColumns = ["id"],
            childColumns = ["supplierId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("supplierId")],
)
data class SupplierPurchase(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val supplierId: Long,
    /** Total in piastres: the sum of the item line totals. Always positive. */
    val totalAmount: Long,
    /** Paid against this purchase so far, in piastres: creation payment plus later linked payments. 0..[totalAmount]. */
    val paidAmount: Long,
    val purchaseDate: Long,
    val notes: String? = null,
    val createdAt: Long,
)

/**
 * One line of a supplier purchase. The product name is a snapshot: renaming the
 * product never rewrites history. [productId] is null only when the product no
 * longer exists — products are never physically deleted (only deactivated), so in
 * practice it is always set; the nullability keeps a hand-edited backup from
 * breaking the history.
 */
@Entity(
    tableName = "supplier_purchase_items",
    foreignKeys = [
        ForeignKey(
            entity = SupplierPurchase::class,
            parentColumns = ["id"],
            childColumns = ["purchaseId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Product::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("purchaseId")],
)
data class SupplierPurchaseItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val purchaseId: Long,
    val productId: Long? = null,
    /** Name as it was at purchase time. */
    val productName: String,
    val quantity: Int,
    /** Cost per unit in piastres. Never negative. */
    val unitCost: Long,
    /** quantity * unitCost, overflow-checked at creation. */
    val lineTotal: Long,
)

/**
 * One payment to a supplier. [purchaseId] links the payment to a specific
 * purchase; null means a general payment against the supplier's overall
 * outstanding balance. Payments are never edited or deleted: they are history.
 */
@Entity(
    tableName = "supplier_payments",
    foreignKeys = [
        ForeignKey(
            entity = Supplier::class,
            parentColumns = ["id"],
            childColumns = ["supplierId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = SupplierPurchase::class,
            parentColumns = ["id"],
            childColumns = ["purchaseId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("supplierId"), Index("purchaseId")],
)
data class SupplierPayment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val supplierId: Long,
    /** The purchase this payment is against, or null for a general payment. */
    val purchaseId: Long? = null,
    /** Amount in piastres. Always positive. */
    val amount: Long,
    /** A [PaymentMethod] enum name. */
    val paymentMethod: String,
    val paymentDate: Long,
    val notes: String? = null,
    val createdAt: Long,
)

/** The single settings row of this installation (id is always 1). All money is in minor units. */
@Entity(tableName = "shop_settings")
data class ShopSettings(
    @PrimaryKey val id: Int = 1,
    val shopName: String = "",
    /** Blank means "use the app's default symbol". */
    val currencySymbol: String = "",
    /** Used by every station that has no rounding of its own. */
    val roundingPolicy: RoundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
    val minimumChargeMinor: Long = 0L,
    /** Prefills the hourly rate of a newly added station. Null means "no default". */
    val defaultHourlyRateMinor: Long? = null,
    /** Payment methods offered in the payment dialogs, as enum names joined by commas. Null means all. */
    val enabledPaymentMethods: String? = null,
    val logoUri: String? = null,
    val darkTheme: Boolean = true,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    /**
     * Which authentication system gates the app: "LEGACY_PIN" (the shared PIN, the
     * default every existing shop keeps after upgrading) or "STAFF_ACCOUNTS"
     * (individual employee sign-in). Stored by name, like the enums. It flips only
     * through the explicit owner activation flow and never silently reverts; a
     * backup restore preserves the device's mode instead of importing one.
     */
    @ColumnInfo(defaultValue = "'LEGACY_PIN'")
    val authenticationMode: String = "LEGACY_PIN",
)

/** The payment methods offered to the cashier, in their fixed display order. Never empty. */
fun ShopSettings.enabledMethods(): List<PaymentMethod> {
    val parsed = enabledPaymentMethods
        ?.split(',')
        ?.mapNotNull { name -> PaymentMethod.entries.firstOrNull { it.name == name.trim() } }
        ?.distinct()
        .orEmpty()
    return parsed.ifEmpty { PaymentMethod.entries }
}

@Entity(tableName = "stations", indices = [Index("archived"), Index("number")])
data class Station(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val number: Int,
    val name: String,
    val type: StationType,
    val hourlyRateMinor: Long,
    /** Null means "use the shop default". */
    val roundingPolicy: RoundingPolicy? = null,
    /** Null means "use the shop default". */
    val minimumChargeMinor: Long? = null,
    val status: StationStatus = StationStatus.AVAILABLE,
    /** Archived stations are hidden but keep all their history. Never deleted. */
    val archived: Boolean = false,
    /**
     * The one open (running or paused) session on this station, or null. Set with a
     * compare-and-set UPDATE, which is what makes two simultaneous sessions impossible.
     */
    val activeSessionId: Long? = null,
    val createdAtWall: Long,
)

@Entity(
    tableName = "sessions",
    foreignKeys = [
        ForeignKey(
            entity = Station::class,
            parentColumns = ["id"],
            childColumns = ["stationId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("stationId"), Index("status"), Index("endedAtWall"), Index("customerId")],
)
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val stationId: Long,
    val customerName: String? = null,
    /**
     * The customer this session belongs to, or null for a walk-in with no customer
     * record. Deliberately NOT a Room foreign key: the column was added by
     * MIGRATION_6_7, and SQLite cannot add a foreign key to an existing table
     * (ALTER TABLE ADD COLUMN). Rebuilding the sessions table in the migration
     * would break the payments, session items and pauses that reference it.
     * Integrity is enforced where it can be: start() refuses an unknown or
     * archived customer, customers are never deleted (only archived), and the
     * backup validator checks every customerId against the customers in the file.
     */
    val customerId: Long? = null,
    val status: SessionStatus,
    // Pricing frozen at start: later edits to the station never touch this session.
    val hourlyRateMinor: Long,
    val roundingPolicy: RoundingPolicy,
    val minimumChargeMinor: Long,
    /** Planned duration (countdown). Null means an open-ended session. */
    val plannedMillis: Long? = null,
    /**
     * Retained for compatibility (backup format, old rows): true exactly when the session
     * has a planned duration. Every planned session stops at its planned end — the
     * behaviour no longer depends on this flag, only on [plannedMillis].
     */
    @ColumnInfo(defaultValue = "0") val autoStop: Boolean = false,
    // Timer state (see SessionClockState). Nothing here ticks; time is recomputed on demand.
    val startedAtWall: Long,
    val accumulatedMillis: Long,
    val runningSinceWall: Long? = null,
    val runningSinceElapsed: Long? = null,
    val runningSinceBootId: Long? = null,
    val endedAtWall: Long? = null,
    // Filled in when the session is finished.
    val playChargeMinor: Long? = null,
    val discountMinor: Long = 0L,
    val totalMinor: Long? = null,
    val note: String? = null,
)

// Defensive on read (S4, completed at the source): a stored row whose timer columns
// contradict each other — e.g. RUNNING with only some of the three running-since
// columns set, from a hand-edited backup restore — must not throw on read. The
// status and accumulated time are the trustworthy parts; a contradictory mark is
// dropped and the session is read as paused at its accumulated time (never below
// zero). The row is repaired the next time the session is written. This is the
// same rule as SessionRepository.safeClockState(), which is now redundant but kept.
fun Session.clockState(): SessionClockState = try {
    SessionClockState(
        status = status,
        startedAtWallMillis = startedAtWall,
        accumulatedMillis = accumulatedMillis,
        runningSince = if (runningSinceWall != null && runningSinceElapsed != null && runningSinceBootId != null) {
            ClockMark(runningSinceWall, runningSinceElapsed, runningSinceBootId)
        } else {
            null
        },
        endedAtWallMillis = endedAtWall,
    )
} catch (e: IllegalArgumentException) {
    SessionClockState(
        status = SessionStatus.PAUSED,
        startedAtWallMillis = startedAtWall,
        accumulatedMillis = accumulatedMillis.coerceAtLeast(0L),
        runningSince = null,
        endedAtWallMillis = null,
    )
}

fun Session.withClock(state: SessionClockState): Session = copy(
    status = state.status,
    startedAtWall = state.startedAtWallMillis,
    accumulatedMillis = state.accumulatedMillis,
    runningSinceWall = state.runningSince?.wallMillis,
    runningSinceElapsed = state.runningSince?.elapsedMillis,
    runningSinceBootId = state.runningSince?.bootId,
    endedAtWall = state.endedAtWallMillis,
)

val Session.pricing: PricingConfig
    get() = PricingConfig(Money(hourlyRateMinor), roundingPolicy, Money(minimumChargeMinor))

/** History of pauses, for reference and audit. Billing uses only the session's timer state. */
@Entity(
    tableName = "session_pauses",
    foreignKeys = [
        ForeignKey(
            entity = Session::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("sessionId")],
)
data class SessionPause(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val pausedAtWall: Long,
    val resumedAtWall: Long? = null,
)

@Entity(tableName = "products", indices = [Index("active"), Index("category")])
data class Product(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val category: String,
    val priceMinor: Long,
    val costMinor: Long? = null,
    val stockQty: Int = 0,
    val lowStockThreshold: Int = 0,
    /** When false the product can always be sold and stock is not tracked. */
    val trackStock: Boolean = true,
    /** Inactive products are hidden from selling but keep all their history. */
    val active: Boolean = true,
)

@Entity(
    tableName = "session_items",
    foreignKeys = [
        ForeignKey(
            entity = Session::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = Product::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("sessionId"), Index("productId")],
)
data class SessionItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val productId: Long,
    /** Name, price and cost as they were at the time of sale. */
    val productName: String,
    val unitPriceMinor: Long,
    val unitCostMinor: Long? = null,
    val quantity: Int,
    val addedAtWall: Long,
    /** Set when the line is cancelled/returned. Voided lines are ignored in totals. */
    val voidedAtWall: Long? = null,
    /**
     * How many units of stock this line actually took at sale time: [quantity] when the
     * product tracked stock then, 0 otherwise. Recorded once, never re-read from the
     * product, so a later change to the product's trackStock flag cannot rewrite what a
     * past sale meant — voiding the line returns exactly this many units.
     */
    @ColumnInfo(defaultValue = "0")
    val stockTakenQty: Int = 0,
)

@Entity(
    tableName = "sales",
    indices = [Index("createdAtWall"), Index(value = ["idempotencyKey"], unique = true), Index("customerId")],
)
data class Sale(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAtWall: Long,
    val customerName: String? = null,
    /** See [Session.customerId]: same rule — no foreign key, validated at the edges. */
    val customerId: Long? = null,
    val status: SaleStatus = SaleStatus.COMPLETED,
    val discountMinor: Long = 0L,
    val totalMinor: Long,
    val note: String? = null,
    val voidedAtWall: Long? = null,
    /**
     * Key of the sale itself, set when the sale is created (with or without a payment).
     * Replaying a sale with the same key returns the existing sale instead of creating a
     * second one; a key that belongs to a voided sale is rejected. Null for sales created
     * before v6 — those were never deduplicated and cannot be backfilled.
     */
    val idempotencyKey: String? = null,
)

@Entity(
    tableName = "sale_items",
    foreignKeys = [
        ForeignKey(
            entity = Sale::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = Product::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("saleId"), Index("productId")],
)
data class SaleItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val saleId: Long,
    val productId: Long,
    val productName: String,
    val unitPriceMinor: Long,
    val unitCostMinor: Long? = null,
    val quantity: Int,
    /**
     * How many units of stock this line actually took at sale time: [quantity] when the
     * product tracked stock then, 0 otherwise. See [SessionItem.stockTakenQty].
     */
    @ColumnInfo(defaultValue = "0")
    val stockTakenQty: Int = 0,
)

/**
 * One payment against exactly one session OR one sale. The unique [idempotencyKey] makes a repeated
 * tap or retry record the payment only once. Payments are never edited: a wrong one is voided
 * ([voidedAtWall]) and a new one is entered, and both appear in the audit log.
 */
@Entity(
    tableName = "payments",
    foreignKeys = [
        ForeignKey(
            entity = Session::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
        ForeignKey(
            entity = Sale::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index("sessionId"),
        Index("saleId"),
        Index("paidAtWall"),
        Index(value = ["idempotencyKey"], unique = true),
    ],
)
data class Payment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long? = null,
    val saleId: Long? = null,
    val amountMinor: Long,
    /**
     * Part of [amountMinor] the customer chose to leave as a tip instead of getting it back as
     * change. Tips do not pay down the bill: the bill-applied portion of a payment is
     * [amountMinor] - [tipMinor]. Tips stay inside [amountMinor] because that money physically
     * entered the drawer, so collected figures keep counting it.
     */
    val tipMinor: Long = 0,
    val method: PaymentMethod,
    val paidAtWall: Long,
    val reference: String? = null,
    val idempotencyKey: String,
    val operatorId: Long? = null,
    val voidedAtWall: Long? = null,
)

@Entity(tableName = "expenses", indices = [Index("spentAtWall")])
data class Expense(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: ExpenseCategory,
    val amountMinor: Long,
    val note: String? = null,
    val spentAtWall: Long,
    val operatorId: Long? = null,
    val voidedAtWall: Long? = null,
)

/** A saved end-of-day report. Closings are never edited; corrections are separate audited entries. */
@Entity(tableName = "daily_closings", indices = [Index(value = ["businessDate"], unique = true)])
data class DailyClosing(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** ISO date, e.g. 2026-12-07. */
    val businessDate: String,
    val closedAtWall: Long,
    val playRevenueMinor: Long,
    val itemsRevenueMinor: Long,
    val totalSalesMinor: Long,
    val collectedMinor: Long,
    val collectedCashMinor: Long,
    val expensesMinor: Long,
    val outstandingMinor: Long,
    val sessionsCount: Int,
    val expectedCashMinor: Long,
    val actualCashMinor: Long,
    val differenceMinor: Long,
    val note: String? = null,
    val operatorId: Long? = null,
    /** The float this closing used, kept on the record so it explains its own expected cash. 0 before v11. */
    val openingCashMinor: Long = 0,
)

/**
 * The cash the drawer starts a business day with, entered once when the day is opened.
 * One row per business date: the float belongs to its own day and is never carried over
 * automatically, so yesterday's 500 says nothing about today. A day with no row is simply
 * a day whose float was not recorded — the closing then works exactly as it did before
 * floats existed.
 */
@Entity(tableName = "day_openings")
data class DayOpening(
    /** ISO date, e.g. 2026-12-07. One float per day. */
    @PrimaryKey val businessDate: String,
    /** Cash in the drawer at the start of the day, in piastres. Never negative. */
    val openingCashMinor: Long,
    val recordedAtWall: Long,
)

@Entity(tableName = "operators")
data class Operator(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val role: Role,
    val pinHash: String? = null,
    val pinSalt: String? = null,
    val active: Boolean = true,
)

@Entity(
    tableName = "audit_events",
    indices = [Index("atWall"), Index("action"), Index("actorStaffId")],
)
data class AuditEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val atWall: Long,
    val operatorId: Long? = null,
    val action: String,
    val entityType: String,
    val entityId: Long? = null,
    val detail: String? = null,
    /**
     * The staff member who performed the action, in STAFF_ACCOUNTS mode; null in
     * LEGACY_PIN mode and on every pre-v9 entry. Deliberately NOT a foreign key:
     * history must survive whatever happens to the staff table (a backup restore
     * replaces staff wholesale), and a dangling id displays as a neutral fallback
     * instead of breaking the log. Filled by AuditLogger from the trusted session
     * provider, never accepted from a UI form.
     */
    val actorStaffId: Long? = null,
)

/**
 * A built-in staff role (owner / manager / cashier), seeded by MIGRATION_8_9 and
 * on fresh installs with fixed ids 1, 2, 3. Named [StaffRole] so it cannot clash
 * with the dormant [Role] enum of the operators scaffold. Built-in roles cannot
 * be renamed or deleted; manager/cashier defaults are editable, owner's are not: [roleType] ("OWNER",
 * "MANAGER", "CASHIER") is the stable identifier business logic uses, [name] is
 * only the Arabic label shown to the owner.
 */
@Entity(tableName = "roles", indices = [Index(value = ["roleType"], unique = true)])
data class StaffRole(
    @PrimaryKey val id: Long,
    val name: String,
    val roleType: String,
    @ColumnInfo(defaultValue = "1") val isSystemRole: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * One employee account. The phone number is the sign-in identifier (not a
 * secret); [normalizedPhone] is its canonical form and is unique across ALL
 * staff, active or not, so a deactivated account's number can never be quietly
 * reused by a different person and historical attribution stays unambiguous.
 * The passcode itself is never stored: [credentialSalt] + [credentialHash] are
 * a salted PBKDF2 verifier (see CredentialService). [credentialVersion] 1 is
 * that format; 0 with empty salt/hash means NO credential is set — the state
 * staff restored from a backup arrive in, since credential material is never
 * exported — and sign-in rejects it until the owner resets the passcode.
 * Staff are deactivated, never physically deleted, so their history and audit
 * attribution survive.
 */
@Entity(
    tableName = "staff",
    foreignKeys = [
        ForeignKey(
            entity = StaffRole::class,
            parentColumns = ["id"],
            childColumns = ["roleId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["normalizedPhone"], unique = true),
        Index("roleId"),
        Index("isActive"),
    ],
)
data class Staff(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** As the owner typed it, for display. Sign-in matches on [normalizedPhone]. */
    val phone: String,
    val normalizedPhone: String,
    val roleId: Long,
    val credentialSalt: ByteArray,
    val credentialHash: ByteArray,
    @ColumnInfo(defaultValue = "1") val credentialVersion: Int = 1,
    @ColumnInfo(defaultValue = "1") val isActive: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
    val lastSignedInAt: Long? = null,
    val deactivatedAt: Long? = null,
) {
    // ByteArray fields need content equality, or two reads of the same row differ.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Staff) return false
        return id == other.id && name == other.name && phone == other.phone &&
            normalizedPhone == other.normalizedPhone && roleId == other.roleId &&
            credentialSalt.contentEquals(other.credentialSalt) &&
            credentialHash.contentEquals(other.credentialHash) &&
            credentialVersion == other.credentialVersion && isActive == other.isActive &&
            createdAt == other.createdAt && updatedAt == other.updatedAt &&
            lastSignedInAt == other.lastSignedInAt && deactivatedAt == other.deactivatedAt
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + phone.hashCode()
        result = 31 * result + normalizedPhone.hashCode()
        result = 31 * result + roleId.hashCode()
        result = 31 * result + credentialSalt.contentHashCode()
        result = 31 * result + credentialHash.contentHashCode()
        result = 31 * result + credentialVersion
        result = 31 * result + isActive.hashCode()
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + updatedAt.hashCode()
        result = 31 * result + (lastSignedInAt?.hashCode() ?: 0)
        result = 31 * result + (deactivatedAt?.hashCode() ?: 0)
        return result
    }
}

/**
 * One cell of the role-permission matrix: whether [roleId] is granted the
 * permission named [permissionId] (an AppPermission enum name). Every role has
 * an explicit row for every permission — seeded, and easy to edit in the
 * database — so a missing row is never ambiguous: it means denied.
 */
@Entity(
    tableName = "role_permissions",
    primaryKeys = ["roleId", "permissionId"],
    foreignKeys = [
        ForeignKey(
            entity = StaffRole::class,
            parentColumns = ["id"],
            childColumns = ["roleId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RolePermission(
    val roleId: Long,
    val permissionId: String,
    @ColumnInfo(defaultValue = "0") val isGranted: Boolean = false,
)

/**
 * One per-employee permission override: when a row exists for
 * ([staffId], [permissionId]) it wins over the role default in
 * `role_permissions`; clearing the row falls back to the role. No row means
 * "no override", never an implicit grant. CASCADE so the row can never
 * outlive its staff member (staff are deactivated, not deleted, but a backup
 * restore replaces staff wholesale).
 */
@Entity(
    tableName = "staff_permission_overrides",
    primaryKeys = ["staffId", "permissionId"],
    foreignKeys = [
        ForeignKey(
            entity = Staff::class,
            parentColumns = ["id"],
            childColumns = ["staffId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class StaffPermissionOverride(
    val staffId: Long,
    val permissionId: String,
    @ColumnInfo(defaultValue = "0") val isGranted: Boolean = false,
)

/**
 * One employee sign-in session on this device. Only one may be active
 * ([endedAt] null) at a time; starting a new one ends the previous in the same
 * transaction. A row is history, not proof of authentication: after the
 * process dies the owner signs in again and the stale row is ended with
 * endReason APP_RESTART. Never contains credential material.
 */
@Entity(
    tableName = "staff_sessions",
    foreignKeys = [
        ForeignKey(
            entity = Staff::class,
            parentColumns = ["id"],
            childColumns = ["staffId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index("staffId"), Index("endedAt")],
)
data class StaffSession(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val staffId: Long,
    val startedAt: Long,
    val lastActivityAt: Long,
    val endedAt: Long? = null,
    /** LOGOUT, DEACTIVATED, SESSION_REPLACED, RECOVERY or APP_RESTART; null while active. */
    val endReason: String? = null,
)

/**
 * Device-to-device sync state (v10): exactly one row (id = 1) once the owner
 * has configured this device as PRIMARY or MIRROR. No row means sync was
 * never configured and the device behaves exactly as it did before v10.
 * The identity is created by the app initialization path (secure random
 * UUID), never by migration SQL. [lastSnapshotHash] is the divergence hash
 * of the last snapshot this mirror applied (see SnapshotCodec); it is the
 * one adaptation beyond the spec's logical schema, needed to detect local
 * divergence before overwriting a mirror.
 */
@Entity(tableName = "sync_state")
data class SyncState(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "device_label") val deviceLabel: String,
    /** "PRIMARY" or "MIRROR"; enforced by a CHECK constraint in the migration. */
    @ColumnInfo(name = "authority_role") val authorityRole: String,
    @ColumnInfo(name = "sync_enabled") val syncEnabled: Boolean = false,
    /** Primary: last snapshot generation issued. Mirror: last generation applied. */
    val generation: Long = 0,
    @ColumnInfo(name = "last_successful_sync_at") val lastSuccessfulSyncAt: Long? = null,
    @ColumnInfo(name = "last_snapshot_hash") val lastSnapshotHash: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/**
 * One paired peer device (v10). [encryptedSecret] is the pairing shared
 * secret encrypted with AES-GCM under an Android Keystore key (see
 * SecretStore); the raw secret is never stored. Unpairing deletes the row,
 * which invalidates the trust relationship.
 */
@Entity(tableName = "sync_peer")
data class SyncPeer(
    @PrimaryKey @ColumnInfo(name = "peer_device_id") val peerDeviceId: String,
    @ColumnInfo(name = "peer_label") val peerLabel: String,
    @ColumnInfo(name = "encrypted_secret") val encryptedSecret: ByteArray,
    @ColumnInfo(name = "secret_nonce") val secretNonce: ByteArray,
    @ColumnInfo(name = "public_key_fingerprint") val publicKeyFingerprint: String,
    @ColumnInfo(name = "paired_at") val pairedAt: Long,
    @ColumnInfo(name = "last_successful_sync_at") val lastSuccessfulSyncAt: Long? = null,
    @ColumnInfo(name = "last_received_generation") val lastReceivedGeneration: Long = 0,
    val enabled: Boolean = true,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncPeer) return false
        return peerDeviceId == other.peerDeviceId && peerLabel == other.peerLabel &&
            encryptedSecret.contentEquals(other.encryptedSecret) &&
            secretNonce.contentEquals(other.secretNonce) &&
            publicKeyFingerprint == other.publicKeyFingerprint &&
            pairedAt == other.pairedAt &&
            lastSuccessfulSyncAt == other.lastSuccessfulSyncAt &&
            lastReceivedGeneration == other.lastReceivedGeneration &&
            enabled == other.enabled
    }

    override fun hashCode(): Int {
        var result = peerDeviceId.hashCode()
        result = 31 * result + peerLabel.hashCode()
        result = 31 * result + encryptedSecret.contentHashCode()
        result = 31 * result + secretNonce.contentHashCode()
        result = 31 * result + publicKeyFingerprint.hashCode()
        result = 31 * result + pairedAt.hashCode()
        result = 31 * result + (lastSuccessfulSyncAt?.hashCode() ?: 0)
        result = 31 * result + lastReceivedGeneration.hashCode()
        result = 31 * result + enabled.hashCode()
        return result
    }
}

