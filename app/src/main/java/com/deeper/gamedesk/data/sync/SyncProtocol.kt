package com.deeper.gamedesk.data.sync

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/**
 * Wire protocol for device-to-device sync, version 1.
 *
 * Two layers, separately testable:
 *
 * 1. Binary frame (this file's [SyncFrame] / [FrameCodec]). On the wire:
 *    a 4-byte big-endian length prefix (frame length, max [MAX_FRAME_BYTES],
 *    checked before any allocation), then the frame:
 *
 *    offset  size  field
 *    0       4     magic "GDSY"
 *    4       1     protocol version (1)
 *    5       1     message type code (see [SyncMessageType])
 *    6       1     flags: bit 0 = payload is AES-256-GCM encrypted
 *    7       16    sender device id (UUID bytes)
 *    23      16    recipient device id (UUID bytes; all zero when unknown yet)
 *    39      8     snapshot generation, big-endian (0 when not applicable)
 *    47      8     per-connection sequence, big-endian, strictly increasing
 *    55      12    GCM nonce (zero bytes on plaintext pairing frames)
 *    67      n     payload: JSON envelope bytes, or ciphertext+tag of them
 *
 *    The 67-byte header is the GCM additional authenticated data, binding
 *    every encrypted frame to protocol, version, type, sender, recipient,
 *    generation and sequence. Plaintext frames exist only for the pairing
 *    handshake (HELLO, PAIR_REQUEST, PAIR_KEY_EXCHANGE) and carry no
 *    business data; everything after pairing is encrypted and authenticated.
 *
 * 2. JSON envelope ([SyncEnvelope]): protocol, protocolVersion, messageType,
 *    senderDeviceId, recipientDeviceId, sessionId, generation, payload and,
 *    for snapshots, snapshotHash.
 */
object SyncProtocol {
    const val PROTOCOL_ID = "gamedesk-sync"
    const val PROTOCOL_VERSION = 1
    const val SERVICE_TYPE = "_gamedesk-sync._tcp"
    const val MAX_FRAME_BYTES = 64 * 1024 * 1024
    const val HEADER_BYTES = 67
    val MAGIC = byteArrayOf('G'.code.toByte(), 'D'.code.toByte(), 'S'.code.toByte(), 'Y'.code.toByte())
}

enum class SyncMessageType(val code: Int) {
    HELLO(1),
    PAIR_REQUEST(2),
    PAIR_KEY_EXCHANGE(3),
    PAIR_CONFIRM(4),
    PAIR_ACCEPTED(5),
    SYNC_REQUEST(6),
    SYNC_SNAPSHOT(7),
    SYNC_ACK(8),
    SYNC_ERROR(9),
    ;

    companion object {
        fun fromCode(code: Int): SyncMessageType? = entries.firstOrNull { it.code == code }
    }
}

/** Typed sync failures; the UI maps each to its exact Arabic message. */
enum class SyncError {
    /** Identity could not be verified (unknown peer, bad tag, replay, mismatch). */
    IDENTITY,
    /** The peer is not authorized to synchronize (not paired / disabled / wrong role). */
    UNAUTHORIZED,
    /** Snapshot hash or structure failed integrity validation. */
    INTEGRITY,
    /** Unsupported protocol or envelope version. */
    UNSUPPORTED,
    /** Another synchronization is already in progress. */
    BUSY,
    /** The other device could not be reached. */
    UNREACHABLE,
    /** Pairing codes did not match or pairing was not confirmed in time. */
    PAIRING_MISMATCH,
    /** Local data diverged; explicit overwrite confirmation is required. */
    DIVERGED,
    /** Secure storage (Android Keystore) is unavailable on this device. */
    UNSUPPORTED_DEVICE,
    /** Anything else; no internal detail is shown to the owner. */
    FAILED,
}

class SyncException(val error: SyncError, message: String = error.name) : Exception(message)

