package com.deeper.gamedesk.update

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Why a download could not finish or was refused. The last four come from verification: the
 * file arrived but must not be installed.
 */
enum class DownloadFailure {
    NETWORK, TIMEOUT, STORAGE, HTTP,

    /** The file is shorter or longer than the published size: an interrupted or padded download. */
    INCOMPLETE,

    /** The file's hash differs from the published one, or it is not a readable package. */
    CORRUPT,

    /** A different app, a stale or downgraded version, or a signing key that is not ours. */
    UNTRUSTED,

    /** The published release carries no size or hash, so it cannot be checked and is refused. */
    UNVERIFIABLE,
}

/** The outcome of one download. */
sealed interface DownloadResult {
    data class Done(val file: File) : DownloadResult
    data class Failed(val reason: DownloadFailure) : DownloadResult
}

/**
 * Downloads the APK into the app's own cache, reporting progress as a 0..100 percentage.
 * It never throws: every failure comes back as [DownloadResult.Failed].
 *
 * The bytes land in a `.part` file first. Only a complete download that passes [verify] is renamed
 * to its final `.apk` name, so a [DownloadResult.Done] file is by construction verified and an
 * interrupted, short, oversized or rejected download never leaves an installable file behind. Old
 * files in the updates folder are removed before each attempt.
 */
class ApkDownloader(private val cacheDir: () -> File) {

    /**
     * @param expectedSizeBytes the published size; a response that disagrees, or streams more than
     *   this, is stopped. Null skips only this early check ([verify] still decides).
     * @param verify runs on the completed `.part` file; a non-null result rejects it.
     */
    suspend fun download(
        url: String,
        fileName: String,
        expectedSizeBytes: Long? = null,
        verify: (File) -> DownloadFailure? = { null },
        onProgress: (Int) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val directory = File(cacheDir(), "updates")
        if (!directory.exists() && !directory.mkdirs()) return@withContext DownloadResult.Failed(DownloadFailure.STORAGE)
        directory.listFiles()?.forEach { it.delete() }
        val target = File(directory, fileName)
        val partial = File(directory, "$fileName.part")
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
            if (expectedSizeBytes != null && total > 0L && total != expectedSizeBytes) {
                return@withContext DownloadResult.Failed(DownloadFailure.INCOMPLETE)
            }
            var written = 0L
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        written += read
                        // Never write more than the release says exists.
                        if (expectedSizeBytes != null && written > expectedSizeBytes) {
                            partial.delete()
                            return@withContext DownloadResult.Failed(DownloadFailure.INCOMPLETE)
                        }
                        output.write(buffer, 0, read)
                        if (total > 0L) onProgress(((written * 100) / total).toInt().coerceIn(0, 100))
                    }
                    output.flush()
                }
            }
            // A stream that ends early is an interrupted download, not a smaller file.
            if (written <= 0L || (total > 0L && written != total)) {
                partial.delete()
                return@withContext DownloadResult.Failed(DownloadFailure.NETWORK)
            }
            val rejected = verify(partial)
            if (rejected != null) {
                partial.delete()
                return@withContext DownloadResult.Failed(rejected)
            }
            if (!partial.renameTo(target)) {
                partial.delete()
                return@withContext DownloadResult.Failed(DownloadFailure.STORAGE)
            }
            onProgress(100)
            DownloadResult.Done(target)
        } catch (timeout: SocketTimeoutException) {
            partial.delete()
            DownloadResult.Failed(DownloadFailure.TIMEOUT)
        } catch (io: IOException) {
            partial.delete()
            DownloadResult.Failed(DownloadFailure.NETWORK)
        } catch (storage: SecurityException) {
            partial.delete()
            DownloadResult.Failed(DownloadFailure.STORAGE)
        } catch (other: Exception) {
            partial.delete()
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
