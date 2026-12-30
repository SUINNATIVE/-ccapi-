package com.example.canonlutsync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.LinkProperties

/**
 * Binds the process to the Wi-Fi network that can reach the camera, so mobile
 * data can stay on without hijacking traffic to the camera's IP.
 */
class WifiNetworkBinder(
    context: Context,
    private val cameraIp: () -> String,
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (matchesCameraSubnet(connectivityManager.getLinkProperties(network), cameraIp())) {
                connectivityManager.bindProcessToNetwork(network)
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (matchesCameraSubnet(linkProperties, cameraIp())) {
                connectivityManager.bindProcessToNetwork(network)
            }
        }

        override fun onLost(network: Network) {
            connectivityManager.bindProcessToNetwork(null)
        }
    }

    private fun matchesCameraSubnet(props: LinkProperties?, ip: String): Boolean {
        if (props == null) return false
        val parts = ip.trim().split('.')
        if (parts.size != 3) return false // require /24 prefix, otherwise do not bind
        val prefix = "${parts[0]}.${parts[1]}.${parts[2]}."
        return props.linkAddresses.any { it.address.hostAddress?.startsWith(prefix) == true }
    }

    fun bindToWifi() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        connectivityManager.registerNetworkCallback(request, networkCallback)
        rebind()
    }

    /** Re-evaluate current Wi-Fi networks (e.g. after switching to camera AP or editing camera IP). */
    fun rebind() {
        val ip = cameraIp()
        val target = connectivityManager.allNetworks.firstOrNull { network ->
            val caps = connectivityManager.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                matchesCameraSubnet(connectivityManager.getLinkProperties(network), ip)
        }
        connectivityManager.bindProcessToNetwork(target)
    }

    fun unbind() {
        connectivityManager.bindProcessToNetwork(null)
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
    }
}
