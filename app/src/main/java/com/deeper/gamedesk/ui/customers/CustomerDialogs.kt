package com.deeper.gamedesk.ui.customers

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.data.db.Customer
import com.deeper.gamedesk.data.repo.CustomerDraft
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import com.deeper.gamedesk.ui.theme.Spacing

/**
 * Adds a customer, or edits one that already exists. An existing customer can also
 * be archived from here: archiving hides them from the list and the picker, and
 * their sessions, sales and points stay untouched.
 */
@Composable
fun CustomerEditDialog(
    customer: Customer?,
    onSave: (CustomerDraft) -> Unit,
    onArchive: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(customer?.name ?: "") }
    var phone by remember { mutableStateOf(customer?.phone ?: "") }
    var note by remember { mutableStateOf(customer?.note ?: "") }
    val valid = name.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (customer == null) R.string.dialog_customer_add else R.string.dialog_customer_edit,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_customer_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text(stringResource(R.string.field_customer_phone)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.field_customer_note)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (onArchive != null) {
                    TextButton(onClick = onArchive) {
                        Text(
                            stringResource(R.string.action_archive_customer),
                            color = GameDeskTokens.colors.danger,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { onSave(CustomerDraft(name, phone, note)) },
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
