package com.deeper.gamedesk.data.sync

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.DailyClosing
import com.deeper.gamedesk.data.db.DayOpening
import com.deeper.gamedesk.data.db.Expense
import com.deeper.gamedesk.data.db.ExpenseCategory
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.Operator
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Role
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.SaleStatus
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.data.db.SessionItem
import com.deeper.gamedesk.data.db.SessionPause
import com.deeper.gamedesk.data.db.Staff
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPayment
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.data.db.SupplierPurchaseItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full-snapshot serialization, validation and atomic application.
 *
 * Allowlist (by construction — a future table does not sync until it is
 * added here explicitly): stations, products, customers, suppliers,
 * supplier_purchases, supplier_purchase_items, supplier_payments, sessions,
 * session_pauses, session_items, sales, sale_items, payments, expenses,
 * daily_closings, audit_events, operators (identity only, PIN material
 * stripped), staff (sanitized identity only, never credentials).
 *
 * Never synced, device-local: shop_settings, roles, role_permissions,
 * staff_permission_overrides, staff_sessions, sync_state, sync_peer.
 * Overrides and staff sessions that still reference surviving staff are
 * preserved across an apply; they are local authorization state, not data.
 *
 * Primary keys and foreign keys are preserved exactly. Nothing is merged,
 * summed or recalculated: the primary's rows replace the mirror's rows.
 */
object SnapshotCodec {

    val ALLOWLIST = listOf(
        "stations", "products", "customers", "suppliers", "supplier_purchases",
        "supplier_purchase_items", "supplier_payments", "sessions", "session_pauses",
        "session_items", "sales", "sale_items", "payments", "expenses",
        "daily_closings", "day_openings", "audit_events", "operators", "staff",
    )

    val EXCLUDED = listOf(
        "shop_settings", "roles", "role_permissions", "staff_permission_overrides",
        "staff_sessions", "sync_state", "sync_peer",
    )

    /** Parsed, validated snapshot rows ready to apply. */
    class SnapshotData(
        val stations: List<Station>,
        val products: List<Product>,
        val customers: List<Customer>,
        val suppliers: List<Supplier>,
        val supplierPurchases: List<SupplierPurchase>,
        val supplierPurchaseItems: List<SupplierPurchaseItem>,
        val supplierPayments: List<SupplierPayment>,
        val sessions: List<Session>,
        val sessionPauses: List<SessionPause>,
        val sessionItems: List<SessionItem>,
        val sales: List<Sale>,
        val saleItems: List<SaleItem>,
        val payments: List<Payment>,
        val expenses: List<Expense>,
        val dailyClosings: List<DailyClosing>,
        val auditEvents: List<AuditEvent>,
        val operators: List<Operator>,
        val staff: List<Staff>,
        val dayOpenings: List<DayOpening>,
    )

    enum class GenerationDecision { APPLY, NO_OP, REJECT_OLDER, INTEGRITY_CONFLICT }

    /**
     * Idempotency rules: same generation + same hash is a no-op; lower
     * generation is rejected; same generation with a different hash is an
     * integrity conflict; higher generation applies.
     */
    fun generationDecision(
        currentGeneration: Long,
        currentHash: String?,
        incomingGeneration: Long,
        incomingHash: String,
    ): GenerationDecision = when {
        incomingGeneration < currentGeneration -> GenerationDecision.REJECT_OLDER
        incomingGeneration == currentGeneration && currentHash == incomingHash ->
            GenerationDecision.NO_OP
        incomingGeneration == currentGeneration -> GenerationDecision.INTEGRITY_CONFLICT
        else -> GenerationDecision.APPLY
    }

    // ---- generation (primary side) ------------------------------------------

