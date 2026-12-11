package com.deeper.gamedesk.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.repo.AuditLogger
import com.deeper.gamedesk.testutil.FakeTimeSource
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * SecretStore for tests: Robolectric has no Android Keystore, so the secret
 * is wrapped with an in-memory AES key. Same contract as production —
 * ciphertext + nonce out, raw secret never stored.
 */
class FakeSecretStore : SecretStore {
    private val key = SyncCrypto.randomBytes(32)

    override fun encrypt(secret: ByteArray): Pair<ByteArray, ByteArray> {
        val (nonce, ciphertext) = SyncCrypto.encrypt(key, secret, ByteArray(0))
        return ciphertext to nonce
    }

    override fun decrypt(ciphertext: ByteArray, nonce: ByteArray): ByteArray =
        SyncCrypto.decrypt(key, nonce, ciphertext, ByteArray(0))

    @Suppress("unused")
    private fun unused() = SecretKeySpec(key, "AES")
}

/** One device: in-memory DB seeded like a fresh install, manager, fake clock. */
class SyncDevice {
    val db: GameDeskDatabase = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        GameDeskDatabase::class.java,
    ).allowMainThreadQueries()
        .addCallback(GameDeskDatabase.SEED_CALLBACK)
        .build()

    val time = FakeTimeSource()
    val audit = AuditLogger(db.auditDao(), time, null)
    val roleProvider = SyncRoleProvider(db)
    val secretStore = FakeSecretStore()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val sync = SyncManager(
        context = null,
        db = db,
        time = time,
        audit = audit,
        roleProvider = roleProvider,
        secretStore = secretStore,
        scope = scope,
    )

    fun close() {
        sync.stopServer()
        scope.cancel()
        db.close()
    }
}
