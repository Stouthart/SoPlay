package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class EventsTest {
    init {
        hereAllowed = true // This class's own servers run here
    }

    private val transport = "/MediaRenderer/AVTransport/Event"
    private val rendering = "/MediaRenderer/RenderingControl/Event"
    private val loopback = InetAddress.getByName("127.0.0.1")

    /** A controller taking events at a port of its own: each NOTIFY's head, answered with [status]. */
    private class Controller : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val heads = LinkedBlockingQueue<Map<String, String>>()

        @Volatile
        var status = "200 OK"

        @Volatile
        var hold: CountDownLatch? = null

        init {
            thread(isDaemon = true) {
                while (true) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    client.use {
                        val r = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val lines = generateSequence { r.readLine()?.takeIf(String::isNotEmpty) }.toList()
                        heads.add(lines.drop(1).associate { l -> l.substringBefore(':') to l.substringAfter(':').trim() } + ("" to lines[0]))
                        hold?.await()
                        it.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    }
                }
            }
        }

        val callback get() = "<http://127.0.0.1:${socket.localPort}/events/ab12>"

        fun next(): Map<String, String>? = heads.poll(2, TimeUnit.SECONDS)

        fun none(): Boolean = heads.poll(300, TimeUnit.MILLISECONDS) == null

        override fun close() = socket.close()
    }

    private fun subscribe(e: Events, path: String, callback: String, from: InetAddress = loopback, timeout: String? = "Second-3600") =
        e.answer("SUBSCRIBE", path, buildMap {
            put("callback", callback)
            put("nt", "upnp:event")
            if (timeout != null) put("timeout", timeout)
        }, from)

    private fun renew(e: Events, path: String, sid: String, from: InetAddress = loopback) =
        e.answer("SUBSCRIBE", path, mapOf("sid" to sid, "timeout" to "Second-3600"), from)

    private fun sid(a: Answered) = a.text.lines().first { it.startsWith("SID: ") }.removePrefix("SID: ").trim()

    private fun status(a: Answered) = a.text.substringBefore("\r\n")

    @Test
    fun aControllerFollowsTheRoom() {
        val e = Events()
        val a = subscribe(e, transport, "<http://127.0.0.1:8789/events/ab12>", timeout = "Second-7200")
        assertEquals("HTTP/1.1 200 OK", status(a))
        assertTrue(sid(a).matches(Regex("uuid:[0-9a-f-]{36}")))
        assertTrue("TIMEOUT: Second-3600\r\n" in a.text) // As long as a speaker grants, at most
        assertNotNull(a.greet)
        assertTrue("TIMEOUT: Second-600\r\n" in e.answer("SUBSCRIBE", transport, mapOf("sid" to sid(a), "timeout" to "Second-600"), loopback).text)
        assertEquals("HTTP/1.1 200 OK", status(e.answer("UNSUBSCRIBE", transport, mapOf("sid" to sid(a)), loopback)))
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, sid(a)))) // Gone
    }

    @Test
    fun followingsRefused() {
        val e = Events()
        val other = InetAddress.getByName("10.0.0.9")
        assertEquals("HTTP/1.1 404 Not Found", status(subscribe(e, "/ZoneGroupTopology/Event", "<http://127.0.0.1:8789/e>")))
        assertEquals("HTTP/1.1 412 Precondition Failed", status(subscribe(e, transport, "<http://10.0.0.9:8789/e>"))) // Another machine
        assertEquals("HTTP/1.1 412 Precondition Failed", status(e.answer("SUBSCRIBE", transport, mapOf("callback" to "<http://127.0.0.1/e>"), loopback)))
        val a = subscribe(e, transport, "<http://127.0.0.1:8789/e>")
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, "uuid:nothing-of-ours")))
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, sid(a), other))) // Not its caller
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, rendering, sid(a)))) // Not its service
        assertEquals("HTTP/1.1 412 Precondition Failed", status(e.answer("UNSUBSCRIBE", transport, mapOf("sid" to sid(a)), other)))
        val both = mapOf("sid" to sid(a), "callback" to "<http://127.0.0.1:8789/e>", "nt" to "upnp:event")
        assertEquals("HTTP/1.1 400 Bad Request", status(e.answer("SUBSCRIBE", transport, both, loopback)))
        assertEquals("HTTP/1.1 200 OK", status(renew(e, transport, sid(a)))) // Held all along
    }

    @Test
    fun callbacks() {
        val at = InetAddress.getByName("192.168.8.2")
        val (to, path) = callback("<http://10.0.0.1:8789/x><http://192.168.8.2:8789/events/ab?c=1>", at)!!
        assertEquals(at, to.address)
        assertEquals(8789, to.port)
        assertEquals("/events/ab?c=1", path)
        assertEquals(80 to "/", callback("<http://192.168.8.2>", at)!!.let { it.first.port to it.second })
        assertNull(callback("<https://192.168.8.2:8789/e>", at))
        assertNull(callback("<http://user@192.168.8.2:8789/e>", at))
        assertNull(callback("<http://deck.lan:8789/e>", at)) // By a name
        assertNull(callback("<http://192.168.8.2:8789/a b>", at))
        assertNull(callback("<http://192.168.8.2:8789/${"a".repeat(300)}>", at))
        assertNull(callback("http://192.168.8.2:8789/e", at))
        assertNull(callback(null, at))
        assertNull(callback("<http://[::1]:8789/e>", InetAddress.getByName("::1")))
    }

    @Test
    fun times() {
        assertEquals(1800, seconds("Second-1800"))
        assertEquals(60, seconds("second-60"))
        assertEquals(3600, seconds("Second-86400"))
        assertEquals(3600, seconds("infinite"))
        assertEquals(3600, seconds("Second-0"))
        assertEquals(3600, seconds(null))
    }

    @Test
    fun aFollowingLapses() {
        var now = 0L
        val e = Events { now }
        val a = subscribe(e, transport, "<http://127.0.0.1:8789/e>", timeout = "Second-60")
        now = 59_000
        assertEquals("HTTP/1.1 200 OK", status(renew(e, transport, sid(a)))) // For another hour from here
        now = 59_000 + 3_600_000
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, sid(a))))
    }

    @Test
    fun aCallerHasEightAndTheRoomThirtyTwo() {
        val e = Events()
        val first = (1..9).map { subscribe(e, transport, "<http://10.0.0.1:8789/e>", InetAddress.getByName("10.0.0.1")) }
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, sid(first[0]), InetAddress.getByName("10.0.0.1"))))
        assertEquals("HTTP/1.1 200 OK", status(renew(e, transport, sid(first[1]), InetAddress.getByName("10.0.0.1"))))
        for (i in 2..4) repeat(8) {
            assertEquals("HTTP/1.1 200 OK", status(subscribe(e, transport, "<http://10.0.0.$i:8789/e>", InetAddress.getByName("10.0.0.$i"))))
        }
        assertEquals("HTTP/1.1 503 Service Unavailable", status(subscribe(e, transport, "<http://10.0.0.5:8789/e>", InetAddress.getByName("10.0.0.5"))))
    }

    @Test(timeout = 10_000)
    fun followingsAreKeptOverANewStart() {
        val dir = File.createTempFile("events", "").apply { delete(); mkdir() }
        try {
            val file = File(dir, "followings")
            var t = 1_000L // The device's own clock, from its start
            var w = 1_800_000_000_000L // The time of day
            fun started() = Events(wall = { w }, now = { t }).apply { keep(file) }
            Controller().use { c ->
                val before = started()
                val a = subscribe(before, transport, c.callback)
                val volume = subscribe(before, rendering, c.callback)
                val gone = subscribe(before, rendering, c.callback)
                assertEquals("HTTP/1.1 200 OK", status(before.answer("UNSUBSCRIBE", rendering, mapOf("sid" to sid(gone)), loopback)))
                before.open = true
                before.greet(a.greet!!)
                assertEquals("0", c.next()!!["SEQ"])
                before.greet(volume.greet!!)
                assertEquals("0", c.next()!!["SEQ"])
                before.tell(TRANSPORT)
                assertEquals("1", c.next()!!["SEQ"])
                // The app, and the device, start anew half an hour later: the device's own clock from its start again.
                t = 5
                w += 1_800_000
                val after = started()
                after.open = true
                after.tell() // Both services catch up, with each SID's next sequence number.
                val heads = List(2) { c.next()!! }.associateBy { it["SID"] }
                val head = heads.getValue(sid(a))
                assertEquals("NOTIFY /events/ab12 HTTP/1.1", head[""])
                assertEquals("2", head["SEQ"])
                assertEquals("1", heads.getValue(sid(volume))["SEQ"])
                assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(after, rendering, sid(gone)))) // Ended before
                assertEquals("HTTP/1.1 200 OK", status(renew(after, transport, sid(a)))) // Held still: another hour
                // That hour up while the app was gone: not read back.
                w += 3_600_000
                assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(started(), transport, sid(a))))
            }
            assertEquals(listOf("followings"), dir.list()!!.toList()) // Nothing left beside it
            file.writeBytes(byteArrayOf(0, 0, 0, 1, 0, 0)) // Cut short: as none
            val damaged = started()
            assertTrue(status(subscribe(damaged, transport, "<http://127.0.0.1:9/e>")).endsWith("200 OK"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(timeout = 10_000)
    fun changesAreTold() {
        Controller().use { c ->
            val e = Events()
            val a = subscribe(e, transport, c.callback)
            e.open = true
            e.greet(a.greet!!)
            val first = c.next()!!
            assertEquals("NOTIFY /events/ab12 HTTP/1.1", first[""])
            assertEquals(sid(a), first["SID"])
            assertEquals("0", first["SEQ"])
            assertEquals("upnp:event", first["NT"])
            assertEquals("upnp:propchange", first["NTS"])
            assertEquals("0", first["CONTENT-LENGTH"])
            e.tell(TRANSPORT)
            assertEquals("1", c.next()!!["SEQ"])
            e.tell(RENDERING) // Not followed
            assertTrue(c.none())
            e.open = false // The room is off
            e.tell(TRANSPORT)
            assertTrue(c.none())
            e.open = true
            c.status = "412 Precondition Failed" // The controller started anew: it holds no such following
            e.tell(TRANSPORT)
            assertEquals("2", c.next()!!["SEQ"])
            Thread.sleep(200)
            assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, sid(a))))
        }
    }

    @Test(timeout = 10_000)
    fun changesWhileOneIsOnItsWayGoWithTheNext() {
        Controller().use { c ->
            val e = Events()
            val a = subscribe(e, rendering, c.callback)
            e.open = true
            val held = CountDownLatch(1)
            c.hold = held
            e.greet(a.greet!!)
            assertEquals("0", c.next()!!["SEQ"])
            repeat(20) { e.tell(RENDERING) } // A volume drag, as the first is answered
            c.hold = null
            held.countDown()
            assertEquals("1", c.next()!!["SEQ"])
            assertTrue(c.none())
        }
    }

    /**
     * A controller that answers a byte at a time, never ending its line, holds up no other: they are told while its
     * event still waits. Its own next change goes once that event's 2 s are up, not beside it.
     */
    @Test(timeout = 15_000)
    fun aSlowControllerHoldsNoOneLong() {
        val reached = LinkedBlockingQueue<Unit>() // The slow controller's connections
        val drip = dripping(reached)
        drip.use {
            Controller().use { c ->
                val e = Events()
                val slow = subscribe(e, transport, "<http://127.0.0.1:${drip.localPort}/e>")
                val fine = subscribe(e, transport, c.callback)
                e.open = true
                e.greet(slow.greet!!)
                assertNotNull(reached.poll(2, TimeUnit.SECONDS))
                e.greet(fine.greet!!)
                assertNotNull(c.heads.poll(1, TimeUnit.SECONDS)) // While the slow one's event waits
                e.tell(TRANSPORT)
                assertNull(reached.poll(500, TimeUnit.MILLISECONDS)) // Its event still on its way: the next waits
                assertNotNull(reached.poll(3, TimeUnit.SECONDS)) // Then goes, once that one's 2 s are up
            }
        }
    }

    /**
     * Four slow followings, each with a change still to tell, keep all four senders a while: a following that waits
     * meanwhile is told as the first of them is done, before any of theirs goes again, not after their next 2 s.
     */
    @Test(timeout = 15_000)
    fun aFollowingThatWaitsGoesBeforeBusyOnesAgain() {
        dripping(LinkedBlockingQueue()).use { drip ->
            Controller().use { c ->
                val e = Events()
                val slow = List(4) { subscribe(e, transport, "<http://127.0.0.1:${drip.localPort}/e$it>") }
                val fine = subscribe(e, transport, c.callback)
                e.open = true
                for (s in slow) e.greet(s.greet!!)
                Thread.sleep(200) // All four on their way
                e.greet(fine.greet!!)
                e.tell(TRANSPORT) // The slow ones' next, due once theirs are done
                assertNotNull(c.heads.poll(3, TimeUnit.SECONDS)) // After their 2 s, not after 4
            }
        }
    }

    /** A controller that answers a byte at a time, never ending its line: one for each connection, each [reached]. */
    private fun dripping(reached: LinkedBlockingQueue<Unit>): ServerSocket {
        val drip = ServerSocket(0, 8, loopback)
        thread(isDaemon = true) {
            while (true) {
                val s = try {
                    drip.accept()
                } catch (_: IOException) {
                    break
                }
                reached.add(Unit)
                thread(isDaemon = true) {
                    try {
                        s.getOutputStream().let { out -> repeat(60) { out.write('x'.code); out.flush(); Thread.sleep(500) } }
                    } catch (_: Exception) {
                    } finally {
                        s.close()
                    }
                }
            }
        }
        return drip
    }

    /** A controller that takes no event three times in a row is told no more; one taken between starts the count anew. */
    @Test(timeout = 15_000)
    fun threeMissesEndAFollowing() {
        val port = ServerSocket(0, 1, loopback).use { it.localPort } // No one there
        val e = Events()
        val a = subscribe(e, transport, "<http://127.0.0.1:$port/e>")
        e.open = true
        repeat(2) {
            e.tell(TRANSPORT)
            Thread.sleep(200)
        }
        assertEquals("HTTP/1.1 200 OK", status(renew(e, transport, sid(a)))) // Two: still held
        e.tell(TRANSPORT)
        Thread.sleep(200)
        assertEquals("HTTP/1.1 412 Precondition Failed", status(renew(e, transport, sid(a))))
        Controller().use { c ->
            val b = subscribe(e, transport, c.callback)
            c.status = "500 Internal Server Error"
            repeat(2) {
                e.tell(TRANSPORT)
                assertNotNull(c.next())
            }
            c.status = "200 OK"
            e.tell(TRANSPORT)
            assertNotNull(c.next())
            c.status = "500 Internal Server Error"
            repeat(2) {
                e.tell(TRANSPORT)
                assertNotNull(c.next())
            }
            Thread.sleep(200)
            assertEquals("HTTP/1.1 200 OK", status(renew(e, transport, sid(b)))) // Taken in between: two in a row
        }
    }

    @Test(timeout = 10_000)
    fun aControllerNotThereIsToldOfTheNextChange() {
        val port = ServerSocket(0, 1, loopback).use { it.localPort } // Free again: no one there
        val e = Events()
        val a = subscribe(e, transport, "<http://127.0.0.1:$port/e>")
        e.open = true
        e.greet(a.greet!!)
        Thread.sleep(300)
        assertEquals("HTTP/1.1 200 OK", status(renew(e, transport, sid(a)))) // Still held
    }
}
