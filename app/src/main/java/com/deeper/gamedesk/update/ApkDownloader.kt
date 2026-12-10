package com.deeper.gamedesk.update

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Why a download could not finish. */
enum class DownloadFailure { NETWORK, TIMEOUT, STORAGE, HTTP }

/** The outcome of one download. */
sealed interface DownloadResult {
    data class Done(val file: File) : DownloadResult
    data class Failed(val reason: DownloadFailure) : DownloadResult
}

/**
 * Downloads the APK into the app's own cache, reporting progress as a 0..100 percentage.
 * It never throws: every failure comes back as [DownloadResult.Failed], and a half-written file
 * is deleted before returning.
 */
class ApkDownloader(private val cacheDir: () -> File) {

    suspend fun download(
        url: String,
        fileName: String,
        onProgress: (Int) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val directory = File(cacheDir(), "updates")
        if (!directory.exists() && !directory.mkdirs()) return@withContext DownloadResult.Failed(DownloadFailure.STORAGE)
        val target = File(directory, fileName)
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MILLIS
                readTimeout = READ_TIMEOUT_MILLIS
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/octet-stream")
            }
            val status = connection.responseCode
            if (status !in 200..299) return@withContext DownloadResult.Failed(DownloadFailure.HTTP)
            val total = connection.contentLengthLong
            var written = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0L) onProgress(((written * 100) / total).toInt().coerceIn(0, 100))
                    }
                    output.flush()
                }
            }
            if (written <= 0L) {
                target.delete()
                return@withContext DownloadResult.Failed(DownloadFailure.NETWORK)
            }
            onProgress(100)
            DownloadResult.Done(target)
        } catch (timeout: SocketTimeoutException) {
            target.delete()
            DownloadResult.Failed(DownloadFailure.TIMEOUT)
        } catch (io: IOException) {
            target.delete()
            DownloadResult.Failed(DownloadFailure.NETWORK)
        } catch (storage: SecurityException) {
            target.delete()
            DownloadResult.Failed(DownloadFailure.STORAGE)
        } catch (other: Exception) {
            target.delete()
            DownloadResult.Failed(DownloadFailure.NETWORK)
        } finally {
            connection?.disconnect()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val READ_TIMEOUT_MILLIS = 30_000
    }
}
