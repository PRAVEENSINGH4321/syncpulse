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
 * Manages offline local Wi-Fi Hotspot (LocalOnlyHotspot on Android 8+) safely without
 * wedging Android's SoftAP driver, detects existing Personal Hotspot / local Wi-Fi IPv4
 * addresses, and computes subnet broadcast targets for offline discovery.
 *
 * Key safety guarantees:
 * - Guards against concurrent startLocalOnlyHotspot() calls (calling twice can wedge SoftAP until reboot).
 * - Checks Wi-Fi state and existing Personal Hotspot AP interfaces before starting LocalOnlyHotspot.
 * - Always strips literal double quotes from SSID/passphrase on API 26–29.
 * - Always closes LocalOnlyHotspotReservation cleanly in synchronized stopLocalOnlyHotspot().
 */
class LocalHotspotManager(private val context: Context) {

    data class HotspotInfo(
        val active: Boolean,
        val ssid: String?,
        val passphrase: String?,
        val error: String? = null,
        val needsWifiOn: Boolean = false
    )

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val hotspotLock = Any()

    @Volatile
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    @Volatile
    private var isStarting = false

    private var multicastLock: WifiManager.MulticastLock? = null

    fun isWifiEnabled(): Boolean = try {
        wifiManager.isWifiEnabled
    } catch (_: Exception) {
        false
    }

    /**
     * Returns true if an Android Personal Hotspot / SoftAP interface (ap*, swlan*, softap*, wlan1/2)
     * already has an active IPv4 address.
     */
    fun isApInterfaceActive(): Boolean = findBestLocalIpv4(preferApOnly = true).isNotBlank()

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
        }
    }

    fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun startLocalOnlyHotspot(onResult: (HotspotInfo) -> Unit) {
        val perms = PermissionHelper.hotspotPermissions()
        val hasPerm = perms.all { PermissionHelper.hasPermission(appContext, it) }
        if (!hasPerm) {
            onResult(
                HotspotInfo(
                    active = false,
                    ssid = null,
                    passphrase = null,
                    error = "Grant Nearby Wi-Fi / Location permission, or turn on Android Personal Hotspot."
                )
            )
            return
        }

        // If Personal Hotspot is already active, do NOT fight it with LocalOnlyHotspot!
        if (reservation == null && isApInterfaceActive()) {
            onResult(
                HotspotInfo(
                    active = false,
                    ssid = null,
                    passphrase = null,
                    error = "Personal Hotspot is already ON — using it directly (${findBestLocalIpv4(preferApOnly = true)})."
                )
            )
            return
        }

        // Android 10+ blocks apps from silently turning Wi-Fi on; prompt floating Wi-Fi panel instead.
        if (!isWifiEnabled()) {
            onResult(
                HotspotInfo(
                    active = false,
                    ssid = null,
                    passphrase = null,
                    needsWifiOn = true,
                    error = "Turn on Wi-Fi first (tap 'Turn On Wi-Fi'), or enable Personal Hotspot."
                )
            )
            return
        }

        synchronized(hotspotLock) {
            // Prevent concurrent startLocalOnlyHotspot calls — a known cause of wedging SoftAP until reboot!
            if (isStarting) {
                return
            }
            if (reservation != null) {
                val (ssid, psk) = readReservationCredentials(reservation)
                onResult(HotspotInfo(active = true, ssid = ssid, passphrase = psk))
                return
            }
            isStarting = true
        }

        try {
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                        synchronized(hotspotLock) {
                            isStarting = false
                            // Close any stale prior reservation before replacing
                            try {
                                if (reservation != null && reservation !== res) {
                                    reservation?.close()
                                }
                            } catch (_: Exception) {
                            }
                            reservation = res
                        }
                        val (ssid, psk) = readReservationCredentials(res)
                        onResult(HotspotInfo(active = true, ssid = ssid, passphrase = psk))
                    }

                    override fun onStopped() {
                        synchronized(hotspotLock) {
                            isStarting = false
                            reservation = null
                        }
                        onResult(HotspotInfo(active = false, ssid = null, passphrase = null))
                    }

                    override fun onFailed(reason: Int) {
                        synchronized(hotspotLock) {
                            isStarting = false
                            reservation = null
                        }
                        val reasonText = when (reason) {
                            ERROR_NO_CHANNEL -> "No Wi-Fi channel free. Try Personal Hotspot instead."
                            ERROR_GENERIC -> "Local Hotspot unavailable on this device. Use Personal Hotspot instead."
                            ERROR_INCOMPATIBLE_MODE -> "Turn off existing Hotspot/Wi-Fi Direct, or stay in Local Wi-Fi mode to share it directly."
                            ERROR_TETHERING_DISALLOWED -> "Hotspot disallowed by device policy. Use shared Wi-Fi."
                            else -> "Hotspot unavailable (code $reason). Use Personal Hotspot or shared Wi-Fi."
                        }
                        onResult(HotspotInfo(active = false, ssid = null, passphrase = null, error = reasonText))
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (e: Exception) {
            synchronized(hotspotLock) {
                isStarting = false
                reservation = null
            }
            onResult(
                HotspotInfo(
                    active = false,
                    ssid = null,
                    passphrase = null,
                    error = e.message ?: "Failed to start local hotspot. Use Personal Hotspot or local Wi-Fi."
                )
            )
        }
    }

    fun stopLocalOnlyHotspot() {
        val toClose: WifiManager.LocalOnlyHotspotReservation?
        synchronized(hotspotLock) {
            isStarting = false
            toClose = reservation
            reservation = null
        }
        if (toClose != null) {
            try {
                toClose.close()
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readReservationCredentials(res: WifiManager.LocalOnlyHotspotReservation?): Pair<String?, String?> {
        if (res == null) return null to null
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val config = res.softApConfiguration
                config.ssid?.removeSurrounding("\"") to config.passphrase?.removeSurrounding("\"")
            } else {
                val config = res.wifiConfiguration
                config?.SSID?.removeSurrounding("\"") to config?.preSharedKey?.removeSurrounding("\"")
            }
        } catch (_: Exception) {
            null to null
        }
    }

    fun findBestLocalIpv4(preferApOnly: Boolean = false): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return if (preferApOnly) "" else "127.0.0.1"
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
        }
        return candidates.maxByOrNull { it.first }?.second ?: if (preferApOnly) "" else "127.0.0.1"
    }

    fun getBroadcastAddresses(): List<InetAddress> {
        val result = linkedSetOf<String>()
        result.add("255.255.255.255")
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp")) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    val broadcast = ifaceAddr.broadcast
                    if (broadcast is Inet4Address) {
                        broadcast.hostAddress?.let(result::add)
                    }
                }
            }
        } catch (_: Exception) {
        }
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
