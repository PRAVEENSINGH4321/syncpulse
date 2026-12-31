package com.syncpulse.app.network.sync

import android.os.SystemClock
import com.syncpulse.app.CaptureMode
import com.syncpulse.app.ClientSyncStatus
import com.syncpulse.app.ConnectedClientInfo
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Host-side offline local transport server:
 * - UDP port (default 47820): receives JOIN_REQ, NTP_PING, CLIENT_STATUS, LEAVE;
 *   replies with JOIN_ACK / NTP_PONG and broadcasts AUDIO_CHUNK + HOST_STATE to every client.
 * - TCP port (default 47821): reliable control fallback for JOIN / LEAVE / CALL_MUTED updates.
 * - UDP Discovery port (default 47822): answers short room-code subnet discovery broadcasts.
 */
class RoomHostServer(
    private val hostName: String,
    private val roomCode: String,
    private val sessionToken: String,
    private val udpPort: Int = SyncProtocol.DEFAULT_UDP_PORT,
    private val tcpPort: Int = SyncProtocol.DEFAULT_TCP_PORT,
    private val discoveryPort: Int = SyncProtocol.DEFAULT_DISCOVERY_PORT,
    private val sampleRate: Int = 48_000,
    private val channels: Int = 2,
    private val frameSamples: Int = 960,
    private val codec: Byte = SyncProtocol.CODEC_IMA_ADPCM,
    private val targetLeadMs: Int = 160,
    private val onClientsChanged: (List<ConnectedClientInfo>) -> Unit
) {

    private data class ClientEntry(
        val deviceId: String,
        @Volatile var name: String,
        @Volatile var address: InetAddress,
        @Volatile var udpPort: Int,
        @Volatile var latencyMs: Int = 0,
        @Volatile var offsetMs: Int = 0,
        @Volatile var driftMs: Int = 0,
        @Volatile var status: ClientSyncStatus = ClientSyncStatus.SYNCING,
        @Volatile var lastSeenMs: Long = SystemClock.elapsedRealtime()
    )

    private val running = AtomicBoolean(false)
    private val audioSeq = AtomicInteger(0)
    private val clients = ConcurrentHashMap<String, ClientEntry>()
    private val clientsByEndpoint = ConcurrentHashMap<String, String>()

    private var udpSocket: DatagramSocket? = null
    private var discoverySocket: DatagramSocket? = null
    private var tcpServerSocket: ServerSocket? = null
    private val sendLock = Any()

    private var executor = Executors.newCachedThreadPool()

    @Volatile
    var captureMode: CaptureMode = CaptureMode.LOCAL_SONG_QUEUE

    @Volatile
    var isPausedByCall: Boolean = false

    @Volatile
    var isDrmBlocked: Boolean = false

    @Volatile
    var trackTitle: String = ""

    @Volatile
    var hostAmplitude: Float = 0f

    val clientCount: Int
        get() = clients.size

    fun start() {
        if (!running.compareAndSet(false, true)) return
        if (executor.isShutdown) {
            executor = Executors.newCachedThreadPool()
        }

        val uSocket = DatagramSocket(null).apply {
            reuseAddress = true
            receiveBufferSize = 256 * 1024
            sendBufferSize = 512 * 1024
            soTimeout = 500
            try {
                trafficClass = 0xB8 // Expedited Forwarding for low Wi-Fi jitter
            } catch (_: Exception) {
            }
            bind(InetSocketAddress(udpPort))
        }
        udpSocket = uSocket

        val dSocket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 500
                bind(InetSocketAddress(discoveryPort))
            }
        } catch (_: Exception) {
            null
        }
        discoverySocket = dSocket

        val tSocket = try {
            ServerSocket().apply {
                reuseAddress = true
                soTimeout = 500
                bind(InetSocketAddress(tcpPort))
            }
        } catch (_: Exception) {
            null
        }
        tcpServerSocket = tSocket

        executor.execute { udpReceiveLoop(uSocket) }
        if (dSocket != null) {
            executor.execute { discoveryLoop(dSocket) }
        }
        if (tSocket != null) {
            executor.execute { tcpAcceptLoop(tSocket) }
        }
        executor.execute { maintenanceLoop() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
        try {
            discoverySocket?.close()
        } catch (_: Exception) {
        }
        try {
            tcpServerSocket?.close()
        } catch (_: Exception) {
        }
        udpSocket = null
        discoverySocket = null
        tcpServerSocket = null
        clients.clear()
        clientsByEndpoint.clear()
        notifyClients()
        executor.shutdownNow()
    }

    fun broadcastAudioChunk(
        encodedPayload: ByteArray,
        targetPlayAtHostUs: Long,
        chunkCodec: Byte = codec,
        chunkFrameSamples: Int = frameSamples,
        extraFlags: Int = 0
    ) {
        if (!running.get()) return
        val socket = udpSocket ?: return
        if (clients.isEmpty()) return

        var flags = extraFlags
        if (isPausedByCall) flags = flags or SyncProtocol.AUDIO_FLAG_HOST_CALL_PAUSED
        if (isDrmBlocked) flags = flags or SyncProtocol.AUDIO_FLAG_HOST_DRM_BLOCKED

        val packet = SyncProtocol.Packet.AudioChunk(
            seq = audioSeq.incrementAndGet(),
            codec = chunkCodec,
            flags = flags,
            sampleRate = sampleRate,
            channels = channels,
            frameSamples = chunkFrameSamples,
            targetPlayAtHostUs = targetPlayAtHostUs,
            payload = encodedPayload
        )
        val bytes = SyncProtocol.encode(packet)
        sendBytesToAllClients(socket, bytes)
    }

    fun broadcastHostState() {
        if (!running.get()) return
        val socket = udpSocket ?: return
        if (clients.isEmpty()) return

        val statePacket = SyncProtocol.Packet.HostState(
            captureMode = captureMode,
            isPausedByCall = isPausedByCall,
            isDrmBlocked = isDrmBlocked,
            trackTitle = trackTitle,
            clientCount = clients.size,
            hostAmplitudeByte = (hostAmplitude.coerceIn(0f, 1f) * 255f).toInt()
        )
        sendBytesToAllClients(socket, SyncProtocol.encode(statePacket))
    }

    private fun sendBytesToAllClients(socket: DatagramSocket, bytes: ByteArray) {
        val snapshot = clients.values.toList()
        if (snapshot.isEmpty()) return
        synchronized(sendLock) {
            for (client in snapshot) {
                try {
                    val dgram = DatagramPacket(bytes, bytes.size, client.address, client.udpPort)
                    socket.send(dgram)
                } catch (_: Exception) {
                    // Skip transient send failure for a single client
                }
            }
        }
    }

    private fun sendUdpPacket(socket: DatagramSocket, address: InetAddress, port: Int, packet: SyncProtocol.Packet) {
        val bytes = SyncProtocol.encode(packet)
        synchronized(sendLock) {
            try {
                socket.send(DatagramPacket(bytes, bytes.size, address, port))
            } catch (_: Exception) {
            }
        }
    }

    private fun udpReceiveLoop(socket: DatagramSocket) {
        val buf = ByteArray(2048)
        while (running.get() && !socket.isClosed) {
            try {
                val dgram = DatagramPacket(buf, buf.size)
                socket.receive(dgram)
                val recvUs = monotonicUs()
                val packet = SyncProtocol.decode(dgram.data, dgram.length) ?: continue
                handleUdpPacket(socket, dgram.address, dgram.port, recvUs, packet)
            } catch (_: SocketTimeoutException) {
                // Loop back and check running flag
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                // Malformed packet ignored
            }
        }
    }

    private fun handleUdpPacket(
        socket: DatagramSocket,
        address: InetAddress,
        port: Int,
        recvUs: Long,
        packet: SyncProtocol.Packet
    ) {
        when (packet) {
            is SyncProtocol.Packet.JoinReq -> {
                val ack = processJoin(packet, address, port)
                sendUdpPacket(socket, address, port, ack)
                if (ack.accepted) {
                    broadcastHostState()
                }
            }
            is SyncProtocol.Packet.NtpPing -> {
                val endpointKey = "${address.hostAddress}:$port"
                clientsByEndpoint[endpointKey]?.let { deviceId ->
                    clients[deviceId]?.lastSeenMs = SystemClock.elapsedRealtime()
                }
                val sendUs = monotonicUs()
                sendUdpPacket(
                    socket,
                    address,
                    port,
                    SyncProtocol.Packet.NtpPong(
                        seq = packet.seq,
                        clientSendUs = packet.clientSendUs,
                        hostRecvUs = recvUs,
                        hostSendUs = sendUs
                    )
                )
            }
            is SyncProtocol.Packet.ClientStatus -> {
                processClientStatus(packet, address, port)
            }
            is SyncProtocol.Packet.Leave -> {
                if (SyncProtocol.normalizeCode(packet.token) == SyncProtocol.normalizeCode(sessionToken)) {
                    removeClient(packet.deviceId)
                }
            }
            else -> Unit
        }
    }

    private fun processJoin(
        req: SyncProtocol.Packet.JoinReq,
        address: InetAddress,
        clientUdpPort: Int
    ): SyncProtocol.Packet.JoinAck {
        val valid = SyncProtocol.normalizeCode(req.token) == SyncProtocol.normalizeCode(sessionToken)
        if (!valid) {
            return SyncProtocol.Packet.JoinAck(
                accepted = false,
                hostName = hostName,
                roomCode = roomCode,
                sampleRate = sampleRate,
                channels = channels,
                frameSamples = frameSamples,
                codec = codec,
                targetLeadMs = targetLeadMs,
                captureMode = captureMode,
                isHostInCall = isPausedByCall,
                nowHostUs = monotonicUs(),
                rejectReason = "Invalid room code or session token"
            )
        }

        val entry = ClientEntry(
            deviceId = req.deviceId,
            name = req.deviceName.ifBlank { "Phone" },
            address = address,
            udpPort = clientUdpPort,
            status = ClientSyncStatus.SYNCING,
            lastSeenMs = SystemClock.elapsedRealtime()
        )
        clients[req.deviceId] = entry
        clientsByEndpoint["${address.hostAddress}:$clientUdpPort"] = req.deviceId
        notifyClients()

        return SyncProtocol.Packet.JoinAck(
            accepted = true,
            hostName = hostName,
            roomCode = roomCode,
            sampleRate = sampleRate,
            channels = channels,
            frameSamples = frameSamples,
            codec = codec,
            targetLeadMs = targetLeadMs,
            captureMode = captureMode,
            isHostInCall = isPausedByCall,
            nowHostUs = monotonicUs()
        )
    }

    private fun processClientStatus(
        statusPkt: SyncProtocol.Packet.ClientStatus,
        address: InetAddress,
        udpPortFromPacket: Int?
    ) {
        if (SyncProtocol.normalizeCode(statusPkt.token) != SyncProtocol.normalizeCode(sessionToken)) return
        val existing = clients[statusPkt.deviceId]
        val newStatus = when {
            (statusPkt.statusFlags and SyncProtocol.CLIENT_FLAG_CALL_MUTED) != 0 -> ClientSyncStatus.CALL_MUTED
            (statusPkt.statusFlags and SyncProtocol.CLIENT_FLAG_TIGHTLY_LOCKED) != 0 -> ClientSyncStatus.TIGHTLY_LOCKED
            (statusPkt.statusFlags and SyncProtocol.CLIENT_FLAG_SYNCED) != 0 -> ClientSyncStatus.SYNCED
            else -> ClientSyncStatus.SYNCING
        }

        if (existing != null) {
            existing.name = statusPkt.deviceName.ifBlank { existing.name }
            existing.address = address
            if (udpPortFromPacket != null) {
                existing.udpPort = udpPortFromPacket
                clientsByEndpoint["${address.hostAddress}:$udpPortFromPacket"] = statusPkt.deviceId
            }
            existing.latencyMs = statusPkt.latencyMs
            existing.offsetMs = statusPkt.offsetMs
            existing.driftMs = statusPkt.driftMs
            existing.status = newStatus
            existing.lastSeenMs = SystemClock.elapsedRealtime()
        } else if (udpPortFromPacket != null) {
            clients[statusPkt.deviceId] = ClientEntry(
                deviceId = statusPkt.deviceId,
                name = statusPkt.deviceName.ifBlank { "Phone" },
                address = address,
                udpPort = udpPortFromPacket,
                latencyMs = statusPkt.latencyMs,
                offsetMs = statusPkt.offsetMs,
                driftMs = statusPkt.driftMs,
                status = newStatus,
                lastSeenMs = SystemClock.elapsedRealtime()
            )
            clientsByEndpoint["${address.hostAddress}:$udpPortFromPacket"] = statusPkt.deviceId
        }
        notifyClients()
    }

    private fun removeClient(deviceId: String) {
        val removed = clients.remove(deviceId)
        if (removed != null) {
            clientsByEndpoint.remove("${removed.address.hostAddress}:${removed.udpPort}")
            notifyClients()
        }
    }

    private fun discoveryLoop(socket: DatagramSocket) {
        val buf = ByteArray(512)
        while (running.get() && !socket.isClosed) {
            try {
                val dgram = DatagramPacket(buf, buf.size)
                socket.receive(dgram)
                val packet = SyncProtocol.decode(dgram.data, dgram.length) ?: continue
                if (packet is SyncProtocol.Packet.DiscoverReq) {
                    val reqToken = SyncProtocol.normalizeCode(packet.token)
                    if (reqToken == SyncProtocol.normalizeCode(sessionToken) ||
                        reqToken == SyncProtocol.normalizeCode(roomCode)
                    ) {
                        val reply = SyncProtocol.Packet.DiscoverRes(
                            token = sessionToken,
                            roomCode = roomCode,
                            udpPort = udpPort,
                            tcpPort = tcpPort,
                            hostName = hostName
                        )
                        val bytes = SyncProtocol.encode(reply)
                        socket.send(DatagramPacket(bytes, bytes.size, dgram.address, dgram.port))
                    }
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
            }
        }
    }

    private fun tcpAcceptLoop(serverSocket: ServerSocket) {
        while (running.get() && !serverSocket.isClosed) {
            try {
                val socket = serverSocket.accept()
                executor.execute { handleTcpClient(socket) }
            } catch (_: SocketTimeoutException) {
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
            }
        }
    }

    private fun handleTcpClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 4000
                val input = DataInputStream(s.getInputStream())
                val output = DataOutputStream(s.getOutputStream())
                val length = input.readInt()
                if (length <= 0 || length > 16384) return
                val bytes = ByteArray(length)
                input.readFully(bytes)
                val packet = SyncProtocol.decode(bytes, length) ?: return

                when (packet) {
                    is SyncProtocol.Packet.JoinReq -> {
                        val ack = processJoin(packet, s.inetAddress, udpPort)
                        val outBytes = SyncProtocol.encode(ack)
                        output.writeInt(outBytes.size)
                        output.write(outBytes)
                        output.flush()
                    }
                    is SyncProtocol.Packet.ClientStatus -> {
                        // TCP fallback updates call-muted/status even if UDP packet was dropped
                        processClientStatus(packet, s.inetAddress, udpPortFromPacket = null)
                    }
                    is SyncProtocol.Packet.Leave -> {
                        if (SyncProtocol.normalizeCode(packet.token) == SyncProtocol.normalizeCode(sessionToken)) {
                            removeClient(packet.deviceId)
                        }
                    }
                    else -> Unit
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun maintenanceLoop() {
        var tick = 0
        while (running.get()) {
            try {
                Thread.sleep(1000)
                val now = SystemClock.elapsedRealtime()
                var removedAny = false
                val it = clients.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    if (now - entry.value.lastSeenMs > 12_000L) {
                        clientsByEndpoint.remove("${entry.value.address.hostAddress}:${entry.value.udpPort}")
                        it.remove()
                        removedAny = true
                    }
                }
                if (removedAny) notifyClients()

                // Periodic room metadata & amplitude heartbeat every 1s
                if (tick % 2 == 0) {
                    broadcastHostState()
                }
                tick++
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun notifyClients() {
        val list = clients.values
            .map {
                ConnectedClientInfo(
                    deviceId = it.deviceId,
                    name = it.name,
                    ipAddress = it.address.hostAddress ?: "",
                    latencyMs = it.latencyMs,
                    clockOffsetMs = it.offsetMs,
                    driftMs = it.driftMs,
                    status = it.status,
                    lastSeenEpochMs = it.lastSeenMs
                )
            }
            .sortedBy { it.name.lowercase() }
        onClientsChanged(list)
    }

    companion object {
        fun monotonicUs(): Long = SystemClock.elapsedRealtimeNanos() / 1_000L
    }
}
