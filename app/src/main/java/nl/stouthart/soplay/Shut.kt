package nl.stouthart.soplay

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.InetAddress

/**
 * Whether [address] is this device's own on mobile data or on a VPN, over mobile data or Wi-Fi alike: no one there is
 * of the home, or the home is reached another way, so the room doesn't answer on it. Every other address is open to the
 * room, as Wi-Fi's, a cable's and the device's own hotspot's.
 */
@Suppress("DEPRECATION") // All networks as they are now: a callback would tell the same, later
fun ConnectivityManager.shut(address: InetAddress): Boolean = allNetworks.any { network ->
    getNetworkCapabilities(network)?.let {
        it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } == true && getLinkProperties(network)?.linkAddresses?.any { it.address == address } == true
}
