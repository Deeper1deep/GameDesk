package com.deeper.gamedesk.data.sync

import com.deeper.gamedesk.data.backup.BackupRepository
import com.deeper.gamedesk.data.db.Product
import com.deeper.gamedesk.testutil.value
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End-to-end pairing and snapshot sync over a loopback socket: real ECDH,
 * real frames, real Room databases on both sides. No sleeps — tests wait on
 * state flows and job completion.
 */
@RunWith(RobolectricTestRunner::class)
class SyncLoopbackTest {

    private lateinit var primary: SyncDevice
    private lateinit var mirror: SyncDevice

    @Before
    fun setUp() {
        primary = SyncDevice()
        mirror = SyncDevice()
    }

    @After
    fun tearDown() {
        primary.close()
        mirror.close()
    }

    private suspend fun awaitServerPort(): Int = withTimeout(10_000) {
        while (primary.sync.serverPort <= 0) delay(10)
        primary.sync.serverPort
    }

    private suspend fun configureBoth() {
        primary.sync.configure(DeviceRole.PRIMARY, "primary")
        mirror.sync.configure(DeviceRole.MIRROR, "mirror")
    }

    private suspend fun pair(confirm: Boolean = true) {
        val port = awaitServerPort()
        primary.sync.beginPairingSession()
        val pairing = kotlinx.coroutines.coroutineScope {
            val job = async { mirror.sync.pairWith("127.0.0.1", port) }
            withTimeout(10_000) {
                primary.sync.status.first { it.phase == SyncPhase.PAIRING_CONFIRM }
                mirror.sync.status.first { it.phase == SyncPhase.PAIRING_CONFIRM }
            }
            assertEquals(
                primary.sync.status.value.pairingCode,
                mirror.sync.status.value.pairingCode,
            )
            primary.sync.confirmPairing(confirm)
            mirror.sync.confirmPairing(confirm)
            job
        }
        pairing.await()
    }

    @Test
    fun pairingAndSyncRoundTripOverLoopback(): Unit = runBlocking {
        configureBoth()
        primary.db.backupDao().insertProducts(
            listOf(Product(1, "pepsi", "drinks", 1000, 600, 5, 1, true, true)),
        )
        pair()
        assertEquals(1, primary.db.syncPeerDao().all().size)
        assertEquals(1, mirror.db.syncPeerDao().all().size)
        // Stored secret is ciphertext, not the raw pairing secret.
        val stored = mirror.db.syncPeerDao().all().single()
        assertTrue(stored.encryptedSecret.isNotEmpty())
        assertEquals(12, stored.secretNonce.size)

        mirror.sync.syncNow("127.0.0.1", awaitServerPort())
        assertEquals(5, mirror.db.backupDao().allProducts().single().stockQty)
        val mirrorState = mirror.db.syncStateDao().get()!!
        assertEquals(1L, mirrorState.generation)
        assertTrue(mirrorState.lastSuccessfulSyncAt != null)
        assertEquals(1L, primary.db.syncStateDao().get()!!.generation)

        // Second sync: new generation, updated stock, no duplicates.
        primary.db.productDao().update(Product(1, "pepsi", "drinks", 1000, 600, 2, 1, true, true))
        mirror.sync.syncNow("127.0.0.1", awaitServerPort())
        assertEquals(2, mirror.db.backupDao().allProducts().single().stockQty)
        assertEquals(1, mirror.db.backupDao().allProducts().size)
        assertEquals(2L, mirror.db.syncStateDao().get()!!.generation)
    }

    @Test
    fun firstSyncOverExistingMirrorDataNeedsConfirmation(): Unit = runBlocking {
        configureBoth()
        primary.db.backupDao().insertProducts(
            listOf(Product(1, "pepsi", "drinks", 1000, 600, 5, 1, true, true)),
        )
        // Mirror already holds business data before its first sync: that is
        // not silently overwritten — explicit confirmation is required.
        mirror.db.backupDao().insertProducts(
            listOf(Product(9, "local-only", "drinks", 500, 300, 3, 1, true, true)),
        )
        pair()
        val error = assertThrows(SyncException::class.java) {
            runBlocking { mirror.sync.syncNow("127.0.0.1", awaitServerPort()) }
        }
        assertEquals(SyncError.DIVERGED, error.error)
        assertEquals(1, mirror.db.backupDao().allProducts().size)
        assertEquals(9L, mirror.db.backupDao().allProducts().single().id)

        mirror.sync.syncNow("127.0.0.1", awaitServerPort(), overwriteConfirmed = true)
        assertEquals(1, mirror.db.backupDao().allProducts().size)
        assertEquals(1L, mirror.db.backupDao().allProducts().single().id)
        assertEquals(5, mirror.db.backupDao().allProducts().single().stockQty)
    }

