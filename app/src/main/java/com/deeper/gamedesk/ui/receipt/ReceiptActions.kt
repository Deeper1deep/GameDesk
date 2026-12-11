package com.deeper.gamedesk.ui.receipt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.deeper.gamedesk.R
import com.deeper.gamedesk.receipt.ReceiptCsvHeaders
import com.deeper.gamedesk.receipt.ReceiptKind
import com.deeper.gamedesk.receipt.ReceiptLabels
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.receipt.ReceiptPdf
import com.deeper.gamedesk.receipt.receiptCsv
import com.deeper.gamedesk.receipt.receiptText
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.GDCard
import com.deeper.gamedesk.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The receipt labels from resources, for the card and for the text/PDF renderers. */
@Composable
fun rememberReceiptLabels(): ReceiptLabels = ReceiptLabels(
    sessionTitle = stringResource(R.string.receipt_title_session),
    saleTitle = stringResource(R.string.receipt_title_sale),
    subtotal = stringResource(R.string.receipt_subtotal),
    discount = stringResource(R.string.receipt_discount),
    tip = stringResource(R.string.receipt_tip),
    total = stringResource(R.string.receipt_total),
    paymentMethod = stringResource(R.string.receipt_payment_method),
    customer = stringResource(R.string.receipt_customer),
    points = stringResource(R.string.receipt_points),
)

/** The CSV column headers from resources. */
@Composable
fun rememberReceiptCsvHeaders(): ReceiptCsvHeaders = ReceiptCsvHeaders(
    date = stringResource(R.string.receipt_csv_date),
    kind = stringResource(R.string.receipt_csv_kind),
    reference = stringResource(R.string.receipt_csv_reference),
    customer = stringResource(R.string.receipt_csv_customer),
    subtotal = stringResource(R.string.receipt_csv_subtotal),
    discount = stringResource(R.string.receipt_csv_discount),
    tip = stringResource(R.string.receipt_csv_tip),
    total = stringResource(R.string.receipt_csv_total),
    paymentMethod = stringResource(R.string.receipt_csv_payment_method),
)

/**
 * A finished session's or a sale's receipt: a preview of the receipt text plus the three
 * actions — print, share as PDF, export as CSV — and a dismiss button. The file work runs
 * off the main thread; only the share/print handoff runs on it. A failed action shows one
 * short error line in the card instead of failing silently.
 */
@Composable
fun ReceiptActionsCard(
    model: ReceiptModel,
    labels: ReceiptLabels,
    paymentMethodLabel: String?,
    symbol: String,
    csvHeaders: ReceiptCsvHeaders,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val lines = remember(model, labels, paymentMethodLabel, symbol) {
        receiptText(model, labels, paymentMethodLabel, symbol)
    }
    val jobName = if (model.kind == ReceiptKind.SESSION) labels.sessionTitle else labels.saleTitle

    GDCard(modifier = modifier.fillMaxWidth()) {
        Text(
            text = jobName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            lines.filter { it.isNotEmpty() }.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        GDButton(
            text = stringResource(R.string.receipt_print),
            onClick = {
                scope.launch {
                    failed = false
                    try {
                        val file = withContext(Dispatchers.IO) {
                            ReceiptPdf.renderPdf(context, model, labels, paymentMethodLabel, symbol)
                        }
                        ReceiptPdf.printPdf(context, file, jobName)
                    } catch (e: Exception) {
                        failed = true
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        GDButton(
            text = stringResource(R.string.receipt_share_pdf),
            onClick = {
                scope.launch {
                    failed = false
                    try {
                        val file = withContext(Dispatchers.IO) {
                            ReceiptPdf.renderPdf(context, model, labels, paymentMethodLabel, symbol)
                        }
                        ReceiptPdf.sharePdf(context, file)
                    } catch (e: Exception) {
                        failed = true
                    }
                }
            },
            style = GDButtonStyle.SECONDARY,
            modifier = Modifier.fillMaxWidth(),
        )
        GDButton(
            text = stringResource(R.string.receipt_export_csv),
            onClick = {
                scope.launch {
                    failed = false
                    try {
                        val text = receiptCsv(
                            listOf(model),
                            csvHeaders,
                            kindLabel = { if (it == ReceiptKind.SESSION) labels.sessionTitle else labels.saleTitle },
                            paymentMethodLabel = { paymentMethodLabel ?: "" },
                        )
                        val file = withContext(Dispatchers.IO) {
                            ReceiptPdf.writeCsvFile(context, text)
                        }
                        ReceiptPdf.shareCsv(context, file)
                    } catch (e: Exception) {
                        failed = true
                    }
                }
            },
            style = GDButtonStyle.SECONDARY,
            modifier = Modifier.fillMaxWidth(),
        )
        if (failed) {
            Text(
                text = stringResource(R.string.receipt_action_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.receipt_dismiss))
            }
        }
    }
}