data class SyncFrame(
    val type: SyncMessageType,
    val encrypted: Boolean,
    val senderDeviceId: String,
    val recipientDeviceId: String,
    val generation: Long,
    val sequence: Long,
    val nonce: ByteArray,
    /** Payload bytes as they travel: JSON envelope, or ciphertext when [encrypted]. */
    val payload: ByteArray,
) {
    /** The 67-byte header, used verbatim as GCM AAD. */
    fun headerBytes(): ByteArray {
        val out = ByteArray(SyncProtocol.HEADER_BYTES)
        SyncProtocol.MAGIC.copyInto(out, 0)
        out[4] = SyncProtocol.PROTOCOL_VERSION.toByte()
        out[5] = type.code.toByte()
        out[6] = if (encrypted) 1 else 0
        uuidBytes(senderDeviceId).copyInto(out, 7)
        uuidBytes(recipientDeviceId).copyInto(out, 23)
        writeLongBE(out, 39, generation)
        writeLongBE(out, 47, sequence)
        nonce.copyInto(out, 55, 0, minOf(nonce.size, SyncCrypto.GCM_NONCE_BYTES))
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncFrame) return false
        return type == other.type && encrypted == other.encrypted &&
            senderDeviceId == other.senderDeviceId &&
            recipientDeviceId == other.recipientDeviceId &&
            generation == other.generation && sequence == other.sequence &&
            nonce.contentEquals(other.nonce) && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + encrypted.hashCode()
        result = 31 * result + senderDeviceId.hashCode()
        result = 31 * result + recipientDeviceId.hashCode()
        result = 31 * result + generation.hashCode()
        result = 31 * result + sequence.hashCode()
        result = 31 * result + nonce.contentHashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        const val ZERO_UUID = "00000000-0000-0000-0000-000000000000"

        fun uuidBytes(id: String): ByteArray {
            val uuid = try {
                UUID.fromString(id)
            } catch (bad: IllegalArgumentException) {
                throw SyncException(SyncError.IDENTITY, "invalid device id")
            }
            val out = ByteArray(16)
            writeLongBE(out, 0, uuid.mostSignificantBits)
            writeLongBE(out, 8, uuid.leastSignificantBits)
            return out
        }

        fun uuidString(bytes: ByteArray, offset: Int): String {
            val most = readLongBE(bytes, offset)
            val least = readLongBE(bytes, offset + 8)
            return UUID(most, least).toString()
        }

        fun writeLongBE(out: ByteArray, offset: Int, value: Long) {
            for (i in 0 until 8) {
                out[offset + i] = (value ushr (56 - 8 * i)).toByte()
            }
        }

        fun readLongBE(bytes: ByteArray, offset: Int): Long {
            var value = 0L
            for (i in 0 until 8) {
                value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
            }
            return value
        }
    }
}

object FrameCodec {

    /** Serializes [frame] with its 4-byte length prefix. */
    fun encode(frame: SyncFrame): ByteArray {
        val header = frame.headerBytes()
        val frameLength = header.size + frame.payload.size
        require(frameLength <= SyncProtocol.MAX_FRAME_BYTES) { "frame too large" }
        val out = ByteArray(4 + frameLength)
        out[0] = (frameLength ushr 24).toByte()
        out[1] = (frameLength ushr 16).toByte()
        out[2] = (frameLength ushr 8).toByte()
        out[3] = frameLength.toByte()
        header.copyInto(out, 4)
        frame.payload.copyInto(out, 4 + header.size)
        return out
    }

