package com.syncpulse.app.network.sync

import android.net.Network
import android.os.SystemClock
import com.syncpulse.app.ClientSyncStatus
import com.syncpulse.app.RoomInvite
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Client-side UDP + TCP control engine:
 * - Discovers room by short room code via UDP subnet broadcast if host IP is unknown.
 * - Joins host over a dedicated UDP socket (so host replies directly back to this socket).
 * - Runs NTP-style ping/pong bursts on join and continuous 1 Hz updates thereafter.
 * - Streams decoded audio chunks + timing metadata into callback for jitter buffer playback.
 * - Reports sync/drift/latency and instant Call-Muted transitions over BOTH UDP and TCP.
 */
class RoomClientEngine(
    private val deviceId: String,
    private val deviceName: String,
    private val onConnected: (SyncProtocol.Packet.JoinAck, InetAddress) -> Unit,
    private val onJoinFailed: (String) -> Unit,
    private val onAudioChunk: (SyncProtocol.Packet.AudioChunk, Double) -> Unit,
    private val onHostState: (SyncProtocol.Packet.HostState) -> Unit,
    private val onSyncMetrics: (oneWayMs: Int, rttMs: Int, offsetMs: Double, lossPct: Float) -> Unit,
    private val onDisconnected: (String) -> Unit
) {

    val clockSync = NtpClockSync(windowSize = 12)

    private val running = AtomicBoolean(false)
    private val ntpSeq = AtomicInteger(0)
    private val sendLock = Any()

    private var socket: DatagramSocket? = null
    private var hostAddress: InetAddress? = null
    private var activeNetwork: Network? = null
    private var hostUdpPort: Int = SyncProtocol.DEFAULT_UDP_PORT
    private var hostTcpPort: Int = SyncProtocol.DEFAULT_TCP_PORT
    private var sessionToken: String = ""

    private var lastAudioSeq: Int = -1
    private var receivedAudioPackets: Long = 0L
    private var lostAudioPackets: Long = 0L
    private var lastPacketReceivedMs: Long = 0L
    private var ackReceived = AtomicBoolean(false)

    @Volatile
    var isCallMuted: Boolean = false

    @Volatile
    var currentDriftMs: Int = 0

    @Volatile
    var currentStatus: ClientSyncStatus = ClientSyncStatus.SYNCING

    private var executor = Executors.newCachedThreadPool()

    fun discoverByRoomCode(
        roomCode: String,
        broadcastAddresses: List<InetAddress>,
        directHostIps: List<String> = emptyList(),
        network: Network? = null,
        discoveryPort: Int = SyncProtocol.DEFAULT_DISCOVERY_PORT,
        timeoutMs: Int = 3500
    ): RoomInvite? {
        val normalized = SyncProtocol.normalizeCode(roomCode)
        if (normalized.isBlank()) return null

        val targets = linkedSetOf<InetAddress>()
        for (ip in directHostIps) {
            if (ip.isBlank() || ip == "127.0.0.1" || ip == "0.0.0.0") continue
            try {
                targets.add(InetAddress.getByName(ip))
            } catch (_: Exception) {
            }
        }
        targets.addAll(broadcastAddresses)

        var probeSocket: DatagramSocket? = null
        return try {
            probeSocket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 350
            }
            if (network != null) {
                try {
                    network.bindSocket(probeSocket)
                } catch (_: Exception) {
                }
            }
            val reqBytes = SyncProtocol.encode(SyncProtocol.Packet.DiscoverReq(normalized))
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            val recvBuf = ByteArray(512)

            while (SystemClock.elapsedRealtime() < deadline) {
                for (target in targets) {
                    try {
                        probeSocket.send(DatagramPacket(reqBytes, reqBytes.size, target, discoveryPort))
                    } catch (_: Exception) {
                    }
                }
                val windowEnd = SystemClock.elapsedRealtime() + 450
                while (SystemClock.elapsedRealtime() < windowEnd) {
                    try {
                        val dgram = DatagramPacket(recvBuf, recvBuf.size)
                        probeSocket.receive(dgram)
                        val packet = SyncProtocol.decode(dgram.data, dgram.length)
                        if (packet is SyncProtocol.Packet.DiscoverRes) {
                            return RoomInvite(
                                hostIp = dgram.address.hostAddress ?: continue,
                                udpPort = packet.udpPort,
                                tcpPort = packet.tcpPort,
                                token = packet.token,
                                roomCode = packet.roomCode,
                                hostName = packet.hostName
                            )
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            try {
                probeSocket?.close()
            } catch (_: Exception) {
            }
        }
    }

    fun connect(invite: RoomInvite, network: Network? = null, alternateIps: List<String> = emptyList()) {
        disconnect(sendLeave = false)
        if (!running.compareAndSet(false, true)) return
        if (executor.isShutdown) {
            executor = Executors.newCachedThreadPool()
        }

        clockSync.reset()
        ackReceived.set(false)
        lastAudioSeq = -1
        receivedAudioPackets = 0L
        lostAudioPackets = 0L
        hostUdpPort = invite.udpPort
        hostTcpPort = invite.tcpPort
        activeNetwork = network
        sessionToken = SyncProtocol.normalizeCode(invite.token)

        val candidateIps = linkedSetOf<String>()
        if (invite.hostIp.isNotBlank() && invite.hostIp != "127.0.0.1" && invite.hostIp != "0.0.0.0") {
            candidateIps.add(invite.hostIp)
        }
        alternateIps.forEach { ip ->
            if (ip.isNotBlank() && ip != "127.0.0.1" && ip != "0.0.0.0") {
                candidateIps.add(ip)
            }
        }

        executor.execute {
            try {
                val candidates = candidateIps.mapNotNull { ip ->
                    try {
                        InetAddress.getByName(ip)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (candidates.isEmpty()) {
                    onJoinFailed("Host IP not found. Connect to the host's hotspot/Wi-Fi first.")
                    disconnect(sendLeave = false)
                    return@execute
                }
                hostAddress = candidates.first()

                val udp = DatagramSocket().apply {
                    receiveBufferSize = 256 * 1024
                    sendBufferSize = 128 * 1024
                    soTimeout = 400
                    try {
                        trafficClass = 0xB8
                    } catch (_: Exception) {
                    }
                }
                if (network != null) {
                    try {
                        network.bindSocket(udp)
                    } catch (_: Exception) {
                    }
                }
                socket = udp
                lastPacketReceivedMs = SystemClock.elapsedRealtime()

                // Start receiver before sending JOIN_REQ so ACK is never missed
                executor.execute { receiveLoop(udp) }

                // Retry JOIN_REQ across all candidate IPs (invite IP + hotspot gateway IP)
                val joinReq = SyncProtocol.Packet.JoinReq(
                    token = sessionToken,
                    deviceId = deviceId,
                    deviceName = deviceName
                )
                repeat(8) { attempt ->
                    if (!running.get() || ackReceived.get()) return@repeat
                    for (addr in candidates) {
                        if (!running.get() || ackReceived.get()) break
                        sendUdp(udp, addr, hostUdpPort, joinReq)
                    }
                    Thread.sleep(if (attempt == 0) 300 else 450)
                }

                val connectedAddr = hostAddress
                if (!ackReceived.get() || connectedAddr == null) {
                    if (running.get()) {
                        onJoinFailed("Could not reach host at ${candidateIps.joinToString(" / ")}:$hostUdpPort. Make sure you are on the host's hotspot/Wi-Fi and the 4-digit code matches.")
                    }
                    disconnect(sendLeave = false)
                    return@execute
                }

                // Rapid NTP burst for immediate <10 ms clock lock
                repeat(8) {
                    if (!running.get()) return@repeat
                    sendNtpPing(udp, connectedAddr)
                    Thread.sleep(80)
                }

                // Steady clock sync & status reporting loop
                executor.execute { heartbeatLoop(udp, connectedAddr) }
            } catch (e: Exception) {
                if (running.get()) {
                    onJoinFailed(e.message ?: "Failed to connect to host")
                }
                disconnect(sendLeave = false)
            }
        }
    }

    fun sendStatusNow(forceTcpBackup: Boolean = false) {
        val udp = socket ?: return
        val addr = hostAddress ?: return
        if (!running.get() || sessionToken.isBlank()) return

        var flags = 0
        if (isCallMuted) {
            flags = flags or SyncProtocol.CLIENT_FLAG_CALL_MUTED
        } else {
            when (currentStatus) {
                ClientSyncStatus.TIGHTLY_LOCKED -> {
                    flags = flags or SyncProtocol.CLIENT_FLAG_SYNCED or SyncProtocol.CLIENT_FLAG_TIGHTLY_LOCKED
                }
                ClientSyncStatus.SYNCED -> {
                    flags = flags or SyncProtocol.CLIENT_FLAG_SYNCED
                }
                else -> Unit
            }
        }

        val packet = SyncProtocol.Packet.ClientStatus(
            token = sessionToken,
            deviceId = deviceId,
            deviceName = deviceName,
            statusFlags = flags,
            latencyMs = clockSync.oneWayDelayMs,
            offsetMs = clockSync.clockOffsetMs.toInt(),
            driftMs = currentDriftMs
        )
        sendUdp(udp, addr, hostUdpPort, packet)

        if (forceTcpBackup) {
            executor.execute { sendTcpControl(addr, hostTcpPort, packet) }
        }
    }

    fun disconnect(sendLeave: Boolean = true) {
        val wasRunning = running.getAndSet(false)
        val udp = socket
        val addr = hostAddress
        if (wasRunning && sendLeave && udp != null && addr != null && sessionToken.isNotBlank()) {
            val leave = SyncProtocol.Packet.Leave(sessionToken, deviceId)
            sendUdp(udp, addr, hostUdpPort, leave)
            try {
                Thread { sendTcpControl(addr, hostTcpPort, leave) }.start()
            } catch (_: Exception) {
            }
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        hostAddress = null
        activeNetwork = null
        executor.shutdownNow()
    }

    private fun receiveLoop(udp: DatagramSocket) {
        val buf = ByteArray(2048)
        while (running.get() && !udp.isClosed) {
            try {
                val dgram = DatagramPacket(buf, buf.size)
                udp.receive(dgram)
                val recvUs = RoomHostServer.monotonicUs()
                lastPacketReceivedMs = SystemClock.elapsedRealtime()
                val packet = SyncProtocol.decode(dgram.data, dgram.length) ?: continue

                when (packet) {
                    is SyncProtocol.Packet.JoinAck -> {
                        if (packet.accepted) {
                            hostAddress = dgram.address
                            clockSync.seedInitialOffset(packet.nowHostUs, recvUs)
                            if (ackReceived.compareAndSet(false, true)) {
                                onConnected(packet, dgram.address)
                            }
                        } else {
                            onJoinFailed(packet.rejectReason.ifBlank { "Room rejected connection" })
                            disconnect(sendLeave = false)
                        }
                    }
                    is SyncProtocol.Packet.NtpPong -> {
                        clockSync.recordPong(
                            t1Us = packet.clientSendUs,
                            t2Us = packet.hostRecvUs,
                            t3Us = packet.hostSendUs,
                            t4Us = recvUs
                        )
                        val total = receivedAudioPackets + lostAudioPackets
                        val lossPct = if (total > 0) (lostAudioPackets * 100f / total) else 0f
                        onSyncMetrics(clockSync.oneWayDelayMs, clockSync.rttMs, clockSync.clockOffsetMs, lossPct)
                    }
                    is SyncProtocol.Packet.AudioChunk -> {
                        if (lastAudioSeq >= 0 && packet.seq > lastAudioSeq + 1) {
                            val gap = packet.seq - lastAudioSeq - 1
                            if (gap < 200) lostAudioPackets += gap
                        }
                        if (packet.seq > lastAudioSeq) {
                            lastAudioSeq = packet.seq
                        }
                        receivedAudioPackets++
                        onAudioChunk(packet, clockSync.clockOffsetUs)
                    }
                    is SyncProtocol.Packet.HostState -> {
                        onHostState(packet)
                    }
                    else -> Unit
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
            }
        }
    }

    private fun heartbeatLoop(udp: DatagramSocket, addr: InetAddress) {
        while (running.get() && !udp.isClosed) {
            try {
                Thread.sleep(1000)
                sendNtpPing(udp, addr)
                sendStatusNow(forceTcpBackup = false)

                val silentForMs = SystemClock.elapsedRealtime() - lastPacketReceivedMs
                if (silentForMs > 15_000L) {
                    onDisconnected("Lost contact with host room.")
                    disconnect(sendLeave = false)
                    break
                }
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun sendNtpPing(udp: DatagramSocket, addr: InetAddress) {
        val ping = SyncProtocol.Packet.NtpPing(
            seq = ntpSeq.incrementAndGet(),
            clientSendUs = RoomHostServer.monotonicUs()
        )
        sendUdp(udp, addr, hostUdpPort, ping)
    }

    private fun sendUdp(udp: DatagramSocket, addr: InetAddress, port: Int, packet: SyncProtocol.Packet) {
        val bytes = SyncProtocol.encode(packet)
        synchronized(sendLock) {
            try {
                if (!udp.isClosed) {
                    udp.send(DatagramPacket(bytes, bytes.size, addr, port))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun sendTcpControl(addr: InetAddress, port: Int, packet: SyncProtocol.Packet) {
        try {
            Socket().use { tcp ->
                activeNetwork?.let { net ->
                    try {
                        net.bindSocket(tcp)
                    } catch (_: Exception) {
                    }
                }
                tcp.connect(InetSocketAddress(addr, port), 1500)
                tcp.soTimeout = 1500
                val bytes = SyncProtocol.encode(packet)
                val out = DataOutputStream(tcp.getOutputStream())
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }
}