    /** Reads the allowlisted tables into the canonical tables payload. */
    suspend fun readTables(db: GameDeskDatabase): JSONObject {
        val dao = db.backupDao()
        return JSONObject()
            .put("stations", JSONArray(dao.allStations().sortedBy { it.id }.map(::stationJson)))
            .put("products", JSONArray(dao.allProducts().sortedBy { it.id }.map(::productJson)))
            .put("customers", JSONArray(dao.allCustomers().sortedBy { it.id }.map(::customerJson)))
            .put("suppliers", JSONArray(dao.allSuppliers().sortedBy { it.id }.map(::supplierJson)))
            .put(
                "supplier_purchases",
                JSONArray(dao.allSupplierPurchases().sortedBy { it.id }.map(::supplierPurchaseJson)),
            )
            .put(
                "supplier_purchase_items",
                JSONArray(dao.allSupplierPurchaseItems().sortedBy { it.id }.map(::supplierPurchaseItemJson)),
            )
            .put(
                "supplier_payments",
                JSONArray(dao.allSupplierPayments().sortedBy { it.id }.map(::supplierPaymentJson)),
            )
            .put("sessions", JSONArray(dao.allSessions().sortedBy { it.id }.map(::sessionJson)))
            .put(
                "session_pauses",
                JSONArray(dao.allSessionPauses().sortedBy { it.id }.map(::sessionPauseJson)),
            )
            .put(
                "session_items",
                JSONArray(dao.allSessionItems().sortedBy { it.id }.map(::sessionItemJson)),
            )
            .put("sales", JSONArray(dao.allSales().sortedBy { it.id }.map(::saleJson)))
            .put("sale_items", JSONArray(dao.allSaleItems().sortedBy { it.id }.map(::saleItemJson)))
            .put("payments", JSONArray(dao.allPayments().sortedBy { it.id }.map(::paymentJson)))
            .put("expenses", JSONArray(dao.allExpenses().sortedBy { it.id }.map(::expenseJson)))
            .put(
                "daily_closings",
                JSONArray(dao.allDailyClosings().sortedBy { it.id }.map(::dailyClosingJson)),
            )
            .put(
                "day_openings",
                JSONArray(dao.allDayOpenings().sortedBy { it.businessDate }.map(::dayOpeningJson)),
            )
            .put(
                "audit_events",
                JSONArray(dao.allAuditEvents().sortedBy { it.id }.map(::auditEventJson)),
            )
            .put("operators", JSONArray(dao.allOperators().sortedBy { it.id }.map(::operatorJson)))
            .put("staff", JSONArray(dao.allStaff().sortedBy { it.id }.map(::staffJson)))
    }

    /** SHA-256 of the canonical tables payload: the snapshot integrity hash. */
    fun snapshotHash(tables: JSONObject): String =
        SyncCrypto.sha256Hex(SyncCrypto.canonicalJson(tables).toByteArray(Charsets.UTF_8))

    /**
     * Hash used only for mirror divergence detection. Excludes audit_events
     * (the mirror appends its own operational sync events) and staff
     * lastSignedInAt (mirror sign-ins update it), so neither looks like a
     * business-data change. Everything else must match the last applied
     * snapshot exactly.
     */
    fun divergenceHash(tables: JSONObject): String {
        val copy = JSONObject(tables.toString())
        copy.remove("audit_events")
        val staff = copy.optJSONArray("staff")
        if (staff != null) {
            for (i in 0 until staff.length()) {
                staff.optJSONObject(i)?.remove("lastSignedInAt")
            }
        }
        return snapshotHash(copy)
    }

    suspend fun currentDivergenceHash(db: GameDeskDatabase): String =
        divergenceHash(readTables(db))

    /**
     * True when every allowlisted business table is empty (a fresh mirror).
     * audit_events is excluded, exactly as in [divergenceHash]: pairing
     * appends a SYNC_PAIRED operational event before the first sync, and
     * that must not make an uninitialised mirror look diverged. Any real
     * pre-existing business row still counts, so first sync over existing
     * data still requires explicit overwrite confirmation.
     */
    suspend fun isEmpty(db: GameDeskDatabase): Boolean {
        val tables = readTables(db)
        return ALLOWLIST.filter { it != "audit_events" }
            .all { (tables.optJSONArray(it)?.length() ?: 0) == 0 }
    }

    // ---- validation + parsing (mirror side) ---------------------------------

