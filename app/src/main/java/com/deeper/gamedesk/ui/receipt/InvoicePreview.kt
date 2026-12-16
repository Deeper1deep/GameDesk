package com.deeper.gamedesk.ui.receipt

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.deeper.gamedesk.receipt.InvoiceContent
import com.deeper.gamedesk.receipt.InvoiceField
import com.deeper.gamedesk.receipt.InvoicePalette
import com.deeper.gamedesk.ui.common.ShopLogoImage

private val Purple = Color(InvoicePalette.PURPLE)
private val PurpleDeep = Color(InvoicePalette.PURPLE_DEEP)
private val PurpleTint = Color(InvoicePalette.PURPLE_TINT)
private val PurpleWash = Color(InvoicePalette.PURPLE_WASH)
private val PurpleLine = Color(InvoicePalette.PURPLE_LINE)
private val Ink = Color(InvoicePalette.INK)
private val Muted = Color(InvoicePalette.MUTED)
private val Hairline = Color(InvoicePalette.HAIRLINE)

/**
 * The invoice as a sheet of white paper: a purple top band, the shop (with its logo), the title,
 * date/reference/customer, the item table, the summary with a highlighted total, and a thank-you
 * line. It reads the same [InvoiceContent] the PDF is drawn from, so the preview matches what is
 * shared and printed. The paper stays white in dark mode, like the printed page.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InvoicePreview(
    content: InvoiceContent,
    logoUri: String?,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(InvoicePalette.PAPER))
            .border(BorderStroke(1.dp, PurpleLine), shape),
    ) {
        Box(Modifier.fillMaxWidth().height(6.dp).background(Purple))
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (logoUri != null) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(BorderStroke(1.dp, PurpleLine), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        ShopLogoImage(logoUri, modifier = Modifier.size(44.dp))
                    }
                }
                Text(
                    text = content.shopName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Ink,
                )
                Text(
                    text = content.title,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(PurpleTint)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = PurpleDeep,
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(PurpleLine))

            val metaFields = content.meta.filter { it.value.isNotBlank() } + listOfNotNull(content.customer)
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PurpleWash)
                    .border(BorderStroke(1.dp, PurpleLine), RoundedCornerShape(10.dp))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                metaFields.forEach { Field(it) }
            }

            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(PurpleTint)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    HeaderCell(content.itemHeader, Modifier.weight(1f), TextAlign.Start)
                    HeaderCell(content.quantityHeader, Modifier.width(48.dp), TextAlign.Center)
                    HeaderCell(content.amountHeader, Modifier.width(84.dp), TextAlign.End)
                }
                content.rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = row.label,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink,
                        )
                        Text(
                            text = row.quantity.toString(),
                            modifier = Modifier.width(48.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ink,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = row.amount,
                            modifier = Modifier.width(84.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = Ink,
                            textAlign = TextAlign.End,
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                content.summary.forEach { f ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        Text(f.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Muted)
                        Text(
                            f.value,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = Ink,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Purple)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        content.total.label,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Text(
                        content.total.value,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                }
            }

            if (content.details.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    content.details.forEach { f ->
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(PurpleWash)
                                .border(BorderStroke(1.dp, PurpleLine), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) { Field(f) }
                    }
                }
            }

            if (content.thanks.isNotBlank()) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
                Text(
                    text = content.thanks,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = PurpleDeep,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Field(field: InvoiceField) {
    Column {
        if (field.label.isNotBlank()) {
            Text(field.label, style = MaterialTheme.typography.labelMedium, color = Muted)
        }
        Spacer(Modifier.height(2.dp))
        Text(
            field.value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
        )
    }
}

@Composable
private fun HeaderCell(text: String, modifier: Modifier, align: TextAlign) {
    if (text.isBlank()) return
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = PurpleDeep,
        textAlign = align,
    )
}
