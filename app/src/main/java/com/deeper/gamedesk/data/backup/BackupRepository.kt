package com.deeper.gamedesk.data.backup

import androidx.room.withTransaction
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.AuditEvent
import com.deeper.gamedesk.data.db.DailyClosing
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
import com.deeper.gamedesk.data.db.ShopSettings
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.data.repo.FailReason
import com.deeper.gamedesk.data.repo.Outcome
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

private const val FORMAT_VERSION = 1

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
 * the complete document (structure, types, enums, and that every reference points at a row in
 * the same file) before anything is deleted, then wipes and re-inserts in ONE transaction, so a
 * bad backup can never destroy the current data.
 */
class BackupRepository(
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
) {
    private val dao = db.backupDao()

    /** The whole database as one pretty-printed JSON document. Read in one consistent snapshot. */
    suspend fun exportJson(): String = db.withTransaction {
        val root = JSONObject()
        root.put("app", "gamedesk")
        root.put("formatVersion", FORMAT_VERSION)
        root.put("exportedAtWall", time.wallMillis())
        root.put("settings", dao.allSettings().firstOrNull()?.let(::settingsJson) ?: JSONObject.NULL)
        root.put("stations", jsonArray(dao.allStations(), ::stationJson))
        root.put("sessions", jsonArray(dao.allSessions(), ::sessionJson))
        root.put("sessionPauses", jsonArray(dao.allSessionPauses(), ::pauseJson))
        root.put("sessionItems", jsonArray(dao.allSessionItems(), ::sessionItemJson))
        root.put("products", jsonArray(dao.allProducts(), ::productJson))
        root.put("sales", jsonArray(dao.allSales(), ::saleJson))
        root.put("saleItems", jsonArray(dao.allSaleItems(), ::saleItemJson))
        root.put("payments", jsonArray(dao.allPayments(), ::paymentJson))
        root.put("expenses", jsonArray(dao.allExpenses(), ::expenseJson))
        root.put("dailyClosings", jsonArray(dao.allDailyClosings(), ::closingJson))
        root.put("operators", jsonArray(dao.allOperators(), ::operatorJson))
        root.put("auditEvents", jsonArray(dao.allAuditEvents(), ::auditJson))
        root.toString(2)
    }

    /**
     * Validates [text] completely, then replaces ALL current data with it. Returns
     * [FailReason.INVALID_BACKUP] (and changes nothing) when the file is not a valid backup.
     */
    suspend fun importJson(text: String): Outcome<BackupSummary> {
        val parsed = try {
            parse(text)
        } catch (bad: BadBackup) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        } catch (bad: JSONException) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        } catch (bad: NumberFormatException) {
            return Outcome.Fail(FailReason.INVALID_BACKUP)
        }
        return try {
            db.withTransaction {
                dao.deletePayments()
                dao.deleteSessionItems()
                dao.deleteSessionPauses()
                dao.deleteSaleItems()
                dao.deleteSales()
                dao.deleteSessions()
                dao.deleteExpenses()
                dao.deleteDailyClosings()
                dao.deleteAuditEvents()
                dao.deleteStations()
                dao.deleteProducts()
                dao.deleteOperators()
                dao.deleteSettings()

                parsed.settings?.let { dao.insertSettings(listOf(it)) }
                if (parsed.stations.isNotEmpty()) dao.insertStations(parsed.stations)
                if (parsed.products.isNotEmpty()) dao.insertProducts(parsed.products)
                if (parsed.operators.isNotEmpty()) dao.insertOperators(parsed.operators)
                if (parsed.sessions.isNotEmpty()) dao.insertSessions(parsed.sessions)
                if (parsed.sessionPauses.isNotEmpty()) dao.insertSessionPauses(parsed.sessionPauses)
                if (parsed.sessionItems.isNotEmpty()) dao.insertSessionItems(parsed.sessionItems)
                if (parsed.sales.isNotEmpty()) dao.insertSales(parsed.sales)
                if (parsed.saleItems.isNotEmpty()) dao.insertSaleItems(parsed.saleItems)
                if (parsed.payments.isNotEmpty()) dao.insertPayments(parsed.payments)
                if (parsed.expenses.isNotEmpty()) dao.insertExpenses(parsed.expenses)
                if (parsed.dailyClosings.isNotEmpty()) dao.insertDailyClosings(parsed.dailyClosings)
                if (parsed.auditEvents.isNotEmpty()) dao.insertAuditEvents(parsed.auditEvents)
            }
            audit.log(AuditAction.BACKUP_RESTORED, "settings", null, "sessions=${parsed.sessions.size}")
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
        val sessions: List<Session>,
        val sessionPauses: List<SessionPause>,
        val sessionItems: List<SessionItem>,
        val products: List<Product>,
        val sales: List<Sale>,
        val saleItems: List<SaleItem>,
        val payments: List<Payment>,
        val expenses: List<Expense>,
        val dailyClosings: List<DailyClosing>,
        val operators: List<Operator>,
        val auditEvents: List<AuditEvent>,
    )

    private fun parse(text: String): Parsed {
        val root = JSONObject(text)
        if (root.optString("app") != "gamedesk") throw BadBackup("app")
        if (root.optInt("formatVersion", -1) != FORMAT_VERSION) throw BadBackup("formatVersion")

        val parsed = Parsed(
            settings = if (root.isNull("settings")) null else settingsFrom(root.getJSONObject("settings")),
            stations = root.getJSONArray("stations").objects().map(::stationFrom),
            sessions = root.getJSONArray("sessions").objects().map(::sessionFrom),
            sessionPauses = root.getJSONArray("sessionPauses").objects().map(::pauseFrom),
            sessionItems = root.getJSONArray("sessionItems").objects().map(::sessionItemFrom),
            products = root.getJSONArray("products").objects().map(::productFrom),
            sales = root.getJSONArray("sales").objects().map(::saleFrom),
            saleItems = root.getJSONArray("saleItems").objects().map(::saleItemFrom),
            payments = root.getJSONArray("payments").objects().map(::paymentFrom),
            expenses = root.getJSONArray("expenses").objects().map(::expenseFrom),
            dailyClosings = root.getJSONArray("dailyClosings").objects().map(::closingFrom),
            operators = root.getJSONArray("operators").objects().map(::operatorFrom),
            auditEvents = root.getJSONArray("auditEvents").objects().map(::auditFrom),
        )
        validate(parsed)
        return parsed
    }

    /** Every reference must point at a row inside the same file, or the restore would corrupt the ledger. */
    private fun validate(parsed: Parsed) {
        val stationIds = parsed.stations.map { it.id }.toSet()
        val sessionIds = parsed.sessions.map { it.id }.toSet()
        val productIds = parsed.products.map { it.id }.toSet()
        val saleIds = parsed.sales.map { it.id }.toSet()

        if (stationIds.size != parsed.stations.size) throw BadBackup("stations.id")
        if (sessionIds.size != parsed.sessions.size) throw BadBackup("sessions.id")
        if (productIds.size != parsed.products.size) throw BadBackup("products.id")
        if (saleIds.size != parsed.sales.size) throw BadBackup("sales.id")

        parsed.sessions.forEach { if (it.stationId !in stationIds) throw BadBackup("sessions.stationId") }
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

    // ---- JSON mapping ------------------------------------------------------------------------

    private fun <T> jsonArray(rows: List<T>, map: (T) -> JSONObject): JSONArray {
        val array = JSONArray()
        rows.forEach { array.put(map(it)) }
        return array
    }

    private fun settingsJson(s: ShopSettings) = JSONObject()
        .put("shopName", s.shopName)
        .put("currencySymbol", s.currencySymbol)
        .put("roundingPolicy", s.roundingPolicy.name)
        .put("minimumChargeMinor", s.minimumChargeMinor)
        .put("defaultHourlyRateMinor", s.defaultHourlyRateMinor?.let { it } ?: JSONObject.NULL)
        .put("enabledPaymentMethods", s.enabledPaymentMethods ?: JSONObject.NULL)
        .put("logoUri", s.logoUri ?: JSONObject.NULL)
        .put("darkTheme", s.darkTheme)
        .put("pinHash", s.pinHash ?: JSONObject.NULL)
        .put("pinSalt", s.pinSalt ?: JSONObject.NULL)

    private fun settingsFrom(o: JSONObject) = ShopSettings(
        shopName = o.reqString("shopName"),
        currencySymbol = o.reqString("currencySymbol"),
        roundingPolicy = o.reqEnum("roundingPolicy"),
        minimumChargeMinor = o.reqLong("minimumChargeMinor"),
        defaultHourlyRateMinor = o.optLongOrNull("defaultHourlyRateMinor"),
        enabledPaymentMethods = o.optStringOrNull("enabledPaymentMethods"),
        logoUri = o.optStringOrNull("logoUri"),
        darkTheme = o.reqBool("darkTheme"),
        pinHash = o.optStringOrNull("pinHash"),
        pinSalt = o.optStringOrNull("pinSalt"),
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

    private fun sessionJson(s: Session) = JSONObject()
        .put("id", s.id)
        .put("stationId", s.stationId)
        .put("customerName", s.customerName ?: JSONObject.NULL)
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
        .put("status", s.status.name)
        .put("discountMinor", s.discountMinor)
        .put("totalMinor", s.totalMinor)
        .put("note", s.note ?: JSONObject.NULL)
        .put("voidedAtWall", s.voidedAtWall?.let { it } ?: JSONObject.NULL)

    private fun saleFrom(o: JSONObject) = Sale(
        id = o.reqLong("id"),
        createdAtWall = o.reqLong("createdAtWall"),
        customerName = o.optStringOrNull("customerName"),
        status = o.reqEnum<SaleStatus>("status"),
        discountMinor = o.reqLong("discountMinor"),
        totalMinor = o.reqLong("totalMinor"),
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

    private fun saleItemFrom(o: JSONObject) = SaleItem(
        id = o.reqLong("id"),
        saleId = o.reqLong("saleId"),
        productId = o.reqLong("productId"),
        productName = o.reqString("productName"),
        unitPriceMinor = o.reqLong("unitPriceMinor"),
        unitCostMinor = o.optLongOrNull("unitCostMinor"),
        quantity = o.reqInt("quantity"),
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

    private fun operatorJson(op: Operator) = JSONObject()
        .put("id", op.id)
        .put("name", op.name)
        .put("role", op.role.name)
        .put("pinHash", op.pinHash ?: JSONObject.NULL)
        .put("pinSalt", op.pinSalt ?: JSONObject.NULL)
        .put("active", op.active)

    private fun operatorFrom(o: JSONObject) = Operator(
        id = o.reqLong("id"),
        name = o.reqString("name"),
        role = o.reqEnum<Role>("role"),
        pinHash = o.optStringOrNull("pinHash"),
        pinSalt = o.optStringOrNull("pinSalt"),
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

    private fun auditFrom(o: JSONObject) = AuditEvent(
        id = o.reqLong("id"),
        atWall = o.reqLong("atWall"),
        operatorId = o.optLongOrNull("operatorId"),
        action = o.reqString("action"),
        entityType = o.reqString("entityType"),
        entityId = o.optLongOrNull("entityId"),
        detail = o.optStringOrNull("detail"),
    )
}
