package com.deeper.gamedesk.update

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import org.json.JSONObject

/** Where the published release metadata lives: the GameDesk-Updates repo, on its default branch. */
const val LATEST_JSON_URL =
    "https://raw.githubusercontent.com/Deeper1deep/GameDesk-Updates/main/latest.json"

/** What latest.json says about the newest published release. */
data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val apkUrl: String,
    val sha256: String? = null,
    val sizeBytes: Long? = null,
    /** SHA-256 of the signing certificate the release is signed with, when latest.json names it. */
    val signingCertSha256: String? = null,
)

/** Why a check could not answer. */
enum class FailureReason { NETWORK, TIMEOUT, MALFORMED, HTTP }

/** The outcome of one check. */
sealed interface UpdateResult {
    /** The installed build is the newest one published. */
    data object UpToDate : UpdateResult

    /** A newer build is published. */
    data class Available(val info: UpdateInfo) : UpdateResult

    /** The check could not answer. Callers show a quiet note, never an error dialog. */
    data class Failed(val reason: FailureReason) : UpdateResult
}

/** A published build is newer than the installed one only when its versionCode is higher. */
fun isNewer(remoteVersionCode: Int, installedVersionCode: Int): Boolean =
    remoteVersionCode > installedVersionCode

/**
 * Parsing of latest.json, kept separate from the network so it can be tested on its own.
 */
object UpdateJson {

    /**
     * Returns the release described by [body], or null when the body is not usable: not JSON,
     * or missing a positive versionCode, a versionName, or an apkUrl. Fields this build does not
     * know are ignored, so a field added to latest.json later cannot break an older app.
     */
    fun parse(body: String): UpdateInfo? {
        val text = body.trim()
        if (text.isEmpty()) return null
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            return null
        }
        val versionName = json.optString("versionName").trim()
        val apkUrl = json.optString("apkUrl").trim()
        val versionCode = json.optInt("versionCode", 0)
        if (versionName.isEmpty() || apkUrl.isEmpty() || versionCode <= 0) return null
        val sha256 = json.optString("sha256").trim().ifEmpty { null }
        val sizeBytes = if (json.has("sizeBytes") && !json.isNull("sizeBytes")) {
            json.optLong("sizeBytes", 0L)
        } else {
            0L
        }
        return UpdateInfo(
            versionName = versionName,
            versionCode = versionCode,
            apkUrl = apkUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes.takeIf { it > 0L },
            signingCertSha256 = json.optString("signingCertSha256").trim().ifEmpty { null },
        )
    }
}

/** Thrown by [HttpFetcher] when the server answers with a status outside 2xx. */
class HttpStatusException(val status: Int) : IOException("HTTP $status")

/**
 * Fetches latest.json and decides whether a newer build is published.
 *
 * [check] never throws: every way the network or the file can fail comes back as
 * [UpdateResult.Failed]. It is a suspend function so the caller runs it off the main thread.
 */
class UpdateChecker(private val fetch: (String) -> String) {

    suspend fun check(installedVersionCode: Int): UpdateResult {
        val body = try {
            fetch(LATEST_JSON_URL)
        } catch (timeout: SocketTimeoutException) {
            return UpdateResult.Failed(FailureReason.TIMEOUT)
        } catch (http: HttpStatusException) {
            return UpdateResult.Failed(FailureReason.HTTP)
        } catch (io: IOException) {
            return UpdateResult.Failed(FailureReason.NETWORK)
        } catch (other: Exception) {
            return UpdateResult.Failed(FailureReason.NETWORK)
        }
        if (body.isBlank()) return UpdateResult.Failed(FailureReason.NETWORK)
        val info = UpdateJson.parse(body) ?: return UpdateResult.Failed(FailureReason.MALFORMED)
        return if (isNewer(info.versionCode, installedVersionCode)) {
            UpdateResult.Available(info)
        } else {
            UpdateResult.UpToDate
        }
    }
}

/**
 * The real network call, on plain [HttpURLConnection] so the app needs no HTTP library.
 * Short timeouts: a settings screen should never wait long on the network.
 */
object HttpFetcher {

    private const val CONNECT_TIMEOUT_MILLIS = 5_000
    private const val READ_TIMEOUT_MILLIS = 10_000
    private const val MAX_BODY_CHARS = 64 * 1024

    fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            val status = connection.responseCode
            if (status !in 200..299) throw HttpStatusException(status)
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (text.length > MAX_BODY_CHARS) text.substring(0, MAX_BODY_CHARS) else text
        } finally {
            connection.disconnect()
        }
    }
}