    /**
     * Parses and fully validates a tables payload before anything touches
     * the database: every allowlisted section present, no excluded section,
     * unique positive ids, foreign keys resolvable inside the snapshot,
     * enum names valid, no credential material anywhere.
     */
    fun parseTables(tables: JSONObject): SnapshotData {
        for (excluded in EXCLUDED) {
            if (tables.has(excluded)) {
                throw SyncException(SyncError.INTEGRITY, "snapshot contains local table $excluded")
            }
        }
        fun section(name: String): JSONArray = tables.optJSONArray(name)
            ?: throw SyncException(SyncError.INTEGRITY, "snapshot missing section $name")

        val stations = section("stations").objects().map(::parseStation)
        val products = section("products").objects().map(::parseProduct)
        val customers = section("customers").objects().map(::parseCustomer)
        val suppliers = section("suppliers").objects().map(::parseSupplier)
        val supplierPurchases = section("supplier_purchases").objects().map(::parseSupplierPurchase)
        val supplierPurchaseItems =
            section("supplier_purchase_items").objects().map(::parseSupplierPurchaseItem)
        val supplierPayments = section("supplier_payments").objects().map(::parseSupplierPayment)
        val sessions = section("sessions").objects().map(::parseSession)
        val sessionPauses = section("session_pauses").objects().map(::parseSessionPause)
        val sessionItems = section("session_items").objects().map(::parseSessionItem)
        val sales = section("sales").objects().map(::parseSale)
        val saleItems = section("sale_items").objects().map(::parseSaleItem)
        val payments = section("payments").objects().map(::parsePayment)
        val expenses = section("expenses").objects().map(::parseExpense)
        val dailyClosings = section("daily_closings").objects().map(::parseDailyClosing)
        val dayOpenings = section("day_openings").objects().map(::parseDayOpening)
        val auditEvents = section("audit_events").objects().map(::parseAuditEvent)
        val operators = section("operators").objects().map(::parseOperator)
        val staff = section("staff").objects().map(::parseStaff)

        fun <T> uniqueIds(name: String, rows: List<T>, id: (T) -> Long): Set<Long> {
            val ids = rows.map(id)
            if (ids.any { it <= 0 } || ids.toSet().size != ids.size) {
                throw SyncException(SyncError.INTEGRITY, "duplicate or invalid ids in $name")
            }
            return ids.toSet()
        }
        val stationIds = uniqueIds("stations", stations) { it.id }
        val productIds = uniqueIds("products", products) { it.id }
        uniqueIds("customers", customers) { it.id }
        val supplierIds = uniqueIds("suppliers", suppliers) { it.id }
        val purchaseIds = uniqueIds("supplier_purchases", supplierPurchases) { it.id }
        uniqueIds("supplier_purchase_items", supplierPurchaseItems) { it.id }
        uniqueIds("supplier_payments", supplierPayments) { it.id }
        val sessionIds = uniqueIds("sessions", sessions) { it.id }
        uniqueIds("session_pauses", sessionPauses) { it.id }
        uniqueIds("session_items", sessionItems) { it.id }
        val saleIds = uniqueIds("sales", sales) { it.id }
        uniqueIds("sale_items", saleItems) { it.id }
        uniqueIds("payments", payments) { it.id }
        uniqueIds("expenses", expenses) { it.id }
        uniqueIds("daily_closings", dailyClosings) { it.id }
        uniqueIds("audit_events", auditEvents) { it.id }
        uniqueIds("operators", operators) { it.id }
        uniqueIds("staff", staff) { it.id }
        if (staff.map { it.normalizedPhone }.toSet().size != staff.size) {
            throw SyncException(SyncError.INTEGRITY, "duplicate staff phone in snapshot")
        }
        if (dailyClosings.map { it.businessDate }.toSet().size != dailyClosings.size) {
            throw SyncException(SyncError.INTEGRITY, "duplicate closing date in snapshot")
        }

        fun requireRef(ok: Boolean, what: String) {
            if (!ok) throw SyncException(SyncError.INTEGRITY, "unresolved reference: $what")
        }
        sessions.forEach { requireRef(it.stationId in stationIds, "session station") }
        sessionPauses.forEach { requireRef(it.sessionId in sessionIds, "pause session") }
        sessionItems.forEach {
            requireRef(it.sessionId in sessionIds, "session item session")
            requireRef(it.productId in productIds, "session item product")
        }
        saleItems.forEach {
            requireRef(it.saleId in saleIds, "sale item sale")
            requireRef(it.productId in productIds, "sale item product")
        }
        payments.forEach {
            requireRef(it.sessionId == null || it.sessionId in sessionIds, "payment session")
            requireRef(it.saleId == null || it.saleId in saleIds, "payment sale")
        }
        supplierPurchases.forEach { requireRef(it.supplierId in supplierIds, "purchase supplier") }
        supplierPurchaseItems.forEach {
            requireRef(it.purchaseId in purchaseIds, "purchase item purchase")
            requireRef(it.productId == null || it.productId in productIds, "purchase item product")
        }
        supplierPayments.forEach {
            requireRef(it.supplierId in supplierIds, "supplier payment supplier")
            requireRef(it.purchaseId == null || it.purchaseId in purchaseIds, "supplier payment purchase")
        }
        staff.forEach { requireRef(it.roleId in 1L..3L, "staff role") }

        return SnapshotData(
            stations, products, customers, suppliers, supplierPurchases,
            supplierPurchaseItems, supplierPayments, sessions, sessionPauses,
            sessionItems, sales, saleItems, payments, expenses, dailyClosings,
            auditEvents, operators, staff, dayOpenings,
        )
    }

    // ---- atomic application ---------------------------------------------------

