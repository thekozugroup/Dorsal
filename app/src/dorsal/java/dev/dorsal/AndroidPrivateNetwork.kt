package dev.dorsal

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.dorsal.agent.PrivateNetwork
import dev.dorsal.agent.VpnRoute
import okhttp3.Dns

/** Look up the current VPN on each operation. Android can replace a VPN's network
 * handle while a phone roams between Wi-Fi and mobile data. */
internal class AndroidPrivateNetwork(private val context: Context) : PrivateNetwork {
    override fun current(): VpnRoute? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return try {
            val network = connectivity.activeNetwork ?: return null
            val caps = connectivity.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
            VpnRoute(object : Dns {
                override fun lookup(hostname: String) = network.getAllByName(hostname).toList()
            }, network.socketFactory, connectivity.getLinkProperties(network)?.domains)
        } catch (_: SecurityException) {
            // Device policy may hide network details. Android still routes traffic.
            null
        }
    }
}
