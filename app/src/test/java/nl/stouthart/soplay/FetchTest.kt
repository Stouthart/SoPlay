package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FetchTest {
    init {
        hereAllowed = true // This class's own servers run here
    }

    /** A server here that hands each connection, and its request's lines, to [answer]. */
    private fun server(answer: (Socket, List<String>) -> Unit): ServerSocket {
        val s = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (true) {
                val client = try {
                    s.accept()
                } catch (e: IOException) {
                    break
                }
                thread(isDaemon = true) {
                    try {
                        client.use {
                            val asked = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            answer(it, generateSequence { asked.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList())
                        }
                    } catch (e: IOException) {
                    }
                }
            }
        }
        return s
    }

    /** A port that counts down [reached] for each connection and closes it, as before a secure connection's start. */
    private fun listener(reached: CountDownLatch): ServerSocket {
        val s = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (true) {
                try {
                    s.accept().close()
                    reached.countDown()
                } catch (e: IOException) {
                    break
                }
            }
        }
        return s
    }

    private fun moved(to: String) = server { it, _ ->
        it.getOutputStream().write("HTTP/1.1 302 Found\r\nLocation: $to\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
    }

    /** Whether the stream at [address] asks the listener on [port]. */
    private fun streamReaches(address: (port: Int) -> String): Boolean {
        val reached = CountDownLatch(1)
        return listener(reached).use { other ->
            moved(address(other.localPort)).use { first ->
                val source = HttpSource("http://127.0.0.1:${first.localPort}/live", 512)
                try {
                    try {
                        source.read(ByteArray(16), 0, 16)
                    } catch (e: IOException) { // The listener ends every connection: that it was asked is what counts
                    }
                    reached.await(3, TimeUnit.SECONDS)
                } finally {
                    source.close()
                }
            }
        }
    }

    @Test(timeout = 10_000)
    fun aStreamMovedToHttpsIsFollowed() {
        assertTrue(streamReaches { "https://127.0.0.1:$it/live" })
    }

    @Test(timeout = 10_000)
    fun aStreamMovedWithinHttpIsFollowed() {
        assertTrue(streamReaches { "http://127.0.0.1:$it/live" })
    }

    /** A music service's track asks SoDeck for its quality, and only SoDeck: not the server SoDeck sends it on to. */
    @Test(timeout = 10_000)
    fun aServiceTrackAsksSoDeckForItsQuality() {
        val asked = Collections.synchronizedList(ArrayList<List<String>>())
        server { it, request ->
            asked += request
            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 64\r\nConnection: close\r\n\r\n".toByteArray() + ByteArray(64))
        }.use { stream ->
            server { it, request ->
                asked += request
                it.getOutputStream().write(
                    "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${stream.localPort}/a\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                )
            }.use { deck ->
                val source = HttpSource("http://127.0.0.1:${deck.localPort}/file?u=x-sonos-http%3Atrack%253a1%253a5.mp3&s=ab", 512, 192_000)
                try {
                    assertTrue(source.read(ByteArray(16), 0, 16) > 0)
                } finally {
                    source.close()
                }
            }
        }
        assertEquals(2, asked.size)
        assertTrue(asked[0].contains("X-Deck-Rate: 192000"))
        assertTrue(asked[1].none { it.startsWith("X-Deck-Rate", ignoreCase = true) })
    }

    /**
     * A seek in a music service's track asks SoDeck again, from the place, in the same quality: another quality would be
     * another file, and the place in it another place. The server SoDeck sends it on to gets the place alone.
     */
    @Test(timeout = 10_000)
    fun aSeekInAServiceTrackAsksSoDeckForTheSameQuality() {
        val file = ByteArray(100_000) { (it % 251).toByte() }
        val toDeck = Collections.synchronizedList(ArrayList<List<String>>())
        val toStream = Collections.synchronizedList(ArrayList<List<String>>())
        server { it, request ->
            toStream += request
            val from = request.firstOrNull { line -> line.startsWith("Range: bytes=") }
                ?.removePrefix("Range: bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val head = if (from == 0) "HTTP/1.1 200 OK\r\n" else
                "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-${file.size - 1}/${file.size}\r\n"
            val out = it.getOutputStream()
            out.write("${head}Content-Length: ${file.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(file, from, file.size - from) // Blocks while the ring is full, until the seek lets go of it
        }.use { stream ->
            server { it, request ->
                toDeck += request
                it.getOutputStream().write(
                    "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${stream.localPort}/a\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                )
            }.use { deck ->
                val source = HttpSource("http://127.0.0.1:${deck.localPort}/file?u=x-sonos-http%3Atrack%253a1%253a5.flac&s=ab", 512, 192_000)
                try {
                    val buffer = ByteArray(16)
                    assertTrue(source.read(buffer, 0, 16) > 0)
                    source.seekToPosition(50_000) // Past what the ring holds: fetched anew
                    assertTrue(source.read(buffer, 0, 16) > 0)
                    assertEquals(file[50_000], buffer[0])
                } finally {
                    source.close()
                }
            }
        }
        assertEquals(2, toDeck.size)
        assertTrue(toDeck[0].contains("X-Deck-Rate: 192000") && toDeck[0].none { it.startsWith("Range:") })
        assertTrue(toDeck[1].contains("X-Deck-Rate: 192000") && toDeck[1].contains("Range: bytes=50000-"))
        assertTrue(toStream[1].contains("Range: bytes=50000-"))
        assertTrue(toStream.flatten().none { it.startsWith("X-Deck-Rate", ignoreCase = true) })
        assertTrue(toDeck.flatten().any { it == "User-Agent: SoPlay/${BuildConfig.VERSION_NAME}" })
    }

    @Test(timeout = 10_000)
    fun aCoverMovedToHttpsIsFollowed() {
        val reached = CountDownLatch(1)
        listener(reached).use { https ->
            moved("https://127.0.0.1:${https.localPort}/cover.jpg").use { http ->
                cover("http://127.0.0.1:${http.localPort}/cover.jpg", tries = 1)
                assertTrue(reached.await(3, TimeUnit.SECONDS))
            }
        }
    }

    /**
     * A station has no length: its connection broken after it played a while, it's asked for anew, without a place in
     * it, which some stations' servers refuse (416), and its server answers that as it answered the first, with what
     * plays now. The station plays on from that.
     */
    @Test(timeout = 10_000)
    fun aStationPlaysOnAfterItsConnectionDrops() {
        eligibleStation { dropped(file = false) }
    }

    @Test(timeout = 10_000)
    fun aStationPlaysOnWhenItsServerClosesTheStreamNormally() {
        eligibleStation { dropped(file = false, cleanEnd = true) }
    }

    private fun eligibleStation(work: () -> Unit) {
        val before = stationRetryMs
        stationRetryMs = 0 // As one that played long enough
        try {
            work()
        } finally {
            stationRetryMs = before
        }
    }

    /** A station that breaks off before it played ten seconds, as with the network still gone, stops. */
    @Test(timeout = 10_000)
    fun aStationThatBreaksOffSoonStops() = dropped(file = false, soon = true)

    /** A file whose server tells its size only at the fetch after a break, and sends it whole: on from the place. */
    @Test(timeout = 10_000)
    fun aFileThatTellsItsSizeAtTheRetryPlaysOnFromItsPlace() = dropped(file = true)

    @Test(timeout = 10_000)
    fun aStandaloneFileWithAKnownByteLengthStillResumesByRange() =
        dropped(file = true, standalone = true, lengthKnown = true)

    private fun dropped(
        file: Boolean, soon: Boolean = false, cleanEnd: Boolean = false,
        standalone: Boolean = !file, lengthKnown: Boolean = false,
    ) {
        val ranges = Collections.synchronizedList(ArrayList<String>())
        val read = CountDownLatch(1)
        server { it, request ->
            val n = synchronized(ranges) {
                ranges += request.firstOrNull { line -> line.startsWith("Range:", ignoreCase = true) } ?: "whole"
                ranges.size
            }
            val out = it.getOutputStream()
            val whole = file && n > 1
            val length = if (whole || lengthKnown) "Content-Length: 8000\r\n" else ""
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n${length}Connection: close\r\n\r\n".toByteArray())
            if (whole) out.write(ByteArray(4000) { 1 }) // From its start: what was read before
            out.write(ByteArray(4000) { n.toByte() })
            out.flush()
            if (n == 1) {
                read.await(5, TimeUnit.SECONDS)
                if (!cleanEnd) it.setSoLinger(true, 0) // A reset, as a network that drops it, not an end
            } else if (!file) {
                Thread.sleep(3_000)
            }
        }.use { station ->
            val source = HttpSource("http://127.0.0.1:${station.localPort}/live", 64 * 1024) { standalone }
            try {
                val buffer = ByteArray(4000)
                var got = 0
                while (got < 4000) got += source.read(buffer, got, 4000 - got).also { n -> assertTrue(n > 0) }
                read.countDown()
                if (soon) {
                    assertThrows(IOException::class.java) { source.read(buffer, 0, 16) }
                    assertEquals(listOf("whole"), ranges.toList())
                    return@use
                }
                assertTrue(source.read(buffer, 0, 16) > 0)
                assertEquals(2.toByte(), buffer[0]) // The second fetch's
                assertEquals(listOf("whole", if (file) "Range: bytes=4000-" else "whole"), ranges.toList())
            } finally {
                source.close()
            }
        }
    }

    /**
     * A WAV stream without a size, its connection broken, comes from its start again: it ends there. Read on, its
     * samples would be cut at the wrong byte: 24-bit ones after the 44 bytes of its head, 16-bit ones after a break
     * between their bytes. That is noise, as loud as it gets.
     */
    @Test(timeout = 10_000)
    fun aWavStreamEndsWhereItsConnectionDrops() = droppedWav()

    @Test(timeout = 10_000)
    fun aWavStreamWithASplitHeaderEndsWhereItsConnectionDrops() = droppedWav(splitHeader = true)

    @Test(timeout = 10_000)
    fun aWavStreamDoesNotSpliceAReplayIntoItsHeader() = droppedWav(dropInHeader = true)

    private fun droppedWav(splitHeader: Boolean = false, dropInHeader: Boolean = false) {
        val head = "RIFF".toByteArray() + ByteArray(40)
        val fetches = AtomicInteger()
        val firstByte = CountDownLatch(1)
        val read = CountDownLatch(1)
        server { it, _ ->
            val first = fetches.incrementAndGet() == 1
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n".toByteArray())
            if (first && dropInHeader) {
                out.write(head, 0, 1)
            } else if (first && splitHeader) {
                out.write(head, 0, 1)
                out.flush()
                if (!firstByte.await(3, TimeUnit.SECONDS)) return@server
                out.write(head, 1, head.size - 1)
            } else {
                out.write(head)
            }
            if (!first || !dropInHeader) out.write(ByteArray(if (first) 6_000 else 24_000))
            out.flush()
            if (first) {
                read.await(5, TimeUnit.SECONDS)
                it.setSoLinger(true, 0) // A reset, as a network that drops it, not an end
            }
        }.use { live ->
            val source = HttpSource("http://127.0.0.1:${live.localPort}/live.wav", 64 * 1024)
            try {
                val buffer = ByteArray(if (dropInHeader) 1 else head.size + 6_000)
                var got = 0
                if (splitHeader) {
                    got = source.read(buffer, 0, buffer.size)
                    assertEquals(1, got)
                    firstByte.countDown()
                }
                while (got < buffer.size) got += source.read(buffer, got, buffer.size - got).also { n -> assertTrue(n > 0) }
                read.countDown()
                assertThrows(IOException::class.java) { source.read(buffer, 0, minOf(16, buffer.size)) }
            } finally {
                source.close()
            }
        }
    }
}