    /**
     * Replaces the allowlisted tables with [data] in one Room transaction
     * and records the applied generation/hash/timestamp in the same
     * transaction, so success is never reported before commit. Device-local
     * tables are preserved; staff permission overrides and staff sessions
     * referencing surviving staff are carried over.
     */
    suspend fun applySnapshot(
        db: GameDeskDatabase,
        data: SnapshotData,
        generation: Long,
        divergenceHash: String,
        nowWall: Long,
        peerDeviceId: String,
    ) {
        val dao = db.backupDao()
        db.withTransaction {
            val survivingStaff = data.staff.map { it.id }.toSet()
            val keptOverrides = db.staffPermissionOverrideDao().all()
                .filter { it.staffId in survivingStaff }
            val keptSessions = db.staffSessionDao().all()
                .filter { it.staffId in survivingStaff }

            // Children before parents so foreign keys never block the wipe.
            dao.deletePayments()
            dao.deleteSessionItems()
            dao.deleteSessionPauses()
            dao.deleteSaleItems()
            dao.deleteSales()
            dao.deleteSessions()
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
            dao.deleteCustomers()
            dao.deleteOperators()
            dao.deleteStaffSessions()
            dao.deleteStaffPermissionOverrides()
            dao.deleteStaff()

            if (data.stations.isNotEmpty()) dao.insertStations(data.stations)
            if (data.products.isNotEmpty()) dao.insertProducts(data.products)
            if (data.customers.isNotEmpty()) dao.insertCustomers(data.customers)
            if (data.suppliers.isNotEmpty()) dao.insertSuppliers(data.suppliers)
            if (data.supplierPurchases.isNotEmpty()) {
                dao.insertSupplierPurchases(data.supplierPurchases)
            }
            if (data.supplierPurchaseItems.isNotEmpty()) {
                dao.insertSupplierPurchaseItems(data.supplierPurchaseItems)
            }
            if (data.supplierPayments.isNotEmpty()) {
                dao.insertSupplierPayments(data.supplierPayments)
            }
            if (data.sessions.isNotEmpty()) dao.insertSessions(data.sessions)
            if (data.sessionPauses.isNotEmpty()) dao.insertSessionPauses(data.sessionPauses)
            if (data.sessionItems.isNotEmpty()) dao.insertSessionItems(data.sessionItems)
            if (data.sales.isNotEmpty()) dao.insertSales(data.sales)
            if (data.saleItems.isNotEmpty()) dao.insertSaleItems(data.saleItems)
            if (data.payments.isNotEmpty()) dao.insertPayments(data.payments)
            if (data.expenses.isNotEmpty()) dao.insertExpenses(data.expenses)
            if (data.dailyClosings.isNotEmpty()) dao.insertDailyClosings(data.dailyClosings)
            if (data.dayOpenings.isNotEmpty()) dao.insertDayOpenings(data.dayOpenings)
            if (data.operators.isNotEmpty()) dao.insertOperators(data.operators)
            if (data.staff.isNotEmpty()) dao.insertStaff(data.staff)
            if (data.auditEvents.isNotEmpty()) dao.insertAuditEvents(data.auditEvents)
            if (keptOverrides.isNotEmpty()) dao.insertStaffPermissionOverrides(keptOverrides)
            if (keptSessions.isNotEmpty()) db.staffSessionDao().insertAll(keptSessions)

            val state = db.syncStateDao().get()
                ?: throw SyncException(SyncError.UNAUTHORIZED, "sync not configured")
            db.syncStateDao().update(
                state.copy(
                    generation = generation,
                    lastSuccessfulSyncAt = nowWall,
                    lastSnapshotHash = divergenceHash,
                ),
            )
            db.syncPeerDao().get(peerDeviceId)?.let { peer ->
                db.syncPeerDao().update(
                    peer.copy(
                        lastSuccessfulSyncAt = nowWall,
                        lastReceivedGeneration = generation,
                    ),
                )
            }
        }
    }

    // ---- row -> JSON ----------------------------------------------------------

    private fun stationJson(s: Station) = JSONObject()
        .put("id", s.id).put("number", s.number).put("name", s.name)
        .put("type", s.type.name).put("hourlyRateMinor", s.hourlyRateMinor)
        .putNullable("roundingPolicy", s.roundingPolicy?.name)
        .putNullable("minimumChargeMinor", s.minimumChargeMinor)
        .put("status", s.status.name).put("archived", s.archived)
        .putNullable("activeSessionId", s.activeSessionId)
        .put("createdAtWall", s.createdAtWall)

    private fun productJson(p: Product) = JSONObject()
        .put("id", p.id).put("name", p.name).put("category", p.category)
        .put("priceMinor", p.priceMinor).putNullable("costMinor", p.costMinor)
        .put("stockQty", p.stockQty).put("lowStockThreshold", p.lowStockThreshold)
        .put("trackStock", p.trackStock).put("active", p.active)

