package com.deeper.gamedesk.ui.common

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads the shop logo chosen in settings.
 *
 * Decoding uses the platform [BitmapFactory] only: a first bounds pass measures the image, then a
 * second pass decodes it downsampled so a huge photo never exhausts memory. A missing file, a
 * revoked permission, or a corrupt image simply yields no logo instead of a crash.
 */
object ShopLogoDecoder {

    /** Largest power-of-two downsample that keeps both dimensions at or above [maxDim]. */
    fun sampleSizeFor(width: Int, height: Int, maxDim: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= maxDim && height / (sample * 2) >= maxDim) {
            sample *= 2
        }
        return sample
    }

    suspend fun decode(resolver: ContentResolver, uriString: String, maxDim: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            try {
                val uri = Uri.parse(uriString)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    ?: return@withContext null
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
                }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            } catch (_: Exception) {
                null
            }
        }
}

/** Shows the logo at [uriString], or nothing when there is none or it cannot be read. */
@Composable
fun ShopLogoImage(uriString: String?, modifier: Modifier = Modifier, maxDim: Int = 256) {
    if (uriString == null) return
    val context = LocalContext.current
    var bitmap by remember(uriString) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uriString) {
        bitmap = ShopLogoDecoder.decode(context.contentResolver, uriString, maxDim)
    }
    bitmap?.let { Image(bitmap = it.asImageBitmap(), contentDescription = null, modifier = modifier) }
}
