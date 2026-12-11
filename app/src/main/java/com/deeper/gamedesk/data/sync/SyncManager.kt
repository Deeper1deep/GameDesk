package com.deeper.gamedesk.data.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.deeper.gamedesk.billing.TimeSource
import com.deeper.gamedesk.data.db.GameDeskDatabase
import com.deeper.gamedesk.data.db.SyncPeer
import com.deeper.gamedesk.data.db.SyncState
import com.deeper.gamedesk.data.repo.AuditAction
import com.deeper.gamedesk.data.repo.AuditLogger
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A primary found by NSD discovery. The label is display only, never trust. */
data class DiscoveredPrimary(
    val serviceName: String,
    val deviceId: String?,
    val label: String,
    val host: String?,
    val port: Int,
)

enum class SyncPhase {
    IDLE, DISCOVERING, PAIRING_WAITING, PAIRING_CONFIRM, CONNECTING,
    AUTHENTICATING, DOWNLOADING, APPLYING, SUCCESS, ERROR,
}

data class SyncStatus(
    val phase: SyncPhase = SyncPhase.IDLE,
    val pairingCode: String? = null,
    val peerLabel: String? = null,
    val discovered: List<DiscoveredPrimary> = emptyList(),
    val error: SyncError? = null,
    val lastSyncAt: Long? = null,
)

/**
 * Orchestrates optional same-Wi-Fi sync: device identity and role, NSD
 * discovery, ECDH pairing with a six-digit authentication string, the
 * primary's TCP snapshot server, and the mirror's snapshot download.
 *
 * Single-writer by construction: the primary only ever sends snapshots and
 * never accepts business data; the mirror only ever receives and applies
 * them. One connection at a time (mutex); a second attempt gets a busy
 * error. The server runs only while sync is enabled on a PRIMARY device,
 * in the app process — there is no background or cloud availability.
 */
