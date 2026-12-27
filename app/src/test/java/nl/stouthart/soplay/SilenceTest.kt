package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class SilenceTest {
    init {
        hereAllowed = true // This class's own servers run here
    }

    @Test
    fun silenceIsWholeFramesOfTheOutput() {
        assertEquals(150 * 48 * 4, silenceBytes(48000, 2, 16, 150)) // 7,200 frames of 4 bytes
        assertEquals(300 * 96 * 6, silenceBytes(96000, 2, 24, 300)) // packed 24-bit: 6 bytes a frame
        assertEquals(0, silenceBytes(48000, 2, 16, 0)) // Off
        assertEquals(0, silenceBytes(0, 2, 16, 150)) // no output yet
        assertEquals(0, silenceBytes(44100, 0, 16, 150))
    }

    @Test
    fun aFrameIsNeverCut() {
        // 44.1 kHz at 150 ms is 6,615 frames: a whole number; 1 ms of 44.1 kHz is 44 frames, the rest is dropped
        assertEquals(6615 * 4, silenceBytes(44100, 2, 16, 150))
        assertEquals(44 * 4, silenceBytes(44100, 2, 16, 1))
        assertEquals(0, silenceBytes(44100, 2, 16, 1) % 4)
    }

    @Test
    fun theSilencePlaysWhenTheRouteOrOutputRateChangesOrIsBluetooth() {
        val dac = ResyncStream(OutputRoute(listOf(1), bluetooth = false), 44_100)
        val bluetooth = ResyncStream(OutputRoute(listOf(2), bluetooth = true), 44_100)
        assertEquals(500, resyncMs(500, bluetooth, bluetooth))
        assertEquals(0, resyncMs(500, dac, dac))
        assertEquals(500, resyncMs(500, dac.copy(rate = 96_000), dac))
        assertEquals(500, resyncMs(500, dac.copy(route = OutputRoute(listOf(3), bluetooth = false)), dac))
        assertEquals(250, resyncMs(250, dac, null))
        assertEquals(250, resyncMs(250, null, dac))
    }

    @Test
    fun theChoicesRunFrom125To1000AndHoldTheDefault() {
        assertEquals(listOf(125, 250, 500, 1000), ResyncDelay.choices.toList())
        assertTrue(250 in ResyncDelay.choices)
    }

    @Test
    fun resumptionRequiresConfirmedByteRanges() {
        for ((headers, expected) in listOf(
            "" to false,
            "Accept-Ranges: none\r\n" to false,
            "Accept-Ranges: bytes\r\n" to true,
            "Accept-Ranges: BYTES\r\n" to true,
            "Content-Range: bytes 0-3/4\r\n" to true,
        )) {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                server.soTimeout = 5000
                val failure = AtomicReference<Throwable>()
                val serving = thread {
                    try {
                        server.accept().use { client ->
                            client.soTimeout = 5000
                            val input = client.getInputStream().bufferedReader()
                            while (!input.readLine().isNullOrEmpty()) {}
                            val code = if (headers.startsWith("Content-Range")) "206 Partial Content" else "200 OK"
                            client.getOutputStream().write(
                                "HTTP/1.1 $code\r\nContent-Length: 4\r\n${headers}Connection: close\r\n\r\n1234".toByteArray(),
                            )
                        }
                    } catch (e: Throwable) {
                        failure.set(e)
                    }
                }
                val source = HttpSource("http://127.0.0.1:${server.localPort}/track", 1024)
                try {
                    assertEquals(4L, source.getLength())
                    assertEquals(headers, expected, source.canSeek)
                } finally {
                    source.close()
                    serving.join(5000)
                }
                assertTrue("server did not finish", !serving.isAlive)
                failure.get()?.let { throw AssertionError(it) }
            }
        }
    }
}
