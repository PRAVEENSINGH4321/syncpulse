package com.syncpulse.app.network.sync

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Connects a Client phone automatically to the Host's offline LocalOnlyHotspot
 * (so QR scanning connects in one tap without visiting Android Settings) and binds
 * socket/process traffic to the Wi-Fi network even when mobile data is ON and the
 * hotspot has no internet access.
 */
class HotspotClientConnector(context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private var activeCallback: ConnectivityManager.NetworkCallback? = null
    private var boundNetwork: Network? = null

    fun isWifiEnabled(): Boolean = try {
        wifiManager.isWifiEnabled
    } catch (_: Exception) {
        false
    }

    /**
     * Connects to the specified hotspot SSID + WPA2 passphrase (if provided).
     * Calls [onConnected] with the bound Wi-Fi [Network] and discovered gateway IPv4 (if any),
     * or [onFailed] with a user-friendly message if cancelled or unavailable.
     */
    fun connectToHotspot(
        ssid: String,
        passphrase: String?,
        timeoutMs: Int = 35_000,
        onConnected: (network: Network?, gatewayIp: String?) -> Unit,
        onFailed: (reason: String) -> Unit
    ) {
        val cleanSsid = ssid.trim().removeSurrounding("\"")
        if (cleanSsid.isBlank()) {
            onFailed("Hotspot name (SSID) is missing from QR code.")
            return
        }

        if (!isWifiEnabled()) {
            onFailed("Wi-Fi is turned OFF. Tap 'Turn On Wi-Fi' first, then retry.")
            return
        }

        // If already connected to this exact hotspot SSID, reuse that Wi-Fi network directly!
        val currentSsid = getConnectedWifiSsid()
        if (currentSsid != null && currentSsid.equals(cleanSsid, ignoreCase = true)) {
            val wifiNet = findActiveWifiNetwork()
            if (wifiNet != null) {
                bindToNetwork(wifiNet)
                onConnected(wifiNet, getGatewayIpv4(wifiNet))
                return
            }
        }

        disconnect()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            connectApi29Plus(cleanSsid, passphrase, timeoutMs, onConnected, onFailed)
        } else {
            connectLegacy(cleanSsid, passphrase, onConnected, onFailed)
        }
    }

    /**
     * Finds and binds to whatever Wi-Fi / Hotspot network is currently connected,
     * even if it has NO internet capability and mobile data is turned ON.
     */
    fun bindToCurrentWifiNetwork(): Pair<Network?, String?> {
        val wifiNet = findActiveWifiNetwork()
        if (wifiNet != null) {
            bindToNetwork(wifiNet)
            return wifiNet to getGatewayIpv4(wifiNet)
        }
        return null to getLegacyDhcpGatewayIp()
    }

    fun getCurrentBoundNetwork(): Network? = boundNetwork ?: findActiveWifiNetwork()

    fun getCandidateHostIps(preferredIp: String?, network: Network?): List<String> {
        val list = linkedSetOf<String>()
        val gw = getGatewayIpv4(network) ?: getLegacyDhcpGatewayIp()
        if (!preferredIp.isNullOrBlank() && preferredIp != "127.0.0.1" && preferredIp != "0.0.0.0") {
            list.add(preferredIp.trim())
        }
        if (!gw.isNullOrBlank() && gw != "127.0.0.1" && gw != "0.0.0.0") {
            list.add(gw)
        }
        // Common Android hotspot gateway defaults if DHCP/LinkProperties didn't expose one
        list.add("192.168.43.1")
        list.add("192.168.49.1")
        return list.toList()
    }

    /**
     * Waits briefly after onAvailable(network) for DHCP/routes to populate on Samsung/Xiaomi/Pixel.
     */
    fun waitForGatewayIpv4(network: Network?, maxWaitMs: Long = 1800L): String? {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            val gw = getGatewayIpv4(network)
            if (!gw.isNullOrBlank()) return gw
            try {
                Thread.sleep(200)
            } catch (_: InterruptedException) {
                break
            }
        }
        return getGatewayIpv4(network)
    }

    /**
     * Computes IPv4 broadcast address from the bound Wi-Fi network's LinkProperties
     * (handles randomized Android 11+ LocalOnlyHotspot subnets like 192.168.187.0/24).
     */
    fun getBroadcastAddresses(network: Network?): List<InetAddress> {
        val ips = linkedSetOf<String>()
        ips.add("255.255.255.255")
        if (network != null) {
            try {
                val lp = connectivityManager.getLinkProperties(network)
                lp?.linkAddresses?.forEach { linkAddr ->
                    val addr = linkAddr.address
                    val prefix = linkAddr.prefixLength
                    if (addr is Inet4Address && prefix in 8..30) {
                        val raw = addr.address
                        val ipInt = ((raw[0].toInt() and 0xFF) shl 24) or
                            ((raw[1].toInt() and 0xFF) shl 16) or
                            ((raw[2].toInt() and 0xFF) shl 8) or
                            (raw[3].toInt() and 0xFF)
                        val mask = -1 shl (32 - prefix)
                        val bcast = ipInt or mask.inv()
                        val bBytes = byteArrayOf(
                            ((bcast ushr 24) and 0xFF).toByte(),
                            ((bcast ushr 16) and 0xFF).toByte(),
                            ((bcast ushr 8) and 0xFF).toByte(),
                            (bcast and 0xFF).toByte()
                        )
                        InetAddress.getByAddress(bBytes).hostAddress?.let(ips::add)
                    }
                }
            } catch (_: Exception) {
            }
        }
        ips.add("192.168.43.255")
        return ips.mapNotNull { ip ->
            try {
                InetAddress.getByName(ip)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun getGatewayIpv4(network: Network?): String? {
        if (network != null) {
            try {
                val lp = connectivityManager.getLinkProperties(network)
                val gw = lp?.routes
                    ?.firstOrNull { route ->
                        val g = route.gateway
                        route.isDefaultRoute && g is Inet4Address && !g.isAnyLocalAddress
                    }
                    ?.gateway
                    ?: lp?.routes
                        ?.firstOrNull { route ->
                            val g = route.gateway
                            g is Inet4Address && !g.isAnyLocalAddress
                        }
                        ?.gateway
                val addr = gw?.hostAddress
                if (!addr.isNullOrBlank() && addr != "0.0.0.0") return addr
            } catch (_: Exception) {
            }
        }
        return getLegacyDhcpGatewayIp()
    }

    fun disconnect() {
        val cb = activeCallback
        activeCallback = null
        if (cb != null) {
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        boundNetwork = null
        try {
            connectivityManager.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
    }

    private fun bindToNetwork(network: Network) {
        boundNetwork = network
        try {
            connectivityManager.bindProcessToNetwork(network)
        } catch (_: Exception) {
        }
    }

    private fun connectApi29Plus(
        ssid: String,
        passphrase: String?,
        timeoutMs: Int,
        onConnected: (Network?, String?) -> Unit,
        onFailed: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val settled = AtomicBoolean(false)

        val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (!passphrase.isNullOrBlank()) {
            specifierBuilder.setWpa2Passphrase(passphrase)
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            // Essential for offline hotspots that have no internet access
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (settled.compareAndSet(false, true)) {
                    bindToNetwork(network)
                    onConnected(network, getGatewayIpv4(network))
                }
            }

            override fun onUnavailable() {
                if (settled.compareAndSet(false, true)) {
                    disconnect()
                    onFailed("Could not join hotspot \"$ssid\". Tap Connect in the prompt, or connect manually in Wi-Fi Settings.")
                }
            }

            override fun onLost(network: Network) {
                if (boundNetwork == network) {
                    boundNetwork = null
                }
            }
        }
        activeCallback = callback

        try {
            connectivityManager.requestNetwork(request, callback, timeoutMs)
        } catch (e: SecurityException) {
            if (settled.compareAndSet(false, true)) {
                disconnect()
                onFailed("Wi-Fi network switch permission denied. Connect to \"$ssid\" in Wi-Fi Settings.")
            }
        } catch (e: Exception) {
            if (settled.compareAndSet(false, true)) {
                disconnect()
                onFailed(e.message ?: "Failed to connect to hotspot \"$ssid\".")
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun connectLegacy(
        ssid: String,
        passphrase: String?,
        onConnected: (Network?, String?) -> Unit,
        onFailed: (String) -> Unit
    ) {
        try {
            val config = WifiConfiguration().apply {
                SSID = "\"$ssid\""
                if (!passphrase.isNullOrBlank()) {
                    preSharedKey = "\"$passphrase\""
                } else {
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                }
            }
            val netId = wifiManager.addNetwork(config)
            if (netId == -1) {
                onFailed("Connect to \"$ssid\" in Wi-Fi Settings first, then retry.")
                return
            }
            wifiManager.disconnect()
            wifiManager.enableNetwork(netId, true)
            wifiManager.reconnect()

            // Wait briefly for DHCP association
            var attempts = 0
            while (attempts < 16) {
                Thread.sleep(500)
                val current = getConnectedWifiSsid()
                if (current != null && current.equals(ssid, ignoreCase = true)) {
                    val wifiNet = findActiveWifiNetwork()
                    if (wifiNet != null) bindToNetwork(wifiNet)
                    onConnected(wifiNet, getGatewayIpv4(wifiNet))
                    return
                }
                attempts++
            }
            onFailed("Timed out joining \"$ssid\". Connect manually in Wi-Fi Settings and retry.")
        } catch (e: Exception) {
            onFailed(e.message ?: "Could not connect to \"$ssid\" automatically.")
        }
    }

    @Suppress("DEPRECATION")
    private fun findActiveWifiNetwork(): Network? {
        return try {
            connectivityManager.allNetworks.firstOrNull { net ->
                val caps = connectivityManager.getNetworkCapabilities(net)
                caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun getConnectedWifiSsid(): String? {
        return try {
            val raw = wifiManager.connectionInfo?.ssid ?: return null
            val cleaned = raw.removeSurrounding("\"")
            if (cleaned.isBlank() || cleaned == "<unknown ssid>" || cleaned == "0x") null else cleaned
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun getLegacyDhcpGatewayIp(): String? {
        return try {
            val gw = wifiManager.dhcpInfo?.gateway ?: 0
            if (gw == 0) return null
            val bytes = byteArrayOf(
                (gw and 0xFF).toByte(),
                ((gw shr 8) and 0xFF).toByte(),
                ((gw shr 16) and 0xFF).toByte(),
                ((gw shr 24) and 0xFF).toByte()
            )
            InetAddress.getByAddress(bytes).hostAddress
        } catch (_: Exception) {
            null
        }
    }
}