    private fun customerJson(c: Customer) = JSONObject()
        .put("id", c.id).put("name", c.name).putNullable("phone", c.phone)
        .putNullable("note", c.note).put("points", c.points)
        .put("active", c.active).put("createdAtWall", c.createdAtWall)

    private fun supplierJson(s: Supplier) = JSONObject()
        .put("id", s.id).put("name", s.name).putNullable("phone", s.phone)
        .putNullable("address", s.address).putNullable("notes", s.notes)
        .put("isArchived", s.isArchived).put("createdAt", s.createdAt)
        .put("updatedAt", s.updatedAt)

    private fun supplierPurchaseJson(p: SupplierPurchase) = JSONObject()
        .put("id", p.id).put("supplierId", p.supplierId)
        .put("totalAmount", p.totalAmount).put("paidAmount", p.paidAmount)
        .put("purchaseDate", p.purchaseDate).putNullable("notes", p.notes)
        .put("createdAt", p.createdAt)

    private fun supplierPurchaseItemJson(i: SupplierPurchaseItem) = JSONObject()
        .put("id", i.id).put("purchaseId", i.purchaseId)
        .putNullable("productId", i.productId).put("productName", i.productName)
        .put("quantity", i.quantity).put("unitCost", i.unitCost)
        .put("lineTotal", i.lineTotal)

    private fun supplierPaymentJson(p: SupplierPayment) = JSONObject()
        .put("id", p.id).put("supplierId", p.supplierId)
        .putNullable("purchaseId", p.purchaseId).put("amount", p.amount)
        .put("paymentMethod", p.paymentMethod).put("paymentDate", p.paymentDate)
        .putNullable("notes", p.notes).put("createdAt", p.createdAt)

    private fun sessionJson(s: Session) = JSONObject()
        .put("id", s.id).put("stationId", s.stationId)
        .putNullable("customerName", s.customerName)
        .putNullable("customerId", s.customerId)
        .put("status", s.status.name).put("hourlyRateMinor", s.hourlyRateMinor)
        .put("roundingPolicy", s.roundingPolicy.name)
        .put("minimumChargeMinor", s.minimumChargeMinor)
        .putNullable("plannedMillis", s.plannedMillis).put("autoStop", s.autoStop)
        .put("startedAtWall", s.startedAtWall)
        .put("accumulatedMillis", s.accumulatedMillis)
        .putNullable("runningSinceWall", s.runningSinceWall)
        .putNullable("runningSinceElapsed", s.runningSinceElapsed)
        .putNullable("runningSinceBootId", s.runningSinceBootId)
        .putNullable("endedAtWall", s.endedAtWall)
        .putNullable("playChargeMinor", s.playChargeMinor)
        .put("discountMinor", s.discountMinor)
        .putNullable("totalMinor", s.totalMinor).putNullable("note", s.note)

    private fun sessionPauseJson(p: SessionPause) = JSONObject()
        .put("id", p.id).put("sessionId", p.sessionId)
        .put("pausedAtWall", p.pausedAtWall)
        .putNullable("resumedAtWall", p.resumedAtWall)

    private fun sessionItemJson(i: SessionItem) = JSONObject()
        .put("id", i.id).put("sessionId", i.sessionId).put("productId", i.productId)
        .put("productName", i.productName).put("unitPriceMinor", i.unitPriceMinor)
        .putNullable("unitCostMinor", i.unitCostMinor).put("quantity", i.quantity)
        .put("addedAtWall", i.addedAtWall).putNullable("voidedAtWall", i.voidedAtWall)
        .put("stockTakenQty", i.stockTakenQty)

    private fun saleJson(s: Sale) = JSONObject()
        .put("id", s.id).put("createdAtWall", s.createdAtWall)
        .putNullable("customerName", s.customerName)
        .putNullable("customerId", s.customerId).put("status", s.status.name)
        .put("discountMinor", s.discountMinor).put("totalMinor", s.totalMinor)
        .putNullable("note", s.note).putNullable("voidedAtWall", s.voidedAtWall)
        .putNullable("idempotencyKey", s.idempotencyKey)

    private fun saleItemJson(i: SaleItem) = JSONObject()
        .put("id", i.id).put("saleId", i.saleId).put("productId", i.productId)
        .put("productName", i.productName).put("unitPriceMinor", i.unitPriceMinor)
        .putNullable("unitCostMinor", i.unitCostMinor).put("quantity", i.quantity)
        .put("stockTakenQty", i.stockTakenQty)

