package com.deeper.gamedesk.ui.stations

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.common.label
import com.deeper.gamedesk.ui.theme.Spacing

// The photos are landscape pictures of a console or a PC setup.
private const val PanelAspectRatio = 16f / 9f

/**
 * One device type on the Devices tab: its picture in a dark panel (the photos have a black
 * background, so the panel is black in both themes and they blend in), the type name in the type's
 * accent colour, how many devices it has and how they stand, a small button to change the picture,
 * and the button that opens the list of devices of the type. The whole card opens the list too.
 */
@Composable
internal fun StationTypeCard(
    group: StationTypeGroup,
    images: DeviceImages,
    onOpen: () -> Unit,
    onChangePhoto: () -> Unit,
    onResetPhoto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = (StationTypeAccents[group.type] ?: TypeAccent.NEUTRAL).color()

    GDCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onOpen,
        contentPadding = Spacing.md,
        spacing = Spacing.sm,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(PanelAspectRatio)
                .clip(MaterialTheme.shapes.small)
                .background(scheme.scrim),
        ) {
            DeviceTypeImage(type = group.type, images = images, modifier = Modifier.fillMaxSize())
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = group.type.label(), style = MaterialTheme.typography.titleLarge, color = accent)
                Text(
                    text = stringResource(R.string.stations_type_count, group.total),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (images.customVersion(group.type) != null) {
                IconButton(onClick = onResetPhoto) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.stations_reset_photo),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onChangePhoto) {
                Icon(
                    imageVector = Icons.Rounded.PhotoCamera,
                    contentDescription = stringResource(R.string.stations_change_photo),
                    tint = scheme.onSurfaceVariant,
                )
            }
        }
        val availableText = stringResource(R.string.state_available) + " " + group.available
        val sessionText = stringResource(R.string.stations_open_session) + " " + group.inSession
        val maintenanceText = stringResource(R.string.state_maintenance) + " " + group.maintenance
        Text(
            text = listOf(availableText, sessionText, maintenanceText).joinToString(" • "),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        GDButton(
            text = stringResource(R.string.stations_view_devices),
            onClick = onOpen,
            style = GDButtonStyle.SECONDARY,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
