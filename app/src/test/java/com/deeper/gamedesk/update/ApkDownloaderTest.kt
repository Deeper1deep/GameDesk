package com.deeper.gamedesk.update

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The downloader against a real local HTTP server: interrupted, padded, corrupted and rejected
 * downloads must leave no installable file, and only a verified one is promoted to its final name.
 */
class ApkDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private val payload = ByteArray(300_000) { (it % 251).toByte() }

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
    }

    @After
    fun stopServer() = server.stop(0)

    private fun serve(path: String, declared: Long, body: ByteArray, status: Int = 200) {
        server.createContext(path) { exchange ->
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1)
            } else {
                exchange.sendResponseHeaders(200, declared)
                exchange.responseBody.use { it.write(body) }
            }
            exchange.close()
        }
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    private fun updatesDir() = File(tmp.root, "updates")

    private fun downloader() = ApkDownloader { tmp.root }

    private fun leftovers(): List<String> = updatesDir().list()?.toList().orEmpty()

    @Test
    fun aCompleteVerifiedDownloadIsPromotedToItsFinalName(): Unit = runBlocking {
        serve("/ok.apk", payload.size.toLong(), payload)
        var verified: File? = null
        val result = downloader().download(
            url("/ok.apk"), "GameDesk-1.1.0.apk", payload.size.toLong(),
            verify = { file -> verified = file; assertTrue(file.name.endsWith(".part")); null },
        ) {}
        assertTrue(result is DownloadResult.Done)
        val done = (result as DownloadResult.Done).file
        assertEquals("GameDesk-1.1.0.apk", done.name)
        assertTrue(done.readBytes().contentEquals(payload))
        assertEquals(listOf("GameDesk-1.1.0.apk"), leftovers())
        // Verification saw the partial file, before the final name existed.
        assertFalse(verified!!.exists())
    }

    @Test
    fun aRejectedFileIsDeletedAndNeverGetsTheFinalName(): Unit = runBlocking {
        serve("/bad.apk", payload.size.toLong(), payload)
        val result = downloader().download(
            url("/bad.apk"), "GameDesk-1.1.0.apk", payload.size.toLong(),
            verify = { DownloadFailure.CORRUPT },
        ) {}
        assertEquals(DownloadResult.Failed(DownloadFailure.CORRUPT), result)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun anInterruptedDownloadIsFailedAndLeavesNothing(): Unit = runBlocking {
        // Promises 300 KB, sends 100 KB, then the connection ends.
        serve("/cut.apk", payload.size.toLong(), payload.copyOf(100_000))
        var verifyCalled = false
        val result = downloader().download(
            url("/cut.apk"), "GameDesk-1.1.0.apk", payload.size.toLong(),
            verify = { verifyCalled = true; null },
        ) {}
        assertTrue(result is DownloadResult.Failed)
        assertFalse("verification must not run on a short download", verifyCalled)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun aServerThatDisagreesWithThePublishedSizeIsRefusedEarly(): Unit = runBlocking {
        serve("/big.apk", payload.size.toLong(), payload)
        val result = downloader().download(
            url("/big.apk"), "GameDesk-1.1.0.apk", expectedSizeBytes = 1_000L,
        ) {}
        assertEquals(DownloadResult.Failed(DownloadFailure.INCOMPLETE), result)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun httpErrorsFailWithoutCreatingFiles(): Unit = runBlocking {
        serve("/gone.apk", 0, ByteArray(0), status = 404)
        val result = downloader().download(url("/gone.apk"), "GameDesk-1.1.0.apk", null) {}
        assertEquals(DownloadResult.Failed(DownloadFailure.HTTP), result)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun staleFilesFromEarlierAttemptsAreClearedBeforeANewDownload(): Unit = runBlocking {
        updatesDir().mkdirs()
        File(updatesDir(), "GameDesk-0.9.0.apk").writeBytes(byteArrayOf(1))
        File(updatesDir(), "GameDesk-1.1.0.apk.part").writeBytes(byteArrayOf(2))
        serve("/ok.apk", payload.size.toLong(), payload)
        val result = downloader().download(url("/ok.apk"), "GameDesk-1.1.0.apk", payload.size.toLong()) {}
        assertTrue(result is DownloadResult.Done)
        assertEquals(listOf("GameDesk-1.1.0.apk"), leftovers())
    }
}
