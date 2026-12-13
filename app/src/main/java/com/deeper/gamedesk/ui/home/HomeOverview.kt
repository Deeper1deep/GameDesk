package com.deeper.gamedesk.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GameDeskMark
import com.deeper.gamedesk.ui.common.ShopLogoImage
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
