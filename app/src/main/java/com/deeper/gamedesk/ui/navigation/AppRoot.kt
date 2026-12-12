package com.deeper.gamedesk.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalShipping
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.deeper.gamedesk.ui.theme.Spacing
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.auth.AppPermission
import com.deeper.gamedesk.data.auth.AuthState
import com.deeper.gamedesk.ui.customers.CustomersScreen
import com.deeper.gamedesk.ui.home.HomeScreen
import com.deeper.gamedesk.ui.reports.ReportsScreen
import com.deeper.gamedesk.ui.sales.SalesScreen
import com.deeper.gamedesk.ui.settings.SettingsScreen
import com.deeper.gamedesk.ui.stations.StationsScreen
import com.deeper.gamedesk.ui.suppliers.SuppliersScreen

/** The seven top-level destinations, in the order they appear in the bottom bar. */
enum class Tab(@StringRes val label: Int, val icon: ImageVector) {
    HOME(R.string.nav_home, Icons.Rounded.Home),
    STATIONS(R.string.nav_stations, Icons.Rounded.SportsEsports),
    SALES(R.string.nav_sales, Icons.Rounded.ShoppingCart),
    CUSTOMERS(R.string.nav_customers, Icons.Rounded.People),
    SUPPLIERS(R.string.nav_suppliers, Icons.Rounded.LocalShipping),
    REPORTS(R.string.nav_reports, Icons.Rounded.BarChart),
    SETTINGS(R.string.nav_settings, Icons.Rounded.Settings),
}

@Composable
fun AppRoot(auth: AuthState = AuthState(), mirrorNotice: Boolean = false) {
    var selected by rememberSaveable { mutableStateOf(Tab.HOME) }
    // Presentation only — ReportRepository enforces VIEW_REPORTS itself.
    val tabs = Tab.entries.filter { it != Tab.REPORTS || auth.can(AppPermission.VIEW_REPORTS) }
    // If the selected tab just became hidden (sign-in as a cashier), fall back home.
    val effectiveSelected = if (selected in tabs) selected else Tab.HOME

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = tab == effectiveSelected,
                        onClick = { selected = tab },
                        icon = { Icon(imageVector = tab.icon, contentDescription = null) },
                        label = {
                            Text(
                                text = stringResource(tab.label),
                                maxLines = 1,
                                softWrap = false,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Persistent, unobtrusive read-only notice on a mirror device.
            if (mirrorNotice) {
                Text(
                    text = stringResource(R.string.sync_mirror_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                )
            }
            Box(modifier = Modifier.fillMaxSize()) {
            when (effectiveSelected) {
                Tab.HOME -> HomeScreen(onOpenStations = { selected = Tab.STATIONS })
                Tab.STATIONS -> StationsScreen()
                Tab.SALES -> SalesScreen()
                Tab.CUSTOMERS -> CustomersScreen()
                Tab.SUPPLIERS -> SuppliersScreen()
                Tab.REPORTS -> ReportsScreen()
                Tab.SETTINGS -> SettingsScreen()
                }
            }
        }
    }
}
