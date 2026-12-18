package com.deeper.gamedesk.data.backup

import android.util.JsonWriter
import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthSessionProvider
import com.deeper.gamedesk.data.auth.AuthenticationMode
import com.deeper.gamedesk.data.auth.BuiltInRoles
import com.deeper.gamedesk.data.auth.CredentialService
import com.deeper.gamedesk.data.auth.PermissionMatrix
import com.deeper.gamedesk.data.auth.PhoneNumbers
import com.deeper.gamedesk.data.auth.allowed
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.DayOpening
import com.deeper.gamedesk.data.db.Expense
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.sync.SyncRoleProvider
import com.deeper.gamedesk.data.sync.mirrorBlock
import com.deeper.gamedesk.data.db.Operator
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Role
import com.deeper.gamedesk.data.db.RolePermission
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.SaleStatus
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.SessionItem
import com.deeper.gamedesk.data.db.SessionPause
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.StaffPermissionOverride
import com.deeper.gamedesk.data.db.StaffRole
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPayment
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.data.db.SupplierPurchaseItem
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What a restore wrote back, for the confirmation message. */
data class BackupSummary(
    val stations: Int,
    val sessions: Int,
    val products: Int,
    val sales: Int,
    val payments: Int,
    val expenses: Int,
    val closings: Int,
)

/** What a picked backup file turned out to be, before anything is restored. */
sealed interface BackupImportSource {
    /** Legacy plain JSON backup; restore needs no password. */
    class Plain(val bytes: ByteArray) : BackupImportSource

    /** Password-protected envelope; collect the password, then [BackupRepository.importEncrypted]. */
    class Encrypted(val bytes: ByteArray) : BackupImportSource

    /** Refused before restore: unauthorized, oversize, corrupt, or unsupported. */
    data class Failed(val reason: FailReason) : BackupImportSource
}

private const val FORMAT_VERSION = 6

/**
 * Backup format versions.
 *
 * - v1 (legacy): no checksum; may contain `pinHash`/`pinSalt` in settings and operators.
 *   Still imports: the checksum step is skipped and any PIN material is stripped and ignored,
 *   so the restored shop has no PIN until the owner sets one again. v1 files are never
 *   silently rejected just for being v1.
 * - v2: adds a `checksum` field (SHA-256 over the canonical document, see
 *   [computeChecksum]) and exports no PIN material at all. A v2 file whose checksum does
 *   not match is rejected before anything is touched. v2 predates customers: it has no
 *   `customers` section and no `customerId` on sessions or sales. It still imports —
 *   the checksum is verified over the v2 field list, and the restored shop simply has
 *   no customers (every session and sale reads as a walk-in).
 * - v3: adds the `customers` section and `customerId` on sessions and
 *   sales. The checksum covers the customers section too, so a v3 file whose
 *   customers were tampered with is rejected like any other tampering. v3 predates
 *   suppliers: it has no supplier sections, and still imports — the restored shop
 *   simply has no suppliers.
 * - v4: adds the `suppliers`, `supplier_purchases`,
 *   `supplier_purchase_items` and `supplier_payments` sections. The checksum covers
 *   them too, so a v4 file whose supplier records were tampered with is rejected
 *   like any other tampering. v4 predates staff accounts and still imports.
 * - v5: adds the `staff`, `roles`, `rolePermissions` and
 *   `staffPermissionOverrides` sections (a v5 file without the overrides
 *   section reads as no overrides),
 *   `authenticationMode` in settings, and `actorStaffId` on audit events.
 *   Credential material is NEVER exported — no passcodes, salts or hashes — so
 *   restored staff arrive with no credential and cannot sign in until the owner
 *   resets their passcode (or recovers the owner account with the shared PIN).
 *   Sessions are never exported. A restore never changes the device's
 *   authentication mode: importing a staff-mode backup does not activate staff
 *   mode, and importing a legacy backup does not revert it. In staff mode the
 *   device PIN is preserved across the restore (it is the recovery route) and
 *   a backup with no active owner account is rejected, so an import can never
 *   strand the shop without a way in.
 * - v6 (current): adds the `dayOpenings` section (the cash float entered when each business
 *   day was opened). Earlier formats silently dropped it, so a restore lost every opening
 *   balance and the next closing's expected cash no longer matched. The checksum covers the
 *   section. A restore REPLACES the day openings with the file's (a v1–v5 file carries none,
 *   so it leaves none): keeping the device's old openings next to restored closings from a
 *   different history would silently skew expected-cash figures.
 * Any other version is rejected.
 */
private fun isSupportedFormatVersion(version: Int): Boolean = version in 1..FORMAT_VERSION

private class BadBackup(val key: String) : Exception(key)

private fun JSONObject.reqLong(key: String): Long =
    if (has(key) && !isNull(key)) getLong(key) else throw BadBackup(key)

private fun JSONObject.reqInt(key: String): Int =
    if (has(key) && !isNull(key)) getInt(key) else throw BadBackup(key)

private fun JSONObject.reqString(key: String): String =
    if (has(key) && !isNull(key)) getString(key) else throw BadBackup(key)

private fun JSONObject.optLongOrNull(key: String): Long? =
    if (has(key) && !isNull(key)) getLong(key) else null

private fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) getString(key) else null

private fun JSONObject.reqBool(key: String): Boolean = when (opt(key)) {
    is Boolean -> getBoolean(key)
    else -> throw BadBackup(key)
}

private inline fun <reified T : Enum<T>> JSONObject.reqEnum(key: String): T =
    try {
        enumValueOf<T>(reqString(key))
    } catch (bad: IllegalArgumentException) {
        throw BadBackup(key)
    }

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { index ->
    optJSONObject(index) ?: throw BadBackup("[$index]")
}

/**
 * Full JSON backup and restore of the whole database. The file is versioned; a restore validates
 * the complete document (structure, types, enums, ranges, duplicate ids, and that every
 * reference points at a row in the same file) before anything is deleted, then wipes and
 * re-inserts in ONE transaction — including the audit event that records the restore — so a
 * bad backup can never destroy the current data.
 *
 * Security notes:
 * - No PIN material is ever exported: neither the shop PIN nor any operator PIN hash/salt
 *   leaves the device. A v1 file that still contains them imports fine, but the PIN fields
 *   are stripped and ignored, so the restored shop has no PIN until the owner sets one.
 * - v2 files carry a SHA-256 checksum over the canonical document; a mismatch rejects the
 *   file before any data is touched. v1 files predate checksums and are verified structurally.
 * - Export streams the document to the destination instead of building the whole database
 *   as one in-memory string; import reads in bounded chunks and fails before the file can
 *   exhaust memory (see [MAX_BACKUP_BYTES]). The optional password-protected export
 *   ([exportEncryptedTo]) is the one exception: it builds the document in memory so the
 *   complete encrypted envelope exists before the destination is touched, and no plaintext
 *   ever reaches disk. Decryption likewise happens in memory, and the authenticated JSON
 *   goes through the same validation as a plain file.
 * - Restore is a deliberate owner action that replaces the entire ledger, closings included,
 *   so the closed-day guards that block day-to-day postings do not apply to it: a backup
 *   that contains a closed day must still restore, or no real backup would ever restore.
 */
class BackupRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    private val auth: AuthSessionProvider? = null,
    private val syncPolicy: SyncRoleProvider? = null,
) {
    private val dao = db.backupDao()

    /** Voids persisted quick-access state after staff are replaced (set by the container). */
    @Volatile
    var sessionHooks: com.deeper.gamedesk.data.auth.SessionHooks? = null

    companion object {
        /** Largest backup accepted on import (about 20 MB). Checked while reading, not after. */
        const val MAX_BACKUP_BYTES = 20_000_000
        private const val READ_CHUNK_BYTES = 8_192
    }

    /** One consistent snapshot of the database, read inside a single transaction. */
    private class Snapshot(
        val settings: ShopSettings?,
        val stations: List<Station>,
        val customers: List<Customer>,
        val suppliers: List<Supplier>,
        val supplierPurchases: List<SupplierPurchase>,
        val supplierPurchaseItems: List<SupplierPurchaseItem>,
        val supplierPayments: List<SupplierPayment>,
        val sessions: List<Session>,
        val sessionPauses: List<SessionPause>,
        val sessionItems: List<SessionItem>,
        val products: List<Product>,
        val sales: List<Sale>,
        val saleItems: List<SaleItem>,
        val payments: List<Payment>,
        val expenses: List<Expense>,
        val dailyClosings: List<DailyClosing>,
        val dayOpenings: List<DayOpening>,
        val operators: List<Operator>,
        val auditEvents: List<AuditEvent>,
        val staff: List<Staff>,
        val roles: List<StaffRole>,
        val rolePermissions: List<RolePermission>,
        val staffPermissionOverrides: List<StaffPermissionOverride>,
    )

    /**
     * Writes the full backup to [out] as pretty-printed JSON, section by section. The document
     * is never assembled as one string: each section is built, checksummed, then written and
     * dropped, so peak memory is bounded by the largest single table (plus the DAO lists the
     * snapshot itself holds), not by the whole database. The caller owns [out] and closes it.
     */
    suspend fun exportTo(out: OutputStream): Outcome<Unit> {
        if (!auth.allowed(AppPermission.BACKUP_EXPORT)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        writeBackupJson(out)
        return Outcome.Ok(Unit)
    }

    /**
     * Writes the same backup document as [exportTo], wrapped in the
     * password-protected envelope (see [EncryptedBackup]). The JSON is built
     * in memory and the complete envelope is finished before anything is
     * written to [out], so a cancelled or failed export never exposes a
     * partial file as a completed backup; no plaintext touches disk. The
     * caller owns [out] and [password] and clears the password afterwards.
     * Cancellation propagates; it is never converted to a failure outcome.
     */
    suspend fun exportEncryptedTo(out: OutputStream, password: CharArray): Outcome<Unit> {
        if (!auth.allowed(AppPermission.BACKUP_EXPORT)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        if (password.isEmpty()) {
            return Outcome.Fail(FailReason.BACKUP_PASSWORD_EMPTY)
        }
        currentCoroutineContext().ensureActive()
        val buffer = ByteArrayOutputStream()
        writeBackupJson(buffer)
        val plaintext = buffer.toByteArray()
        val envelope = try {
            currentCoroutineContext().ensureActive()
            EncryptedBackup.encrypt(plaintext, password)
        } finally {
            plaintext.fill(0)
        }
        currentCoroutineContext().ensureActive()
        return try {
            out.write(envelope)
            out.flush()
            Outcome.Ok(Unit)
        } catch (io: IOException) {
            Outcome.Fail(FailReason.BACKUP_EXPORT_FAILED)
        }
    }

    /** The backup document itself, exactly as [exportTo] has always written it. */
    private suspend fun writeBackupJson(out: OutputStream) {
        val snapshot = db.withTransaction {
            Snapshot(
                settings = dao.allSettings().firstOrNull(),
                stations = dao.allStations(),
                customers = dao.allCustomers(),
                suppliers = dao.allSuppliers(),
                supplierPurchases = dao.allSupplierPurchases(),
                supplierPurchaseItems = dao.allSupplierPurchaseItems(),
                supplierPayments = dao.allSupplierPayments(),
                sessions = dao.allSessions(),
                sessionPauses = dao.allSessionPauses(),
                sessionItems = dao.allSessionItems(),
                products = dao.allProducts(),
                sales = dao.allSales(),
                saleItems = dao.allSaleItems(),
                payments = dao.allPayments(),
                expenses = dao.allExpenses(),
                dailyClosings = dao.allDailyClosings(),
                dayOpenings = dao.allDayOpenings().sortedBy { it.businessDate },
                operators = dao.allOperators(),
                auditEvents = dao.allAuditEvents(),
                staff = dao.allStaff(),
                roles = dao.allRoles(),
                rolePermissions = dao.allRolePermissions(),
                staffPermissionOverrides = dao.allStaffPermissionOverrides(),
            )
        }
        val exportedAt = time.wallMillis()
        val header: List<Pair<String, Any?>> = listOf(
            "app" to "gamedesk",
            "formatVersion" to FORMAT_VERSION,
            "exportedAtWall" to exportedAt,
        )
        // Builders, not values: each section is built once for the checksum and once for
        // writing, then dropped, instead of holding the whole document in memory.
        val sections: List<Pair<String, () -> Any?>> = listOf(
            "settings" to { snapshot.settings?.let(::settingsJson) ?: JSONObject.NULL },
            "stations" to { jsonArray(snapshot.stations, ::stationJson) },
            "customers" to { jsonArray(snapshot.customers, ::customerJson) },
            "suppliers" to { jsonArray(snapshot.suppliers, ::supplierJson) },
            "supplier_purchases" to { jsonArray(snapshot.supplierPurchases, ::supplierPurchaseJson) },
            "supplier_purchase_items" to { jsonArray(snapshot.supplierPurchaseItems, ::supplierPurchaseItemJson) },
            "supplier_payments" to { jsonArray(snapshot.supplierPayments, ::supplierPaymentJson) },
            "staff" to { jsonArray(snapshot.staff, ::staffJson) },
            "roles" to { jsonArray(snapshot.roles, ::roleJson) },
            "rolePermissions" to { jsonArray(snapshot.rolePermissions, ::rolePermissionJson) },
            "staffPermissionOverrides" to {
                jsonArray(snapshot.staffPermissionOverrides, ::staffPermissionOverrideJson)
            },
            "sessions" to { jsonArray(snapshot.sessions, ::sessionJson) },
            "sessionPauses" to { jsonArray(snapshot.sessionPauses, ::pauseJson) },
            "sessionItems" to { jsonArray(snapshot.sessionItems, ::sessionItemJson) },
            "products" to { jsonArray(snapshot.products, ::productJson) },
            "sales" to { jsonArray(snapshot.sales, ::saleJson) },
            "saleItems" to { jsonArray(snapshot.saleItems, ::saleItemJson) },
            "payments" to { jsonArray(snapshot.payments, ::paymentJson) },
            "expenses" to { jsonArray(snapshot.expenses, ::expenseJson) },
            "dailyClosings" to { jsonArray(snapshot.dailyClosings, ::closingJson) },
            "dayOpenings" to { jsonArray(snapshot.dayOpenings, ::dayOpeningJson) },
            "operators" to { jsonArray(snapshot.operators, ::operatorJson) },
            "auditEvents" to { jsonArray(snapshot.auditEvents, ::auditJson) },
        )
        val fields = header.asSequence() + sections.asSequence().map { (name, build) -> name to build() }
        val checksum = computeChecksum(fields)

        val writer = JsonWriter(OutputStreamWriter(BufferedOutputStream(out), Charsets.UTF_8))
        writer.setIndent("  ")
        writer.beginObject()
        writer.name("app").value("gamedesk")
        writer.name("formatVersion").value(FORMAT_VERSION.toLong())
        writer.name("exportedAtWall").value(exportedAt)
        writer.name("checksum").value(checksum)
        sections.forEach { (name, build) ->
            writer.name(name)
            writer.writeJsonValue(build())
        }
        writer.endObject()
        writer.flush()
    }

    /**
     * Writes [value] as real JSON through [android.util.JsonWriter].
     *
     * This is what the old `writer.jsonValue(build().toString())` call was trying to do:
     * write a section (a [JSONObject]/[JSONArray] built by the section builders) verbatim
     * as JSON, not as a quoted string. `jsonValue` does not exist on Android's JsonWriter
     * — it is a Gson `JsonWriter` method — so the call never compiled. Writing the
     * section with `value(String)` instead would have compiled but silently broken the
     * backup format (sections would be JSON strings, not objects/arrays, and import
     * would reject them). Recursing through the value with the writer's own
     * `beginObject`/`name`/`value`/`beginArray` calls writes the same structure.
     */
    private fun JsonWriter.writeJsonValue(value: Any?) {
        when (value) {
            null, JSONObject.NULL -> nullValue()
            is JSONObject -> {
                beginObject()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    name(key)
                    writeJsonValue(value.get(key))
                }
                endObject()
            }
            is JSONArray -> {
                beginArray()
                for (index in 0 until value.length()) {
                    writeJsonValue(value.get(index))
                }
                endArray()
            }
            is String -> value(value)
            is Number -> value(value)
            is Boolean -> value(value)
            else -> throw IllegalStateException("Unsupported backup value: ${value.javaClass.name}")
        }
    }

    /**
     * Reads a backup from [input] in bounded chunks and fails with
     * [FailReason.INVALID_BACKUP] as soon as the file exceeds [MAX_BACKUP_BYTES] — before
     * the whole file is ever loaded into memory. The caller owns [input] and closes it.
     */
    suspend fun importStream(input: InputStream): Outcome<BackupSummary> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.BACKUP_IMPORT)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        val bytes = try {
            readBounded(input, MAX_BACKUP_BYTES)
        } catch (io: IOException) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        } ?: return Outcome.Fail(FailReason.INVALID_BACKUP)
        // An encrypted file is never fed to the JSON parser: it needs the
        // password flow (inspectImport + importEncrypted) instead.
        if (EncryptedBackup.isEncrypted(bytes)) {
            return Outcome.Fail(FailReason.BACKUP_PASSWORD_REQUIRED)
        }
        return importJson(bytes.toString(Charsets.UTF_8))
    }

    /**
     * Reads a picked backup file (bounded, like [importStream]) and reports
     * what it is, without restoring anything: plain JSON restores with no
     * password, an encrypted envelope asks for one first, and corrupt or
     * unsupported envelopes are refused here. The caller owns [input].
     */
    suspend fun inspectImport(input: InputStream): BackupImportSource {
        if (!auth.allowed(AppPermission.BACKUP_IMPORT)) {
            return BackupImportSource.Failed(FailReason.UNAUTHORIZED)
        }
        // The envelope adds a 53-byte header and a 16-byte tag around a
        // payload that itself respects MAX_BACKUP_BYTES.
        val bytes = try {
            readBounded(input, MAX_BACKUP_BYTES + EncryptedBackup.HEADER_SIZE + 16)
        } catch (io: IOException) {
            return BackupImportSource.Failed(FailReason.BACKUP_IMPORT_FAILED)
        } ?: return BackupImportSource.Failed(FailReason.INVALID_BACKUP)
        return when (EncryptedBackup.classify(bytes)) {
            EncryptedBackup.Kind.PLAIN -> BackupImportSource.Plain(bytes)
            EncryptedBackup.Kind.ENCRYPTED -> BackupImportSource.Encrypted(bytes)
            EncryptedBackup.Kind.UNSUPPORTED ->
                BackupImportSource.Failed(FailReason.BACKUP_UNSUPPORTED)
            EncryptedBackup.Kind.CORRUPT ->
                BackupImportSource.Failed(FailReason.BACKUP_CORRUPT)
        }
    }

    /** Restores plain JSON bytes from [inspectImport] through the existing pipeline. */
    suspend fun importPlain(bytes: ByteArray): Outcome<BackupSummary> = syncPolicy.mirrorBlock() ?:
        importJson(bytes.toString(Charsets.UTF_8))

    /**
     * Decrypts an encrypted backup in memory and hands the authenticated
     * JSON to the existing validation and restore pipeline. Nothing in the
     * database is touched until GCM authentication has succeeded for the
     * whole file and [importJson] has validated the payload. The caller
     * owns [password] and clears it afterwards; cancellation propagates.
     */
    suspend fun importEncrypted(bytes: ByteArray, password: CharArray): Outcome<BackupSummary> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.BACKUP_IMPORT)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        if (!EncryptedBackup.isEncrypted(bytes)) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        }
        if (password.isEmpty()) {
            return Outcome.Fail(FailReason.BACKUP_PASSWORD_EMPTY)
        }
        currentCoroutineContext().ensureActive()
        return when (val result = EncryptedBackup.decrypt(bytes, password)) {
            is EncryptedBackup.DecryptResult.Failure -> Outcome.Fail(
                when (result.error) {
                    EncryptedBackup.Error.WRONG_PASSWORD_OR_TAMPERED ->
                        FailReason.BACKUP_WRONG_PASSWORD
                    EncryptedBackup.Error.CORRUPT -> FailReason.BACKUP_CORRUPT
                    EncryptedBackup.Error.UNSUPPORTED -> FailReason.BACKUP_UNSUPPORTED
                },
            )
            is EncryptedBackup.DecryptResult.Success -> try {
                currentCoroutineContext().ensureActive()
                importJson(result.plaintext.toString(Charsets.UTF_8))
            } finally {
                result.plaintext.fill(0)
            }
        }
    }

    /**
     * Reads [input] fully in bounded chunks, or returns null as soon as it
     * exceeds [cap] bytes — before the whole file is ever loaded.
     */
    private fun readBounded(input: InputStream, cap: Int): ByteArray? {
        val bytes = ByteArrayOutputStream()
        val chunk = ByteArray(READ_CHUNK_BYTES)
        var total = 0
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            total += read
            if (total > cap) return null
            bytes.write(chunk, 0, read)
        }
        return bytes.toByteArray()
    }

    /**
     * Validates [text] completely, then replaces ALL current data with it. Returns
     * [FailReason.INVALID_BACKUP] (and changes nothing) when the file is not a valid backup.
     * Also refuses text over [MAX_BACKUP_BYTES] characters; prefer [importStream], which
     * enforces the limit while reading instead of after the text is already in memory.
     */
    suspend fun importJson(text: String): Outcome<BackupSummary> {
        syncPolicy.mirrorBlock()?.let { return it }
        if (!auth.allowed(AppPermission.BACKUP_IMPORT)) {
            return Outcome.Fail(FailReason.UNAUTHORIZED)
        }
        if (text.length > MAX_BACKUP_BYTES) return Outcome.Fail(FailReason.INVALID_BACKUP)
        val parsed = try {
            parse(text)
        } catch (bad: BadBackup) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        } catch (bad: JSONException) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        } catch (bad: NumberFormatException) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        }
        // The device's authentication state is not part of the backup: the mode
        // never changes on restore, and in staff mode the shared PIN (the owner
        // recovery route) is preserved, because restored staff have no
        // credentials until the owner resets them. A staff-mode device also
        // refuses a backup with no active owner — importing it would strand
        // the shop with nobody able to sign in or recover.
        val deviceSettings = dao.allSettings().firstOrNull()
        val deviceMode = AuthenticationMode.fromStored(deviceSettings?.authenticationMode)
        if (deviceMode == AuthenticationMode.STAFF_ACCOUNTS) {
            val ownerRoleIds = parsed.roles
                .filter { it.roleType == BuiltInRoles.OWNER_TYPE }
                .map { it.id }
                .toSet()
            val hasActiveOwner = parsed.staff.any { it.isActive && it.roleId in ownerRoleIds }
            if (!hasActiveOwner) return Outcome.Fail(FailReason.INVALID_BACKUP)
        }
        val restoredSettings = when {
            parsed.settings != null -> parsed.settings.copy(
                authenticationMode = deviceMode.name,
                pinHash = if (deviceMode == AuthenticationMode.STAFF_ACCOUNTS) {
                    deviceSettings?.pinHash
                } else {
                    null
                },
                pinSalt = if (deviceMode == AuthenticationMode.STAFF_ACCOUNTS) {
                    deviceSettings?.pinSalt
                } else {
                    null
                },
            )
            deviceMode == AuthenticationMode.STAFF_ACCOUNTS -> deviceSettings
            else -> null
        }
        return try {
            db.withTransaction {
                dao.deletePayments()
                dao.deleteSessionItems()
                dao.deleteSessionPauses()
                dao.deleteSaleItems()
                dao.deleteSales()
                dao.deleteSessions()
                dao.deleteCustomers()
                dao.deleteSupplierPayments()
                dao.deleteSupplierPurchaseItems()
                dao.deleteSupplierPurchases()
                dao.deleteSuppliers()
                dao.deleteExpenses()
                dao.deleteDailyClosings()
                dao.deleteDayOpenings()
                dao.deleteAuditEvents()
                dao.deleteStations()
                dao.deleteProducts()
                dao.deleteOperators()
                dao.deleteStaffSessions()
                dao.deleteStaffPermissionOverrides()
                dao.deleteRolePermissions()
                dao.deleteStaff()
                dao.deleteRoles()
                dao.deleteSettings()

                restoredSettings?.let { dao.insertSettings(listOf(it)) }
                if (parsed.stations.isNotEmpty()) dao.insertStations(parsed.stations)
                if (parsed.products.isNotEmpty()) dao.insertProducts(parsed.products)
                if (parsed.operators.isNotEmpty()) dao.insertOperators(parsed.operators)
                if (parsed.customers.isNotEmpty()) dao.insertCustomers(parsed.customers)
                if (parsed.suppliers.isNotEmpty()) dao.insertSuppliers(parsed.suppliers)
                if (parsed.supplierPurchases.isNotEmpty()) dao.insertSupplierPurchases(parsed.supplierPurchases)
                if (parsed.supplierPurchaseItems.isNotEmpty()) dao.insertSupplierPurchaseItems(parsed.supplierPurchaseItems)
                if (parsed.supplierPayments.isNotEmpty()) dao.insertSupplierPayments(parsed.supplierPayments)
                if (parsed.roles.isNotEmpty()) dao.insertRoles(parsed.roles)
                if (parsed.staff.isNotEmpty()) dao.insertStaff(parsed.staff)
                if (parsed.rolePermissions.isNotEmpty()) {
                    dao.insertRolePermissions(parsed.rolePermissions)
                }
                if (parsed.staffPermissionOverrides.isNotEmpty()) {
                    dao.insertStaffPermissionOverrides(parsed.staffPermissionOverrides)
                }
                reseedStaffDefaults(parsed)
                if (parsed.sessions.isNotEmpty()) dao.insertSessions(parsed.sessions)
                if (parsed.sessionPauses.isNotEmpty()) dao.insertSessionPauses(parsed.sessionPauses)
                if (parsed.sessionItems.isNotEmpty()) dao.insertSessionItems(parsed.sessionItems)
                if (parsed.sales.isNotEmpty()) dao.insertSales(parsed.sales)
                if (parsed.saleItems.isNotEmpty()) dao.insertSaleItems(parsed.saleItems)
                if (parsed.payments.isNotEmpty()) dao.insertPayments(parsed.payments)
                if (parsed.expenses.isNotEmpty()) dao.insertExpenses(parsed.expenses)
                if (parsed.dailyClosings.isNotEmpty()) dao.insertDailyClosings(parsed.dailyClosings)
                if (parsed.dayOpenings.isNotEmpty()) dao.insertDayOpenings(parsed.dayOpenings)
                if (parsed.auditEvents.isNotEmpty()) dao.insertAuditEvents(parsed.auditEvents)
                // Inside the same transaction as the restore: a failed restore leaves no
                // trace of itself, and a successful one always records that it happened.
                audit.log(AuditAction.BACKUP_RESTORED, "settings", null, "sessions=${parsed.sessions.size}")
            }
            // The staff rows were replaced wholesale: any in-memory session now
            // points at a different (credential-less) account, so it ends here.
            // The owner signs in again after recovering/resetting credentials.
            if (deviceMode == AuthenticationMode.STAFF_ACCOUNTS) auth?.clearSession()
            sessionHooks?.onAllRevoked()
            auth?.refreshMode()
            Outcome.Ok(
                BackupSummary(
                    stations = parsed.stations.size,
                    sessions = parsed.sessions.size,
                    products = parsed.products.size,
                    sales = parsed.sales.size,
                    payments = parsed.payments.size,
                    expenses = parsed.expenses.size,
                    closings = parsed.dailyClosings.size,
                ),
            )
        } catch (conflict: Exception) {
            // A constraint that slipped past validation: the transaction already rolled back.
            Outcome.Fail(FailReason.INVALID_BACKUP)
        }
    }

    // ---- parsing and validation ------------------------------------------------------------

    private class Parsed(
        val settings: ShopSettings?,
        val stations: List<Station>,
        val customers: List<Customer>,
        val suppliers: List<Supplier>,
        val supplierPurchases: List<SupplierPurchase>,
        val supplierPurchaseItems: List<SupplierPurchaseItem>,
        val supplierPayments: List<SupplierPayment>,
        val sessions: List<Session>,
        val sessionPauses: List<SessionPause>,
        val sessionItems: List<SessionItem>,
        val products: List<Product>,
        val sales: List<Sale>,
        val saleItems: List<SaleItem>,
        val payments: List<Payment>,
        val expenses: List<Expense>,
        val dailyClosings: List<DailyClosing>,
        val dayOpenings: List<DayOpening>,
        val operators: List<Operator>,
        val auditEvents: List<AuditEvent>,
        val staff: List<Staff>,
        val roles: List<StaffRole>,
        val rolePermissions: List<RolePermission>,
        val staffPermissionOverrides: List<StaffPermissionOverride>,
        val formatVersion: Int,
    )

    /**
     * After a restore, guarantees the built-in roles exist (a pre-v5 backup has
     * none, and activation needs them) without overwriting anything the file
     * carried. The permission matrix is only re-seeded when the file brought
     * none at all, so an edited matrix — including deliberately missing rows,
     * which mean denied — survives the restore exactly.
     */
    private suspend fun reseedStaffDefaults(parsed: Parsed) {
        db.staffRoleDao().insertIgnore(
            BuiltInRoles.ALL.map { seed ->
                StaffRole(
                    id = seed.id,
                    name = seed.name,
                    roleType = seed.roleType,
                    isSystemRole = true,
                    createdAt = 0,
                    updatedAt = 0,
                )
            },
        )
        if (parsed.rolePermissions.isNotEmpty() && parsed.formatVersion < 6) {
            // A v5 matrix predates the station/supplier permissions. They cannot have been
            // deliberately denied there, so give them their defaults (existing rows untouched);
            // without this a restored manager would lose station and supplier access.
            db.rolePermissionDao().insertIgnore(
                BuiltInRoles.ALL.flatMap { role ->
                    PermissionMatrix.ADDED_AFTER_BACKUP_V5.map { permission ->
                        RolePermission(
                            roleId = role.id,
                            permissionId = permission.name,
                            isGranted = PermissionMatrix.isGrantedByDefault(role.id, permission),
                        )
                    }
                },
            )
        }
        if (parsed.rolePermissions.isEmpty()) {
            db.rolePermissionDao().insertIgnore(
                BuiltInRoles.ALL.flatMap { role ->
                    AppPermission.entries.map { permission ->
                        RolePermission(
                            roleId = role.id,
                            permissionId = permission.name,
                            isGranted = PermissionMatrix.isGrantedByDefault(role.id, permission),
                        )
                    }
                },
            )
        }
    }

    private fun parse(text: String): Parsed {
        val root = JSONObject(text)
        if (root.optString("app") != "gamedesk") throw BadBackup("app")
        val version = root.optInt("formatVersion", -1)
        if (!isSupportedFormatVersion(version)) throw BadBackup("formatVersion")
        // v1 predates checksums: structurally validated, checksum step skipped. v2, v3
        // and v4 must carry a checksum that matches the document, or the file was
        // tampered with. Each version is verified over its own field list (v2 has no
        // customers section, v3 has no supplier sections); a checksum computed over
        // the wrong list would reject every old file.
        if (version >= 2) verifyChecksum(root, version)

        val parsed = Parsed(
            settings = if (root.isNull("settings")) null else settingsFrom(root.getJSONObject("settings")),
            stations = root.getJSONArray("stations").objects().map(::stationFrom),
            // v1 and v2 predate customers: their files have no customers section, and
            // any customers a hand-edited old file carries are ignored, not imported.
            customers = if (version >= 3) {
                root.getJSONArray("customers").objects().map(::customerFrom)
            } else {
                emptyList()
            },
            // v1–v3 predate suppliers: their files have no supplier sections, and any
            // supplier rows a hand-edited old file carries are ignored, not imported.
            suppliers = if (version >= 4) {
                root.getJSONArray("suppliers").objects().map(::supplierFrom)
            } else {
                emptyList()
            },
            supplierPurchases = if (version >= 4) {
                root.getJSONArray("supplier_purchases").objects().map(::supplierPurchaseFrom)
            } else {
                emptyList()
            },
            supplierPurchaseItems = if (version >= 4) {
                root.getJSONArray("supplier_purchase_items").objects().map(::supplierPurchaseItemFrom)
            } else {
                emptyList()
            },
            supplierPayments = if (version >= 4) {
                root.getJSONArray("supplier_payments").objects().map(::supplierPaymentFrom)
            } else {
                emptyList()
            },
            sessions = root.getJSONArray("sessions").objects().map(::sessionFrom),
            sessionPauses = root.getJSONArray("sessionPauses").objects().map(::pauseFrom),
            sessionItems = root.getJSONArray("sessionItems").objects().map(::sessionItemFrom),
            products = root.getJSONArray("products").objects().map(::productFrom),
            sales = root.getJSONArray("sales").objects().map(::saleFrom),
            saleItems = root.getJSONArray("saleItems").objects().map(::saleItemFrom),
            payments = root.getJSONArray("payments").objects().map(::paymentFrom),
            expenses = root.getJSONArray("expenses").objects().map(::expenseFrom),
            dailyClosings = root.getJSONArray("dailyClosings").objects().map(::closingFrom),
            // v1–v5 predate day openings: no section, and any rows a hand-edited old file
            // carries are ignored, not imported.
            dayOpenings = if (version >= 6) {
                root.getJSONArray("dayOpenings").objects().map(::dayOpeningFrom)
            } else {
                emptyList()
            },
            operators = root.getJSONArray("operators").objects().map(::operatorFrom),
            // actorStaffId exists only in v5 files; older files read as actorless.
            auditEvents = root.getJSONArray("auditEvents").objects()
                .map { auditFrom(it, withActor = version >= 5) },
            // v1–v4 predate staff accounts: no staff sections, ignored if present.
            staff = if (version >= 5) {
                root.getJSONArray("staff").objects().map(::staffFrom)
            } else {
                emptyList()
            },
            roles = if (version >= 5) {
                root.getJSONArray("roles").objects().map(::roleFrom)
            } else {
                emptyList()
            },
            rolePermissions = if (version >= 5) {
                root.getJSONArray("rolePermissions").objects().map(::rolePermissionFrom)
            } else {
                emptyList()
            },
            // Overrides joined format v5 before it shipped; a v5 file without
            // the section simply has no overrides.
            staffPermissionOverrides = if (version >= 5) {
                root.optJSONArray("staffPermissionOverrides")?.objects()
                    ?.map(::staffPermissionOverrideFrom) ?: emptyList()
            } else {
                emptyList()
            },
            formatVersion = version,
        )
        validate(parsed)
        return parsed
    }

    /** Every reference must point at a row inside the same file, or the restore would corrupt the ledger. */
    private fun validate(parsed: Parsed) {
        val stationIds = parsed.stations.map { it.id }.toSet()
        val customerIds = parsed.customers.map { it.id }.toSet()
        val supplierIds = parsed.suppliers.map { it.id }.toSet()
        val supplierPurchaseIds = parsed.supplierPurchases.map { it.id }.toSet()
        val sessionIds = parsed.sessions.map { it.id }.toSet()
        val productIds = parsed.products.map { it.id }.toSet()
        val saleIds = parsed.sales.map { it.id }.toSet()
        val operatorIds = parsed.operators.map { it.id }.toSet()
        val staffIds = parsed.staff.map { it.id }.toSet()
        val roleIds = parsed.roles.map { it.id }.toSet()

        fun <T> checkUnique(rows: List<T>, id: (T) -> Long, key: String) {
            if (rows.map(id).toSet().size != rows.size) throw BadBackup(key)
        }

        if (stationIds.size != parsed.stations.size) throw BadBackup("stations.id")
        if (customerIds.size != parsed.customers.size) throw BadBackup("customers.id")
        if (supplierIds.size != parsed.suppliers.size) throw BadBackup("suppliers.id")
        if (supplierPurchaseIds.size != parsed.supplierPurchases.size) throw BadBackup("supplier_purchases.id")
        checkUnique(parsed.supplierPurchaseItems, { it.id }, "supplier_purchase_items.id")
        checkUnique(parsed.supplierPayments, { it.id }, "supplier_payments.id")
        if (sessionIds.size != parsed.sessions.size) throw BadBackup("sessions.id")
        if (productIds.size != parsed.products.size) throw BadBackup("products.id")
        if (saleIds.size != parsed.sales.size) throw BadBackup("sales.id")
        checkUnique(parsed.sessionPauses, { it.id }, "sessionPauses.id")
        checkUnique(parsed.sessionItems, { it.id }, "sessionItems.id")
        checkUnique(parsed.saleItems, { it.id }, "saleItems.id")
        checkUnique(parsed.payments, { it.id }, "payments.id")
        checkUnique(parsed.expenses, { it.id }, "expenses.id")
        checkUnique(parsed.dailyClosings, { it.id }, "dailyClosings.id")
        checkUnique(parsed.operators, { it.id }, "operators.id")
        checkUnique(parsed.auditEvents, { it.id }, "auditEvents.id")
        checkUnique(parsed.staff, { it.id }, "staff.id")
        checkUnique(parsed.roles, { it.id }, "roles.id")
        if (parsed.roles.map { it.roleType }.toSet().size != parsed.roles.size) {
            throw BadBackup("roles.roleType")
        }
        if (parsed.staff.map { it.normalizedPhone }.toSet().size != parsed.staff.size) {
            throw BadBackup("staff.normalizedPhone")
        }
        val permissionCells = parsed.rolePermissions.map { it.roleId to it.permissionId }
        if (permissionCells.toSet().size != permissionCells.size) {
            throw BadBackup("rolePermissions")
        }
        val overrideCells = parsed.staffPermissionOverrides.map { it.staffId to it.permissionId }
        if (overrideCells.toSet().size != overrideCells.size) {
            throw BadBackup("staffPermissionOverrides")
        }

        fun checkNonNegative(value: Long, key: String) {
            if (value < 0) throw BadBackup(key)
        }
        fun checkNonNegative(value: Long?, key: String) {
            if ((value ?: 0L) < 0) throw BadBackup(key)
        }

        // Money, rates and counts are never negative. differenceMinor is the one exception:
        // actual cash can legitimately come out below the expected cash, so it may be negative.
        parsed.settings?.let {
            checkNonNegative(it.minimumChargeMinor, "settings.minimumChargeMinor")
            checkNonNegative(it.defaultHourlyRateMinor, "settings.defaultHourlyRateMinor")
        }
        parsed.stations.forEach {
            checkNonNegative(it.hourlyRateMinor, "stations.hourlyRateMinor")
            checkNonNegative(it.minimumChargeMinor, "stations.minimumChargeMinor")
            it.activeSessionId?.let { active ->
                if (active !in sessionIds) throw BadBackup("stations.activeSessionId")
            }
        }
        parsed.sessions.forEach {
            checkNonNegative(it.hourlyRateMinor, "sessions.hourlyRateMinor")
            checkNonNegative(it.minimumChargeMinor, "sessions.minimumChargeMinor")
            checkNonNegative(it.accumulatedMillis, "sessions.accumulatedMillis")
            checkNonNegative(it.plannedMillis, "sessions.plannedMillis")
            checkNonNegative(it.discountMinor, "sessions.discountMinor")
            checkNonNegative(it.playChargeMinor, "sessions.playChargeMinor")
            checkNonNegative(it.totalMinor, "sessions.totalMinor")
        }
        parsed.customers.forEach {
            if (it.name.isBlank()) throw BadBackup("customers.name")
            if (it.points < 0) throw BadBackup("customers.points")
        }
        parsed.suppliers.forEach {
            if (it.name.isBlank()) throw BadBackup("suppliers.name")
        }
        parsed.supplierPurchases.forEach {
            if (it.totalAmount <= 0) throw BadBackup("supplier_purchases.totalAmount")
            if (it.paidAmount < 0 || it.paidAmount > it.totalAmount) throw BadBackup("supplier_purchases.paidAmount")
        }
        parsed.supplierPurchaseItems.forEach {
            if (it.quantity <= 0) throw BadBackup("supplier_purchase_items.quantity")
            checkNonNegative(it.unitCost, "supplier_purchase_items.unitCost")
            // The line total is quantity * unit cost, exactly — a tampered line is rejected.
            val expected = try {
                Math.multiplyExact(it.quantity.toLong(), it.unitCost)
            } catch (e: ArithmeticException) {
                throw BadBackup("supplier_purchase_items.lineTotal")
            }
            if (it.lineTotal != expected) throw BadBackup("supplier_purchase_items.lineTotal")
        }
        // The purchase total is the sum of its line totals — checked here, not trusted.
        parsed.supplierPurchases.forEach { purchase ->
            val linesTotal = try {
                parsed.supplierPurchaseItems
                    .filter { it.purchaseId == purchase.id }
                    .fold(0L) { acc, item -> Math.addExact(acc, item.lineTotal) }
            } catch (e: ArithmeticException) {
                throw BadBackup("supplier_purchases.totalAmount")
            }
            if (linesTotal != purchase.totalAmount) throw BadBackup("supplier_purchases.totalAmount")
        }
        parsed.supplierPayments.forEach {
            if (it.amount <= 0) throw BadBackup("supplier_payments.amount")
            try {
                enumValueOf<PaymentMethod>(it.paymentMethod)
            } catch (bad: IllegalArgumentException) {
                throw BadBackup("supplier_payments.paymentMethod")
            }
        }
        parsed.sessionPauses.forEach {
            if ((it.resumedAtWall ?: Long.MAX_VALUE) < it.pausedAtWall) throw BadBackup("sessionPauses.resumedAtWall")
        }
        parsed.sessionItems.forEach {
            checkNonNegative(it.unitPriceMinor, "sessionItems.unitPriceMinor")
            checkNonNegative(it.unitCostMinor, "sessionItems.unitCostMinor")
            if (it.quantity <= 0) throw BadBackup("sessionItems.quantity")
            if (it.stockTakenQty < 0 || it.stockTakenQty > it.quantity) throw BadBackup("sessionItems.stockTakenQty")
        }
        parsed.products.forEach {
            checkNonNegative(it.priceMinor, "products.priceMinor")
            checkNonNegative(it.costMinor, "products.costMinor")
            if (it.stockQty < 0) throw BadBackup("products.stockQty")
            if (it.lowStockThreshold < 0) throw BadBackup("products.lowStockThreshold")
        }
        parsed.sales.forEach {
            checkNonNegative(it.discountMinor, "sales.discountMinor")
            checkNonNegative(it.totalMinor, "sales.totalMinor")
        }
        parsed.saleItems.forEach {
            checkNonNegative(it.unitPriceMinor, "saleItems.unitPriceMinor")
            checkNonNegative(it.unitCostMinor, "saleItems.unitCostMinor")
            if (it.quantity <= 0) throw BadBackup("saleItems.quantity")
            if (it.stockTakenQty < 0 || it.stockTakenQty > it.quantity) throw BadBackup("saleItems.stockTakenQty")
        }
        parsed.payments.forEach {
            checkNonNegative(it.amountMinor, "payments.amountMinor")
            checkNonNegative(it.tipMinor, "payments.tipMinor")
            // A tip is part of the amount paid, never more than it.
            if (it.tipMinor > it.amountMinor) throw BadBackup("payments.tipMinor")
            it.operatorId?.let { operator -> if (operator !in operatorIds) throw BadBackup("payments.operatorId") }
        }
        parsed.expenses.forEach {
            checkNonNegative(it.amountMinor, "expenses.amountMinor")
            it.operatorId?.let { operator -> if (operator !in operatorIds) throw BadBackup("expenses.operatorId") }
        }
        // One float per business date, a real ISO date, never negative: a duplicate would make
        // the restore throw mid-transaction and a bad date could never be matched by a closing.
        if (parsed.dayOpenings.map { it.businessDate }.toSet().size != parsed.dayOpenings.size) {
            throw BadBackup("dayOpenings.businessDate")
        }
        parsed.dayOpenings.forEach {
            try {
                java.time.LocalDate.parse(it.businessDate)
            } catch (bad: java.time.format.DateTimeParseException) {
                throw BadBackup("dayOpenings.businessDate")
            }
            checkNonNegative(it.openingCashMinor, "dayOpenings.openingCashMinor")
            checkNonNegative(it.recordedAtWall, "dayOpenings.recordedAtWall")
        }
        parsed.dailyClosings.forEach {
            checkNonNegative(it.playRevenueMinor, "dailyClosings.playRevenueMinor")
            checkNonNegative(it.itemsRevenueMinor, "dailyClosings.itemsRevenueMinor")
            checkNonNegative(it.totalSalesMinor, "dailyClosings.totalSalesMinor")
            checkNonNegative(it.collectedMinor, "dailyClosings.collectedMinor")
            checkNonNegative(it.collectedCashMinor, "dailyClosings.collectedCashMinor")
            checkNonNegative(it.expensesMinor, "dailyClosings.expensesMinor")
            checkNonNegative(it.outstandingMinor, "dailyClosings.outstandingMinor")
            if (it.sessionsCount < 0) throw BadBackup("dailyClosings.sessionsCount")
            checkNonNegative(it.expectedCashMinor, "dailyClosings.expectedCashMinor")
            checkNonNegative(it.actualCashMinor, "dailyClosings.actualCashMinor")
            if (it.businessDate.isBlank()) throw BadBackup("dailyClosings.businessDate")
            it.operatorId?.let { operator -> if (operator !in operatorIds) throw BadBackup("dailyClosings.operatorId") }
        }
        parsed.auditEvents.forEach {
            it.operatorId?.let { operator -> if (operator !in operatorIds) throw BadBackup("auditEvents.operatorId") }
            it.actorStaffId?.let { actor -> if (actor !in staffIds) throw BadBackup("auditEvents.actorStaffId") }
            if (it.action.isBlank()) throw BadBackup("auditEvents.action")
            if (it.entityType.isBlank()) throw BadBackup("auditEvents.entityType")
        }
        parsed.roles.forEach {
            if (it.name.isBlank()) throw BadBackup("roles.name")
            if (it.roleType !in setOf(
                    BuiltInRoles.OWNER_TYPE, BuiltInRoles.MANAGER_TYPE,
                    BuiltInRoles.CASHIER_TYPE, "CUSTOM",
                )
            ) {
                throw BadBackup("roles.roleType")
            }
        }
        parsed.staff.forEach {
            if (it.name.isBlank()) throw BadBackup("staff.name")
            if (it.roleId !in roleIds) throw BadBackup("staff.roleId")
            // The stored normalized form must be the normalization of the phone,
            // and a plausible Egyptian mobile, or sign-in could never match it.
            if (!PhoneNumbers.isValid(it.phone)) throw BadBackup("staff.phone")
            if (it.normalizedPhone != PhoneNumbers.normalize(it.phone)) {
                throw BadBackup("staff.normalizedPhone")
            }
        }
        parsed.rolePermissions.forEach {
            if (it.roleId !in roleIds) throw BadBackup("rolePermissions.roleId")
            if (AppPermission.entries.none { permission -> permission.name == it.permissionId }) {
                throw BadBackup("rolePermissions.permissionId")
            }
        }
        parsed.staffPermissionOverrides.forEach {
            if (it.staffId !in staffIds) throw BadBackup("staffPermissionOverrides.staffId")
            if (AppPermission.entries.none { permission -> permission.name == it.permissionId }) {
                throw BadBackup("staffPermissionOverrides.permissionId")
            }
        }

        parsed.sessions.forEach { if (it.stationId !in stationIds) throw BadBackup("sessions.stationId") }
        parsed.sessions.forEach {
            it.customerId?.let { customer ->
                if (customer !in customerIds) throw BadBackup("sessions.customerId")
            }
        }
        parsed.supplierPurchases.forEach {
            if (it.supplierId !in supplierIds) throw BadBackup("supplier_purchases.supplierId")
        }
        parsed.supplierPurchaseItems.forEach {
            if (it.purchaseId !in supplierPurchaseIds) throw BadBackup("supplier_purchase_items.purchaseId")
            it.productId?.let { product ->
                if (product !in productIds) throw BadBackup("supplier_purchase_items.productId")
            }
        }
        parsed.supplierPayments.forEach {
            if (it.supplierId !in supplierIds) throw BadBackup("supplier_payments.supplierId")
            it.purchaseId?.let { purchaseId ->
                if (purchaseId !in supplierPurchaseIds) throw BadBackup("supplier_payments.purchaseId")
                // A payment linked to a purchase must belong to that purchase's supplier.
                val purchase = parsed.supplierPurchases.first { p -> p.id == purchaseId }
                if (purchase.supplierId != it.supplierId) throw BadBackup("supplier_payments.purchaseId")
            }
        }
        parsed.sales.forEach {
            it.customerId?.let { customer ->
                if (customer !in customerIds) throw BadBackup("sales.customerId")
            }
        }
        parsed.sessionPauses.forEach { if (it.sessionId !in sessionIds) throw BadBackup("sessionPauses.sessionId") }
        parsed.sessionItems.forEach {
            if (it.sessionId !in sessionIds) throw BadBackup("sessionItems.sessionId")
            if (it.productId !in productIds) throw BadBackup("sessionItems.productId")
        }
        parsed.saleItems.forEach {
            if (it.saleId !in saleIds) throw BadBackup("saleItems.saleId")
            if (it.productId !in productIds) throw BadBackup("saleItems.productId")
        }
        val keys = mutableSetOf<String>()
        parsed.payments.forEach { payment ->
            if ((payment.sessionId == null) == (payment.saleId == null)) throw BadBackup("payments.owner")
            payment.sessionId?.let { if (it !in sessionIds) throw BadBackup("payments.sessionId") }
            payment.saleId?.let { if (it !in saleIds) throw BadBackup("payments.saleId") }
            if (payment.idempotencyKey.isBlank()) throw BadBackup("payments.idempotencyKey")
            if (!keys.add(payment.idempotencyKey)) throw BadBackup("payments.idempotencyKey")
        }
    }

    // ---- checksum -----------------------------------------------------------------------------

    /**
     * SHA-256 over the document's fields in a fixed order, each rendered canonically
     * (`name:canonical-json\n`). Canonical JSON sorts object keys, so the digest does not
     * depend on key order in the file or in org.json's maps; the same logical document
     * always hashes the same way at export and at import. The `checksum` field itself is
     * never part of the digest.
     *
     * Visible for testing only: the v2-compatibility test forges a genuine v2 file and
     * must checksum it exactly the way production does, instead of reimplementing the
     * canonicalization (which drifted and rejected the file). No production caller
     * outside this class uses it.
     */
    @VisibleForTesting
    internal fun computeChecksum(fields: Sequence<Pair<String, Any?>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach { (name, value) ->
            val canonical = StringBuilder().append(name).append(':')
            canonical.appendCanonical(value)
            canonical.append('\n')
            digest.update(canonical.toString().toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /**
     * The document's fields in checksum order, read back from a parsed file. v2 files
     * were checksummed without a customers section, so their list is the old one;
     * v3 files include customers (after stations, matching the export order) but no
     * supplier sections; v4 files include all four supplier sections as well.
     */
    private fun documentFields(root: JSONObject, version: Int): List<Pair<String, Any?>> {
        val fields = mutableListOf(
            "app" to root.get("app"),
            "formatVersion" to root.get("formatVersion"),
            "exportedAtWall" to root.get("exportedAtWall"),
            "settings" to root.get("settings"),
            "stations" to root.get("stations"),
        )
        if (version >= 3) fields += "customers" to root.get("customers")
        if (version >= 4) {
            fields += "suppliers" to root.get("suppliers")
            fields += "supplier_purchases" to root.get("supplier_purchases")
            fields += "supplier_purchase_items" to root.get("supplier_purchase_items")
            fields += "supplier_payments" to root.get("supplier_payments")
        }
        if (version >= 5) {
            fields += "staff" to root.get("staff")
            fields += "roles" to root.get("roles")
            fields += "rolePermissions" to root.get("rolePermissions")
            // Present in every current export and covered by the checksum;
            // absent in a v5 file written before overrides existed.
            if (root.has("staffPermissionOverrides")) {
                fields += "staffPermissionOverrides" to root.get("staffPermissionOverrides")
            }
        }
        fields += listOf(
            "sessions" to root.get("sessions"),
            "sessionPauses" to root.get("sessionPauses"),
            "sessionItems" to root.get("sessionItems"),
            "products" to root.get("products"),
            "sales" to root.get("sales"),
            "saleItems" to root.get("saleItems"),
            "payments" to root.get("payments"),
            "expenses" to root.get("expenses"),
            "dailyClosings" to root.get("dailyClosings"),
        )
        if (version >= 6) fields += "dayOpenings" to root.get("dayOpenings")
        fields += listOf(
            "operators" to root.get("operators"),
            "auditEvents" to root.get("auditEvents"),
        )
        return fields
    }

    /** Rejects a v2/v3/v4 file whose checksum is missing, malformed, or does not match its content. */
    private fun verifyChecksum(root: JSONObject, version: Int) {
        val expected = root.optString("checksum", "")
        if (!expected.matches(Regex("[0-9a-f]{64}"))) throw BadBackup("checksum")
        root.remove("checksum")
        val actual = computeChecksum(documentFields(root, version).asSequence())
        if (!MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))) {
            throw BadBackup("checksum")
        }
    }

    private fun StringBuilder.appendCanonical(value: Any?) {
        when (value) {
            null, JSONObject.NULL -> append("null")
            is JSONObject -> {
                append('{')
                value.keys().asSequence().toList().sorted().forEachIndexed { index, key ->
                    if (index > 0) append(',')
                    append(JSONObject.quote(key))
                    append(':')
                    appendCanonical(value.get(key))
                }
                append('}')
            }
            is JSONArray -> {
                append('[')
                for (index in 0 until value.length()) {
                    if (index > 0) append(',')
                    appendCanonical(value.get(index))
                }
                append(']')
            }
            is String -> append(JSONObject.quote(value))
            is Number, is Boolean -> append(value.toString())
            else -> throw BadBackup("checksum")
        }
    }

    // ---- JSON mapping ------------------------------------------------------------------------

    private fun <T> jsonArray(rows: List<T>, map: (T) -> JSONObject): JSONArray {
        val array = JSONArray()
        rows.forEach { array.put(map(it)) }
        return array
    }

    /**
     * Settings without PIN material: the hash and salt never leave the device, so a backup
     * file can never be used to brute-force the owner's PIN offline. A restore therefore
     * leaves the shop without a PIN until the owner sets one again.
     */
    private fun settingsJson(s: ShopSettings) = JSONObject()
        .put("shopName", s.shopName)
        .put("currencySymbol", s.currencySymbol)
        .put("roundingPolicy", s.roundingPolicy.name)
        .put("minimumChargeMinor", s.minimumChargeMinor)
        .put("defaultHourlyRateMinor", s.defaultHourlyRateMinor?.let { it } ?: JSONObject.NULL)
        .put("enabledPaymentMethods", s.enabledPaymentMethods ?: JSONObject.NULL)
        .put("logoUri", s.logoUri ?: JSONObject.NULL)
        .put("darkTheme", s.darkTheme)
        // Informational only: a restore preserves the DEVICE's mode, never
        // imports one (see importJson). Covered by the checksum like the rest.
        .put("authenticationMode", s.authenticationMode)

    private fun settingsFrom(o: JSONObject) = ShopSettings(
        shopName = o.reqString("shopName"),
        currencySymbol = o.reqString("currencySymbol"),
        roundingPolicy = o.reqEnum("roundingPolicy"),
        minimumChargeMinor = o.reqLong("minimumChargeMinor"),
        defaultHourlyRateMinor = o.optLongOrNull("defaultHourlyRateMinor"),
        enabledPaymentMethods = o.optStringOrNull("enabledPaymentMethods"),
        logoUri = o.optStringOrNull("logoUri"),
        darkTheme = o.reqBool("darkTheme"),
        authenticationMode = o.optStringOrNull("authenticationMode")
            ?: AuthenticationMode.LEGACY_PIN.name,
        // Any pinHash/pinSalt a v1 file still carries is stripped and ignored on purpose:
        // PIN material from an old backup must never be re-imported into this device.
        pinHash = null,
        pinSalt = null,
    )

    private fun stationJson(s: Station) = JSONObject()
        .put("id", s.id)
        .put("number", s.number)
        .put("name", s.name)
        .put("type", s.type.name)
        .put("hourlyRateMinor", s.hourlyRateMinor)
        .put("roundingPolicy", s.roundingPolicy?.name ?: JSONObject.NULL)
        .put("minimumChargeMinor", s.minimumChargeMinor?.let { it } ?: JSONObject.NULL)
        .put("status", s.status.name)
        .put("archived", s.archived)
        .put("activeSessionId", s.activeSessionId?.let { it } ?: JSONObject.NULL)
        .put("createdAtWall", s.createdAtWall)

    private fun stationFrom(o: JSONObject) = Station(
        id = o.reqLong("id"),
        number = o.reqInt("number"),
        name = o.reqString("name"),
        type = o.reqEnum<StationType>("type"),
        hourlyRateMinor = o.reqLong("hourlyRateMinor"),
        roundingPolicy = o.optStringOrNull("roundingPolicy")?.let { name ->
            try {
                enumValueOf<RoundingPolicy>(name)
            } catch (bad: IllegalArgumentException) {
                throw BadBackup("roundingPolicy")
            }
        },
        minimumChargeMinor = o.optLongOrNull("minimumChargeMinor"),
        status = o.reqEnum("status"),
        archived = o.reqBool("archived"),
        activeSessionId = o.optLongOrNull("activeSessionId"),
        createdAtWall = o.reqLong("createdAtWall"),
    )

    private fun customerJson(c: Customer) = JSONObject()
        .put("id", c.id)
        .put("name", c.name)
        .put("phone", c.phone ?: JSONObject.NULL)
        .put("note", c.note ?: JSONObject.NULL)
        .put("points", c.points)
        .put("active", c.active)
        .put("createdAtWall", c.createdAtWall)

    private fun customerFrom(o: JSONObject) = Customer(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        phone = o.optStringOrNull("phone"),
        note = o.optStringOrNull("note"),
        points = o.reqInt("points"),
        active = o.reqBool("active"),
        createdAtWall = o.reqLong("createdAtWall"),
    )

    private fun supplierJson(s: Supplier) = JSONObject()
        .put("id", s.id)
        .put("name", s.name)
        .put("phone", s.phone ?: JSONObject.NULL)
        .put("address", s.address ?: JSONObject.NULL)
        .put("notes", s.notes ?: JSONObject.NULL)
        .put("isArchived", s.isArchived)
        .put("createdAt", s.createdAt)
        .put("updatedAt", s.updatedAt)

    private fun supplierFrom(o: JSONObject) = Supplier(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        phone = o.optStringOrNull("phone"),
        address = o.optStringOrNull("address"),
        notes = o.optStringOrNull("notes"),
        isArchived = o.reqBool("isArchived"),
        createdAt = o.reqLong("createdAt"),
        updatedAt = o.reqLong("updatedAt"),
    )

    private fun supplierPurchaseJson(p: SupplierPurchase) = JSONObject()
        .put("id", p.id)
        .put("supplierId", p.supplierId)
        .put("totalAmount", p.totalAmount)
        .put("paidAmount", p.paidAmount)
        .put("purchaseDate", p.purchaseDate)
        .put("notes", p.notes ?: JSONObject.NULL)
        .put("createdAt", p.createdAt)

    private fun supplierPurchaseFrom(o: JSONObject) = SupplierPurchase(
        id = o.reqLong("id"),
        supplierId = o.reqLong("supplierId"),
        totalAmount = o.reqLong("totalAmount"),
        paidAmount = o.reqLong("paidAmount"),
        purchaseDate = o.reqLong("purchaseDate"),
        notes = o.optStringOrNull("notes"),
        createdAt = o.reqLong("createdAt"),
    )

    private fun supplierPurchaseItemJson(i: SupplierPurchaseItem) = JSONObject()
        .put("id", i.id)
        .put("purchaseId", i.purchaseId)
        .put("productId", i.productId?.let { it } ?: JSONObject.NULL)
        .put("productName", i.productName)
        .put("quantity", i.quantity)
        .put("unitCost", i.unitCost)
        .put("lineTotal", i.lineTotal)

    private fun supplierPurchaseItemFrom(o: JSONObject) = SupplierPurchaseItem(
        id = o.reqLong("id"),
        purchaseId = o.reqLong("purchaseId"),
        productId = o.optLongOrNull("productId"),
        productName = o.reqString("productName"),
        quantity = o.reqInt("quantity"),
        unitCost = o.reqLong("unitCost"),
        lineTotal = o.reqLong("lineTotal"),
    )

    private fun supplierPaymentJson(p: SupplierPayment) = JSONObject()
        .put("id", p.id)
        .put("supplierId", p.supplierId)
        .put("purchaseId", p.purchaseId?.let { it } ?: JSONObject.NULL)
        .put("amount", p.amount)
        .put("paymentMethod", p.paymentMethod)
        .put("paymentDate", p.paymentDate)
        .put("notes", p.notes ?: JSONObject.NULL)
        .put("createdAt", p.createdAt)

    private fun supplierPaymentFrom(o: JSONObject) = SupplierPayment(
        id = o.reqLong("id"),
        supplierId = o.reqLong("supplierId"),
        purchaseId = o.optLongOrNull("purchaseId"),
        amount = o.reqLong("amount"),
        paymentMethod = o.reqString("paymentMethod"),
        paymentDate = o.reqLong("paymentDate"),
        notes = o.optStringOrNull("notes"),
        createdAt = o.reqLong("createdAt"),
    )

    private fun sessionJson(s: Session) = JSONObject()
        .put("id", s.id)
        .put("stationId", s.stationId)
        .put("customerName", s.customerName ?: JSONObject.NULL)
        .put("customerId", s.customerId?.let { it } ?: JSONObject.NULL)
        .put("status", s.status.name)
        .put("hourlyRateMinor", s.hourlyRateMinor)
        .put("roundingPolicy", s.roundingPolicy.name)
        .put("minimumChargeMinor", s.minimumChargeMinor)
        .put("plannedMillis", s.plannedMillis?.let { it } ?: JSONObject.NULL)
        .put("autoStop", s.autoStop)
        .put("startedAtWall", s.startedAtWall)
        .put("accumulatedMillis", s.accumulatedMillis)
        .put("runningSinceWall", s.runningSinceWall?.let { it } ?: JSONObject.NULL)
        .put("runningSinceElapsed", s.runningSinceElapsed?.let { it } ?: JSONObject.NULL)
        .put("runningSinceBootId", s.runningSinceBootId?.let { it } ?: JSONObject.NULL)
        .put("endedAtWall", s.endedAtWall?.let { it } ?: JSONObject.NULL)
        .put("playChargeMinor", s.playChargeMinor?.let { it } ?: JSONObject.NULL)
        .put("discountMinor", s.discountMinor)
        .put("totalMinor", s.totalMinor?.let { it } ?: JSONObject.NULL)
        .put("note", s.note ?: JSONObject.NULL)

    private fun sessionFrom(o: JSONObject) = Session(
        id = o.reqLong("id"),
        stationId = o.reqLong("stationId"),
        customerName = o.optStringOrNull("customerName"),
        // Old files (v1/v2) have no customerId: the session reads as a walk-in.
        customerId = o.optLongOrNull("customerId"),
        status = o.reqEnum("status"),
        hourlyRateMinor = o.reqLong("hourlyRateMinor"),
        roundingPolicy = o.reqEnum("roundingPolicy"),
        minimumChargeMinor = o.reqLong("minimumChargeMinor"),
        plannedMillis = o.optLongOrNull("plannedMillis"),
        autoStop = o.reqBool("autoStop"),
        startedAtWall = o.reqLong("startedAtWall"),
        accumulatedMillis = o.reqLong("accumulatedMillis"),
        runningSinceWall = o.optLongOrNull("runningSinceWall"),
        runningSinceElapsed = o.optLongOrNull("runningSinceElapsed"),
        runningSinceBootId = o.optLongOrNull("runningSinceBootId"),
        endedAtWall = o.optLongOrNull("endedAtWall"),
        playChargeMinor = o.optLongOrNull("playChargeMinor"),
        discountMinor = o.reqLong("discountMinor"),
        totalMinor = o.optLongOrNull("totalMinor"),
        note = o.optStringOrNull("note"),
    )

    private fun pauseJson(p: SessionPause) = JSONObject()
        .put("id", p.id)
        .put("sessionId", p.sessionId)
        .put("pausedAtWall", p.pausedAtWall)
        .put("resumedAtWall", p.resumedAtWall?.let { it } ?: JSONObject.NULL)

    private fun pauseFrom(o: JSONObject) = SessionPause(
        id = o.reqLong("id"),
        sessionId = o.reqLong("sessionId"),
        pausedAtWall = o.reqLong("pausedAtWall"),
        resumedAtWall = o.optLongOrNull("resumedAtWall"),
    )

    private fun sessionItemJson(i: SessionItem) = JSONObject()
        .put("id", i.id)
        .put("sessionId", i.sessionId)
        .put("productId", i.productId)
        .put("productName", i.productName)
        .put("unitPriceMinor", i.unitPriceMinor)
        .put("unitCostMinor", i.unitCostMinor?.let { it } ?: JSONObject.NULL)
        .put("quantity", i.quantity)
        .put("stockTakenQty", i.stockTakenQty)
        .put("addedAtWall", i.addedAtWall)
        .put("voidedAtWall", i.voidedAtWall?.let { it } ?: JSONObject.NULL)

    private fun sessionItemFrom(o: JSONObject) = SessionItem(
        id = o.reqLong("id"),
        sessionId = o.reqLong("sessionId"),
        productId = o.reqLong("productId"),
        productName = o.reqString("productName"),
        unitPriceMinor = o.reqLong("unitPriceMinor"),
        unitCostMinor = o.optLongOrNull("unitCostMinor"),
        quantity = o.reqInt("quantity"),
        stockTakenQty = o.optInt("stockTakenQty", 0),
        addedAtWall = o.reqLong("addedAtWall"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
    )

    private fun productJson(p: Product) = JSONObject()
        .put("id", p.id)
        .put("name", p.name)
        .put("category", p.category)
        .put("priceMinor", p.priceMinor)
        .put("costMinor", p.costMinor?.let { it } ?: JSONObject.NULL)
        .put("stockQty", p.stockQty)
        .put("lowStockThreshold", p.lowStockThreshold)
        .put("trackStock", p.trackStock)
        .put("active", p.active)

    private fun productFrom(o: JSONObject) = Product(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        category = o.reqString("category"),
        priceMinor = o.reqLong("priceMinor"),
        costMinor = o.optLongOrNull("costMinor"),
        stockQty = o.reqInt("stockQty"),
        lowStockThreshold = o.reqInt("lowStockThreshold"),
        trackStock = o.reqBool("trackStock"),
        active = o.reqBool("active"),
    )

    private fun saleJson(s: Sale) = JSONObject()
        .put("id", s.id)
        .put("createdAtWall", s.createdAtWall)
        .put("customerName", s.customerName ?: JSONObject.NULL)
        .put("customerId", s.customerId?.let { it } ?: JSONObject.NULL)
        .put("status", s.status.name)
        .put("discountMinor", s.discountMinor)
        .put("totalMinor", s.totalMinor)
        .put("idempotencyKey", s.idempotencyKey ?: JSONObject.NULL)
        .put("note", s.note ?: JSONObject.NULL)
        .put("voidedAtWall", s.voidedAtWall?.let { it } ?: JSONObject.NULL)

    private fun saleFrom(o: JSONObject) = Sale(
        id = o.reqLong("id"),
        createdAtWall = o.reqLong("createdAtWall"),
        customerName = o.optStringOrNull("customerName"),
        // Old files (v1/v2) have no customerId: the sale reads as a walk-in.
        customerId = o.optLongOrNull("customerId"),
        status = o.reqEnum<SaleStatus>("status"),
        discountMinor = o.reqLong("discountMinor"),
        totalMinor = o.reqLong("totalMinor"),
        idempotencyKey = o.optStringOrNull("idempotencyKey"),
        note = o.optStringOrNull("note"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
    )

    private fun saleItemJson(i: SaleItem) = JSONObject()
        .put("id", i.id)
        .put("saleId", i.saleId)
        .put("productId", i.productId)
        .put("productName", i.productName)
        .put("unitPriceMinor", i.unitPriceMinor)
        .put("unitCostMinor", i.unitCostMinor?.let { it } ?: JSONObject.NULL)
        .put("quantity", i.quantity)
        .put("stockTakenQty", i.stockTakenQty)

    private fun saleItemFrom(o: JSONObject) = SaleItem(
        id = o.reqLong("id"),
        saleId = o.reqLong("saleId"),
        productId = o.reqLong("productId"),
        productName = o.reqString("productName"),
        unitPriceMinor = o.reqLong("unitPriceMinor"),
        unitCostMinor = o.optLongOrNull("unitCostMinor"),
        quantity = o.reqInt("quantity"),
        stockTakenQty = o.optInt("stockTakenQty", 0),
    )

    private fun paymentJson(p: Payment) = JSONObject()
        .put("id", p.id)
        .put("sessionId", p.sessionId?.let { it } ?: JSONObject.NULL)
        .put("saleId", p.saleId?.let { it } ?: JSONObject.NULL)
        .put("amountMinor", p.amountMinor)
        .put("tipMinor", p.tipMinor)
        .put("method", p.method.name)
        .put("paidAtWall", p.paidAtWall)
        .put("reference", p.reference ?: JSONObject.NULL)
        .put("idempotencyKey", p.idempotencyKey)
        .put("operatorId", p.operatorId?.let { it } ?: JSONObject.NULL)
        .put("voidedAtWall", p.voidedAtWall?.let { it } ?: JSONObject.NULL)

    private fun paymentFrom(o: JSONObject) = Payment(
        id = o.reqLong("id"),
        sessionId = o.optLongOrNull("sessionId"),
        saleId = o.optLongOrNull("saleId"),
        amountMinor = o.reqLong("amountMinor"),
        tipMinor = o.reqLong("tipMinor"),
        method = o.reqEnum<PaymentMethod>("method"),
        paidAtWall = o.reqLong("paidAtWall"),
        reference = o.optStringOrNull("reference"),
        idempotencyKey = o.reqString("idempotencyKey"),
        operatorId = o.optLongOrNull("operatorId"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
    )

    private fun expenseJson(e: Expense) = JSONObject()
        .put("id", e.id)
        .put("category", e.category.name)
        .put("amountMinor", e.amountMinor)
        .put("note", e.note ?: JSONObject.NULL)
        .put("spentAtWall", e.spentAtWall)
        .put("operatorId", e.operatorId?.let { it } ?: JSONObject.NULL)
        .put("voidedAtWall", e.voidedAtWall?.let { it } ?: JSONObject.NULL)

    private fun expenseFrom(o: JSONObject) = Expense(
        id = o.reqLong("id"),
        category = o.reqEnum<ExpenseCategory>("category"),
        amountMinor = o.reqLong("amountMinor"),
        note = o.optStringOrNull("note"),
        spentAtWall = o.reqLong("spentAtWall"),
        operatorId = o.optLongOrNull("operatorId"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
    )

    private fun closingJson(c: DailyClosing) = JSONObject()
        .put("id", c.id)
        .put("businessDate", c.businessDate)
        .put("closedAtWall", c.closedAtWall)
        .put("playRevenueMinor", c.playRevenueMinor)
        .put("itemsRevenueMinor", c.itemsRevenueMinor)
        .put("totalSalesMinor", c.totalSalesMinor)
        .put("collectedMinor", c.collectedMinor)
        .put("collectedCashMinor", c.collectedCashMinor)
        .put("expensesMinor", c.expensesMinor)
        .put("outstandingMinor", c.outstandingMinor)
        .put("sessionsCount", c.sessionsCount)
        .put("expectedCashMinor", c.expectedCashMinor)
        .put("actualCashMinor", c.actualCashMinor)
        .put("differenceMinor", c.differenceMinor)
        .put("note", c.note ?: JSONObject.NULL)
        .put("operatorId", c.operatorId?.let { it } ?: JSONObject.NULL)

    private fun closingFrom(o: JSONObject) = DailyClosing(
        id = o.reqLong("id"),
        businessDate = o.reqString("businessDate"),
        closedAtWall = o.reqLong("closedAtWall"),
        playRevenueMinor = o.reqLong("playRevenueMinor"),
        itemsRevenueMinor = o.reqLong("itemsRevenueMinor"),
        totalSalesMinor = o.reqLong("totalSalesMinor"),
        collectedMinor = o.reqLong("collectedMinor"),
        collectedCashMinor = o.reqLong("collectedCashMinor"),
        expensesMinor = o.reqLong("expensesMinor"),
        outstandingMinor = o.reqLong("outstandingMinor"),
        sessionsCount = o.reqInt("sessionsCount"),
        expectedCashMinor = o.reqLong("expectedCashMinor"),
        actualCashMinor = o.reqLong("actualCashMinor"),
        differenceMinor = o.reqLong("differenceMinor"),
        note = o.optStringOrNull("note"),
        operatorId = o.optLongOrNull("operatorId"),
    )

    private fun dayOpeningJson(o: DayOpening) = JSONObject()
        .put("businessDate", o.businessDate)
        .put("openingCashMinor", o.openingCashMinor)
        .put("recordedAtWall", o.recordedAtWall)

    private fun dayOpeningFrom(o: JSONObject) = DayOpening(
        businessDate = o.reqString("businessDate"),
        openingCashMinor = o.reqLong("openingCashMinor"),
        recordedAtWall = o.reqLong("recordedAtWall"),
    )

    /** Operator PIN material is never exported, for the same reason as the shop PIN. */
    private fun operatorJson(op: Operator) = JSONObject()
        .put("id", op.id)
        .put("name", op.name)
        .put("role", op.role.name)
        .put("active", op.active)

    private fun operatorFrom(o: JSONObject) = Operator(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        role = o.reqEnum<Role>("role"),
        // pinHash/pinSalt from a v1 file are stripped and ignored; see settingsFrom.
        pinHash = null,
        pinSalt = null,
        active = o.reqBool("active"),
    )

    private fun auditJson(a: AuditEvent) = JSONObject()
        .put("id", a.id)
        .put("atWall", a.atWall)
        .put("operatorId", a.operatorId?.let { it } ?: JSONObject.NULL)
        .put("action", a.action)
        .put("entityType", a.entityType)
        .put("entityId", a.entityId?.let { it } ?: JSONObject.NULL)
        .put("detail", a.detail ?: JSONObject.NULL)
        .put("actorStaffId", a.actorStaffId?.let { it } ?: JSONObject.NULL)

    private fun auditFrom(o: JSONObject, withActor: Boolean) = AuditEvent(
        id = o.reqLong("id"),
        atWall = o.reqLong("atWall"),
        operatorId = o.optLongOrNull("operatorId"),
        action = o.reqString("action"),
        entityType = o.reqString("entityType"),
        entityId = o.optLongOrNull("entityId"),
        detail = o.optStringOrNull("detail"),
        // Pre-v5 files have no actor attribution; any value a hand-edited old
        // file carries is ignored rather than trusted.
        actorStaffId = if (withActor) o.optLongOrNull("actorStaffId") else null,
    )

    /**
     * Staff identity and role only. Credential material (salt, hash, passcode)
     * is never exported, so a backup file can never be used to sign in as an
     * employee or to brute-force passcodes offline.
     */
    private fun staffJson(s: Staff) = JSONObject()
        .put("id", s.id)
        .put("name", s.name)
        .put("phone", s.phone)
        .put("normalizedPhone", s.normalizedPhone)
        .put("roleId", s.roleId)
        .put("isActive", s.isActive)
        .put("createdAt", s.createdAt)
        .put("updatedAt", s.updatedAt)
        .put("lastSignedInAt", s.lastSignedInAt?.let { it } ?: JSONObject.NULL)
        .put("deactivatedAt", s.deactivatedAt?.let { it } ?: JSONObject.NULL)

    private fun staffFrom(o: JSONObject) = Staff(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        phone = o.reqString("phone"),
        normalizedPhone = o.reqString("normalizedPhone"),
        roleId = o.reqLong("roleId"),
        // No credential: the owner must reset the passcode (or recover the
        // owner account with the shared PIN) before this account can sign in.
        credentialSalt = ByteArray(0),
        credentialHash = ByteArray(0),
        credentialVersion = CredentialService.NO_CREDENTIAL_VERSION,
        isActive = o.reqBool("isActive"),
        createdAt = o.reqLong("createdAt"),
        updatedAt = o.reqLong("updatedAt"),
        lastSignedInAt = o.optLongOrNull("lastSignedInAt"),
        deactivatedAt = o.optLongOrNull("deactivatedAt"),
    )

    private fun roleJson(r: StaffRole) = JSONObject()
        .put("id", r.id)
        .put("name", r.name)
        .put("roleType", r.roleType)
        .put("isSystemRole", r.isSystemRole)
        .put("createdAt", r.createdAt)
        .put("updatedAt", r.updatedAt)

    private fun roleFrom(o: JSONObject) = StaffRole(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        roleType = o.reqString("roleType"),
        isSystemRole = o.reqBool("isSystemRole"),
        createdAt = o.reqLong("createdAt"),
        updatedAt = o.reqLong("updatedAt"),
    )

    private fun rolePermissionJson(p: RolePermission) = JSONObject()
        .put("roleId", p.roleId)
        .put("permissionId", p.permissionId)
        .put("isGranted", p.isGranted)

    private fun rolePermissionFrom(o: JSONObject) = RolePermission(
        roleId = o.reqLong("roleId"),
        permissionId = o.reqString("permissionId"),
        isGranted = o.reqBool("isGranted"),
    )

    private fun staffPermissionOverrideJson(p: StaffPermissionOverride) = JSONObject()
        .put("staffId", p.staffId)
        .put("permissionId", p.permissionId)
        .put("isGranted", p.isGranted)

    private fun staffPermissionOverrideFrom(o: JSONObject) = StaffPermissionOverride(
        staffId = o.reqLong("staffId"),
        permissionId = o.reqString("permissionId"),
        isGranted = o.reqBool("isGranted"),
    )
}
