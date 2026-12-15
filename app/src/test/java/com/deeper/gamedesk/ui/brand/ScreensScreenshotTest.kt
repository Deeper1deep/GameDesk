package com.deeper.gamedesk.ui.brand

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.deeper.gamedesk.billing.SessionStatus
import com.deeper.gamedesk.billing.RoundingPolicy
import com.deeper.gamedesk.data.db.Payment
import com.deeper.gamedesk.data.db.PaymentMethod
import com.deeper.gamedesk.data.db.Sale
import com.deeper.gamedesk.data.db.SaleItem
import com.deeper.gamedesk.data.db.Session
import com.deeper.gamedesk.ui.navigation.AppRoot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.deeper.gamedesk.data.db.Supplier
import com.deeper.gamedesk.data.db.SupplierPurchase
import com.deeper.gamedesk.ui.suppliers.PurchaseEntryScreen
import com.deeper.gamedesk.ui.suppliers.SupplierDetailsScreen
import com.deeper.gamedesk.ui.suppliers.SupplierPaymentScreen
import com.deeper.gamedesk.ui.suppliers.SuppliersScreen
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.GameDeskApp
import com.deeper.gamedesk.data.AppContainer
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.data.db.StationStatus
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.customers.CustomersScreen
import com.deeper.gamedesk.ui.expenses.ExpensesScreen
import com.deeper.gamedesk.ui.settings.LockScreen
import com.deeper.gamedesk.ui.staff.StaffManageScreen
import com.deeper.gamedesk.ui.staff.StaffSignInScreen
import com.deeper.gamedesk.ui.home.HomeScreen
import com.deeper.gamedesk.ui.reports.ReportsScreen
import com.deeper.gamedesk.ui.sales.SalesScreen
import com.deeper.gamedesk.ui.settings.SettingsScreen
import com.deeper.gamedesk.ui.stations.StationsScreen
import com.deeper.gamedesk.ui.theme.GameDeskTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real screens (dashboard, devices, sales, customers, reports, settings) against a
 * seeded local database, in dark and light, RTL, and writes PNGs to app/build/screenshots. The
 * data is a fixture of this test only; nothing here is shown to users. Each test asserts that
 * the screen drew real content (a seeded name for data screens) so a blank render fails.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1100dp-xhdpi")
class ScreensScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val container: AppContainer
        get() = ApplicationProvider.getApplicationContext<GameDeskApp>().container

    @Before
    fun seed(): Unit = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        val db = container.database
        val ids = listOf(
            Triple(1, "بلايستيشن 1", StationType.PS5) to 4_000L,
            Triple(2, "بلايستيشن 2", StationType.PS4) to 2_500L,
            Triple(3, "كمبيوتر 1", StationType.PC) to 2_000L,
            Triple(4, "إكس بوكس 1", StationType.XBOX) to 3_000L,
            Triple(5, "بلايستيشن 3", StationType.PS5) to 4_000L,
        ).map { (t, rate) ->
            db.stationDao().insert(
                Station(
                    number = t.first,
                    name = t.second,
                    type = t.third,
                    hourlyRateMinor = rate,
                    status = if (t.first == 5) StationStatus.MAINTENANCE else StationStatus.AVAILABLE,
                    createdAtWall = now,
                ),
            )
        }
        db.customerDao().insert(Customer(name = "أحمد علي", phone = "01000000001", points = 120, createdAtWall = now))
        db.customerDao().insert(Customer(name = "منى حسن", phone = "01000000002", points = 15, createdAtWall = now))
        listOf(
            Product(name = "مياه معدنية", category = "مشروبات", priceMinor = 1_000, stockQty = 40, lowStockThreshold = 5),
            Product(name = "شيبسي", category = "سناكس", priceMinor = 1_500, stockQty = 3, lowStockThreshold = 5),
            Product(name = "قهوة", category = "مشروبات", priceMinor = 2_500, stockQty = 0, trackStock = false),
        ).forEach { db.productDao().insert(it) }
        val supplierId = db.supplierDao().insert(
            Supplier(name = "مورد المشروبات", phone = "01000000009", createdAt = now, updatedAt = now),
        )
        db.supplierPurchaseDao().insert(
            SupplierPurchase(supplierId = supplierId, totalAmount = 250_000, paidAmount = 100_000, purchaseDate = now, createdAt = now),
        )
        // A week of history so the charts, recent payments and best sellers have something to draw.
        listOf(6_000L, 9_500L, 4_000L, 12_000L, 8_000L, 15_000L, 7_000L).forEachIndexed { index, amount ->
            val at = now - (6 - index) * 86_400_000L
            val sessionId = db.sessionDao().insert(
                Session(
                    stationId = ids[index % 4],
                    customerName = if (index % 2 == 0) "منى حسن" else null,
                    status = SessionStatus.COMPLETED,
                    hourlyRateMinor = 4_000,
                    roundingPolicy = RoundingPolicy.PER_MINUTE_NEAREST,
                    minimumChargeMinor = 0,
                    startedAtWall = at - 3_600_000L,
                    accumulatedMillis = 3_600_000L,
                    endedAtWall = at,
                    playChargeMinor = amount,
                    totalMinor = amount,
                ),
            )
            db.paymentDao().insertIgnore(
                Payment(sessionId = sessionId, amountMinor = amount, method = PaymentMethod.CASH, paidAtWall = at, idempotencyKey = "shot-$index"),
            )
        }
        val saleId = db.saleDao().insert(Sale(createdAtWall = now, totalMinor = 4_500))
        db.saleDao().insertItems(listOf(SaleItem(saleId = saleId, productId = 2, productName = "شيبسي", unitPriceMinor = 1_500, quantity = 3)))
        // Two live sessions so the dashboard and devices show running cards.
        container.sessions.start(ids[0], "أحمد علي", plannedMillis = 2 * 3_600_000L)
        container.sessions.start(ids[2], null)
    }

    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun homeDark() = shot("home-dark", true, "آخر المدفوعات") { HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {}) }

    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun homeLight() = shot("home-light", false, "آخر المدفوعات") { HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {}) }

    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
    fun shellDark() = shot("shell-dark", true, "الصالة الآن") { AppRoot() }

    @Test @Config(qualifiers = "w900dp-h900dp-xhdpi")
    fun devicesTablet() = shot("devices-tablet", true, "بلايستيشن 1") { StationsScreen() }

    @Test fun devicesDark() = shot("devices-dark", true, null) { StationsScreen() }
    @Test fun devicesLight() = shot("devices-light", false, null) { StationsScreen() }
    @Test fun salesDark() = shot("sales-dark", true, null) { SalesScreen() }
    @Test fun salesLight() = shot("sales-light", false, null) { SalesScreen() }
    @Test fun posDark() = shot("pos-dark", true, null, tab = "بيع مباشر") { SalesScreen() }
    @Test fun posLight() = shot("pos-light", false, null, tab = "بيع مباشر") { SalesScreen() }
    @Test fun suppliersDark() = shot("suppliers-dark", true, "مورد المشروبات") { SuppliersScreen() }
    @Test fun suppliersLight() = shot("suppliers-light", false, "مورد المشروبات") { SuppliersScreen() }
    @Test fun customersDark() = shot("customers-dark", true, "أحمد علي") { CustomersScreen() }
    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun reportsDark() = shot("reports-dark", true, null, "جارٍ تحميل") { ReportsScreen() }
    @Test fun reportsLight() = shot("reports-light", false, null, "جارٍ تحميل") { ReportsScreen() }
    @Test fun settingsDark() = shot("settings-dark", true, null) { SettingsScreen() }
    @Test fun settingsLight() = shot("settings-light", false, null) { SettingsScreen() }

    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsShop() = shot("settings-shop", true, null, tab = "بيانات المحل") { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsBilling() = shot("settings-billing", false, null, tab = "التسعير والدفع") { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsTeam() = shot("settings-team", true, null, tab = "الحسابات والحماية") { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
    fun lockDark() = shot("lock-dark", true, "فتح") { LockScreen(onUnlocked = {}) }
    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
    fun lockLight() = shot("lock-light", false, "فتح") { LockScreen(onUnlocked = {}) }
    @Test @Config(qualifiers = "w411dp-h891dp-xhdpi")
    fun signInDark() = shot("sign-in-dark", true, null) { StaffSignInScreen() }
    @Test fun staffDark() = shot("staff-dark", true, "إدارة الموظفين") { StaffManageScreen(onBack = {}) }
    @Test fun expensesDark() = shot("expenses-dark", true, null) { ExpensesScreen() }

    @Test fun supplierDetailsDark() = shot("supplier-details-dark", true, "مورد المشروبات") {
        SupplierDetailsScreen(supplierId = 1, onBack = {}, onNewPurchase = {}, onNewPayment = {})
    }
    @Test fun purchaseEntryLight() = shot("purchase-entry-light", false, "مورد المشروبات") {
        PurchaseEntryScreen(supplierId = 1, onBack = {}, onSaved = {})
    }
    @Test fun supplierPaymentDark() = shot("supplier-payment-dark", true, "مورد المشروبات") {
        SupplierPaymentScreen(supplierId = 1, purchaseId = null, onBack = {}, onSaved = {})
    }

    // ---- Dialogs, bottom sheets and settings sub-pages -------------------------------------

    @Test fun dlgProductAdd() = shot("dlg-product-add", true, null, act = { click("إضافة منتج") }) { SalesScreen() }
    @Test fun dlgProductEditLight() = shot("dlg-product-edit-light", false, null, act = { clickFirstText("شيبسي") }) { SalesScreen() }
    @Test fun dlgStock() = shot("dlg-stock", true, null, act = { clickDesc("تعديل المخزون") }) { SalesScreen() }
    @Test fun dlgCustomerAdd() = shot("dlg-customer-add", true, "أحمد علي", act = { click("إضافة زبون") }) { CustomersScreen() }
    @Test fun dlgExpenseAdd() = shot("dlg-expense-add", false, null, act = { click("إضافة مصروف") }) { ExpensesScreen() }
    @Test fun dlgStaffAdd() = shot("dlg-staff-add", true, "إدارة الموظفين", act = { click("إضافة موظف") }) { StaffManageScreen(onBack = {}) }
    @Test fun dlgRoles() = shot("dlg-roles", true, "إدارة الموظفين", act = { click("صلاحيات الأدوار") }) { StaffManageScreen(onBack = {}) }
    @Test fun dlgStationAdd() = shot("dlg-station-add", true, null, act = { click("إضافة جهاز") }) { StationsScreen() }
    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun dlgSessionProducts() = shot("dlg-session-products", true, "آخر المدفوعات", act = { clickDesc("إضافة مشروبات") }) {
        HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {})
    }
    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun dlgSessionFinishLight() = shot("dlg-session-finish-light", false, "آخر المدفوعات", act = { clickFirstText("إنهاء") }) {
        HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {})
    }
    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun dlgDayOpening() = shot("dlg-day-opening", true, "آخر المدفوعات", act = { click("بداية اليوم") }) {
        HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {})
    }
    @Test fun posCartSheet() = shot("pos-cart-sheet", true, null, tab = "بيع مباشر", act = {
        click("مياه معدنية")
        click("مياه معدنية")
        clickFirstText("إتمام الدفع")
    }) { SalesScreen() }
    @Test fun posCartFilledLight() = shot("pos-cart-filled-light", false, null, tab = "بيع مباشر", act = { click("شيبسي") }) { SalesScreen() }
    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsBackup() = shot("settings-backup", true, null, tab = "النسخ الاحتياطي") { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsSync() = shot("settings-sync", false, null, tab = "المزامنة بين الأجهزة") { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h1600dp-xhdpi")
    fun settingsAudit() = shot("settings-audit", true, null, tab = "سجل النشاط") { SettingsScreen() }

    // ---- Small phone (320dp), large font (1.5x) and LTR layout direction ---------------------

    @Test @Config(qualifiers = "w320dp-h1500dp-xhdpi")
    fun narrowHome() = shot("narrow-home", true, "آخر المدفوعات") { HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {}) }
    @Test @Config(qualifiers = "w320dp-h900dp-xhdpi")
    fun narrowPos() = shot("narrow-pos", false, null, tab = "بيع مباشر") { SalesScreen() }
    @Test @Config(qualifiers = "w320dp-h900dp-xhdpi")
    fun narrowDevices() = shot("narrow-devices", true, null) { StationsScreen() }
    @Test @Config(qualifiers = "w320dp-h1300dp-xhdpi")
    fun narrowSettings() = shot("narrow-settings", false, null) { SettingsScreen() }
    @Test @Config(qualifiers = "w320dp-h1500dp-xhdpi")
    fun narrowReports() = shot("narrow-reports", true, null, "جارٍ تحميل") { ReportsScreen() }
    @Test @Config(qualifiers = "w320dp-h900dp-xhdpi")
    fun narrowStaff() = shot("narrow-staff", true, "إدارة الموظفين") { StaffManageScreen(onBack = {}) }

    @Test @Config(qualifiers = "w411dp-h2600dp-xhdpi")
    fun bigFontHome() = shot("bigfont-home", true, "آخر المدفوعات", fontScale = 1.5f) { HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {}) }
    @Test @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    fun bigFontPos() = shot("bigfont-pos", false, null, tab = "بيع مباشر", fontScale = 1.5f, act = { click("مياه معدنية") }) { SalesScreen() }
    @Test @Config(qualifiers = "w411dp-h1300dp-xhdpi")
    fun bigFontDevices() = shot("bigfont-devices", true, null, fontScale = 1.5f) { StationsScreen() }
    @Test @Config(qualifiers = "w411dp-h1800dp-xhdpi")
    fun bigFontSettings() = shot("bigfont-settings", false, null, fontScale = 1.5f) { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h2400dp-xhdpi")
    fun bigFontReports() = shot("bigfont-reports", false, null, "جارٍ تحميل", fontScale = 1.5f) { ReportsScreen() }
    @Test @Config(qualifiers = "w320dp-h1600dp-xhdpi")
    fun narrowBigFontSettings() = shot("narrow-bigfont-settings", true, null, fontScale = 1.5f) { SettingsScreen() }

    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun ltrHome() = shot("ltr-home", true, "آخر المدفوعات", ltr = true) { HomeScreen(onOpenSales = {}, onOpenStations = {}, onOpenCustomers = {}, onOpenReports = {}) }
    @Test fun ltrDevices() = shot("ltr-devices", false, null, ltr = true) { StationsScreen() }
    @Test fun ltrPos() = shot("ltr-pos", true, null, tab = "بيع مباشر", ltr = true) { SalesScreen() }
    @Test fun ltrSettings() = shot("ltr-settings", true, null, ltr = true) { SettingsScreen() }
    @Test @Config(qualifiers = "w411dp-h2200dp-xhdpi")
    fun ltrReports() = shot("ltr-reports", false, null, "جارٍ تحميل", ltr = true) { ReportsScreen() }

    private fun shot(
        name: String,
        dark: Boolean,
        waitFor: String?,
        waitGone: String? = null,
        tab: String? = null,
        ltr: Boolean = false,
        fontScale: Float = 1f,
        act: (() -> Unit)? = null,
        screen: @Composable () -> Unit,
    ) {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalLayoutDirection provides if (ltr) LayoutDirection.Ltr else LayoutDirection.Rtl,
                LocalDensity provides Density(base.density, fontScale),
            ) {
                GameDeskTheme(darkTheme = dark) {
                    // A Surface, like the app's Scaffold, so default text and icons get the theme's colour.
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { screen() }
                }
            }
        }
        if (waitFor != null) {
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText(waitFor).fetchSemanticsNodes().isNotEmpty()
            }
        }
        if (tab != null) {
            compose.onNodeWithText(tab).performClick()
            compose.waitForIdle()
        }
        if (act != null) {
            act()
            compose.waitForIdle()
        }
        if (waitGone != null) {
            compose.waitUntil(timeoutMillis = 20_000) {
                compose.onAllNodesWithText(waitGone, substring = true).fetchSemanticsNodes().isEmpty()
            }
        }
        // Let data-driven content (flows, the dashboard's settle delay) finish arriving.
        Thread.sleep(1_500)
        compose.waitForIdle()

        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val colours = HashSet<Int>()
        for (x in 0 until bitmap.width step 9) for (y in 0 until bitmap.height step 9) colours.add(bitmap.getPixel(x, y))
        assertTrue("$name looks blank (${colours.size} colours)", colours.size > 8)

        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // Dialogs and bottom sheets live in their own window, which the activity view does not
        // draw. Draw every extra window root (the last one is the topmost) so they are inspected.
        try {
            val wmg = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmg.getMethod("getInstance").invoke(null)
            val field = wmg.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val roots = (field.get(instance) as List<android.view.View>).filter { it !== view && it.width > 0 && it.height > 0 }
            if (roots.isNotEmpty()) {
                val top = roots.last()
                val image = Bitmap.createBitmap(top.width, top.height, Bitmap.Config.ARGB_8888)
                top.draw(Canvas(image))
                File(dir, "$name-dialog.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } else {
                File(dir, "$name-dialog.txt").writeText("no extra window")
            }
        } catch (e: Throwable) {
            File(dir, "$name-dialog.txt").writeText("dialog capture failed: $e")
        }
    }

    private fun click(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(text).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun clickDesc(desc: String) {
        compose.onAllNodesWithContentDescription(desc).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun clickFirstText(text: String) {
        compose.onAllNodesWithText(text).onFirst().performClick()
        compose.waitForIdle()
    }
}