    /**
     * Parses one frame body (without the length prefix). Rejects bad magic,
     * unsupported versions, unknown types and truncated headers before any
     * payload is trusted.
     */
    fun decode(body: ByteArray): SyncFrame {
        if (body.size < SyncProtocol.HEADER_BYTES) {
            throw SyncException(SyncError.INTEGRITY, "truncated frame header")
        }
        for (i in SyncProtocol.MAGIC.indices) {
            if (body[i] != SyncProtocol.MAGIC[i]) {
                throw SyncException(SyncError.INTEGRITY, "bad frame magic")
            }
        }
        val version = body[4].toInt() and 0xFF
        if (version != SyncProtocol.PROTOCOL_VERSION) {
            throw SyncException(SyncError.UNSUPPORTED, "protocol version $version")
        }
        val type = SyncMessageType.fromCode(body[5].toInt() and 0xFF)
            ?: throw SyncException(SyncError.UNSUPPORTED, "unknown message type")
        val encrypted = (body[6].toInt() and 1) == 1
        return SyncFrame(
            type = type,
            encrypted = encrypted,
            senderDeviceId = SyncFrame.uuidString(body, 7),
            recipientDeviceId = SyncFrame.uuidString(body, 23),
            generation = SyncFrame.readLongBE(body, 39),
            sequence = SyncFrame.readLongBE(body, 47),
            nonce = body.copyOfRange(55, 67),
            payload = body.copyOfRange(SyncProtocol.HEADER_BYTES, body.size),
        )
    }

    fun writeFrame(out: OutputStream, frame: SyncFrame) {
        out.write(encode(frame))
        out.flush()
    }

    /**
     * Reads exactly one frame, tolerating partial TCP reads. The declared
     * length is validated against [SyncProtocol.MAX_FRAME_BYTES] before the
     * body buffer is allocated. Returns null on a clean end of stream
     * before any byte of a new frame.
     */
    fun readFrame(input: InputStream): SyncFrame? {
        val prefix = ByteArray(4)
        val first = input.read()
        if (first < 0) return null
        prefix[0] = first.toByte()
        readFully(input, prefix, 1, 3)
        val length = ((prefix[0].toInt() and 0xFF) shl 24) or
            ((prefix[1].toInt() and 0xFF) shl 16) or
            ((prefix[2].toInt() and 0xFF) shl 8) or
            (prefix[3].toInt() and 0xFF)
        if (length < SyncProtocol.HEADER_BYTES || length > SyncProtocol.MAX_FRAME_BYTES) {
            throw SyncException(SyncError.INTEGRITY, "declared frame length $length")
        }
        val body = ByteArray(length)
        readFully(input, body, 0, length)
        return decode(body)
    }

    private fun readFully(input: InputStream, buffer: ByteArray, offset: Int, count: Int) {
        var read = 0
        while (read < count) {
            val n = input.read(buffer, offset + read, count - read)
            if (n < 0) throw EOFException("stream ended mid-frame")
            read += n
        }
    }
}

/** The JSON envelope carried inside a frame payload. */
data class SyncEnvelope(
    val messageType: SyncMessageType,
    val senderDeviceId: String,
    val recipientDeviceId: String,
    val sessionId: String,
    val generation: Long = 0,
    val payload: JSONObject = JSONObject(),
    val snapshotHash: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("protocol", SyncProtocol.PROTOCOL_ID)
        .put("protocolVersion", SyncProtocol.PROTOCOL_VERSION)
        .put("messageType", messageType.name)
        .put("senderDeviceId", senderDeviceId)
        .put("recipientDeviceId", recipientDeviceId)
        .put("sessionId", sessionId)
        .put("generation", generation)
        .put("payload", payload)
        .also { if (snapshotHash != null) it.put("snapshotHash", snapshotHash) }

    fun toBytes(): ByteArray = toJson().toString().toByteArray(Charsets.UTF_8)

    companion object {
        /**
         * Parses and validates an envelope. Unknown protocol, unsupported
         * version, unknown message type and malformed device ids are
         * rejected here, before any payload field is read.
         */
        fun parse(bytes: ByteArray): SyncEnvelope {
            val root = try {
                JSONObject(String(bytes, Charsets.UTF_8))
            } catch (bad: JSONException) {
                throw SyncException(SyncError.INTEGRITY, "envelope is not JSON")
            }
            if (root.optString("protocol") != SyncProtocol.PROTOCOL_ID) {
                throw SyncException(SyncError.INTEGRITY, "unknown protocol")
            }
            if (root.optInt("protocolVersion", -1) != SyncProtocol.PROTOCOL_VERSION) {
                throw SyncException(SyncError.UNSUPPORTED, "envelope protocol version")
            }
            val type = SyncMessageType.entries.firstOrNull { it.name == root.optString("messageType") }
                ?: throw SyncException(SyncError.UNSUPPORTED, "unknown message type")
            val sender = root.optString("senderDeviceId")
            val recipient = root.optString("recipientDeviceId")
            // Validates UUID form; throws IDENTITY otherwise.
            SyncFrame.uuidBytes(sender)
            SyncFrame.uuidBytes(recipient)
            val sessionId = root.optString("sessionId")
            if (sessionId.isBlank()) throw SyncException(SyncError.INTEGRITY, "missing session id")
            return SyncEnvelope(
                messageType = type,
                senderDeviceId = sender,
                recipientDeviceId = recipient,
                sessionId = sessionId,
                generation = root.optLong("generation", 0),
                payload = root.optJSONObject("payload") ?: JSONObject(),
                snapshotHash = root.optString("snapshotHash").ifBlank { null },
            )
        }
    }
}

