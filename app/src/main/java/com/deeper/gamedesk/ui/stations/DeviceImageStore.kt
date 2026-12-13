package com.deeper.gamedesk.ui.stations

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.deeper.gamedesk.data.db.StationType
import com.deeper.gamedesk.ui.common.ShopLogoDecoder
import com.deeper.gamedesk.ui.theme.Sizes
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Photos the owner picked for the type cards. Each is copied into the app's own storage, so it
 * survives the original being moved or deleted, and its path is kept in SharedPreferences under a
 * key of its own per type. Like the theme choice this needs no database migration.
 */
object DeviceImageStore {
    private const val PREFS = "gamedesk_device_images"
    private const val DIR = "device_images"
    private const val MAX_DIM = 1024
    private const val JPEG_QUALITY = 88

    fun prefKey(type: StationType): String = "device_image_${type.name}"

    fun fileNameFor(type: StationType): String = "${type.name.lowercase()}.jpg"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The picked photo of [type], or null when there is none or its file is gone. */
    fun customFile(context: Context, type: StationType): File? {
        val path = prefs(context).getString(prefKey(type), null) ?: return null
        return File(path).takeIf { it.isFile }
    }

    /**
     * Decodes the picked image downsampled (so a huge photo never exhausts memory), writes it to
     * app storage and remembers its path. False when it could not be read or written; nothing
     * is changed then.
     */
    suspend fun save(context: Context, type: StationType, source: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            val bitmap = ShopLogoDecoder.decode(context.contentResolver, source.toString(), MAX_DIM)
                ?: return@withContext false
            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            val target = File(dir, fileNameFor(type))
            val temp = File(dir, fileNameFor(type) + ".tmp")
            val written = temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            if (!written) {
                temp.delete()
                return@withContext false
            }
            temp.copyTo(target, overwrite = true)
            temp.delete()
            prefs(context).edit().putString(prefKey(type), target.absolutePath).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Forgets the picked photo, so the bundled one (or the placeholder) shows again. */
    fun reset(context: Context, type: StationType) {
        customFile(context, type)?.delete()
        prefs(context).edit().remove(prefKey(type)).apply()
    }
}

/** Which types have a picked photo right now, as observable state: a change redraws the cards. */
@Stable
class DeviceImages internal constructor(private val context: Context) {
    private val versions = mutableStateMapOf<StationType, Long>()

    init {
        StationType.entries.forEach { refresh(it) }
    }

    /** The picked photo's modification time, or null when the type uses its bundled photo. */
    fun customVersion(type: StationType): Long? = versions[type]

    fun customFile(type: StationType): File? = DeviceImageStore.customFile(context, type)

    private fun refresh(type: StationType) {
        val file = DeviceImageStore.customFile(context, type)
        if (file == null) versions.remove(type) else versions[type] = file.lastModified()
    }

    suspend fun save(type: StationType, source: Uri): Boolean {
        val saved = DeviceImageStore.save(context, type, source)
        refresh(type)
        return saved
    }

    fun reset(type: StationType) {
        DeviceImageStore.reset(context, type)
        refresh(type)
    }
}

@Composable
fun rememberDeviceImages(): DeviceImages {
    val context = LocalContext.current.applicationContext
    return remember(context) { DeviceImages(context) }
}

/**
 * The picture of a type: the owner's picked photo if there is one, else the bundled photo, else a
 * placeholder icon. It only fills its [modifier]; put it inside a dark panel, because the photos
 * have a black background.
 */
@Composable
internal fun DeviceTypeImage(type: StationType, images: DeviceImages, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val version = images.customVersion(type)
    var custom by remember(type, version) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(type, version) {
        custom = if (version == null) {
            null
        } else {
            images.customFile(type)?.let { file ->
                ShopLogoDecoder.decode(context.contentResolver, Uri.fromFile(file).toString(), 1024)?.asImageBitmap()
            }
        }
    }
    val loaded = custom
    val bundled = BuiltInDeviceImages[type]
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else if (bundled != null) {
        Image(painter = painterResource(bundled), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.SportsEsports,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(Sizes.iconMd * 2),
            )
        }
    }
}
