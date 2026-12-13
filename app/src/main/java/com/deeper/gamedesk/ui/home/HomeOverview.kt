package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.CardTone
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.GameDeskMark
import com.deeper.gamedesk.ui.common.ShopLogoImage
import com.deeper.gamedesk.ui.theme.GDText
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Sizes
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The top of the dashboard: the shop's own logo and name (never sample branding), the screen
 * heading, and today's business date. It scrolls with the page and takes no fixed height.
 */
@Composable
internal fun HomeHeader(
    shopName: String,
    logoUri: String?,
    dateText: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md),
    ) {
        if (logoUri != null) {
            ShopLogoImage(
                uriString = logoUri,
                modifier = Modifier.size(Sizes.logo).clip(MaterialTheme.shapes.medium),
            )
        } else {
            // No shop logo chosen yet: show the GameDesk mark so the header is never bare.
            GameDeskMark(size = Sizes.logo)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = shopName,
                style = MaterialTheme.typography.labelLarge,
                color = GameDeskTokens.colors.accentText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.nav_home),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = dateText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class StatusSegment(val count: Int, val color: Color)

/**
 * How the stations stand right now: the total, one proportional bar, and the four counts. It
 * replaces a grid of equally loud tiles with one quiet card; the list below does the filtering.
 */
@Composable
internal fun StationStatusOverview(summary: HomeSummary, modifier: Modifier = Modifier) {
    val tokens = GameDeskTokens.colors
    val scheme = MaterialTheme.colorScheme
    val segments = listOf(
        StatusSegment(summary.running, scheme.primary),
        StatusSegment(summary.paused, tokens.warning),
        StatusSegment(summary.available, tokens.success),
        StatusSegment(summary.maintenance, tokens.danger),
    )
    GDCard(modifier = modifier.fillMaxWidth(), tone = CardTone.SURFACE) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(
                text = stringResource(R.string.home_total_stations),
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(text = summary.total.toString(), style = GDText.figure, color = scheme.onSurface)
        }
        StatusBar(segments = segments)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            StatusCount(
                count = summary.running,
                label = stringResource(R.string.state_running),
                color = tokens.accentText,
                modifier = Modifier.weight(1f),
            )
            StatusCount(
                count = summary.paused,
                label = stringResource(R.string.state_paused),
                color = tokens.warning,
                modifier = Modifier.weight(1f),
            )
            StatusCount(
                count = summary.available,
                label = stringResource(R.string.state_available),
                color = tokens.success,
                modifier = Modifier.weight(1f),
            )
            StatusCount(
                count = summary.maintenance,
                label = stringResource(R.string.state_maintenance),
                color = tokens.danger,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StatusBar(segments: List<StatusSegment>, modifier: Modifier = Modifier) {
    val visible = segments.filter { it.count > 0 }
    if (visible.isEmpty()) return
    Row(
        modifier = modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        visible.forEach { segment ->
            Box(
                modifier = Modifier
                    .weight(segment.count.toFloat())
                    .fillMaxHeight()
                    .background(segment.color),
            )
        }
    }
}

@Composable
private fun StatusCount(count: Int, label: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = count.toString(), style = GDText.figureSmall, color = color)
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
