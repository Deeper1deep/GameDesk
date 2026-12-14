package com.deeper.gamedesk.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.deeper.gamedesk.R
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * The container of every form and multi-step action (start a session, take a payment, edit a
 * station...). Title and close button stay at the top, the fields scroll in the middle, and the
 * two buttons stay pinned at the bottom above the keyboard, so none of them can be pushed off
 * the screen. [primaryLoading] shows a spinner and blocks repeat taps while a save runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    title: String,
    onDismiss: () -> Unit,
    primaryLabel: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    secondaryLabel: String? = stringResource(R.string.action_cancel),
    /** False keeps a stray swipe from closing a sheet that decides something about money. */
    swipeToDismiss: Boolean = true,
    primaryEnabled: Boolean = true,
    primaryLoading: Boolean = false,
    destructive: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = GameDeskTokens.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { swipeToDismiss || it != SheetValue.Hidden },
        ),
        shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize),
        containerColor = tokens.surfaceElevated,
        contentColor = scheme.onSurface,
        scrimColor = Color.Black.copy(alpha = 0.5f),
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(modifier = modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = Spacing.lg, end = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = stringResource(R.string.ds_close))
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
                content = content,
            )
            HorizontalDivider(color = tokens.cardBorder)
            Row(
                modifier = Modifier.fillMaxWidth().padding(Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md),
            ) {
                if (secondaryLabel != null) {
                    GDButton(
                        text = secondaryLabel,
                        onClick = onDismiss,
                        style = GDButtonStyle.OUTLINE,
                        modifier = Modifier.weight(1f),
                    )
                }
                GDButton(
                    text = primaryLabel,
                    onClick = onPrimary,
                    style = if (destructive) GDButtonStyle.DANGER else GDButtonStyle.PRIMARY,
                    enabled = primaryEnabled,
                    loading = primaryLoading,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** A short blocking question: restore a backup, remove the PIN, void an expense. */
@Composable
fun AppConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissLabel: String = stringResource(R.string.action_cancel),
    destructive: Boolean = false,
    icon: ImageVector? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val iconSlot: (@Composable () -> Unit)? = if (icon != null) {
        @Composable { Icon(imageVector = icon, contentDescription = null) }
    } else {
        null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        icon = iconSlot,
        title = { Text(text = title) },
        text = { Text(text = message) },
        confirmButton = {
            GDButton(
                text = confirmLabel,
                onClick = onConfirm,
                style = if (destructive) GDButtonStyle.DANGER else GDButtonStyle.PRIMARY,
                compact = true,
            )
        },
        dismissButton = {
            GDButton(text = dismissLabel, onClick = onDismiss, style = GDButtonStyle.TEXT, compact = true)
        },
        shape = MaterialTheme.shapes.large,
        containerColor = GameDeskTokens.colors.surfaceElevated,
        iconContentColor = if (destructive) GameDeskTokens.colors.danger else GameDeskTokens.colors.accentText,
        titleContentColor = scheme.onSurface,
        textContentColor = scheme.onSurfaceVariant,
    )
}
