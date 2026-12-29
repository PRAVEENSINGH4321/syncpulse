package com.syncpulse.app.network.sync

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.syncpulse.app.PermissionHelper
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Manages offline local Wi-Fi Hotspot (LocalOnlyHotspot on Android 8+)
 * and detects local AP / Wi-Fi IPv4 addresses + subnet broadcast targets
 * without requiring internet connectivity.
 */
class LocalHotspotManager(private val context: Context) {

    data class HotspotInfo(
        val active: Boolean,
        val ssid: String?,
        val passphrase: String?,
        val error: String? = null
    )

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                multicastLock = wifiManager.createMulticastLock("SyncPulseDiscovery").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        } catch (_: Exception) {
            // Optional best-effort lock
        }
    }

    fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
            // Ignore
        }
    }

    @SuppressLint("MissingPermission")
    fun startLocalOnlyHotspot(onResult: (HotspotInfo) -> Unit) {
        val perms = PermissionHelper.hotspotPermissions()
        val hasPerm = perms.all { PermissionHelper.hasPermission(context, it) }
        if (!hasPerm) {
            onResult(
                HotspotInfo(
                    active = false,
                    ssid = null,
                    passphrase = null,
                    error = "Grant Nearby Wi-Fi / Location permission or use Android Hotspot / local Wi-Fi."
                )
            )
            return
        }

        stopLocalOnlyHotspot()

        try {
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                        reservation = res
                        val ssid: String?
                        val psk: String?
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val config = res.softApConfiguration
                            ssid = config.ssid
                            psk = config.passphrase
                        } else {
                            @Suppress("DEPRECATION")
                            val config = res.wifiConfiguration
                            ssid = config?.SSID
                            psk = config?.preSharedKey
                        }
                        onResult(HotspotInfo(active = true, ssid = ssid, passphrase = psk))
                    }

                    override fun onStopped() {
                        reservation = null
                        onResult(HotspotInfo(active = false, ssid = null, passphrase = null))
                    }

                    override fun onFailed(reason: Int) {
                        reservation = null
                        val reasonText = when (reason) {
                            ERROR_NO_CHANNEL -> "No Wi-Fi channel available. Try turning Wi-Fi on/off or using Personal Hotspot."
                            ERROR_GENERIC -> "Could not start local hotspot. Use Personal Hotspot or local Wi-Fi."
                            ERROR_INCOMPATIBLE_MODE -> "Turn off existing Personal Hotspot or Wi-Fi Direct first."
                            ERROR_TETHERING_DISALLOWED -> "Hotspot disallowed by device policy. Use shared local Wi-Fi."
                            else -> "Hotspot unavailable (code $reason). Falling back to local Wi-Fi."
                        }
                        onResult(HotspotInfo(active = false, ssid = null, passphrase = null, error = reasonText))
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (e: Exception) {
            onResult(
                HotspotInfo(
                    active = false,
                    ssid = null,
                    passphrase = null,
                    error = e.message ?: "Failed to start local hotspot. Using local Wi-Fi instead."
                )
            )
        }
    }

    fun stopLocalOnlyHotspot() {
        try {
            reservation?.close()
        } catch (_: Exception) {
            // Ignore cleanup errors
        } finally {
            reservation = null
        }
    }

    /**
     * Finds the best local IPv4 address for hosting or discovering offline rooms.
     * Prioritizes AP/hotspot interfaces (`ap*`, `swlan*`, `softap*`, `wlan*`) and private RFC1918
     * addresses while ignoring cellular/mobile-data interfaces (`rmnet*`, `ccmni*`, `pdp*`).
     */
    fun findBestLocalIpv4(preferApOnly: Boolean = false): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "192.168.43.1"
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("pdp") || name.startsWith("tun") ||
                    name.startsWith("ppp") || name.startsWith("v4-")
                ) {
                    continue
                }
                val isApInterface = name.startsWith("ap") || name.startsWith("swlan") ||
                    name.startsWith("softap") || name.startsWith("wlan1") || name.startsWith("wlan2")
                if (preferApOnly && !isApInterface) continue

                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val score = when {
                            isApInterface -> 100
                            ip.startsWith("192.168.43.") || ip.startsWith("192.168.49.") -> 95
                            name.startsWith("wlan") -> 80
                            ip.startsWith("192.168.") -> 65
                            ip.startsWith("10.") -> 55
                            addr.isSiteLocalAddress -> 40
                            else -> 10
                        }
                        candidates.add(score to ip)
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to default
        }
        return candidates.maxByOrNull { it.first }?.second ?: if (preferApOnly) "" else "127.0.0.1"
    }

    /**
     * Collects subnet broadcast addresses plus 255.255.255.255 for offline room-code discovery.
     */
    fun getBroadcastAddresses(): List<InetAddress> {
        val result = linkedSetOf<String>()
        result.add("255.255.255.255")
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    val broadcast = ifaceAddr.broadcast
                    if (broadcast is Inet4Address) {
                        broadcast.hostAddress?.let(result::add)
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to global broadcast
        }
        // Common Android hotspot fallback subnet
        result.add("192.168.43.255")
        return result.mapNotNull { ip ->
            try {
                InetAddress.getByName(ip)
            } catch (_: Exception) {
                null
            }
        }
    }
}