    private fun paymentJson(p: Payment) = JSONObject()
        .put("id", p.id).putNullable("sessionId", p.sessionId)
        .putNullable("saleId", p.saleId).put("amountMinor", p.amountMinor)
        .put("tipMinor", p.tipMinor).put("method", p.method.name)
        .put("paidAtWall", p.paidAtWall).putNullable("reference", p.reference)
        .put("idempotencyKey", p.idempotencyKey)
        .putNullable("operatorId", p.operatorId)
        .putNullable("voidedAtWall", p.voidedAtWall)

    private fun expenseJson(e: Expense) = JSONObject()
        .put("id", e.id).put("category", e.category.name)
        .put("amountMinor", e.amountMinor).putNullable("note", e.note)
        .put("spentAtWall", e.spentAtWall).putNullable("operatorId", e.operatorId)
        .putNullable("voidedAtWall", e.voidedAtWall)

    private fun dayOpeningJson(o: DayOpening) = JSONObject()
        .put("businessDate", o.businessDate)
        .put("openingCashMinor", o.openingCashMinor)
        .put("recordedAtWall", o.recordedAtWall)

    private fun dailyClosingJson(c: DailyClosing) = JSONObject()
        .put("id", c.id).put("businessDate", c.businessDate)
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
        .put("openingCashMinor", c.openingCashMinor)
        .putNullable("note", c.note).putNullable("operatorId", c.operatorId)

    private fun auditEventJson(e: AuditEvent) = JSONObject()
        .put("id", e.id).put("atWall", e.atWall)
        .putNullable("operatorId", e.operatorId).put("action", e.action)
        .put("entityType", e.entityType).putNullable("entityId", e.entityId)
        .putNullable("detail", e.detail).putNullable("actorStaffId", e.actorStaffId)

    /** Identity only: operator PIN material never leaves the primary. */
    private fun operatorJson(o: Operator) = JSONObject()
        .put("id", o.id).put("name", o.name).put("role", o.role.name)
        .put("active", o.active)

    /** Sanitized identity only: no credential material, ever. */
    private fun staffJson(s: Staff) = JSONObject()
        .put("id", s.id).put("name", s.name).put("phone", s.phone)
        .put("normalizedPhone", s.normalizedPhone).put("roleId", s.roleId)
        .put("isActive", s.isActive).put("createdAt", s.createdAt)
        .put("updatedAt", s.updatedAt)
        .putNullable("lastSignedInAt", s.lastSignedInAt)
        .putNullable("deactivatedAt", s.deactivatedAt)

    // ---- JSON -> row ----------------------------------------------------------

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { i ->
        optJSONObject(i) ?: throw SyncException(SyncError.INTEGRITY, "row is not an object")
    }

    private fun JSONObject.reqLong(name: String): Long =
        if (has(name) && !isNull(name)) getLong(name)
        else throw SyncException(SyncError.INTEGRITY, "missing $name")

    private fun JSONObject.optLongOrNull(name: String): Long? =
        if (has(name) && !isNull(name)) getLong(name) else null

    private fun JSONObject.reqInt(name: String): Int =
        if (has(name) && !isNull(name)) getInt(name)
        else throw SyncException(SyncError.INTEGRITY, "missing $name")

    private fun JSONObject.reqString(name: String): String =
        if (has(name) && !isNull(name)) getString(name)
        else throw SyncException(SyncError.INTEGRITY, "missing $name")

    private fun JSONObject.optStringOrNull(name: String): String? =
        if (has(name) && !isNull(name)) getString(name) else null

    private fun JSONObject.reqBoolean(name: String): Boolean =
        if (has(name) && !isNull(name)) getBoolean(name)
        else throw SyncException(SyncError.INTEGRITY, "missing $name")

    private inline fun <reified T : Enum<T>> JSONObject.reqEnum(name: String): T {
        val raw = reqString(name)
        return enumValues<T>().firstOrNull { it.name == raw }
            ?: throw SyncException(SyncError.INTEGRITY, "bad $name value")
    }

    private fun JSONObject.putNullable(name: String, value: Any?): JSONObject =
        put(name, value ?: JSONObject.NULL)

    private fun parseStation(o: JSONObject) = Station(
        id = o.reqLong("id"), number = o.reqInt("number"), name = o.reqString("name"),
        type = o.reqEnum<StationType>("type"),
        hourlyRateMinor = o.reqLong("hourlyRateMinor"),
        roundingPolicy = o.optStringOrNull("roundingPolicy")?.let { raw ->
            RoundingPolicy.entries.firstOrNull { it.name == raw }
                ?: throw SyncException(SyncError.INTEGRITY, "bad roundingPolicy")
        },
        minimumChargeMinor = o.optLongOrNull("minimumChargeMinor"),
        status = o.reqEnum<StationStatus>("status"),
        archived = o.reqBoolean("archived"),
        activeSessionId = o.optLongOrNull("activeSessionId"),
        createdAtWall = o.reqLong("createdAtWall"),
    )

