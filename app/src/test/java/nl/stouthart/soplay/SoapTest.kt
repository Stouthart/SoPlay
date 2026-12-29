package nl.stouthart.soplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class SoapTest {
    init {
        hereAllowed = true // This class's own servers run here
    }

    private val avt = "urn:schemas-upnp-org:service:AVTransport:1"

    @Test
    fun outsideIsAnotherDeviceOfTheNetwork() {
        fun at(a: String) = InetAddress.getByName(a)
        val own = at("192.168.8.103")
        val other = at("192.168.8.104")
        fun accepted(from: InetAddress, to: InetAddress) = outside(from, to) { it == other }
        assertTrue(accepted(at("192.168.8.2"), own)) // The router, or a controller
        assertTrue(accepted(at("10.0.0.7"), at("10.0.0.5")))
        assertTrue(accepted(at("172.16.4.1"), at("172.16.4.2")))
        assertTrue(accepted(at("fe80::1"), at("fe80::2"))) // Link-local, as IPv6's
        assertFalse(accepted(own, own))
        assertFalse(accepted(other, own)) // The device has more than one address.
        assertFalse(accepted(at("127.0.0.1"), at("127.0.0.1")))
        assertFalse(accepted(at("::1"), at("::1")))
        assertFalse(accepted(at("8.8.8.8"), own)) // Not a private address
        assertFalse(accepted(at("100.64.0.1"), own)) // A carrier's shared addresses aren't private either
    }

    @Test
    fun clocks() {
        assertEquals("0:01:23", clock(83_999))
        assertEquals("1:15:00", clock(4_500_000))
        assertEquals(83_000L, millis("0:01:23"))
        assertEquals(219_000L, millis("3:39"))
        assertEquals(30_000L, millis("30"))
        assertNull(millis("1:2:3:4"))
        assertNull(millis("-30"))
        assertNull(millis(""))
    }

    @Test
    fun addresses() {
        assertEquals("http://nas:9790/a.flac", streamUrl("http://nas:9790/a.flac"))
        assertEquals("http://host/live", streamUrl("x-rincon-mp3radio://host/live"))
        assertEquals("https://host/live", streamUrl("x-rincon-mp3radio://https://host/live"))
        assertEquals("http://host/live.aac", streamUrl("aac://host/live.aac"))
        assertNull(streamUrl("x-file-cifs://nas/share/a.flac"))
        assertNull(streamUrl(""))
    }

    /** A controller can't make the device fetch from itself: its own services answer on these. */
    @Test
    fun noAddressOnThisDeviceItself() {
        hereAllowed = false
        try {
            names()
        } finally {
            hereAllowed = true
        }
    }

    private fun names() {
        for (a in listOf("http://127.0.0.1:8080/admin", "http://localhost/x", "https://a.localhost/x", "http://[::1]:80/x",
            "http://0.0.0.0/x", "x-rincon-mp3radio://localhost:9/live", "aac://127.0.0.2/live")) {
            assertNull(a, streamUrl(a))
        }
        assertEquals("http://192.168.8.2:8080/file?u=a", streamUrl("http://192.168.8.2:8080/file?u=a"))
        assertEquals("http://localhost.example.com/x", streamUrl("http://localhost.example.com/x"))
        assertEquals("http://127.radio.example/x", streamUrl("http://127.radio.example/x"))
        assertNull(streamUrl("http:///no-host"))
    }

    /** A server's move is followed to https or within http; one from elsewhere on to this device itself is not. */
    @Test
    fun movesFollowed() {
        fun u(s: String) = java.net.URL(s)
        assertTrue(hop(u("http://radio.example/a"), u("https://cdn.example/a")))
        assertTrue(hop(u("http://radio.example/a"), u("http://cdn.example/a")))
        assertFalse(hop(u("https://radio.example/a"), u("http://cdn.example/a")))
    }

    /** This device itself, by any name or number, is never fetched: not first, not after a server's move. */
    @Test(timeout = 10_000)
    fun thisDeviceIsNotFetchedByAnyName() {
        hereAllowed = false
        try {
            fun u(s: String) = java.net.URL(s)
            for (a in listOf("http://localhost./x", "http://2130706433/x", "http://127.1/x", "http://[::ffff:127.0.0.1]/x",
                "http://[::1]/x", "http://0.0.0.0/x")) {
                assertTrue(a, here(u(a)))
            }
            for (network in java.net.NetworkInterface.getNetworkInterfaces()) {
                for (own in network.inetAddresses) {
                    if (own is java.net.Inet4Address && !own.isLoopbackAddress) {
                        assertTrue(here(u("http://${own.hostAddress}:8080/x")))
                    }
                }
            }
            assertFalse(here(u("http://192.0.2.1/x"))) // Another device
            ServerSocket(0, 8, InetAddress.getLoopbackAddress()).use { s ->
                assertThrows(IOException::class.java) { fetched("http://localhost.:${s.localPort}/x") {} }
            }
        } finally {
            hereAllowed = true
        }
    }

    /** One caller has [CALLER_COMMANDS] commands at a time, so a busy or hostile one can't take every slot. */
    @Test
    fun oneCallerCannotTakeEverySlot() {
        val callers = Callers(8)
        repeat(8) { assertTrue(callers.take("192.168.8.66")) }
        assertFalse(callers.take("192.168.8.66"))
        assertTrue(callers.take("192.168.8.2")) // Another still gets in
        callers.give("192.168.8.66")
        assertTrue(callers.take("192.168.8.66"))
    }

    @Test
    fun deckServiceTracks() {
        assertTrue(deckService("https://192.168.8.2:8788/file?u=x-sonos-http%3Atrack%253a1%253a5.mp3%3Fsid%3D31&s=ab"))
        assertTrue(deckService("http://deck/file?s=ab&u=x-sonos-http%3atrack%253a1%253a5.mp3"))
        assertFalse(deckService("https://192.168.8.2:8788/file?u=x-file-cifs%3A%2F%2Fnas%2Fmusic%2Fa.flac&s=ab")) // a library file
        assertFalse(deckService("https://192.168.8.2:8788/art?u=x-sonos-http%3Atrack%253a1&s=ab"))
        assertFalse(deckService("http://nas:9790/file?x=1#&u=x-sonos-http%3A"))
        assertFalse(deckService("http://nas:9790/a.flac#/file?u=x-sonos-http%3A"))
    }

    @Test
    fun audioRanges() {
        assertEquals(1000L, streamSize(200, null, 1000, 0))
        assertEquals(1000L, streamSize(206, "bytes 100-199/1000", 100, 100))
        assertEquals(-1L, streamSize(206, "bytes 100-199/*", -1, 100))
        assertThrows(IOException::class.java) { streamSize(200, null, 1000, 100) }
        assertThrows(IOException::class.java) { streamSize(206, null, 100, 100) }
        assertThrows(IOException::class.java) { streamSize(206, "bytes 101-200/1000", 100, 100) }
        assertThrows(IOException::class.java) { streamSize(206, "bytes 100-199/1000", 99, 100) }
    }

    // Within seconds: without an answer the reader would wait for one for good.
    @Test(timeout = 5_000)
    fun aFetchThatThrowsFailsTheTrack() {
        val source = HttpSource("http://127.0.0.1:65536/track.flac", 512) // A port no network has
        try {
            assertEquals(-1L, source.getLength())
            assertThrows(IOException::class.java) { source.read(ByteArray(16), 0, 16) }
        } finally {
            source.close()
        }
    }

    @Test(timeout = 5_000)
    fun aServerWithoutRangesIsReadUpToThePlace() {
        val file = ByteArray(1000) { it.toByte() }
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (true) {
                    val client = try {
                        server.accept()
                    } catch (e: IOException) {
                        break
                    }
                    try {
                        client.use {
                            val asked = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            while (asked.readLine().isNotEmpty()) {}
                            val out = it.getOutputStream()
                            out.write("HTTP/1.1 200 OK\r\nContent-Length: ${file.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            out.write(file) // All of it, whatever was asked
                        }
                    } catch (e: IOException) { // A fetch that was left for another
                    }
                }
            }
            val source = HttpSource("http://127.0.0.1:${server.localPort}/track.flac", 64)
            try {
                assertEquals(1000L, source.getLength())
                source.seekToPosition(600) // Past what is waiting
                val got = ByteArray(8)
                var n = 0
                while (n < got.size) n += source.read(got, n, got.size - n)
                assertArrayEquals(file.copyOfRange(600, 608), got)
                assertFalse(source.canSeek)
            } finally {
                source.close()
            }
        }
    }

    @Test
    fun theRoomIsAskedByItsAddress() {
        assertTrue(addressed("192.168.1.20:1400"))
        assertTrue(addressed("10.0.0.7"))
        assertTrue(addressed("[fe80::1%wlan0]:1400"))
        assertTrue(addressed(null))
        assertFalse(addressed("192.168.1.20.example.com"))
        assertFalse(addressed("localhost:1400"))
    }

    /** A name of the local network's own (mDNS), as soc-curl.sh's SONOS_IP may be: no web page has one. */
    @Test
    fun theRoomIsAskedByItsLocalName() {
        assertTrue(addressed("phone.local:1400"))
        assertTrue(addressed("Legion-Tab.local"))
        assertTrue(addressed("a.b-2.LOCAL:1400"))
        assertFalse(addressed("phone.example.com")) // A name of the internet's, as a page that points at this device
        assertFalse(addressed("phone.local.example.com"))
        assertFalse(addressed("local:1400"))
        assertFalse(addressed(".local"))
        assertFalse(addressed("phone.local:"))
        assertFalse(addressed("phone_1.local"))
        assertFalse(addressed("phone.local."))
    }

    @Test
    fun commands() {
        val body = "<s:Body><u:SetAVTransportURI xmlns:u=\"$avt\"><InstanceID>0</InstanceID>" +
            "<CurrentURI>http://nas/a.flac?x=1&amp;y=2</CurrentURI><CurrentURIMetaData/></u:SetAVTransportURI></s:Body>"
        val call = callOf("POST", "/MediaRenderer/AVTransport/Control", "\"$avt#SetAVTransportURI\"", body)!!
        assertEquals("AVTransport", call.service)
        assertEquals("SetAVTransportURI", call.action)
        assertEquals("http://nas/a.flac?x=1&y=2", call.arg("CurrentURI"))
        assertEquals("", call.arg("CurrentURIMetaData"))
        assertNull(call.arg("Target"))
        assertNull(callOf("GET", "/MediaRenderer/AVTransport/Control", "\"$avt#Play\"", ""))
        assertNull(callOf("POST", "/MediaRenderer/RenderingControl/Control", "\"$avt#Play\"", "")) // Another service's address
        assertNull(callOf("POST", "/MediaRenderer/AVTransport/Control", null, ""))
        assertNull(callOf("POST", "/MediaRenderer/AVTransport/Control", "\"$avt#Pl<ay\"", ""))
    }

    @Test
    fun answers() {
        val call = callOf("POST", "/MediaRenderer/AVTransport/Control", "\"$avt#GetMediaInfo\"", "")!!
        val ok = envelope(call, Reply.ok("CurrentURI" to "http://nas/a&b.flac", "NextURI" to ""))
        assert(ok.startsWith("<s:Envelope ")) { ok }
        assert("><s:Body><u:GetMediaInfoResponse xmlns:u=\"$avt\"><CurrentURI>http://nas/a&amp;b.flac</CurrentURI><NextURI></NextURI></u:" in ok) { ok }
        assert(ok.endsWith("</s:Body></s:Envelope>")) { ok }
        val fault = envelope(call, Reply.error(701))
        assert("><s:Body><s:Fault>" in fault && "<errorCode>701</errorCode>" in fault && fault.endsWith("</s:Body></s:Envelope>")) { fault }
    }

    @Test
    fun escapes() {
        assertEquals("a<b>&\"'", unescape("a&lt;b&gt;&amp;&quot;&apos;"))
        assertEquals("id=\"7\" it's é", unescape("id=&#34;7&#34; it&#39;s &#xE9;"))
        assertEquals("&amp;", unescape("&amp;amp;")) // Once: what was escaped twice stays escaped once
        assertEquals("AT&T; &unknown; &#zz; & alone", unescape("AT&T; &unknown; &#zz; & alone"))
        assertEquals("R&D & Rock & Roll", unescape("R&D &amp; Rock &amp; Roll"))
        assertEquals("a&#0;b&#x0;", unescape("a&#0;b&#x0;")) // No NUL: it would cut a C string short
        assertEquals("x&#34;", escape(unescape("x&amp;#34;")).replace("&amp;", "&"))
    }

    @Test
    fun descriptions() {
        val meta = "<DIDL-Lite><item><dc:title>Rock &amp; Roll</dc:title><dc:creator></dc:creator></item></DIDL-Lite>"
        assertEquals("Rock & Roll", didl(meta, "dc:title"))
        assertNull(didl(meta, "dc:creator"))
        assertNull(didl("", "dc:title"))
        assertEquals("FLAC", codecName("audio/flac"))
        assertEquals("MP3", codecName("audio/mpeg"))
    }

    @Test
    fun descriptionsWithAttributes() {
        val meta = "<DIDL-Lite><item><upnp:albumArtURIExtra>not the cover</upnp:albumArtURIExtra>" +
            "<dc:title xml:lang='en'>Rock &amp; Roll</dc:title>" +
            "<upnp:albumArtURI dlna:profileID=\"JPEG_TN\" note=\"a > b\">" +
            "http://nas/cover.jpg?x=1&amp;y=2</upnp:albumArtURI></item></DIDL-Lite>"
        assertEquals("Rock & Roll", didl(meta, "dc:title"))
        assertEquals("http://nas/cover.jpg?x=1&y=2", didl(meta, "upnp:albumArtURI"))
        assertEquals("&amp;", didl("<dc:title xml:lang='en'>&amp;amp;</dc:title>", "dc:title"))
        assertNull(didl("<upnp:albumArtURI dlna:profileID='JPEG_TN'/>", "upnp:albumArtURI"))
        assertNull(didl("<dc:title xml:lang='en'> </dc:title>", "dc:title"))
        assertEquals("Title", didl("<dc:title note='${"x".repeat(64 * 1024)}'>Title</dc:title>", "dc:title"))
    }

    @Test(timeout = 1_000)
    fun incompleteTagsDoNotRescanTheRemainingDescription() {
        val text = "<a ".repeat(40_000)
        assertNull(didl(text, "dc:title"))
        val resources = "<res ".repeat(8_000)
        assertEquals(0L, didlDuration(resources))
        assertEquals(0, didlKbps(resources))
        assertEquals("", didlMime(resources))
        assertEquals(0, didlRate(resources))
        assertEquals(0, didlBits(resources))
    }

    /** Whether [s] holds only characters XML has: a reader refuses a whole answer for one it hasn't. */
    private fun xml(s: String) = s.codePoints().allMatch {
        it == 0x9 || it == 0xA || it == 0xD || it in 0x20..0xD7FF || it in 0xE000..0xFFFD || it in 0x10000..0x10FFFF
    }

    @Test
    fun aControllersCharacterXmlHasNotIsLeftOut() {
        val body = "<CurrentURI>http://nas/a.flac</CurrentURI><CurrentURIMetaData>&lt;DIDL-Lite&gt;&lt;item&gt;" +
            "&lt;dc:title&gt;A&#1;B&lt;/dc:title&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>"
        val meta = callOf("POST", "/MediaRenderer/AVTransport/Control", "\"$avt#SetAVTransportURI\"", body)!!.arg("CurrentURIMetaData")!!
        val asked = callOf("POST", "/MediaRenderer/AVTransport/Control", "\"$avt#GetPositionInfo\"", "")!!
        val answer = envelope(asked, Reply.ok("TrackMetaData" to meta))
        assertTrue(answer, xml(answer))
        assertTrue(answer.contains("AB"))
    }

    @Test
    fun aTagsControlCharacterIsLeftOutAndTheRestKept() {
        assertEquals("AB\t\n\r é \uD83C\uDFB5 &amp;&lt;&gt;&quot;&apos;", escape("A\u0001B\t\n\r é \uD83C\uDFB5 &<>\"'"))
        assertEquals("", escape("\u0000\u001F\uFFFE\uFFFF"))
    }

    /** A controller's ⊖ takes a track out only of the queue its page showed (UpdateID), or when it names none. */
    @Test
    fun aRemoveFromAnOldPageIsRefused() {
        assertTrue(asSeen("5", 5))
        assertFalse(asSeen("5", 6)) // The queue changed since the page was read
        assertTrue(asSeen(null, 6))
        assertTrue(asSeen("", 6))
        assertTrue(asSeen("0", 6))
        assertFalse(asSeen("x", 6))
    }
}
