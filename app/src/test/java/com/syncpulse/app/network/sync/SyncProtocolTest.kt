package com.syncpulse.app.network.sync

import com.syncpulse.app.CaptureMode
import com.syncpulse.app.RoomInvite
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncProtocolTest {

    @Test
    fun roomCodeNormalizationAndFormatting() {
        assertEquals("A7K9M2", SyncProtocol.normalizeCode(" a7k-9m2 "))
        assertEquals("A7K-9M2", SyncProtocol.formatRoomCode("a7k9m2"))
        val generated = SyncProtocol.generateRoomCode(6)
        assertEquals(6, generated.length)
        assertTrue(generated.none { it in listOf('0', 'O', '1', 'I') })
    }

    @Test
    fun inviteUriRoundTripWithHotspotCredentials() {
        val original = RoomInvite(
            hostIp = "192.168.43.1",
            udpPort = 47820,
            tcpPort = 47821,
            token = "K7M9P2",
            roomCode = "K7M9P2",
            ssid = "AndroidShare_4821",
            passphrase = "pass&word=123",
            hostName = "Alex's Pixel"
        )
        val uri = SyncProtocol.encodeInviteUri(original)
        val parsed = SyncProtocol.parseInviteUri(uri)
        assertNotNull(parsed)
        assertEquals(original, parsed)
    }

    @Test
    fun invalidInviteUriReturnsNull() {
        assertNull(SyncProtocol.parseInviteUri("https://example.com"))
        assertNull(SyncProtocol.parseInviteUri("syncpulse://join?ip=192.168.43.1"))
    }

    @Test
    fun audioChunkAndControlPacketsRoundTrip() {
        val payload = ByteArray(967) { (it * 7).toByte() }
        val audioPkt = SyncProtocol.Packet.AudioChunk(
            seq = 42,
            codec = SyncProtocol.CODEC_IMA_ADPCM,
            flags = SyncProtocol.AUDIO_FLAG_HOST_DRM_BLOCKED,
            sampleRate = 48_000,
            channels = 2,
            frameSamples = 960,
            targetPlayAtHostUs = 123_456_789L,
            payload = payload
        )
        val decodedAudio = SyncProtocol.decode(SyncProtocol.encode(audioPkt)) as SyncProtocol.Packet.AudioChunk
        assertEquals(audioPkt.seq, decodedAudio.seq)
        assertEquals(audioPkt.codec, decodedAudio.codec)
        assertEquals(audioPkt.flags, decodedAudio.flags)
        assertEquals(audioPkt.sampleRate, decodedAudio.sampleRate)
        assertEquals(audioPkt.channels, decodedAudio.channels)
        assertEquals(audioPkt.frameSamples, decodedAudio.frameSamples)
        assertEquals(audioPkt.targetPlayAtHostUs, decodedAudio.targetPlayAtHostUs)
        assertArrayEquals(payload, decodedAudio.payload)

        val status = SyncProtocol.Packet.ClientStatus(
            token = "K7M9P2",
            deviceId = "dev-123",
            deviceName = "Maya's Phone",
            statusFlags = SyncProtocol.CLIENT_FLAG_CALL_MUTED,
            latencyMs = 18,
            offsetMs = -42,
            driftMs = 7
        )
        val decodedStatus = SyncProtocol.decode(SyncProtocol.encode(status)) as SyncProtocol.Packet.ClientStatus
        assertEquals(status, decodedStatus)

        val hostState = SyncProtocol.Packet.HostState(
            captureMode = CaptureMode.LOCAL_SONG_QUEUE,
            isPausedByCall = true,
            isDrmBlocked = false,
            trackTitle = "Midnight Disco",
            clientCount = 5,
            hostAmplitudeByte = 192
        )
        val decodedState = SyncProtocol.decode(SyncProtocol.encode(hostState)) as SyncProtocol.Packet.HostState
        assertEquals(hostState, decodedState)
    }

    @Test
    fun ntpPongRoundTrip() {
        val pong = SyncProtocol.Packet.NtpPong(
            seq = 9,
            clientSendUs = 10_000L,
            hostRecvUs = 15_500L,
            hostSendUs = 15_700L
        )
        val decoded = SyncProtocol.decode(SyncProtocol.encode(pong)) as SyncProtocol.Packet.NtpPong
        assertEquals(pong, decoded)
    }
}