class SyncManager(
    private val context: Context?,
    private val db: GameDeskDatabase,
    private val time: TimeSource,
    private val audit: AuditLogger,
    val roleProvider: SyncRoleProvider,
    private val secretStore: SecretStore,
    private val scope: CoroutineScope,
) {
    private val stateDao = db.syncStateDao()
    private val peerDao = db.syncPeerDao()

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    val config: StateFlow<SyncState?> = roleProvider.state
    fun peers(): Flow<List<SyncPeer>> = peerDao.observeAll()

    private val connectionMutex = Mutex()
    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    /** Port the server is listening on (tests bind port 0). */
    @Volatile
    var serverPort: Int = -1
        private set

    // Pairing session (primary side): active only while the owner has the
    // pairing screen open; expires, rate-limits attempts, discards keys.
    @Volatile
    private var pairingExpiresAt: Long = 0
    @Volatile
    private var pairingAttempts: Int = 0
    @Volatile
    private var pairingConfirm: CompletableDeferred<Boolean>? = null

    // Mirror side confirmation for an in-flight pairing.
    @Volatile
    private var mirrorPairingConfirm: CompletableDeferred<Boolean>? = null

    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val discoveredServices = ConcurrentHashMap<String, DiscoveredPrimary>()

    // ---- identity and role configuration -------------------------------------

    suspend fun refresh() {
        roleProvider.refresh()
        val state = roleProvider.state.value
        _status.value = _status.value.copy(lastSyncAt = state?.lastSuccessfulSyncAt)
    }

    /**
     * Explicit owner configuration. Creates the persistent device identity
     * on first configuration (secure random UUID, never from SQL, never
     * cloned by a backup restore — sync tables are not in backups).
     */
    suspend fun configure(role: DeviceRole, label: String) {
        val existing = stateDao.get()
        val now = time.wallMillis()
        val state = if (existing == null) {
            SyncState(
                deviceId = UUID.randomUUID().toString(),
                deviceLabel = label.ifBlank { DEFAULT_LABEL },
                authorityRole = role.name,
                syncEnabled = true,
                generation = 0,
                createdAt = now,
            ).also { stateDao.insert(it) }
        } else {
            existing.copy(
                deviceLabel = label.ifBlank { existing.deviceLabel },
                authorityRole = role.name,
                syncEnabled = true,
            ).also { stateDao.update(it) }
        }
        roleProvider.refresh()
        if (role == DeviceRole.PRIMARY) startServer() else stopServer()
        refresh()
    }

    suspend fun renameDevice(label: String) {
        val state = stateDao.get() ?: return
        if (label.isBlank()) return
        stateDao.update(state.copy(deviceLabel = label.trim()))
        roleProvider.refresh()
    }

    /** Stops connections/discovery. Business data and pairing are kept. */
    suspend fun setSyncEnabled(enabled: Boolean) {
        val state = stateDao.get() ?: return
        stateDao.update(state.copy(syncEnabled = enabled))
        roleProvider.refresh()
        if (enabled && state.authorityRole == DeviceRole.PRIMARY.name) {
            startServer()
        } else {
            stopServer()
            stopDiscovery()
            endPairingSession()
        }
    }

    /**
     * Returning a mirror to PRIMARY is never silent: peers must be unpaired
     * first and the owner confirms explicitly in the UI. The mirror's copy
     * is not promoted automatically under any circumstance.
     */
    suspend fun returnToPrimary() {
        val state = stateDao.get() ?: throw SyncException(SyncError.UNAUTHORIZED)
        if (peerDao.all().isNotEmpty()) {
            throw SyncException(SyncError.UNAUTHORIZED, "unpair before returning to primary")
        }
        stateDao.update(
            state.copy(
                authorityRole = DeviceRole.PRIMARY.name,
                generation = 0,
                lastSnapshotHash = null,
            ),
        )
        roleProvider.refresh()
        if (state.syncEnabled) startServer()
    }

    suspend fun unpair(peerDeviceId: String) {
        peerDao.delete(peerDeviceId)
        audit.log(AuditAction.SYNC_UNPAIRED, "sync", null, null)
    }

    // ---- server lifecycle ------------------------------------------------------

    fun startServer(requestedPort: Int = 0) {
        if (serverJob?.isActive == true) return
        serverJob = scope.launch(Dispatchers.IO) {
            val socket = try {
                ServerSocket(requestedPort)
            } catch (io: IOException) {
                _status.value = _status.value.copy(phase = SyncPhase.ERROR, error = SyncError.FAILED)
                return@launch
            }
            serverSocket = socket
            serverPort = socket.localPort
            registerService(socket.localPort)
            try {
                while (true) {
                    val client = try {
                        socket.accept()
                    } catch (io: IOException) {
                        break // closed by stopServer
                    }
                    launch { handleConnection(client) }
                }
            } finally {
                runCatching { socket.close() }
                if (serverSocket === socket) {
                    serverSocket = null
                    serverPort = -1
                }
                unregisterService()
            }
        }
    }

    fun stopServer() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        serverPort = -1
        serverJob?.cancel()
        serverJob = null
        unregisterService()
    }

    /** Starts the server when this device is an enabled primary. Called on app start. */
    suspend fun startIfEnabled() {
        refresh()
        val state = roleProvider.state.value
        if (state != null && state.syncEnabled &&
            state.authorityRole == DeviceRole.PRIMARY.name
        ) {
            startServer()
        }
    }

    // ---- pairing (primary side) ------------------------------------------------

    /** Opens a pairing session: PAIR_REQUESTs are accepted for [PAIRING_TTL_MILLIS]. */
    fun beginPairingSession() {
        pairingExpiresAt = time.wallMillis() + PAIRING_TTL_MILLIS
        pairingAttempts = 0
        _status.value = _status.value.copy(
            phase = SyncPhase.PAIRING_WAITING, pairingCode = null, error = null,
        )
    }

    fun endPairingSession() {
        pairingExpiresAt = 0
        pairingConfirm?.complete(false)
        pairingConfirm = null
        if (_status.value.phase == SyncPhase.PAIRING_WAITING ||
            _status.value.phase == SyncPhase.PAIRING_CONFIRM
        ) {
            _status.value = _status.value.copy(phase = SyncPhase.IDLE, pairingCode = null)
        }
    }

    /** Owner tapped "code matches" (or cancel) on whichever side is pairing. */
    fun confirmPairing(matches: Boolean) {
        pairingConfirm?.complete(matches)
        mirrorPairingConfirm?.complete(matches)
    }

    private fun pairingSessionActive(): Boolean =
        time.wallMillis() < pairingExpiresAt && pairingAttempts < MAX_PAIRING_ATTEMPTS

    // ---- connection handling (primary) -----------------------------------------

    private suspend fun handleConnection(socket: Socket) {
        socket.use { client ->
            client.soTimeout = SOCKET_TIMEOUT_MILLIS
            if (!connectionMutex.tryLock()) {
                // Busy: tell an identifiable peer, leak nothing to strangers.
                runCatching {
                    val frame = withContext(Dispatchers.IO) {
                        FrameCodec.readFrame(client.getInputStream())
                    }
                    if (frame != null && peerDao.get(frame.senderDeviceId)?.enabled == true) {
                        val state = stateDao.get()
                        if (state != null) {
                            val error = SyncEnvelope(
                                SyncMessageType.SYNC_ERROR, state.deviceId,
                                frame.senderDeviceId, UUID.randomUUID().toString(),
                                payload = JSONObject().put("error", SyncError.BUSY.name),
                            )
                            withContext(Dispatchers.IO) {
                                FrameCodec.writeFrame(
                                    client.getOutputStream(),
                                    plaintextFrame(error),
                                )
                            }
                        }
                    }
                }
                return
            }
            try {
                serveConnection(client)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (sync: SyncException) {
                _status.value = _status.value.copy(phase = SyncPhase.ERROR, error = sync.error)
                // Tell the peer why (typed error only, no data), so an
                // unpaired/unknown device reports UNAUTHORIZED on its side
                // instead of looking merely unreachable.
                runCatching {
                    val state = stateDao.get()
                    val error = SyncEnvelope(
                        SyncMessageType.SYNC_ERROR,
                        state?.deviceId ?: SyncFrame.ZERO_UUID,
                        SyncFrame.ZERO_UUID,
                        UUID.randomUUID().toString(),
                        payload = JSONObject().put("error", sync.error.name),
                    )
                    withContext(Dispatchers.IO) {
                        FrameCodec.writeFrame(client.getOutputStream(), plaintextFrame(error))
                    }
                }
            } catch (io: IOException) {
                // Peer vanished mid-transfer; previous data is untouched.
            } finally {
                connectionMutex.unlock()
            }
        }
    }

    private suspend fun serveConnection(socket: Socket) {
        val state = stateDao.get()
        if (state == null || !state.syncEnabled ||
            state.authorityRole != DeviceRole.PRIMARY.name
        ) {
            throw SyncException(SyncError.UNAUTHORIZED, "not an enabled primary")
        }
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        val first = withContext(Dispatchers.IO) { FrameCodec.readFrame(input) }
            ?: return
        if (first.encrypted) throw SyncException(SyncError.IDENTITY, "unexpected encrypted frame")
        when (first.type) {
            SyncMessageType.PAIR_REQUEST -> servePairing(socket, state, first)
            SyncMessageType.HELLO -> serveSync(socket, state, first)
            else -> throw SyncException(SyncError.IDENTITY, "unexpected first frame")
        }
    }

    private suspend fun servePairing(socket: Socket, state: SyncState, requestFrame: SyncFrame) {
        if (!pairingSessionActive()) {
            throw SyncException(SyncError.UNAUTHORIZED, "no pairing session")
        }
        pairingAttempts += 1
        val request = SyncEnvelope.parse(requestFrame.payload)
        if (request.messageType != SyncMessageType.PAIR_REQUEST ||
            request.senderDeviceId != requestFrame.senderDeviceId
        ) {
            throw SyncException(SyncError.IDENTITY, "malformed pair request")
        }
        val mirrorId = request.senderDeviceId
        val mirrorLabel = request.payload.optString("label").ifBlank { DEFAULT_LABEL }
        val mirrorPublic = SyncCrypto.unbase64(request.payload.optString("publicKey"))
        val mirrorNonce = SyncCrypto.unbase64(request.payload.optString("nonce"))
        if (mirrorNonce.size != 16) throw SyncException(SyncError.IDENTITY, "bad pairing nonce")

        val keyPair = SyncCrypto.generateKeyPair()
        val primaryPublic = SyncCrypto.encodePublicKey(keyPair.public)
        val primaryNonce = SyncCrypto.randomBytes(16)
        val sessionId = UUID.randomUUID().toString()
        val reply = SyncEnvelope(
            SyncMessageType.PAIR_KEY_EXCHANGE, state.deviceId, mirrorId, sessionId,
            payload = JSONObject()
                .put("label", state.deviceLabel)
                .put("publicKey", SyncCrypto.base64(primaryPublic))
                .put("nonce", SyncCrypto.base64(primaryNonce)),
        )
        withContext(Dispatchers.IO) {
            FrameCodec.writeFrame(socket.getOutputStream(), plaintextFrame(reply))
        }

        val shared = SyncCrypto.agree(keyPair, SyncCrypto.decodePublicKey(mirrorPublic))
        try {
            val code = SyncCrypto.pairingCode(
                state.deviceId, mirrorId, primaryPublic, mirrorPublic,
                primaryNonce, mirrorNonce,
            )
            val confirm = CompletableDeferred<Boolean>()
            pairingConfirm = confirm
            _status.value = _status.value.copy(
                phase = SyncPhase.PAIRING_CONFIRM, pairingCode = code,
                peerLabel = mirrorLabel, error = null,
            )
            val sessionKey = SyncCrypto.derivePairingSessionKey(shared, primaryNonce, mirrorNonce)
            val channel = SecureChannel(
                sendKey = SyncCrypto.deriveTransportKey(
                    sessionKey, state.deviceId, mirrorId, primaryNonce + mirrorNonce,
                ),
                receiveKey = SyncCrypto.deriveTransportKey(
                    sessionKey, mirrorId, state.deviceId, primaryNonce + mirrorNonce,
                ),
                localDeviceId = state.deviceId, peerDeviceId = mirrorId,
                sessionId = sessionId,
            )
            try {
                socket.soTimeout = PAIRING_TTL_MILLIS.toInt() + SOCKET_TIMEOUT_MILLIS
                val ownerConfirmed = withTimeoutOrNull(PAIRING_TTL_MILLIS) { confirm.await() }
                if (ownerConfirmed != true) {
                    runCatching {
                        val error = SyncEnvelope(
                            SyncMessageType.SYNC_ERROR, state.deviceId, mirrorId, sessionId,
                            payload = JSONObject().put("error", SyncError.PAIRING_MISMATCH.name),
                        )
                        withContext(Dispatchers.IO) {
                            FrameCodec.writeFrame(socket.getOutputStream(), channel.seal(error))
                        }
                    }
                    throw SyncException(SyncError.PAIRING_MISMATCH, "pairing not confirmed")
                }
                // Mirror must also prove possession of the session key and confirm.
                val confirmFrame = withContext(Dispatchers.IO) {
                    FrameCodec.readFrame(socket.getInputStream())
                } ?: throw SyncException(SyncError.PAIRING_MISMATCH, "mirror went away")
                val confirmEnvelope = channel.open(confirmFrame)
                if (confirmEnvelope.messageType != SyncMessageType.PAIR_CONFIRM ||
                    !confirmEnvelope.payload.optBoolean("confirmed", false)
                ) {
                    throw SyncException(SyncError.PAIRING_MISMATCH, "mirror did not confirm")
                }

                val secret = SyncCrypto.derivePairingSecret(shared, primaryNonce, mirrorNonce)
                try {
                    val (ciphertext, nonce) = secretStore.encrypt(secret)
                    peerDao.upsert(
                        SyncPeer(
                            peerDeviceId = mirrorId,
                            peerLabel = mirrorLabel,
                            encryptedSecret = ciphertext,
                            secretNonce = nonce,
                            publicKeyFingerprint = SyncCrypto.publicKeyFingerprint(mirrorPublic),
                            pairedAt = time.wallMillis(),
                            lastReceivedGeneration = 0,
                            enabled = true,
                        ),
                    )
                } finally {
                    secret.fill(0)
                }
                val accepted = SyncEnvelope(
                    SyncMessageType.PAIR_ACCEPTED, state.deviceId, mirrorId, sessionId,
                    payload = JSONObject().put("label", state.deviceLabel),
                )
                withContext(Dispatchers.IO) {
                    FrameCodec.writeFrame(socket.getOutputStream(), channel.seal(accepted))
                }
                audit.log(AuditAction.SYNC_PAIRED, "sync", null, null)
                endPairingSession()
                _status.value = _status.value.copy(
                    phase = SyncPhase.SUCCESS, pairingCode = null, peerLabel = mirrorLabel,
                )
            } finally {
                channel.clear()
                sessionKey.fill(0)
                pairingConfirm = null
            }
        } finally {
            shared.fill(0)
        }
    }

    private suspend fun serveSync(socket: Socket, state: SyncState, helloFrame: SyncFrame) {
        val hello = SyncEnvelope.parse(helloFrame.payload)
        if (hello.messageType != SyncMessageType.HELLO) {
            throw SyncException(SyncError.IDENTITY, "expected HELLO")
        }
        val mirrorId = hello.senderDeviceId
        val peer = peerDao.get(mirrorId)
        if (peer == null || !peer.enabled) {
            throw SyncException(SyncError.UNAUTHORIZED, "unknown or disabled peer")
        }
        val sessionId = UUID.randomUUID().toString()
        val sessionSalt = SyncCrypto.randomBytes(16)
        val reply = SyncEnvelope(
            SyncMessageType.HELLO, state.deviceId, mirrorId, sessionId,
            payload = JSONObject()
                .put("label", state.deviceLabel)
                .put("sessionSalt", SyncCrypto.base64(sessionSalt)),
        )
        withContext(Dispatchers.IO) {
            FrameCodec.writeFrame(socket.getOutputStream(), plaintextFrame(reply))
        }
        val secret = secretStore.decrypt(peer.encryptedSecret, peer.secretNonce)
        val channel = SecureChannel(
            sendKey = SyncCrypto.deriveTransportKey(secret, state.deviceId, mirrorId, sessionSalt),
            receiveKey = SyncCrypto.deriveTransportKey(secret, mirrorId, state.deviceId, sessionSalt),
            localDeviceId = state.deviceId, peerDeviceId = mirrorId, sessionId = sessionId,
        )
        secret.fill(0)
        try {
            val requestFrame = withContext(Dispatchers.IO) {
                FrameCodec.readFrame(socket.getInputStream())
            } ?: return
            val request = channel.open(requestFrame)
            if (request.messageType != SyncMessageType.SYNC_REQUEST) {
                throw SyncException(SyncError.IDENTITY, "expected SYNC_REQUEST")
            }
            // Generation is issued only for an authenticated paired request.
            val generation = state.generation + 1
            stateDao.update(state.copy(generation = generation))
            roleProvider.refresh()
            val tables = SnapshotCodec.readTables(db)
            val snapshot = SyncEnvelope(
                SyncMessageType.SYNC_SNAPSHOT, state.deviceId, mirrorId, sessionId,
                generation = generation,
                payload = JSONObject()
                    .put("primaryDeviceId", state.deviceId)
                    .put("dbSchemaVersion", DB_SCHEMA_VERSION)
                    .put("createdAtUtc", time.wallMillis())
                    .put("tables", tables),
                snapshotHash = SnapshotCodec.snapshotHash(tables),
            )
            withContext(Dispatchers.IO) {
                FrameCodec.writeFrame(socket.getOutputStream(), channel.seal(snapshot))
            }
            val ackFrame = withContext(Dispatchers.IO) {
                FrameCodec.readFrame(socket.getInputStream())
            } ?: return
            val ack = channel.open(ackFrame)
            if (ack.messageType == SyncMessageType.SYNC_ACK &&
                ack.generation == generation
            ) {
                val now = time.wallMillis()
                peerDao.update(
                    peer.copy(
                        lastSuccessfulSyncAt = now,
                        lastReceivedGeneration = generation,
                    ),
                )
                stateDao.get()?.let { stateDao.update(it.copy(lastSuccessfulSyncAt = now)) }
                roleProvider.refresh()
                _status.value = _status.value.copy(
                    phase = SyncPhase.SUCCESS, lastSyncAt = now, error = null,
                )
            }
        } finally {
            channel.clear()
        }
    }

    // ---- pairing (mirror side) ---------------------------------------------------

    /**
     * Pairs with the primary at [host]:[port]. Displays the SAS through
     * [status]; the owner confirms with [confirmPairing]. Throws
     * [SyncException] with a typed error on any failure; temporary key
     * material is discarded either way.
     */
    suspend fun pairWith(host: String, port: Int) {
        // Mutex first: an overlapping operation reports BUSY, not whatever
        // authorization check it would have failed next.
        if (!connectionMutex.tryLock()) throw SyncException(SyncError.BUSY)
        try {
            val state = stateDao.get()
                ?: throw SyncException(SyncError.UNAUTHORIZED, "configure mirror first")
            if (state.authorityRole != DeviceRole.MIRROR.name) {
                throw SyncException(SyncError.UNAUTHORIZED, "only a mirror pairs this way")
            }
            withContext(Dispatchers.IO) {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS)
                    socket.soTimeout = PAIRING_TTL_MILLIS.toInt() + SOCKET_TIMEOUT_MILLIS
                    pairOverSocket(socket, state)
                }
            }
        } catch (io: IOException) {
            throw SyncException(SyncError.UNREACHABLE, "primary unreachable")
        } finally {
            connectionMutex.unlock()
        }
    }

    private suspend fun pairOverSocket(socket: Socket, state: SyncState) {
        val keyPair = SyncCrypto.generateKeyPair()
        val mirrorPublic = SyncCrypto.encodePublicKey(keyPair.public)
        val mirrorNonce = SyncCrypto.randomBytes(16)
        val request = SyncEnvelope(
            SyncMessageType.PAIR_REQUEST, state.deviceId, SyncFrame.ZERO_UUID,
            UUID.randomUUID().toString(),
            payload = JSONObject()
                .put("label", state.deviceLabel)
                .put("publicKey", SyncCrypto.base64(mirrorPublic))
                .put("nonce", SyncCrypto.base64(mirrorNonce)),
        )
        FrameCodec.writeFrame(socket.getOutputStream(), plaintextFrame(request))
        val replyFrame = FrameCodec.readFrame(socket.getInputStream())
            ?: throw SyncException(SyncError.UNREACHABLE, "primary closed pairing")
        if (replyFrame.encrypted || replyFrame.type != SyncMessageType.PAIR_KEY_EXCHANGE) {
            throw SyncException(SyncError.IDENTITY, "unexpected pairing reply")
        }
        val reply = SyncEnvelope.parse(replyFrame.payload)
        val primaryId = reply.senderDeviceId
        val primaryLabel = reply.payload.optString("label").ifBlank { DEFAULT_LABEL }
        val primaryPublic = SyncCrypto.unbase64(reply.payload.optString("publicKey"))
        val primaryNonce = SyncCrypto.unbase64(reply.payload.optString("nonce"))
        if (primaryNonce.size != 16) throw SyncException(SyncError.IDENTITY, "bad pairing nonce")

        val shared = SyncCrypto.agree(keyPair, SyncCrypto.decodePublicKey(primaryPublic))
        try {
            val code = SyncCrypto.pairingCode(
                primaryId, state.deviceId, primaryPublic, mirrorPublic,
                primaryNonce, mirrorNonce,
            )
            val confirm = CompletableDeferred<Boolean>()
            mirrorPairingConfirm = confirm
            _status.value = _status.value.copy(
                phase = SyncPhase.PAIRING_CONFIRM, pairingCode = code,
                peerLabel = primaryLabel, error = null,
            )
            val sessionKey = SyncCrypto.derivePairingSessionKey(shared, primaryNonce, mirrorNonce)
            val channel = SecureChannel(
                sendKey = SyncCrypto.deriveTransportKey(
                    sessionKey, state.deviceId, primaryId, primaryNonce + mirrorNonce,
                ),
                receiveKey = SyncCrypto.deriveTransportKey(
                    sessionKey, primaryId, state.deviceId, primaryNonce + mirrorNonce,
                ),
                localDeviceId = state.deviceId, peerDeviceId = primaryId,
                sessionId = reply.sessionId,
            )
            try {
                val ownerConfirmed = withTimeoutOrNull(PAIRING_TTL_MILLIS) { confirm.await() }
                if (ownerConfirmed != true) {
                    throw SyncException(SyncError.PAIRING_MISMATCH, "pairing not confirmed")
                }
                val confirmEnvelope = SyncEnvelope(
                    SyncMessageType.PAIR_CONFIRM, state.deviceId, primaryId, reply.sessionId,
                    payload = JSONObject().put("confirmed", true),
                )
                FrameCodec.writeFrame(socket.getOutputStream(), channel.seal(confirmEnvelope))
                val acceptedFrame = FrameCodec.readFrame(socket.getInputStream())
                    ?: throw SyncException(SyncError.PAIRING_MISMATCH, "primary went away")
                val accepted = channel.open(acceptedFrame)
                if (accepted.messageType == SyncMessageType.SYNC_ERROR) {
                    throw SyncException(SyncError.PAIRING_MISMATCH, "primary rejected pairing")
                }
                if (accepted.messageType != SyncMessageType.PAIR_ACCEPTED) {
                    throw SyncException(SyncError.IDENTITY, "unexpected pairing outcome")
                }
                val secret = SyncCrypto.derivePairingSecret(shared, primaryNonce, mirrorNonce)
                try {
                    val (ciphertext, nonce) = secretStore.encrypt(secret)
                    peerDao.upsert(
                        SyncPeer(
                            peerDeviceId = primaryId,
                            peerLabel = primaryLabel,
                            encryptedSecret = ciphertext,
                            secretNonce = nonce,
                            publicKeyFingerprint =
                                SyncCrypto.publicKeyFingerprint(primaryPublic),
                            pairedAt = time.wallMillis(),
                            lastReceivedGeneration = 0,
                            enabled = true,
                        ),
                    )
                } finally {
                    secret.fill(0)
                }
                audit.log(AuditAction.SYNC_PAIRED, "sync", null, null)
                _status.value = _status.value.copy(
                    phase = SyncPhase.SUCCESS, pairingCode = null, peerLabel = primaryLabel,
                )
            } finally {
                channel.clear()
                sessionKey.fill(0)
                mirrorPairingConfirm = null
            }
        } finally {
            shared.fill(0)
        }
    }

    // ---- sync (mirror side) -------------------------------------------------------

    /**
     * Downloads and applies a full snapshot from the paired primary.
     * Divergence is checked before connecting: when local data differs from
     * the last applied snapshot (or pre-existing data exists before the
     * first sync) and [overwriteConfirmed] is false, throws
     * [SyncError.DIVERGED] so the UI can ask explicitly. Nothing is applied
     * partially; the previous dataset survives any failure.
     */
    suspend fun syncNow(host: String, port: Int, overwriteConfirmed: Boolean = false) {
        // Mutex first: an overlapping operation reports BUSY, not whatever
        // authorization/divergence check it would have failed next.
        if (!connectionMutex.tryLock()) throw SyncException(SyncError.BUSY)
        val state: SyncState
        val peer: SyncPeer
        try {
            state = stateDao.get()
                ?: throw SyncException(SyncError.UNAUTHORIZED, "configure mirror first")
            if (state.authorityRole != DeviceRole.MIRROR.name || !state.syncEnabled) {
                throw SyncException(SyncError.UNAUTHORIZED, "not an enabled mirror")
            }
            peer = peerDao.all().firstOrNull { it.enabled }
                ?: throw SyncException(SyncError.UNAUTHORIZED, "no paired primary")
            if (!overwriteConfirmed && hasDiverged(state)) {
                throw SyncException(SyncError.DIVERGED, "local data diverged")
            }
        } catch (failure: Throwable) {
            connectionMutex.unlock()
            throw failure
        }
        try {
            _status.value = _status.value.copy(phase = SyncPhase.CONNECTING, error = null)
            withContext(Dispatchers.IO) {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS)
                    socket.soTimeout = SOCKET_TIMEOUT_MILLIS
                    syncOverSocket(socket, state, peer)
                }
            }
        } catch (io: IOException) {
            _status.value = _status.value.copy(phase = SyncPhase.ERROR, error = SyncError.UNREACHABLE)
            throw SyncException(SyncError.UNREACHABLE, "primary unreachable")
        } catch (sync: SyncException) {
            _status.value = _status.value.copy(phase = SyncPhase.ERROR, error = sync.error)
            throw sync
        } finally {
            connectionMutex.unlock()
        }
    }

    /** Local business data differs from the last applied snapshot. */
    suspend fun hasDiverged(state: SyncState): Boolean {
        val lastHash = state.lastSnapshotHash
        return if (lastHash == null) {
            !SnapshotCodec.isEmpty(db)
        } else {
            SnapshotCodec.currentDivergenceHash(db) != lastHash
        }
    }

    private suspend fun syncOverSocket(socket: Socket, state: SyncState, peer: SyncPeer) {
        val hello = SyncEnvelope(
            SyncMessageType.HELLO, state.deviceId, peer.peerDeviceId,
            UUID.randomUUID().toString(),
            payload = JSONObject()
                .put("label", state.deviceLabel)
                .put("role", DeviceRole.MIRROR.name),
        )
        FrameCodec.writeFrame(socket.getOutputStream(), plaintextFrame(hello))
        val replyFrame = FrameCodec.readFrame(socket.getInputStream())
            ?: throw SyncException(SyncError.UNREACHABLE, "primary closed connection")
        if (replyFrame.encrypted || replyFrame.type == SyncMessageType.SYNC_ERROR) {
            val error = runCatching {
                SyncEnvelope.parse(replyFrame.payload).payload.optString("error")
            }.getOrNull()
            throw SyncException(
                when (error) {
                    SyncError.BUSY.name -> SyncError.BUSY
                    SyncError.UNAUTHORIZED.name -> SyncError.UNAUTHORIZED
                    else -> SyncError.IDENTITY
                },
                "primary refused sync",
            )
        }
        val reply = SyncEnvelope.parse(replyFrame.payload)
        if (reply.messageType != SyncMessageType.HELLO ||
            reply.senderDeviceId != peer.peerDeviceId
        ) {
            throw SyncException(SyncError.IDENTITY, "unexpected HELLO reply")
        }
        _status.value = _status.value.copy(phase = SyncPhase.AUTHENTICATING)
        val sessionSalt = SyncCrypto.unbase64(reply.payload.optString("sessionSalt"))
        if (sessionSalt.size != 16) throw SyncException(SyncError.IDENTITY, "bad session salt")
        val secret = secretStore.decrypt(peer.encryptedSecret, peer.secretNonce)
        val channel = SecureChannel(
            sendKey = SyncCrypto.deriveTransportKey(
                secret, state.deviceId, peer.peerDeviceId, sessionSalt,
            ),
            receiveKey = SyncCrypto.deriveTransportKey(
                secret, peer.peerDeviceId, state.deviceId, sessionSalt,
            ),
            localDeviceId = state.deviceId, peerDeviceId = peer.peerDeviceId,
            sessionId = reply.sessionId,
        )
        secret.fill(0)
        try {
            val request = SyncEnvelope(
                SyncMessageType.SYNC_REQUEST, state.deviceId, peer.peerDeviceId, reply.sessionId,
            )
            FrameCodec.writeFrame(socket.getOutputStream(), channel.seal(request))
            _status.value = _status.value.copy(phase = SyncPhase.DOWNLOADING)
            val snapshotFrame = FrameCodec.readFrame(socket.getInputStream())
                ?: throw SyncException(SyncError.UNREACHABLE, "primary closed during sync")
            val snapshot = channel.open(snapshotFrame)
            if (snapshot.messageType == SyncMessageType.SYNC_ERROR) {
                throw SyncException(SyncError.FAILED, "primary reported sync error")
            }
            if (snapshot.messageType != SyncMessageType.SYNC_SNAPSHOT) {
                throw SyncException(SyncError.IDENTITY, "expected SYNC_SNAPSHOT")
            }
            applySnapshotEnvelope(snapshot, state, peer)
            val ack = SyncEnvelope(
                SyncMessageType.SYNC_ACK, state.deviceId, peer.peerDeviceId, reply.sessionId,
                generation = snapshot.generation,
            )
            FrameCodec.writeFrame(socket.getOutputStream(), channel.seal(ack))
            val now = time.wallMillis()
            _status.value = _status.value.copy(
                phase = SyncPhase.SUCCESS, lastSyncAt = now, error = null,
            )
        } finally {
            channel.clear()
        }
    }

    private suspend fun applySnapshotEnvelope(
        snapshot: SyncEnvelope,
        state: SyncState,
        peer: SyncPeer,
    ) {
        if (snapshot.payload.optString("primaryDeviceId") != peer.peerDeviceId) {
            throw SyncException(SyncError.IDENTITY, "snapshot from wrong primary")
        }
        if (snapshot.payload.optInt("dbSchemaVersion", -1) > DB_SCHEMA_VERSION) {
            throw SyncException(SyncError.UNSUPPORTED, "snapshot schema newer than app")
        }
        val tables = snapshot.payload.optJSONObject("tables")
            ?: throw SyncException(SyncError.INTEGRITY, "snapshot has no tables")
        val hash = SnapshotCodec.snapshotHash(tables)
        if (snapshot.snapshotHash == null || snapshot.snapshotHash != hash) {
            throw SyncException(SyncError.INTEGRITY, "snapshot hash mismatch")
        }
        val divergence = SnapshotCodec.divergenceHash(tables)
        when (
            SnapshotCodec.generationDecision(
                currentGeneration = state.generation,
                currentHash = state.lastSnapshotHash,
                incomingGeneration = snapshot.generation,
                incomingHash = divergence,
            )
        ) {
            SnapshotCodec.GenerationDecision.NO_OP -> return
            SnapshotCodec.GenerationDecision.REJECT_OLDER ->
                throw SyncException(SyncError.INTEGRITY, "older snapshot generation")
            SnapshotCodec.GenerationDecision.INTEGRITY_CONFLICT ->
                throw SyncException(SyncError.INTEGRITY, "same generation, different hash")
            SnapshotCodec.GenerationDecision.APPLY -> Unit
        }
        val data = SnapshotCodec.parseTables(tables)
        _status.value = _status.value.copy(phase = SyncPhase.APPLYING)
        SnapshotCodec.applySnapshot(
            db = db,
            data = data,
            generation = snapshot.generation,
            divergenceHash = divergence,
            nowWall = time.wallMillis(),
            peerDeviceId = peer.peerDeviceId,
        )
        audit.log(
            AuditAction.SYNC_COMPLETED, "sync", null,
            "generation=${snapshot.generation}",
        )
        roleProvider.refresh()
    }

    // ---- NSD discovery -------------------------------------------------------------

    private fun registerService(port: Int) {
        val ctx = context ?: return
        scope.launch {
            val state = stateDao.get() ?: return@launch
            runCatching {
                val manager = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
                nsdManager = manager
                acquireMulticastLock(ctx)
                val info = NsdServiceInfo().apply {
                    serviceName = "GameDesk-${state.deviceLabel}"
                    serviceType = SyncProtocol.SERVICE_TYPE
                    setPort(port)
                    setAttribute("protocol", SyncProtocol.PROTOCOL_VERSION.toString())
                    setAttribute("deviceId", state.deviceId)
                    setAttribute("label", state.deviceLabel)
                    setAttribute("role", DeviceRole.PRIMARY.name)
                }
                val listener = object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(info: NsdServiceInfo) = Unit
                    override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                    override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                }
                registrationListener = listener
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            }
        }
    }

    private fun unregisterService() {
        val manager = nsdManager ?: return
        registrationListener?.let { runCatching { manager.unregisterService(it) } }
        registrationListener = null
        releaseMulticastLock()
    }

    /** User-initiated discovery only; stops when the owner leaves the screen. */
    fun startDiscovery() {
        val ctx = context ?: return
        if (discoveryListener != null) return
        discoveredServices.clear()
        _status.value = _status.value.copy(
            phase = SyncPhase.DISCOVERING, discovered = emptyList(), error = null,
        )
        runCatching {
            val manager = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = manager
            acquireMulticastLock(ctx)
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    _status.value = _status.value.copy(
                        phase = SyncPhase.ERROR, error = SyncError.UNREACHABLE,
                    )
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

                override fun onServiceFound(info: NsdServiceInfo) {
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val attributes = resolved.attributes
                            fun attr(name: String): String? =
                                attributes[name]?.let { String(it, Charsets.UTF_8) }
                            if (attr("protocol") != SyncProtocol.PROTOCOL_VERSION.toString()) return
                            val found = DiscoveredPrimary(
                                serviceName = resolved.serviceName,
                                deviceId = attr("deviceId"),
                                label = attr("label") ?: resolved.serviceName,
                                host = resolved.host?.hostAddress,
                                port = resolved.port,
                            )
                            discoveredServices[resolved.serviceName] = found
                            _status.value = _status.value.copy(
                                discovered = discoveredServices.values.toList(),
                            )
                        }
                    })
                }

                override fun onServiceLost(info: NsdServiceInfo) {
                    discoveredServices.remove(info.serviceName)
                    _status.value = _status.value.copy(
                        discovered = discoveredServices.values.toList(),
                    )
                }
            }
            discoveryListener = listener
            manager.discoverServices(SyncProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            _status.value = _status.value.copy(phase = SyncPhase.ERROR, error = SyncError.UNREACHABLE)
        }
    }

    fun stopDiscovery() {
        val manager = nsdManager
        discoveryListener?.let { listener ->
            if (manager != null) runCatching { manager.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
        if (registrationListener == null) releaseMulticastLock()
        if (_status.value.phase == SyncPhase.DISCOVERING) {
            _status.value = _status.value.copy(phase = SyncPhase.IDLE)
        }
    }

    private fun acquireMulticastLock(ctx: Context) {
        if (multicastLock?.isHeld == true) return
        runCatching {
            val wifi = ctx.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("gamedesk-sync").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
        multicastLock = null
    }

    private fun plaintextFrame(envelope: SyncEnvelope): SyncFrame = SyncFrame(
        type = envelope.messageType,
        encrypted = false,
        senderDeviceId = envelope.senderDeviceId,
        recipientDeviceId = envelope.recipientDeviceId,
        generation = envelope.generation,
        sequence = 0,
        nonce = ByteArray(SyncCrypto.GCM_NONCE_BYTES),
        payload = envelope.toBytes(),
    )

    companion object {
        const val DB_SCHEMA_VERSION = 10
        const val PAIRING_TTL_MILLIS = 120_000L
        const val MAX_PAIRING_ATTEMPTS = 5
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val SOCKET_TIMEOUT_MILLIS = 30_000
        const val DEFAULT_LABEL = "GameDesk"
    }
}
