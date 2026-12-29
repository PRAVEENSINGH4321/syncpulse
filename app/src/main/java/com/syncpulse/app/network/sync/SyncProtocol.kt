package com.syncpulse.app.network.sync

import com.syncpulse.app.CaptureMode
import com.syncpulse.app.RoomInvite
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

object SyncProtocol {
    const val MAGIC_0: Byte = 0x53 // 'S'
    const val MAGIC_1: Byte = 0x50 // 'P'
    const val VERSION: Byte = 0x01

    const val DEFAULT_UDP_PORT = 47820
    const val DEFAULT_TCP_PORT = 47821
    const val DEFAULT_DISCOVERY_PORT = 47822

    const val CODEC_PCM16: Byte = 0
    const val CODEC_IMA_ADPCM: Byte = 1

    // Packet types
    const val TYPE_JOIN_REQ: Byte = 0x01
    const val TYPE_JOIN_ACK: Byte = 0x02
    const val TYPE_NTP_PING: Byte = 0x03
    const val TYPE_NTP_PONG: Byte = 0x04
    const val TYPE_AUDIO_CHUNK: Byte = 0x05
    const val TYPE_CLIENT_STATUS: Byte = 0x06
    const val TYPE_LEAVE: Byte = 0x07
    const val TYPE_DISCOVER_REQ: Byte = 0x08
    const val TYPE_DISCOVER_RES: Byte = 0x09
    const val TYPE_HOST_STATE: Byte = 0x0A

    // Audio chunk flags
    const val AUDIO_FLAG_HOST_CALL_PAUSED = 1 shl 0
    const val AUDIO_FLAG_HOST_DRM_BLOCKED = 1 shl 1
    const val AUDIO_FLAG_SILENCE_HEARTBEAT = 1 shl 2
    const val AUDIO_FLAG_TRACK_CHANGE = 1 shl 3

    // Client status flags
    const val CLIENT_FLAG_SYNCED = 1 shl 0
    const val CLIENT_FLAG_TIGHTLY_LOCKED = 1 shl 1
    const val CLIENT_FLAG_CALL_MUTED = 1 shl 2

    private const val ROOM_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val secureRandom = SecureRandom()

