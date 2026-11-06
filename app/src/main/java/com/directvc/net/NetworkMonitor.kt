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
}
