package nl.stouthart.soplay

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertTrue
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.Executors

const val RATE = 44_100

/** A music server on this computer, whose tracks are silence of the length [put] gives them. */
class Nas : AutoCloseable {
    init {
        hereAllowed = true // Its server runs here
    }

    /** Its answers break off after so many ms of music; 0: at once; -1: never. */
    @Volatile
    var breaksOffAt = -1

    private val files = HashMap<String, ByteArray>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it, "nas").apply { isDaemon = true } }
        createContext("/") { x ->
            val file = files.getValue(x.requestURI.path.trim('/'))
            val from = x.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val most = breaksOffAt
            if (most != 0) try {
                x.responseHeaders.add("Accept-Ranges", "bytes")
                if (from > 0) x.responseHeaders.add("Content-Range", "bytes $from-${file.size - 1}/${file.size}")
                x.sendResponseHeaders(if (from > 0) 206 else 200, (file.size - from).toLong())
                x.responseBody.write(file, from, if (most < 0) file.size - from else minOf(bytes(most), file.size - from))
            } catch (e: IOException) { // The player let go of it, as for a seek
            }
            x.close()
        }
        start()
    }

    private fun bytes(ms: Int) = RATE / 100 * 4 * (ms / 10)

    /** Track [name], [ms] long, as a controller queues it: its description tells the length. */
    fun put(name: String, ms: Int): Item {
        files[name] = ByteBuffer.allocate(4 + bytes(ms)).putInt(RATE).array()
        return Item(
            "http://127.0.0.1:${server.address.port}/$name",
            "$DIDL_HEAD<item id=\"-1\" parentID=\"-1\" restricted=\"true\"><dc:title>$name</dc:title><dc:creator>By $name</dc:creator>" +
                "<res protocolInfo=\"http-get:*:audio/x-wav:*\" duration=\"${clock(ms.toLong())}\">x</res></item></DIDL-Lite>",
        )
    }

    override fun close() = server.stop(0)
}

fun tempDir(): File = File.createTempFile("soplay", "").apply { delete(); mkdir(); deleteOnExit() }

/** Waits for [what], 5 s at most, and fails with [why] when it doesn't come. */
fun await(why: String, what: () -> Boolean) {
    val end = System.nanoTime() + 5_000_000_000
    while (!what() && System.nanoTime() < end) Thread.sleep(5)
    assertTrue(why, what())
}
