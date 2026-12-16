package com.deeper.gamedesk.ui.receipt

import androidx.compose.foundation.layout.Arrangement
import android.widget.Toast
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import com.deeper.gamedesk.ui.theme.GameDeskTokens
import java.io.File
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.deeper.gamedesk.R
import com.deeper.gamedesk.receipt.ReceiptCsvHeaders
import com.deeper.gamedesk.receipt.ReceiptKind
import com.deeper.gamedesk.receipt.ReceiptLabels
import com.deeper.gamedesk.receipt.ReceiptModel
import com.deeper.gamedesk.receipt.ReceiptPdf
import com.deeper.gamedesk.receipt.receiptCsv
import com.deeper.gamedesk.ui.common.GDButton
import com.deeper.gamedesk.ui.common.GDButtonStyle
import com.deeper.gamedesk.ui.common.ShopLogoDecoder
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
    itemHeader = stringResource(R.string.receipt_col_item),
    quantityHeader = stringResource(R.string.receipt_col_qty),
    amountHeader = stringResource(R.string.receipt_col_amount),
    dateLabel = stringResource(R.string.receipt_date),
    sessionReferenceLabel = stringResource(R.string.receipt_ref_session),
    saleReferenceLabel = stringResource(R.string.receipt_ref_sale),
    thanks = stringResource(R.string.receipt_thanks),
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
 * What happens when a session or a sale ends: a small bottom sheet over the screen (the screen
 * stays visible, dimmed, behind it) with buttons only — print, share the PDF, export the CSV —
 * and a close button on its corner. The invoice itself is never shown on the screen; it is the
 * PDF that print and share hand over. File work runs off the main thread; only the
 * share/print handoff runs on it. A failed action shows a short toast instead of failing
 * silently.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiptActionsSheet(
    model: ReceiptModel,
    labels: ReceiptLabels,
    paymentMethodLabel: String?,
    symbol: String,
    csvHeaders: ReceiptCsvHeaders,
    onDismiss: () -> Unit,
    logoUri: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobName = if (model.kind == ReceiptKind.SESSION) labels.sessionTitle else labels.saleTitle
    val failedText = stringResource(R.string.receipt_action_failed)

    fun fail() {
        Toast.makeText(context, failedText, Toast.LENGTH_SHORT).show()
    }

    suspend fun renderPdf(): File = withContext(Dispatchers.IO) {
        // The logo is decoded here, off the main thread; no logo, or one that cannot be read,
        // simply leaves the invoice without it.
        val logo = logoUri?.let { ShopLogoDecoder.decode(context.contentResolver, it, 256) }
        ReceiptPdf.renderPdf(context, model, labels, paymentMethodLabel, symbol, logo)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize),
        containerColor = GameDeskTokens.colors.surfaceElevated,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = Color.Black.copy(alpha = 0.5f),
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = Spacing.lg, end = Spacing.lg, bottom = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.receipt_dismiss),
                    )
                }
            }
            GDButton(
                text = stringResource(R.string.receipt_print),
                onClick = {
                    scope.launch {
                        try {
                            ReceiptPdf.printPdf(context, renderPdf(), jobName)
                        } catch (e: Exception) {
                            fail()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                GDButton(
                    text = stringResource(R.string.receipt_share_pdf),
                    onClick = {
                        scope.launch {
                            try {
                                ReceiptPdf.sharePdf(context, renderPdf())
                            } catch (e: Exception) {
                                fail()
                            }
                        }
                    },
                    style = GDButtonStyle.SECONDARY,
                    icon = Icons.Rounded.Share,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
                GDButton(
                    text = stringResource(R.string.receipt_export_csv),
                    onClick = {
                        scope.launch {
                            try {
                                val text = receiptCsv(
                                    listOf(model),
                                    csvHeaders,
                                    kindLabel = { if (it == ReceiptKind.SESSION) labels.sessionTitle else labels.saleTitle },
                                    paymentMethodLabel = { paymentMethodLabel ?: "" },
                                )
                                val file = withContext(Dispatchers.IO) { ReceiptPdf.writeCsvFile(context, text) }
                                ReceiptPdf.shareCsv(context, file)
                            } catch (e: Exception) {
                                fail()
                            }
                        }
                    },
                    style = GDButtonStyle.SECONDARY,
                    icon = Icons.Rounded.FileDownload,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