/**
 * One authenticated connection's frame protection: directional keys derived
 * from the pairing secret, strictly increasing sequences in both directions
 * (replays rejected), GCM tag verified before any envelope is accepted.
 */
class SecureChannel(
    private val sendKey: ByteArray,
    private val receiveKey: ByteArray,
    private val localDeviceId: String,
    private val peerDeviceId: String,
    val sessionId: String,
) {
    private var sendSequence = 0L
    private var lastReceivedSequence = 0L

    fun seal(envelope: SyncEnvelope): SyncFrame {
        sendSequence += 1
        val unsigned = SyncFrame(
            type = envelope.messageType,
            encrypted = true,
            senderDeviceId = localDeviceId,
            recipientDeviceId = peerDeviceId,
            generation = envelope.generation,
            sequence = sendSequence,
            nonce = ByteArray(SyncCrypto.GCM_NONCE_BYTES),
            payload = ByteArray(0),
        )
        val nonce = SyncCrypto.randomBytes(SyncCrypto.GCM_NONCE_BYTES)
        val header = unsigned.copy(nonce = nonce).headerBytes()
        val ciphertext = SyncCrypto.encryptWithNonce(sendKey, nonce, envelope.toBytes(), header)
        return unsigned.copy(nonce = nonce, payload = ciphertext)
    }

    fun open(frame: SyncFrame): SyncEnvelope {
        if (!frame.encrypted) {
            throw SyncException(SyncError.IDENTITY, "plaintext frame after pairing")
        }
        if (frame.senderDeviceId != peerDeviceId || frame.recipientDeviceId != localDeviceId) {
            throw SyncException(SyncError.IDENTITY, "frame identity mismatch")
        }
        if (frame.sequence <= lastReceivedSequence) {
            throw SyncException(SyncError.IDENTITY, "replayed frame")
        }
        val plaintext = try {
            SyncCrypto.decrypt(receiveKey, frame.nonce, frame.payload, frame.headerBytes())
        } catch (bad: Exception) {
            throw SyncException(SyncError.IDENTITY, "frame authentication failed")
        }
        lastReceivedSequence = frame.sequence
        val envelope = SyncEnvelope.parse(plaintext)
        if (envelope.messageType != frame.type ||
            envelope.senderDeviceId != peerDeviceId ||
            envelope.recipientDeviceId != localDeviceId ||
            envelope.sessionId != sessionId ||
            envelope.generation != frame.generation
        ) {
            throw SyncException(SyncError.IDENTITY, "envelope does not match frame")
        }
        return envelope
    }

    fun clear() {
        sendKey.fill(0)
        receiveKey.fill(0)
    }
}
