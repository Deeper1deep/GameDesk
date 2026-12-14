package com.deeper.gamedesk.ui.common

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.deeper.gamedesk.ui.theme.Spacing

/** One choice of [FilterChips]: [count], when given, shows how many items it would list. */
@Immutable
data class ChipOption<T>(val value: T, val label: String, val count: Int? = null)

/** A scrolling row of single-choice filter chips, each with an optional item count. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> FilterChips(
    options: List<ChipOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        options.forEach { option ->
            val isSelected = option.value == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option.value) },
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = option.label, style = MaterialTheme.typography.labelLarge)
                        if (option.count != null) {
                            Spacer(modifier = Modifier.width(Spacing.sm))
                            Text(
                                text = option.count.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                shape = androidx.compose.foundation.shape.CircleShape,
                border = null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = scheme.surfaceVariant.copy(alpha = 0.7f),
                    selectedContainerColor = scheme.primary,
                    selectedLabelColor = scheme.onPrimary,
                ),
            )
        }
    }
}
