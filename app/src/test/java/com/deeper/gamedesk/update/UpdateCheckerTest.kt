package com.deeper.gamedesk.update

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Robolectric supplies a real org.json, so the parser is exercised as it runs on the device.
 * The network is never touched: every case injects its own fetch.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {

    private val published = """
        {
          "versionName": "0.2.0",
          "versionCode": 2,
          "apkUrl": "https://github.com/Deeper1deep/GameDesk-Updates/releases/download/v0.2.0/GameDesk-0.2.0.apk",
          "sha256": "a796b3b9",
          "sizeBytes": 1585347,
          "signingCertSha256": "f5d511ba"
        }
    """.trimIndent()

    @Test
    fun higherVersionCodeIsNewer() {
        assertTrue(isNewer(remoteVersionCode = 2, installedVersionCode = 1))
    }

    @Test
    fun sameVersionCodeIsNotNewer() {
        assertFalse(isNewer(remoteVersionCode = 2, installedVersionCode = 2))
    }

    @Test
    fun lowerVersionCodeIsNotNewer() {
        assertFalse(isNewer(remoteVersionCode = 1, installedVersionCode = 2))
    }

    @Test
    fun parsesThePublishedShape() {
        val info = UpdateJson.parse(published)
        assertEquals("0.2.0", info?.versionName)
        assertEquals(2, info?.versionCode)
        assertEquals(
            "https://github.com/Deeper1deep/GameDesk-Updates/releases/download/v0.2.0/GameDesk-0.2.0.apk",
            info?.apkUrl,
        )
        assertEquals("a796b3b9", info?.sha256)
        assertEquals(1585347L, info?.sizeBytes)
    }

    @Test
    fun ignoresFieldsItDoesNotKnow() {
        val info = UpdateJson.parse(
            """{"versionName":"1.0.0","versionCode":7,"apkUrl":"https://example.test/a.apk","addedLater":true}""",
        )
        assertEquals(7, info?.versionCode)
        assertNull(info?.sha256)
        assertNull(info?.sizeBytes)
    }

    @Test
    fun rejectsMalformedJson() {
        assertNull(UpdateJson.parse("{not json"))
    }

    @Test
    fun rejectsBlankBody() {
        assertNull(UpdateJson.parse("   "))
    }

    @Test
    fun rejectsMissingVersionCode() {
        assertNull(UpdateJson.parse("""{"versionName":"1.0.0","apkUrl":"https://example.test/a.apk"}"""))
    }

    @Test
    fun rejectsNonPositiveVersionCode() {
        assertNull(UpdateJson.parse("""{"versionName":"1.0.0","versionCode":0,"apkUrl":"https://example.test/a.apk"}"""))
    }

    @Test
    fun rejectsMissingVersionName() {
        assertNull(UpdateJson.parse("""{"versionCode":3,"apkUrl":"https://example.test/a.apk"}"""))
    }

    @Test
    fun rejectsMissingApkUrl() {
        assertNull(UpdateJson.parse("""{"versionName":"1.0.0","versionCode":3}"""))
    }

    @Test
    fun availableWhenPublishedIsNewer() = runBlocking {
        val result = UpdateChecker { published }.check(installedVersionCode = 1)
        assertTrue(result is UpdateResult.Available)
        assertEquals("0.2.0", (result as UpdateResult.Available).info.versionName)
    }

    @Test
    fun upToDateWhenInstalledIsCurrent() = runBlocking {
        val result = UpdateChecker { published }.check(installedVersionCode = 2)
        assertEquals(UpdateResult.UpToDate, result)
    }

    @Test
    fun offlineIsReportedNotThrown() = runBlocking {
        val result = UpdateChecker { throw IOException("offline") }.check(1)
        assertEquals(UpdateResult.Failed(FailureReason.NETWORK), result)
    }

    @Test
    fun timeoutIsReportedNotThrown() = runBlocking {
        val result = UpdateChecker { throw SocketTimeoutException("slow") }.check(1)
        assertEquals(UpdateResult.Failed(FailureReason.TIMEOUT), result)
    }

    @Test
    fun httpErrorIsReportedNotThrown() = runBlocking {
        val result = UpdateChecker { throw HttpStatusException(503) }.check(1)
        assertEquals(UpdateResult.Failed(FailureReason.HTTP), result)
    }

    @Test
    fun malformedBodyIsReportedNotThrown() = runBlocking {
        val result = UpdateChecker { "<html>404</html>" }.check(1)
        assertEquals(UpdateResult.Failed(FailureReason.MALFORMED), result)
    }

    @Test
    fun blankBodyIsReportedNotThrown() = runBlocking {
        val result = UpdateChecker { "" }.check(1)
        assertEquals(UpdateResult.Failed(FailureReason.NETWORK), result)
    }
}
