package com.directvc.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build

class NetworkMonitor(
    private val context: Context
) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var wifiLock: WifiManager.WifiLock? = null
    private var mobileNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var isMobileRequested = false

    companion object {
        const val WEAK_WIFI_RSSI_THRESHOLD = -70 // dBm
    }

    /**
     * Holds low-latency Wi-Fi lock during active calls (Section 6.2).
     */
    fun acquireWifiLock() {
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

    fun checkCurrentWifiSignal() {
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
            if (rssi == null) {
                @Suppress("DEPRECATION")
                val legacyRssi = wifiManager?.connectionInfo?.rssi
                if (legacyRssi != null && legacyRssi != 0 && legacyRssi != -127) {
                    rssi = legacyRssi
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
                    // Mobile standby path is now warm and ready for ICE candidate gathering
                }

                override fun onLost(network: Network) {
                    // Standby cellular path lost
                }
            }

            connectivityManager.requestNetwork(request, callback)
            mobileNetworkCallback = callback
            isMobileRequested = true
        } catch (_: Exception) {
            // Cellular request may be restricted on some devices/permissions
        }
    }

    fun releaseMobileDataStandby() {
        if (!isMobileRequested) return

        mobileNetworkCallback?.let {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (_: Exception) {}
        }
        mobileNetworkCallback = null
        isMobileRequested = false
    }

    fun releaseAll() {
        releaseWifiLock()
        releaseMobileDataStandby()
    }

    /**
     * Section 4.3: Starting Bitrate:
     * Starts at about 2.5 Mbps on Wi-Fi and strong 5G,
     * and about 1.0 Mbps on LTE or weak signal.
     */
    fun getRecommendedStartingBitrateBps(): Int {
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

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            val rssi = try {
                wifiManager?.connectionInfo?.rssi ?: 0
            } catch (_: Exception) {
                0
            }
            if (rssi != 0 && rssi <= WEAK_WIFI_RSSI_THRESHOLD) {
                return 1_000_000 // Weak Wi-Fi -> 1.0 Mbps
            }
            return 2_500_000 // Good Wi-Fi -> 2.5 Mbps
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
