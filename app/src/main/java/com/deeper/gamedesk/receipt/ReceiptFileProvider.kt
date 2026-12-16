package com.deeper.gamedesk.receipt

import androidx.core.content.FileProvider

/**
 * Serves receipt PDFs and CSV exports. It is a subclass of its own because the manifest merger
 * keys `<provider>` entries by class name: two entries that both name
 * `androidx.core.content.FileProvider` collapse into one, which left only the updates authority
 * registered and made `getUriForFile(..., "<package>.receipts", ...)` throw on a real device.
 */
class ReceiptFileProvider : FileProvider()
