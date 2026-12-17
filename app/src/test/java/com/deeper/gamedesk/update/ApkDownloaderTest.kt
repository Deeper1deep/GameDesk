package com.deeper.gamedesk.update

import java.io.File
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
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

    /** Minimal HTTP/1.1 server on a loopback socket (the JDK's HttpServer is not on the Android test classpath). */
    private class Route(val status: Int, val declared: Long, val body: ByteArray)

    private lateinit var server: ServerSocket
    private val routes = ConcurrentHashMap<String, Route>()
    private val payload = ByteArray(300_000) { (it % 251).toByte() }

    @Before
    fun startServer() {
        server = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: SocketException) { return@Thread }
                Thread {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return@use
                        while (true) { val line = reader.readLine() ?: break; if (line.isEmpty()) break }
                        val route = routes[path]
                        val out = s.getOutputStream()
                        if (route == null || route.status != 200) {
                            out.write("HTTP/1.1 ${route?.status ?: 404} X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        } else {
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${route.declared}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(route.body)
                        }
                        out.flush()
                    }
                }.start()
            }
        }.also { it.isDaemon = true }.start()
    }

    @After
    fun stopServer() = server.close()

    private fun serve(path: String, declared: Long, body: ByteArray, status: Int = 200) {
        routes[path] = Route(status, declared, body)
    }

    private fun url(path: String) = "http://127.0.0.1:${server.localPort}$path"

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