    private fun parseProduct(o: JSONObject) = Product(
        id = o.reqLong("id"), name = o.reqString("name"),
        category = o.reqString("category"), priceMinor = o.reqLong("priceMinor"),
        costMinor = o.optLongOrNull("costMinor"), stockQty = o.reqInt("stockQty"),
        lowStockThreshold = o.reqInt("lowStockThreshold"),
        trackStock = o.reqBoolean("trackStock"), active = o.reqBoolean("active"),
    )

    private fun parseCustomer(o: JSONObject) = Customer(
        id = o.reqLong("id"), name = o.reqString("name"),
        phone = o.optStringOrNull("phone"), note = o.optStringOrNull("note"),
        points = o.reqInt("points"), active = o.reqBoolean("active"),
        createdAtWall = o.reqLong("createdAtWall"),
    )

    private fun parseSupplier(o: JSONObject) = Supplier(
        id = o.reqLong("id"), name = o.reqString("name"),
        phone = o.optStringOrNull("phone"), address = o.optStringOrNull("address"),
        notes = o.optStringOrNull("notes"), isArchived = o.reqBoolean("isArchived"),
        createdAt = o.reqLong("createdAt"), updatedAt = o.reqLong("updatedAt"),
    )

    private fun parseSupplierPurchase(o: JSONObject) = SupplierPurchase(
        id = o.reqLong("id"), supplierId = o.reqLong("supplierId"),
        totalAmount = o.reqLong("totalAmount"), paidAmount = o.reqLong("paidAmount"),
        purchaseDate = o.reqLong("purchaseDate"), notes = o.optStringOrNull("notes"),
        createdAt = o.reqLong("createdAt"),
    )

    private fun parseSupplierPurchaseItem(o: JSONObject) = SupplierPurchaseItem(
        id = o.reqLong("id"), purchaseId = o.reqLong("purchaseId"),
        productId = o.optLongOrNull("productId"),
        productName = o.reqString("productName"), quantity = o.reqInt("quantity"),
        unitCost = o.reqLong("unitCost"), lineTotal = o.reqLong("lineTotal"),
    )

    private fun parseSupplierPayment(o: JSONObject) = SupplierPayment(
        id = o.reqLong("id"), supplierId = o.reqLong("supplierId"),
        purchaseId = o.optLongOrNull("purchaseId"), amount = o.reqLong("amount"),
        paymentMethod = o.reqString("paymentMethod").also { raw ->
            if (PaymentMethod.entries.none { it.name == raw }) {
                throw SyncException(SyncError.INTEGRITY, "bad paymentMethod")
            }
        },
        paymentDate = o.reqLong("paymentDate"), notes = o.optStringOrNull("notes"),
        createdAt = o.reqLong("createdAt"),
    )

