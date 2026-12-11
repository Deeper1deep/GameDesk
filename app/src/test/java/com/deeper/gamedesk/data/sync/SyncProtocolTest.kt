package com.deeper.gamedesk.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SyncProtocolTest {

    private val primaryId: String = UUID.randomUUID().toString()
    private val mirrorId: String = UUID.randomUUID().toString()

    private fun frame(payload: ByteArray = "hello".toByteArray()) = SyncFrame(
        type = SyncMessageType.SYNC_SNAPSHOT,
        encrypted = true,
        senderDeviceId = primaryId,
        recipientDeviceId = mirrorId,
        generation = 7,
        sequence = 3,
        nonce = ByteArray(12) { it.toByte() },
        payload = payload,
    )

    @Test
    fun frameLayoutIsExact() {
        val encoded = FrameCodec.encode(frame())
        // 4-byte length prefix covers header + payload.
        val declared = ((encoded[0].toInt() and 0xFF) shl 24) or
            ((encoded[1].toInt() and 0xFF) shl 16) or
            ((encoded[2].toInt() and 0xFF) shl 8) or (encoded[3].toInt() and 0xFF)
        assertEquals(SyncProtocol.HEADER_BYTES + 5, declared)
        assertEquals(4 + declared, encoded.size)
        assertArrayEquals(SyncProtocol.MAGIC, encoded.copyOfRange(4, 8))
        assertEquals(1, encoded[8].toInt())
        assertEquals(SyncMessageType.SYNC_SNAPSHOT.code, encoded[9].toInt())
        assertEquals(1, encoded[10].toInt())
        val decoded = FrameCodec.decode(encoded.copyOfRange(4, encoded.size))
        assertEquals(frame(), decoded)
    }

    /** Delivers at most [chunk] bytes per read, like a slow TCP stream. */
    private class TrickleInputStream(
        private val bytes: ByteArray,
        private val chunk: Int,
    ) : InputStream() {
        private var pos = 0
        override fun read(): Int = if (pos >= bytes.size) -1 else bytes[pos++].toInt() and 0xFF
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= bytes.size) return -1
            val count = minOf(chunk, length, bytes.size - pos)
            bytes.copyInto(buffer, offset, pos, pos + count)
            pos += count
            return count
        }
    }

    @Test
    fun partialSocketReadsReassembleFrame() {
        val out = ByteArrayOutputStream()
        FrameCodec.writeFrame(out, frame())
        FrameCodec.writeFrame(out, frame("second".toByteArray()))
        val input = TrickleInputStream(out.toByteArray(), chunk = 3)
        assertEquals(frame(), FrameCodec.readFrame(input))
        assertEquals(frame("second".toByteArray()), FrameCodec.readFrame(input))
        assertNull(FrameCodec.readFrame(input))
    }

    @Test
    fun oversizedDeclaredLengthRejectedBeforeAllocation() {
        val prefix = byteArrayOf(0x7F, -1, -1, -1) // ~2 GiB declared
        val error = assertThrows(SyncException::class.java) {
            FrameCodec.readFrame(ByteArrayInputStream(prefix))
        }
        assertEquals(SyncError.INTEGRITY, error.error)
    }

    @Test
    fun malformedFramesRejected() {
        val good = FrameCodec.encode(frame()).copyOfRange(4, 4 + SyncProtocol.HEADER_BYTES + 5)
        val badMagic = good.copyOf().also { it[0] = 'X'.code.toByte() }
        assertThrows(SyncException::class.java) { FrameCodec.decode(badMagic) }
        val badVersion = good.copyOf().also { it[4] = 99 }
        val versionError = assertThrows(SyncException::class.java) { FrameCodec.decode(badVersion) }
        assertEquals(SyncError.UNSUPPORTED, versionError.error)
        val badType = good.copyOf().also { it[5] = 99 }
        assertThrows(SyncException::class.java) { FrameCodec.decode(badType) }
        assertThrows(SyncException::class.java) { FrameCodec.decode(good.copyOf(20)) }
    }

    @Test
    fun envelopeValidationRejectsBadProtocolVersionAndIdentity() {
        val envelope = SyncEnvelope(
            SyncMessageType.SYNC_REQUEST, mirrorId, primaryId, "session-1",
        )
        assertEquals(envelope.messageType, SyncEnvelope.parse(envelope.toBytes()).messageType)

        val wrongVersion = envelope.toJson().put("protocolVersion", 99)
        val error = assertThrows(SyncException::class.java) {
            SyncEnvelope.parse(wrongVersion.toString().toByteArray())
        }
        assertEquals(SyncError.UNSUPPORTED, error.error)

        val badIdentity = envelope.toJson().put("senderDeviceId", "not-a-uuid")
        assertThrows(SyncException::class.java) {
            SyncEnvelope.parse(badIdentity.toString().toByteArray())
        }
        val wrongProtocol = envelope.toJson().put("protocol", "something-else")
        assertThrows(SyncException::class.java) {
            SyncEnvelope.parse(wrongProtocol.toString().toByteArray())
        }
    }

    private fun channelPair(): Pair<SecureChannel, SecureChannel> {
        val secret = SyncCrypto.randomBytes(32)
        val salt = SyncCrypto.randomBytes(16)
        val primary = SecureChannel(
            sendKey = SyncCrypto.deriveTransportKey(secret, primaryId, mirrorId, salt),
            receiveKey = SyncCrypto.deriveTransportKey(secret, mirrorId, primaryId, salt),
            localDeviceId = primaryId, peerDeviceId = mirrorId, sessionId = "s1",
        )
        val mirror = SecureChannel(
            sendKey = SyncCrypto.deriveTransportKey(secret, mirrorId, primaryId, salt),
            receiveKey = SyncCrypto.deriveTransportKey(secret, primaryId, mirrorId, salt),
            localDeviceId = mirrorId, peerDeviceId = primaryId, sessionId = "s1",
        )
        return primary to mirror
    }

    @Test
    fun secureChannelRoundTripAndReplayRejected() {
        val (primary, mirror) = channelPair()
        val envelope = SyncEnvelope(
            SyncMessageType.SYNC_SNAPSHOT, primaryId, mirrorId, "s1",
            generation = 4, payload = JSONObject().put("tables", JSONObject()),
            snapshotHash = "abc",
        )
        val sealed = primary.seal(envelope)
        val opened = mirror.open(sealed)
        assertEquals(4L, opened.generation)
        assertEquals("abc", opened.snapshotHash)
        // The identical frame again is a replay.
        val error = assertThrows(SyncException::class.java) { mirror.open(sealed) }
        assertEquals(SyncError.IDENTITY, error.error)
    }

    @Test
    fun secureChannelTamperAndPlaintextRejected() {
        val (primary, mirror) = channelPair()
        val envelope = SyncEnvelope(
            SyncMessageType.SYNC_SNAPSHOT, primaryId, mirrorId, "s1", generation = 1,
        )
        val sealed = primary.seal(envelope)
        val tampered = sealed.copy(
            payload = sealed.payload.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
        )
        assertThrows(SyncException::class.java) { mirror.open(tampered) }
        val plaintext = sealed.copy(encrypted = false, payload = envelope.toBytes())
        assertThrows(SyncException::class.java) { mirror.open(plaintext) }
        val wrongRecipient = sealed.copy(recipientDeviceId = primaryId)
        assertThrows(SyncException::class.java) { mirror.open(wrongRecipient) }
    }
}
