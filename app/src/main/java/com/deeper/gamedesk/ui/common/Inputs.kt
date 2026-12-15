package com.deeper.gamedesk.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.deeper.gamedesk.R

/** A search box with a search icon and a clear button that appears once something is typed. */
@Composable
fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val clearLabel = stringResource(R.string.ds_clear_search)
    val clearButton: (@Composable () -> Unit)? = if (query.isNotEmpty()) {
        @Composable {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = clearLabel)
            }
        }
    } else {
        null
    }
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        placeholder = { Text(text = placeholder) },
        leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = clearButton,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceVariant.copy(alpha = 0.7f),
            unfocusedContainerColor = scheme.surfaceVariant.copy(alpha = 0.7f),
            unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
            focusedBorderColor = scheme.primary,
        ),
    )
}

/**
 * The text field every form uses: a label, optional helper text, and an [error] that replaces the
 * helper. [suffix] is for a unit such as the currency symbol. Pass [onDone] on the last field.
 */
@Composable
fun GDTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    helper: String? = null,
    error: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    suffix: String? = null,
    singleLine: Boolean = true,
    readOnly: Boolean = false,
    enabled: Boolean = true,
    onDone: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val message = error ?: helper
    val supporting: (@Composable () -> Unit)? = if (message != null) {
        @Composable { Text(text = message) }
    } else {
        null
    }
    val suffixSlot: (@Composable () -> Unit)? = if (suffix != null) {
        @Composable { Text(text = suffix) }
    } else {
        null
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(text = label) },
        supportingText = supporting,
        suffix = suffixSlot,
        isError = error != null,
        singleLine = singleLine,
        readOnly = readOnly,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = scheme.surface,
            unfocusedContainerColor = scheme.surface,
        ),
    )
}
