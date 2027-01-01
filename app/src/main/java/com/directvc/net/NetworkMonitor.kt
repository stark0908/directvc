package com.directvc.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import com.directvc.BuildConfig
import com.directvc.app.CallNetwork
import com.directvc.log.DeviceLog

class NetworkMonitor(
    private val context: Context
) : CallNetwork {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var mobileNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var handoverCallback: ConnectivityManager.NetworkCallback? = null
    private var isMobileRequested = false

    companion object {
        const val WEAK_WIFI_RSSI_THRESHOLD = -70 // dBm
    }

    /**
     * Holds low-latency Wi-Fi lock during active calls (Section 6.2).
     */
    override fun acquireWifiLock() {
        if (wifiLock == null && wifiManager != null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wifiManager.createWifiLock(mode, "DirectVC:LowLatencyWifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    fun releaseWifiLock() {
        wifiLock?.let {
            if (it.isHeld) it.release()
        }
        wifiLock = null
    }

    override fun observeHandoverForDiagnostics() {
        if (!BuildConfig.DEBUG || handoverCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var lastNetwork: Network? = null
            private var lastType: String? = null

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (handoverCallback !== this) return
                val type = when {
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                    else -> "OTHER"
                }
                if (network != lastNetwork || type != lastType) DeviceLog.logHandoverEvent("DEFAULT_PATH", type)
                lastNetwork = network
                lastType = type
            }

            override fun onLost(network: Network) {
                if (handoverCallback !== this || network != lastNetwork) return
                DeviceLog.logHandoverEvent("DEFAULT_LOST", lastType)
                lastNetwork = null
                lastType = null
            }
        }
        handoverCallback = callback
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
        } catch (e: Exception) {
            handoverCallback = null
            DeviceLog.logError("NetworkHandover", e.javaClass.simpleName)
        }
    }

    /**
     * Request mobile data standby path when Wi-Fi signal is weak (~ -70 dBm) (Section 2.2).
     */
    fun checkWifiSignalAndRequestBackup(rssi: Int) {
        if (rssi <= WEAK_WIFI_RSSI_THRESHOLD && !isMobileRequested) {
            requestMobileDataStandby()
        } else if (rssi > WEAK_WIFI_RSSI_THRESHOLD && isMobileRequested) {
            releaseMobileDataStandby()
        }
    }

    override fun checkCurrentWifiSignal() {
        try {
            var rssi: Int? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val activeNet = connectivityManager.activeNetwork
                val caps = connectivityManager.getNetworkCapabilities(activeNet)
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    val strength = caps.signalStrength
                    if (strength != 0 && strength != -127 && strength != Int.MIN_VALUE) {
                        rssi = strength
                    }
                }
            }
            if (rssi != null) {
                checkWifiSignalAndRequestBackup(rssi)
            }
        } catch (_: Throwable) {}
    }

    fun requestMobileDataStandby() {
        if (isMobileRequested) return

        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (BuildConfig.DEBUG && mobileNetworkCallback === this) DeviceLog.logHandoverEvent("CELLULAR_STANDBY_AVAILABLE")
                }

                override fun onLost(network: Network) {
                    if (BuildConfig.DEBUG && mobileNetworkCallback === this) DeviceLog.logHandoverEvent("CELLULAR_STANDBY_LOST")
                }
            }

            mobileNetworkCallback = callback
            connectivityManager.requestNetwork(request, callback)
            isMobileRequested = true
        } catch (e: Exception) {
            mobileNetworkCallback = null
            DeviceLog.logError("CellularStandby", e.javaClass.simpleName)
        }
    }

    fun releaseMobileDataStandby() {
        if (!isMobileRequested) return

        val callback = mobileNetworkCallback
        mobileNetworkCallback = null
        callback?.let {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (_: Exception) {}
        }
        isMobileRequested = false
    }

    override fun releaseAll() {
        val callback = handoverCallback
        handoverCallback = null
        if (callback != null) {
            try { connectivityManager.unregisterNetworkCallback(callback) }
            catch (e: Exception) { DeviceLog.logError("NetworkHandover", e.javaClass.simpleName) }
        }
        releaseWifiLock()
        releaseMobileDataStandby()
    }

    /**
     * Section 4.3: Starting Bitrate:
     * Starts at about 2.5 Mbps on Wi-Fi and strong 5G,
     * and about 1.0 Mbps on LTE or weak signal.
     */
    override fun getRecommendedStartingBitrateBps(): Int {
        val activeNetwork = try {
            connectivityManager.activeNetwork
        } catch (_: Exception) {
            null
        } ?: return 1_000_000

        val caps = try {
            connectivityManager.getNetworkCapabilities(activeNetwork)
        } catch (_: Exception) {
            null
        } ?: return 1_000_000

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return 2_500_000
        }

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            val strength = try {
                caps.signalStrength
            } catch (_: Throwable) {
                NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED
            }
            if (strength != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED &&
                strength != 0 && strength != -127 && strength != Int.MIN_VALUE
            ) {
                if (strength <= WEAK_WIFI_RSSI_THRESHOLD) {
                    return 1_000_000 // Weak Wi-Fi -> 1.0 Mbps
                }
            }
            return 2_500_000 // Good Wi-Fi (or unknown signal strength) -> 2.5 Mbps
        }

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            val downstreamKbps = caps.linkDownstreamBandwidthKbps
            if (downstreamKbps >= 15_000) {
                return 2_500_000 // Strong 5G -> 2.5 Mbps
            }
        }

        return 1_000_000 // LTE or weak signal -> 1.0 Mbps
    }
}
