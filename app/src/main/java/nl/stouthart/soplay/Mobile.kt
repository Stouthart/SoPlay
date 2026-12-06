package nl.stouthart.soplay

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.InetAddress

/**
 * Whether [address] is this device's own on mobile data, or on a VPN over it: no one there is of the home, so the room
 * doesn't answer on it. Every other address is open to the room, as Wi-Fi's, a cable's and the device's own hotspot's.
 */
@Suppress("DEPRECATION") // All networks as they are now: a callback would tell the same, later
fun ConnectivityManager.mobile(address: InetAddress): Boolean = allNetworks.any { network ->
    getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
        getLinkProperties(network)?.linkAddresses?.any { it.address == address } == true
}
