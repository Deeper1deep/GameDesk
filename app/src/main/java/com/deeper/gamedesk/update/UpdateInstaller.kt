package com.deeper.gamedesk.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Hands a downloaded APK to Android's own installer. There is no silent install here: the user
 * still confirms in the system prompt, which is the only way an app should update itself.
 */
object UpdateInstaller {

    const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    /** The provider authority declared in the manifest for cache/updates. */
    fun authority(context: Context): String = "${context.packageName}.updates"

    /** The intent that opens the system installer, or null when the file cannot be shared. */
    fun installIntent(context: Context, file: File): Intent? = try {
        val uri = FileProvider.getUriForFile(context, authority(context), file)
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } catch (missing: Exception) {
        null
    }
}
