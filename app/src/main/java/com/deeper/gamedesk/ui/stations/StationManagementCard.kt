package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.billing.Money
import com.deeper.gamedesk.data.db.Station
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.Formatting
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.StatusPill
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/** The three counts at the top of the screen. Only stored facts: status and open sessions. */
@Composable
internal fun StationsSummaryCard(summary: StationsSummary, modifier: Modifier = Modifier) {
    val tokens = GameDeskTokens.colors
    GDCard(modifier = modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SummaryCount(
                count = summary.available,
                label = stringResource(R.string.state_available),
                color = tokens.success,
                modifier = Modifier.weight(1f),
            )
            SummaryCount(
                count = summary.withSession,
                label = stringResource(R.string.stations_with_session),
                color = tokens.accentText,
                modifier = Modifier.weight(1f),
            )
            SummaryCount(
                count = summary.maintenance,
                label = stringResource(R.string.state_maintenance),
                color = tokens.danger,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SummaryCount(count: Int, label: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = count.toString(), style = GDText.figure, color = color)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * One station in the management list: its number, name, console type and hourly price, how it is
 * billed, whether it is in maintenance or has an open session, and a clear edit button.
 */
@Composable
internal fun StationManagementCard(
    station: Station,
    symbol: String,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    onStartSession: (() -> Unit)? = null,
) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val deviceStatus = station.deviceStatus()
    val inMaintenance = deviceStatus == DeviceStatus.MAINTENANCE

    GDCard(
        modifier = modifier.fillMaxWidth(),
        tone = if (inMaintenance) CardTone.OUTLINED else CardTone.SURFACE,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = station.number.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onPrimaryContainer,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(text = station.name, style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
                Text(
                    text = station.type.label(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(
                    R.string.label_rate_per_hour,
                    Formatting.moneyWithSymbol(Money(station.hourlyRateMinor), symbol),
                ),
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
            )
        }

        val minimum = station.minimumChargeMinor
        val roundingText = stringResource(R.string.stations_rounding_value, station.roundingPolicy.label())
        val minimumText = if (minimum != null) {
            stringResource(R.string.stations_min_charge, Formatting.moneyWithSymbol(Money(minimum), symbol))
        } else {
            null
        }
        val billing = if (minimumText != null) "$roundingText • $minimumText" else roundingText
        Text(text = billing, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)

        if (onStartSession != null) {
            GDButton(
                text = stringResource(R.string.action_start),
                onClick = onStartSession,
                icon = Icons.Rounded.PlayArrow,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Row(modifier = Modifier.weight(1f)) {
                when (deviceStatus) {
                    DeviceStatus.AVAILABLE -> StatusPill(text = stringResource(R.string.state_available), color = tokens.success)
                    DeviceStatus.IN_SESSION -> StatusPill(text = stringResource(R.string.stations_open_session), color = tokens.accentText)
                    DeviceStatus.MAINTENANCE -> StatusPill(text = stringResource(R.string.state_maintenance), color = tokens.danger)
                }
            }
            GDButton(
                text = stringResource(R.string.action_edit),
                onClick = onEdit,
                style = GDButtonStyle.OUTLINE,
                icon = Icons.Rounded.Edit,
                compact = true,
            )
        }
    }
}