    private fun parseSession(o: JSONObject) = Session(
        id = o.reqLong("id"), stationId = o.reqLong("stationId"),
        customerName = o.optStringOrNull("customerName"),
        customerId = o.optLongOrNull("customerId"),
        status = o.reqEnum<SessionStatus>("status"),
        hourlyRateMinor = o.reqLong("hourlyRateMinor"),
        roundingPolicy = o.reqEnum<RoundingPolicy>("roundingPolicy"),
        minimumChargeMinor = o.reqLong("minimumChargeMinor"),
        plannedMillis = o.optLongOrNull("plannedMillis"),
        autoStop = o.reqBoolean("autoStop"),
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

    private fun parseSessionPause(o: JSONObject) = SessionPause(
        id = o.reqLong("id"), sessionId = o.reqLong("sessionId"),
        pausedAtWall = o.reqLong("pausedAtWall"),
        resumedAtWall = o.optLongOrNull("resumedAtWall"),
    )

    private fun parseSessionItem(o: JSONObject) = SessionItem(
        id = o.reqLong("id"), sessionId = o.reqLong("sessionId"),
        productId = o.reqLong("productId"), productName = o.reqString("productName"),
        unitPriceMinor = o.reqLong("unitPriceMinor"),
        unitCostMinor = o.optLongOrNull("unitCostMinor"),
        quantity = o.reqInt("quantity"), addedAtWall = o.reqLong("addedAtWall"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
        stockTakenQty = o.reqInt("stockTakenQty"),
    )

    private fun parseSale(o: JSONObject) = Sale(
        id = o.reqLong("id"), createdAtWall = o.reqLong("createdAtWall"),
        customerName = o.optStringOrNull("customerName"),
        customerId = o.optLongOrNull("customerId"),
        status = o.reqEnum<SaleStatus>("status"),
        discountMinor = o.reqLong("discountMinor"),
        totalMinor = o.reqLong("totalMinor"), note = o.optStringOrNull("note"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
        idempotencyKey = o.optStringOrNull("idempotencyKey"),
    )

    private fun parseSaleItem(o: JSONObject) = SaleItem(
        id = o.reqLong("id"), saleId = o.reqLong("saleId"),
        productId = o.reqLong("productId"), productName = o.reqString("productName"),
        unitPriceMinor = o.reqLong("unitPriceMinor"),
        unitCostMinor = o.optLongOrNull("unitCostMinor"),
        quantity = o.reqInt("quantity"), stockTakenQty = o.reqInt("stockTakenQty"),
    )

    private fun parsePayment(o: JSONObject) = Payment(
        id = o.reqLong("id"), sessionId = o.optLongOrNull("sessionId"),
        saleId = o.optLongOrNull("saleId"), amountMinor = o.reqLong("amountMinor"),
        tipMinor = o.reqLong("tipMinor"), method = o.reqEnum<PaymentMethod>("method"),
        paidAtWall = o.reqLong("paidAtWall"),
        reference = o.optStringOrNull("reference"),
        idempotencyKey = o.reqString("idempotencyKey"),
        operatorId = o.optLongOrNull("operatorId"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
    )

    private fun parseExpense(o: JSONObject) = Expense(
        id = o.reqLong("id"), category = o.reqEnum<ExpenseCategory>("category"),
        amountMinor = o.reqLong("amountMinor"), note = o.optStringOrNull("note"),
        spentAtWall = o.reqLong("spentAtWall"),
        operatorId = o.optLongOrNull("operatorId"),
        voidedAtWall = o.optLongOrNull("voidedAtWall"),
    )

    private fun parseDayOpening(o: JSONObject) = DayOpening(
        businessDate = o.reqString("businessDate"),
        openingCashMinor = o.reqLong("openingCashMinor"),
        recordedAtWall = o.reqLong("recordedAtWall"),
    )

    private fun parseDailyClosing(o: JSONObject) = DailyClosing(
        id = o.reqLong("id"), businessDate = o.reqString("businessDate"),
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
        note = o.optStringOrNull("note"), operatorId = o.optLongOrNull("operatorId"),
        openingCashMinor = o.optLongOrNull("openingCashMinor") ?: 0L,
    )

    private fun parseAuditEvent(o: JSONObject) = AuditEvent(
        id = o.reqLong("id"), atWall = o.reqLong("atWall"),
        operatorId = o.optLongOrNull("operatorId"), action = o.reqString("action"),
        entityType = o.reqString("entityType"),
        entityId = o.optLongOrNull("entityId"), detail = o.optStringOrNull("detail"),
        actorStaffId = o.optLongOrNull("actorStaffId"),
    )

    private fun parseOperator(o: JSONObject): Operator {
        if (o.has("pinHash") || o.has("pinSalt")) {
            throw SyncException(SyncError.INTEGRITY, "operator secret in snapshot")
        }
        return Operator(
            id = o.reqLong("id"), name = o.reqString("name"),
            role = o.reqEnum<Role>("role"), pinHash = null, pinSalt = null,
            active = o.reqBoolean("active"),
        )
    }

    private fun parseStaff(o: JSONObject): Staff {
        if (o.has("credentialSalt") || o.has("credentialHash") || o.has("credentialVersion")) {
            throw SyncException(SyncError.INTEGRITY, "staff credential in snapshot")
        }
        return Staff(
            id = o.reqLong("id"), name = o.reqString("name"),
            phone = o.reqString("phone"),
            normalizedPhone = o.reqString("normalizedPhone"),
            roleId = o.reqLong("roleId"),
            // Credential-less on the mirror, exactly like a backup restore:
            // sign-in rejects version 0 until the owner resets the passcode
            // on the primary and the identity syncs again.
            credentialSalt = ByteArray(0), credentialHash = ByteArray(0),
            credentialVersion = 0,
            isActive = o.reqBoolean("isActive"),
            createdAt = o.reqLong("createdAt"), updatedAt = o.reqLong("updatedAt"),
            lastSignedInAt = o.optLongOrNull("lastSignedInAt"),
            deactivatedAt = o.optLongOrNull("deactivatedAt"),
        )
    }
}