    @Test
    fun pairingRejectedWhenOwnerDoesNotConfirm(): Unit = runBlocking {
        configureBoth()
        val port = awaitServerPort()
        primary.sync.beginPairingSession()
        val pairing = async {
            runCatching { mirror.sync.pairWith("127.0.0.1", port) }
        }
        withTimeout(10_000) {
            primary.sync.status.first { it.phase == SyncPhase.PAIRING_CONFIRM }
            mirror.sync.status.first { it.phase == SyncPhase.PAIRING_CONFIRM }
        }
        primary.sync.confirmPairing(false)
        mirror.sync.confirmPairing(false)
        val result = pairing.await()
        assertTrue(result.isFailure)
        assertTrue(primary.db.syncPeerDao().all().isEmpty())
        assertTrue(mirror.db.syncPeerDao().all().isEmpty())
    }

    @Test
    fun unpairedDeviceCannotSync(): Unit = runBlocking {
        configureBoth()
        // Mirror has no paired peer at all.
        val error = assertThrows(SyncException::class.java) {
            runBlocking { mirror.sync.syncNow("127.0.0.1", awaitServerPort()) }
        }
        assertEquals(SyncError.UNAUTHORIZED, error.error)
    }

    @Test
    fun unpairInvalidatesTrust(): Unit = runBlocking {
        configureBoth()
        pair()
        val peerId = primary.db.syncPeerDao().all().single().peerDeviceId
        primary.sync.unpair(peerId)
        assertTrue(primary.db.syncPeerDao().all().isEmpty())
        // Mirror still thinks it is paired; primary must refuse it now.
        val error = assertThrows(SyncException::class.java) {
            runBlocking { mirror.sync.syncNow("127.0.0.1", awaitServerPort()) }
        }
        assertEquals(SyncError.UNAUTHORIZED, error.error)
    }

    @Test
    fun deviceIdentityPersistsAcrossReconfiguration(): Unit = runBlocking {
        primary.sync.configure(DeviceRole.PRIMARY, "primary")
        val first = primary.db.syncStateDao().get()!!.deviceId
        primary.sync.setSyncEnabled(false)
        primary.sync.setSyncEnabled(true)
        primary.sync.renameDevice("renamed")
        val after = primary.db.syncStateDao().get()!!
        assertEquals(first, after.deviceId)
        assertEquals("renamed", after.deviceLabel)
        // A different installation gets a different identity.
        mirror.sync.configure(DeviceRole.MIRROR, "mirror")
        assertNotEquals(first, mirror.db.syncStateDao().get()!!.deviceId)
    }

    @Test
    fun syncDisabledByDefaultUntilConfigured(): Unit = runBlocking {
        assertNull(primary.db.syncStateDao().get())
        assertEquals(-1, primary.sync.serverPort)
        primary.sync.startIfEnabled()
        assertEquals(-1, primary.sync.serverPort)
    }

    @Test
    fun backupExcludesSyncAndRestoreKeepsIdentityAndPeers(): Unit = runBlocking {
        configureBoth()
        pair()
        val identityBefore = mirror.db.syncStateDao().get()!!.deviceId
        val backup = BackupRepository(mirror.db, mirror.time, mirror.audit, null, null)
        val out = ByteArrayOutputStream()
        backup.exportTo(out).value()
        val text = out.toString(Charsets.UTF_8.name())
        assertTrue(!text.contains("sync_state"))
        assertTrue(!text.contains("sync_peer"))
        assertTrue(!text.contains("encrypted_secret"))
        assertTrue(!text.contains(identityBefore))
        val peerId = mirror.db.syncPeerDao().all().single().peerDeviceId
        assertTrue(!text.contains(peerId))
        val root = org.json.JSONObject(text)
        assertTrue(!root.has("sync_state"))
        assertTrue(!root.has("sync_peer"))
        // Restore (as an unconfigured-policy repository, e.g. after returning
        // to primary) must not clone or wipe device identity/trust.
        backup.importJson(text).value()
        assertEquals(identityBefore, mirror.db.syncStateDao().get()!!.deviceId)
        assertEquals(1, mirror.db.syncPeerDao().all().size)
    }

    @Test
    fun concurrentSyncOnMirrorIsBusy(): Unit = runBlocking {
        configureBoth()
        val port = awaitServerPort()
        primary.sync.beginPairingSession()
        val pairing = async { mirror.sync.pairWith("127.0.0.1", port) }
        // Both endpoints must have installed their confirmation deferreds
        // before either confirmation is sent. The mirror can publish its
        // PAIRING_CONFIRM state slightly before the primary does.
        withTimeout(10_000) {
            primary.sync.status.first { it.phase == SyncPhase.PAIRING_CONFIRM }
            mirror.sync.status.first { it.phase == SyncPhase.PAIRING_CONFIRM }
        }
        assertEquals(
            primary.sync.status.value.pairingCode,
            mirror.sync.status.value.pairingCode,
        )

        // Pairing owns the mirror connection mutex; an overlapping sync must
        // fail locally with BUSY without opening a competing socket.
        val error = assertThrows(SyncException::class.java) {
            runBlocking { mirror.sync.syncNow("127.0.0.1", port) }
        }
        assertEquals(SyncError.BUSY, error.error)

        primary.sync.confirmPairing(true)
        mirror.sync.confirmPairing(true)
        pairing.await()
        assertEquals(1, primary.db.syncPeerDao().all().size)
        assertEquals(1, mirror.db.syncPeerDao().all().size)
    }
}
