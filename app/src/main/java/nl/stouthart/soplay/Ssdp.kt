package nl.stouthart.soplay

import android.util.Log
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/** A search for [SEARCH_TARGET] itself: not one for everything, nor for another kind of device. */
fun searchedFor(text: String): Boolean {
    val lines = text.split("\r\n")
    return lines[0].startsWith("M-SEARCH ") && lines.any {
        it.substringBefore(':').trim().equals("ST", ignoreCase = true) && it.substringAfter(':', "").trim() == SEARCH_TARGET
    }
}

/**
 * Answers a search of the local network (SSDP) for this app's own kind of device and no other, so only a controller
 * that asks for it finds it. It listens on the networks there are as it starts, and answers none through an address of
 * this device that is [shut]. [answer]: the reply's text for this device's address as the asker reaches it.
 */
class Ssdp(private val shut: (InetAddress) -> Boolean, private val answer: (local: String) -> String) {
    private var socket: MulticastSocket? = null

    fun start() {
        if (socket != null) return
        val s = try {
            MulticastSocket(1900)
        } catch (e: IOException) {
            Log.w(TAG, "open discovery socket", e)
            return
        }
        socket = s
        Thread({
            try {
                val group = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 1900)
                for (n in NetworkInterface.getNetworkInterfaces()) {
                    // The Wi-Fi: up, and with an address of the local network.
                    if (!n.isUp || n.isLoopback || !n.supportsMulticast()) continue
                    if (n.inetAddresses.asSequence().none { it is Inet4Address && it.isSiteLocalAddress && !shut(it) }) continue
                    try {
                        s.joinGroup(group, n)
                    } catch (e: Exception) {
                        Log.w(TAG, "search on ${n.name}", e)
                    }
                }
                val buffer = ByteArray(1500)
                while (true) {
                    val asked = DatagramPacket(buffer, buffer.size)
                    s.receive(asked)
                    if (!asked.address.isSiteLocalAddress) continue
                    try {
                        if (!searchedFor(String(asked.data, 0, asked.length, Charsets.ISO_8859_1))) continue
                        DatagramSocket().use { reply ->
                            reply.connect(asked.address, asked.port) // Also tells which of this device's addresses it sees
                            if (shut(reply.localAddress)) return@use
                            val text = answer(reply.localAddress.hostAddress.orEmpty()).toByteArray()
                            reply.send(DatagramPacket(text, text.size))
                        }
                    } catch (e: Exception) { // This one's alone: the next search is answered
                        Log.w(TAG, "send discovery reply", e)
                    }
                }
            } catch (e: Exception) {
                if (!s.isClosed) Log.w(TAG, "search", e)
            } finally {
                s.close()
            }
        }, "search").start()
    }

    fun stop() {
        val s = socket
        socket = null
        s?.close()
    }
}