    fun generateRoomCode(length: Int = 6): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(ROOM_CODE_ALPHABET[secureRandom.nextInt(ROOM_CODE_ALPHABET.length)])
        }
        return sb.toString()
    }

    fun normalizeCode(raw: String): String =
        raw.trim().uppercase().replace("-", "").replace(" ", "")

    fun formatRoomCode(code: String): String {
        val norm = normalizeCode(code)
        return if (norm.length == 6) "${norm.substring(0, 3)}-${norm.substring(3)}" else norm
    }

    fun encodeInviteUri(invite: RoomInvite): String {
        fun enc(v: String) = URLEncoder.encode(v, StandardCharsets.UTF_8.name())
        val sb = StringBuilder("syncpulse://join")
        sb.append("?ip=").append(enc(invite.hostIp))
        sb.append("&udp=").append(invite.udpPort)
        sb.append("&tcp=").append(invite.tcpPort)
        sb.append("&tok=").append(enc(normalizeCode(invite.token)))
        sb.append("&room=").append(enc(normalizeCode(invite.roomCode)))
        if (invite.hostName.isNotBlank()) {
            sb.append("&name=").append(enc(invite.hostName.take(32)))
        }
        if (!invite.ssid.isNullOrBlank()) {
            sb.append("&ssid=").append(enc(invite.ssid))
        }
        if (!invite.passphrase.isNullOrBlank()) {
            sb.append("&psk=").append(enc(invite.passphrase))
        }
        return sb.toString()
    }

    fun parseInviteUri(raw: String): RoomInvite? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("syncpulse://join", ignoreCase = true)) return null
        return try {
            val uri = URI(trimmed)
            val query = uri.rawQuery ?: return null
            val params = mutableMapOf<String, String>()
            query.split("&").forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                    val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                    params[key] = value
                }
            }
            val ip = params["ip"]?.takeIf { it.isNotBlank() } ?: return null
            val udp = params["udp"]?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: DEFAULT_UDP_PORT
            val tcp = params["tcp"]?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: DEFAULT_TCP_PORT
            val tok = params["tok"]?.let(::normalizeCode)?.takeIf { it.isNotBlank() } ?: return null
            val room = params["room"]?.let(::normalizeCode)?.takeIf { it.isNotBlank() } ?: tok
            RoomInvite(
                hostIp = ip,
                udpPort = udp,
                tcpPort = tcp,
                token = tok,
                roomCode = room,
                ssid = params["ssid"]?.takeIf { it.isNotBlank() },
                passphrase = params["psk"]?.takeIf { it.isNotBlank() },
                hostName = params["name"]?.takeIf { it.isNotBlank() } ?: "SyncPulse Host"
            )
        } catch (_: Exception) {
            null
        }
    }

    sealed class Packet {
        abstract val type: Byte

        data class JoinReq(
            val token: String,
            val deviceId: String,
            val deviceName: String
        ) : Packet() {
            override val type: Byte = TYPE_JOIN_REQ
        }

        data class JoinAck(
            val accepted: Boolean,
            val hostName: String,
            val roomCode: String,
            val sampleRate: Int,
            val channels: Int,
            val frameSamples: Int,
            val codec: Byte,
            val targetLeadMs: Int,
            val captureMode: CaptureMode,
            val isHostInCall: Boolean,
            val nowHostUs: Long,
            val rejectReason: String = ""
        ) : Packet() {
            override val type: Byte = TYPE_JOIN_ACK
        }

        data class NtpPing(
            val seq: Int,
            val clientSendUs: Long
        ) : Packet() {
            override val type: Byte = TYPE_NTP_PING
        }

        data class NtpPong(
            val seq: Int,
            val clientSendUs: Long,
            val hostRecvUs: Long,
            val hostSendUs: Long
        ) : Packet() {
            override val type: Byte = TYPE_NTP_PONG
        }

        data class AudioChunk(
            val seq: Int,
            val codec: Byte,
            val flags: Int,
            val sampleRate: Int,
            val channels: Int,
            val frameSamples: Int,
            val targetPlayAtHostUs: Long,
            val payload: ByteArray
        ) : Packet() {
            override val type: Byte = TYPE_AUDIO_CHUNK
        }

        data class ClientStatus(
            val token: String,
            val deviceId: String,
            val deviceName: String,
            val statusFlags: Int,
            val latencyMs: Int,
            val offsetMs: Int,
            val driftMs: Int
        ) : Packet() {
            override val type: Byte = TYPE_CLIENT_STATUS
        }

        data class Leave(
            val token: String,
            val deviceId: String
        ) : Packet() {
            override val type: Byte = TYPE_LEAVE
        }

        data class DiscoverReq(
            val token: String
        ) : Packet() {
            override val type: Byte = TYPE_DISCOVER_REQ
        }

        data class DiscoverRes(
            val token: String,
            val roomCode: String,
            val udpPort: Int,
            val tcpPort: Int,
            val hostName: String
        ) : Packet() {
            override val type: Byte = TYPE_DISCOVER_RES
        }

        data class HostState(
            val captureMode: CaptureMode,
            val isPausedByCall: Boolean,
            val isDrmBlocked: Boolean,
            val trackTitle: String,
            val clientCount: Int,
            val hostAmplitudeByte: Int
        ) : Packet() {
            override val type: Byte = TYPE_HOST_STATE
        }
    }

    private fun writeHeader(out: DataOutputStream, type: Byte) {
        out.writeByte(MAGIC_0.toInt())
        out.writeByte(MAGIC_1.toInt())
        out.writeByte(VERSION.toInt())
        out.writeByte(type.toInt())
    }

    private fun writeShortString(out: DataOutputStream, value: String, maxBytes: Int = 96) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val len = bytes.size.coerceAtMost(maxBytes)
        out.writeByte(len)
        out.write(bytes, 0, len)
    }

    private fun readShortString(input: DataInputStream): String {
        val len = input.readUnsignedByte()
        if (len == 0) return ""
        val buf = ByteArray(len)
        input.readFully(buf)
        return String(buf, StandardCharsets.UTF_8)
    }

    fun encode(packet: Packet): ByteArray {
        val baos = ByteArrayOutputStream(
            when (packet) {
                is Packet.AudioChunk -> 28 + packet.payload.size
                else -> 160
            }
        )
        val out = DataOutputStream(baos)
        writeHeader(out, packet.type)
        when (packet) {
            is Packet.JoinReq -> {
                writeShortString(out, normalizeCode(packet.token), 24)
                writeShortString(out, packet.deviceId, 48)
                writeShortString(out, packet.deviceName, 48)
            }
            is Packet.JoinAck -> {
                out.writeByte(if (packet.accepted) 1 else 0)
                writeShortString(out, packet.hostName, 48)
                writeShortString(out, normalizeCode(packet.roomCode), 24)
                out.writeInt(packet.sampleRate)
                out.writeByte(packet.channels)
                out.writeShort(packet.frameSamples)
                out.writeByte(packet.codec.toInt())
                out.writeShort(packet.targetLeadMs)
                out.writeByte(packet.captureMode.wireValue.toInt())
                out.writeByte(if (packet.isHostInCall) 1 else 0)
                out.writeLong(packet.nowHostUs)
                writeShortString(out, packet.rejectReason, 64)
            }
            is Packet.NtpPing -> {
                out.writeInt(packet.seq)
                out.writeLong(packet.clientSendUs)
            }
            is Packet.NtpPong -> {
                out.writeInt(packet.seq)
                out.writeLong(packet.clientSendUs)
                out.writeLong(packet.hostRecvUs)
                out.writeLong(packet.hostSendUs)
            }
            is Packet.AudioChunk -> {
                out.writeInt(packet.seq)
                out.writeByte(packet.codec.toInt())
                out.writeByte(packet.flags)
                out.writeInt(packet.sampleRate)
                out.writeByte(packet.channels)
                out.writeShort(packet.frameSamples)
                out.writeLong(packet.targetPlayAtHostUs)
                out.writeShort(packet.payload.size)
                out.write(packet.payload)
            }
            is Packet.ClientStatus -> {
                writeShortString(out, normalizeCode(packet.token), 24)
                writeShortString(out, packet.deviceId, 48)
                writeShortString(out, packet.deviceName, 48)
                out.writeByte(packet.statusFlags)
                out.writeShort(packet.latencyMs.coerceIn(0, 30000))
                out.writeShort(packet.offsetMs.coerceIn(-30000, 30000))
                out.writeShort(packet.driftMs.coerceIn(-30000, 30000))
            }
            is Packet.Leave -> {
                writeShortString(out, normalizeCode(packet.token), 24)
                writeShortString(out, packet.deviceId, 48)
            }
            is Packet.DiscoverReq -> {
                writeShortString(out, normalizeCode(packet.token), 24)
            }
            is Packet.DiscoverRes -> {
                writeShortString(out, normalizeCode(packet.token), 24)
                writeShortString(out, normalizeCode(packet.roomCode), 24)
                out.writeShort(packet.udpPort)
                out.writeShort(packet.tcpPort)
                writeShortString(out, packet.hostName, 48)
            }
            is Packet.HostState -> {
                out.writeByte(packet.captureMode.wireValue.toInt())
                out.writeByte(if (packet.isPausedByCall) 1 else 0)
                out.writeByte(if (packet.isDrmBlocked) 1 else 0)
                writeShortString(out, packet.trackTitle, 80)
                out.writeShort(packet.clientCount.coerceIn(0, 1024))
                out.writeByte(packet.hostAmplitudeByte.coerceIn(0, 255))
            }
        }
        out.flush()
        return baos.toByteArray()
    }

    fun decode(data: ByteArray, length: Int = data.size): Packet? {
        if (length < 4) return null
        if (data[0] != MAGIC_0 || data[1] != MAGIC_1 || data[2] != VERSION) return null
        return try {
            val buf = ByteBuffer.wrap(data, 3, length - 3).order(ByteOrder.BIG_ENDIAN)
            val type = buf.get()
            when (type) {
                TYPE_JOIN_REQ -> Packet.JoinReq(
                    token = readBufString(buf),
                    deviceId = readBufString(buf),
                    deviceName = readBufString(buf)
                )
                TYPE_JOIN_ACK -> Packet.JoinAck(
                    accepted = buf.get().toInt() != 0,
                    hostName = readBufString(buf),
                    roomCode = readBufString(buf),
                    sampleRate = buf.int,
                    channels = buf.get().toInt() and 0xFF,
                    frameSamples = buf.short.toInt() and 0xFFFF,
                    codec = buf.get(),
                    targetLeadMs = buf.short.toInt() and 0xFFFF,
                    captureMode = CaptureMode.fromWire(buf.get()),
                    isHostInCall = buf.get().toInt() != 0,
                    nowHostUs = buf.long,
                    rejectReason = if (buf.hasRemaining()) readBufString(buf) else ""
                )
                TYPE_NTP_PING -> Packet.NtpPing(
                    seq = buf.int,
                    clientSendUs = buf.long
                )
                TYPE_NTP_PONG -> Packet.NtpPong(
                    seq = buf.int,
                    clientSendUs = buf.long,
                    hostRecvUs = buf.long,
                    hostSendUs = buf.long
                )
                TYPE_AUDIO_CHUNK -> {
                    val seq = buf.int
                    val codec = buf.get()
                    val flags = buf.get().toInt() and 0xFF
                    val sampleRate = buf.int
                    val channels = buf.get().toInt() and 0xFF
                    val frameSamples = buf.short.toInt() and 0xFFFF
                    val targetPlayAtHostUs = buf.long
                    val payloadLen = buf.short.toInt() and 0xFFFF
                    if (payloadLen > buf.remaining()) return null
                    val payload = ByteArray(payloadLen)
                    buf.get(payload)
                    Packet.AudioChunk(
                        seq = seq,
                        codec = codec,
                        flags = flags,
                        sampleRate = sampleRate,
                        channels = channels,
                        frameSamples = frameSamples,
                        targetPlayAtHostUs = targetPlayAtHostUs,
                        payload = payload
                    )
                }
                TYPE_CLIENT_STATUS -> Packet.ClientStatus(
                    token = readBufString(buf),
                    deviceId = readBufString(buf),
                    deviceName = readBufString(buf),
                    statusFlags = buf.get().toInt() and 0xFF,
                    latencyMs = buf.short.toInt() and 0xFFFF,
                    offsetMs = buf.short.toInt(),
                    driftMs = buf.short.toInt()
                )
                TYPE_LEAVE -> Packet.Leave(
                    token = readBufString(buf),
                    deviceId = readBufString(buf)
                )
                TYPE_DISCOVER_REQ -> Packet.DiscoverReq(
                    token = readBufString(buf)
                )
                TYPE_DISCOVER_RES -> Packet.DiscoverRes(
                    token = readBufString(buf),
                    roomCode = readBufString(buf),
                    udpPort = buf.short.toInt() and 0xFFFF,
                    tcpPort = buf.short.toInt() and 0xFFFF,
                    hostName = readBufString(buf)
                )
                TYPE_HOST_STATE -> Packet.HostState(
                    captureMode = CaptureMode.fromWire(buf.get()),
                    isPausedByCall = buf.get().toInt() != 0,
                    isDrmBlocked = buf.get().toInt() != 0,
                    trackTitle = readBufString(buf),
                    clientCount = buf.short.toInt() and 0xFFFF,
                    hostAmplitudeByte = buf.get().toInt() and 0xFF
                )
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readBufString(buf: ByteBuffer): String {
        val len = buf.get().toInt() and 0xFF
        if (len == 0) return ""
        val bytes = ByteArray(len)
        buf.get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }
}
