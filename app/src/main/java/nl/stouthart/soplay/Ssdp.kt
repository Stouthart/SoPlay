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
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A search for [SEARCH_TARGET] itself: not one for everything, nor for another kind of device. */
fun searchedFor(text: String): Boolean {
    val lines = text.split("\r\n")
    return lines[0].startsWith("M-SEARCH ") && lines.any {
        it.substringBefore(':').trim().equals("ST", ignoreCase = true) && it.substringAfter(':', "").trim() == SEARCH_TARGET
    }
}

/**
 * The room's announcement to the search's group (an SSDP NOTIFY), as [id]: that it's here, its description at
 * [location]; or, with none, that it goes.
 */
fun ssdpNotice(id: String, location: String?): String {
    val alive = location != null
    return "NOTIFY * HTTP/1.1\r\nHOST: $GROUP:1900\r\n" +
        (if (alive) "CACHE-CONTROL: max-age=1800\r\nLOCATION: $location\r\n" else "") +
        "NT: $SEARCH_TARGET\r\nNTS: ssdp:${if (alive) "alive" else "byebye"}\r\n" +
        (if (alive) "SERVER: Android UPnP/1.0 SoPlay/${BuildConfig.VERSION_NAME}\r\n" else "") +
        "USN: uuid:$id::$SEARCH_TARGET\r\n\r\n"
}

private const val GROUP = "239.255.255.250"
private val ARRIVAL_MS = longArrayOf(0, 1_000, 3_000)
private val DEPARTURE_MS = longArrayOf(0, 200)

/** One room per process: even a new service replaces the previous one's unsent notices. */
internal class NoticeSchedule(private val after: (Long, () -> Unit) -> Unit) {
    @Volatile
    private var current = Any()

    fun change(): Any = Any().also { current = it }

    fun burst(state: Any, times: LongArray, send: () -> Unit) {
        for (ms in times) after(ms) { if (current === state) send() }
    }
}

// Serialize the sends, too: a send already in progress cannot overtake the new state's first notice.
private val noticeWorker = Executors.newSingleThreadScheduledExecutor { Thread(it, "discovery notices") }
private val notices = NoticeSchedule { ms, send -> noticeWorker.schedule({ send() }, ms, TimeUnit.MILLISECONDS) }

/**
 * Answers a search of the local network (SSDP) for this app's own kind of device and no other, so only a controller
 * that asks for it finds it; and tells the network as it starts that it's here, and as it stops for good that it
 * goes, so a controller that listens has it at once rather than at its next search. It listens and tells on the
 * networks there are as it starts, and on none through an address of this device that is [shut]. [answer]: the
 * reply's text for this device's address as the asker reaches it; [notice], the announcement's, for an address that
 * it's here, for none that it goes.
 */
class Ssdp(
    private val shut: (InetAddress) -> Boolean,
    private val answer: (local: String) -> String,
    private val notice: (local: String?) -> String,
) {
    // Set by the service on the main thread. The listener holds its own socket.
    private var socket: MulticastSocket? = null

    /** The Wi-Fi or a cable, each address of the local network it has that isn't [shut]. */
    private fun networks(): List<Pair<NetworkInterface, Inet4Address>> =
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
            .flatMap { n ->
                n.inetAddresses.asSequence().filterIsInstance<Inet4Address>()
                    .filter { it.isSiteLocalAddress && !shut(it) }.map { n to it }
            }
            .toList()

    fun start() {
        if (socket?.isClosed == false) return
        val s = try {
            MulticastSocket(1900)
        } catch (e: IOException) {
            Log.w(TAG, "open discovery socket", e)
            return
        }
        socket = s
        val state = notices.change()
        Thread({
            try {
                val group = InetSocketAddress(InetAddress.getByName(GROUP), 1900)
                for (n in networks().map { it.first }.distinct()) {
                    try {
                        s.joinGroup(group, n)
                    } catch (e: Exception) {
                        Log.w(TAG, "search on ${n.name}", e)
                    }
                }
                notices.burst(state, ARRIVAL_MS) { if (!s.isClosed) announce(alive = true) }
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

    /** Stops listening; with [goodbye], as the room goes, it tells the network so, twice, as a datagram can be lost. */
    fun stop(goodbye: Boolean = false) {
        val s = socket ?: return
        socket = null
        val state = notices.change()
        s.close()
        if (goodbye) notices.burst(state, DEPARTURE_MS) { announce(alive = false) }
    }

    /** The announcement to the group on each network, from its own address there: that it's here, or that it goes. */
    private fun announce(alive: Boolean) {
        val endpoints = try {
            networks()
        } catch (e: SocketException) {
            Log.w(TAG, "networks for announcement", e)
            return
        }
        val group = InetSocketAddress(GROUP, 1900)
        for ((n, address) in endpoints) {
            try {
                MulticastSocket(InetSocketAddress(address, 0)).use { out ->
                    out.timeToLive = 2 // UPnP's: a router's hop at most
                    val text = notice(if (alive) address.hostAddress else null).toByteArray(Charsets.ISO_8859_1)
                    out.networkInterface = n
                    out.send(DatagramPacket(text, text.size, group))
                }
            } catch (e: IOException) {
                Log.w(TAG, "announce from ${address.hostAddress} on ${n.name}", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "announce from ${address.hostAddress} on ${n.name}", e)
            }
        }
    }
}
