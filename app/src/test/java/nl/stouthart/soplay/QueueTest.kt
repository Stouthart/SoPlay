package nl.stouthart.soplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory

class QueueTest {
    private fun items(vararg names: String) = names.map { Item("http://nas/$it.flac", "") }

    private fun filled(n: Int) = Queue().apply { add(items(*Array(n) { "t${it + 1}" }), 0) }

    private fun written(q: Queue) = ByteArrayOutputStream().also { q.saving()(DataOutputStream(it)) }.toByteArray()

    private fun read(q: Queue, bytes: ByteArray) = q.load(DataInputStream(ByteArrayInputStream(bytes)))

    @Test
    fun aPlaceIsKeptAndReadBack() {
        val dir = File.createTempFile("place", "").apply { delete(); mkdir() }
        try {
            val file = File(dir, "place")
            assertThrows(IOException::class.java) { Queue.keptPlace(file) } // None yet
            Queue.keepPlace(file, Place("content://media/external/audio/media/12", 923_000, 1, "", 41))
            Queue.keepPlace(file, Place("http://nas/Été.flac", 61_500, 7, "all", 42)) // The later one takes its place
            val back = Queue.keptPlace(file)
            assertEquals("http://nas/Été.flac" to 61_500L, back.uri to back.ms)
            assertEquals(7 to "all", back.index to back.repeat)
            assertEquals(42L, back.number) // The queue's file it goes with: read with that one alone
            assertEquals(listOf("place"), dir.list()!!.toList()) // Nothing left beside it
            file.writeBytes(file.readBytes().copyOf(10)) // Cut short
            assertThrows(IOException::class.java) { Queue.keptPlace(file) }
            // As 2.x wrote it: the track and the time alone, no place in the queue.
            file.writeBytes(ByteArrayOutputStream().also { DataOutputStream(it).run { Queue.put(this, "http://nas/a.flac"); writeLong(9_000) } }.toByteArray())
            val old = Queue.keptPlace(file)
            assertEquals("http://nas/a.flac" to 9_000L, old.uri to old.ms)
            assertEquals(-1 to null, old.index to old.repeat)
            assertEquals(0L, old.number) // As 2.x's queue's file has
            // As a build before the number wrote it: not read, so the queue's file's own place counts.
            file.writeBytes(ByteArrayOutputStream().also { DataOutputStream(it).run { writeInt(-3); writeInt(5); Queue.put(this, "one"); Queue.put(this, "http://nas/a.flac"); writeLong(9_000) } }.toByteArray())
            assertThrows(IOException::class.java) { Queue.keptPlace(file) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keptAndReadBack() {
        val q = Queue()
        q.add(listOf(Item("http://nas/a.flac", "<DIDL-Lite><item><dc:title>Été</dc:title></item></DIDL-Lite>"), Item("http://nas/b.flac", "")), 0)
        q.add(items("c"), 0)
        q.jump(2)
        q.repeat = "all"
        q.shuffle = true
        val back = Queue()
        back.add(items("old"), 0) // What it held goes
        read(back, written(q))
        assertEquals(3, back.size)
        assertEquals(2, back.index)
        assertEquals("http://nas/b.flac", back.current!!.uri)
        assertTrue(back.shuffle)
        assertEquals("all", back.repeat)
        assertTrue(back.page(0, 0).first.contains("<dc:title>Été</dc:title>"))
        assertEquals(q.step(1), back.step(1)) // The same draw: what has played doesn't come again
        assertEquals(q.step(2), back.step(2))
        val empty = Queue()
        read(empty, written(Queue()))
        assertEquals(0, empty.size)
        assertEquals(0, empty.index)
    }

    /** The queue is taken under the player's lock and written after it: what changes in between isn't in it. */
    @Test
    fun keptAsItWasWhenTaken() {
        val q = filled(3)
        val then = written(q)
        val saving = q.saving()
        q.add(items("t4"), 0)
        q.jump(2)
        q.repeat = "one"
        q.shuffle = true
        assertArrayEquals(then, ByteArrayOutputStream().also { saving(DataOutputStream(it)) }.toByteArray())
    }

    @Test
    fun whatIsntAQueueIsntRead() {
        val good = written(filled(3))
        val q = filled(2)
        assertThrows(EOFException::class.java) { read(q, good.copyOf(good.size - 4)) } // Cut short
        val place = good.clone().also { it[8] = 9 } // The place of the track that plays: 9 of 3 (after shuffle, repeat's length)
        assertThrows(IOException::class.java) { read(q, place) }
        val many = good.clone().also { it[9] = 0x7f } // A count of two billion tracks
        assertThrows(IOException::class.java) { read(q, many) }
        assertEquals(2, q.size) // As it was
        assertEquals("http://nas/t1.flac", q.current!!.uri)
    }

    /** A shuffled queue of 2.x had no draw in its file: one is made anew; a draw that isn't every place once isn't read. */
    @Test
    fun theDraw() {
        val q = filled(5).apply { jump(3); shuffle = true }
        val bytes = written(q)
        val old = bytes.copyOf(bytes.size - 4 - 4 * 5) // Without the draw, as 2.x wrote it
        val back = Queue()
        back.load(DataInputStream(ByteArrayInputStream(old)), drawn = false)
        assertEquals(3, back.index)
        assertTrue(back.step(1) != 0)
        val twice = bytes.clone().also { it[it.size - 1] = it[it.size - 5] } // The last place drawn as the one before it
        assertThrows(IOException::class.java) { read(Queue(), twice) }
        val outside = bytes.clone().also { it[it.size - 1] = 9 }
        assertThrows(IOException::class.java) { read(Queue(), outside) }
        val stamp = q.stamp
        q.repeat = "all"
        q.move(1)
        assertEquals(stamp, q.stamp) // Not a change of what the queue's file holds
        q.jump(2)
        assertTrue(q.stamp != stamp) // A new draw
    }

    /** A controller can't fill the memory with descriptions: past MAX_CHARS of text, a batch doesn't go in. */
    @Test
    fun takesNoMoreTextThanItHolds() {
        val q = Queue()
        val big = "x".repeat(1 shl 20) // A megabyte of description
        assertEquals(1, q.add(List(31) { Item("http://nas/$it.flac", big) }, 0))
        assertEquals(0, q.add(List(2) { Item("http://nas/b$it.flac", big) }, 0))
        assertEquals(31, q.size)
        assertTrue(q.remove(1))
        assertEquals(31, q.add(List(1) { Item("http://nas/c.flac", big) }, 0)) // Room again
        q.clear()
        assertEquals(1, q.add(List(32) { Item("http://nas/$it.flac", "x".repeat((1 shl 20) - 20)) }, 0))
    }

    @Test
    fun takesNoMoreThanItReadsBack() {
        val q = filled(Queue.MAX_KEPT - 1)
        assertEquals(0, q.add(items("a", "b"), 0)) // Two more is one too many: neither goes in
        assertEquals(Queue.MAX_KEPT - 1, q.size)
        assertEquals(Queue.MAX_KEPT, q.add(items("a"), 0))
        val back = Queue()
        read(back, written(q))
        assertEquals(Queue.MAX_KEPT, back.size)
    }

    @Test
    fun places() {
        val q = Queue()
        assertEquals(0, q.index)
        assertEquals(1, q.add(items("a", "b", "c"), 0))
        assertEquals(1, q.index) // The first track would play
        assertEquals(4, q.add(items("d"), 0))
        assertEquals(5, q.add(items("e"), 9)) // Past the end: at the end
        assertTrue(q.jump(3))
        assertEquals(2, q.add(items("x", "y"), 2)) // Before the one that plays: it moves along
        assertEquals(5, q.index)
        assertEquals("http://nas/c.flac", q.current!!.uri)
        assertEquals(6, q.add(items("z"), 6)) // Right after it: it stays
        assertEquals(5, q.index)
        assertEquals(8, q.size)
    }

    @Test
    fun removing() {
        val q = filled(4)
        q.jump(3)
        assertTrue(q.remove(1))
        assertEquals(2, q.index)
        assertEquals("http://nas/t3.flac", q.current!!.uri)
        assertTrue(q.remove(2)) // The one that plays: what follows takes its place
        assertEquals("http://nas/t4.flac", q.current!!.uri)
        assertTrue(q.remove(2)) // The last one: back to the one before
        assertEquals(1, q.index)
        assertFalse(q.remove(2))
        assertFalse(q.remove(0))
        q.clear()
        assertEquals(0, q.index)
        assertEquals(0, q.size)
    }

    @Test
    fun order() {
        val q = filled(3)
        assertEquals(2, q.step(1))
        assertEquals(0, q.step(-1))
        assertTrue(q.advance())
        assertTrue(q.advance())
        assertEquals(3, q.index)
        assertEquals(0, q.step(1))
        assertFalse(q.advance()) // The end: back at the first, to stop there
        assertEquals(1, q.index)
        q.repeat = "all"
        assertEquals(3, q.step(-1))
        q.jump(3)
        assertEquals(1, q.step(1))
        assertTrue(q.advance())
        assertEquals(1, q.index)
        q.repeat = "one"
        assertTrue(q.advance())
        assertEquals(1, q.index) // The same again
        assertEquals(2, q.step(1)) // Next still goes on
        assertFalse(q.jump(4))
        assertFalse(q.move(-1))
    }

    @Test
    fun shuffled() {
        val q = filled(20)
        q.jump(7)
        q.shuffle = true
        assertEquals(0, q.step(-1)) // The draw starts at the one that plays
        val order = (1..19).map { q.step(it) }
        q.shuffle = true // Set again, as with a change of repeat
        assertEquals(order, (1..19).map { q.step(it) }) // The draw stays
        val seen = mutableSetOf(q.index)
        while (q.advance()) seen.add(q.index)
        assertEquals(20, seen.size) // Every track once
        q.shuffle = false
        q.jump(7)
        assertEquals(8, q.step(1))
    }

    /** The tracks still to come after the current one, in the draw's order. */
    @Test
    fun theLastInPlayOrderIsKnown() {
        val q = filled(4)
        assertFalse(Queue().atLast) // Nothing plays
        q.jump(3)
        assertFalse(q.atLast)
        q.jump(4)
        assertTrue(q.atLast)
        q.repeat = "all"
        assertTrue(q.atLast) // Repeat all comes round again, but none follows it
        q.repeat = ""
        q.shuffle = true
        for (place in 1..4) { // In the drawn order: the last of that, whatever its place
            q.jump(place)
            assertEquals(q.step(1) == 0, q.atLast)
        }
    }

    private fun ahead(q: Queue) = generateSequence(1) { it + 1 }.map { q.step(it) }.takeWhile { it != 0 }.map { q.all()[it - 1].uri }.toList()

    /** Those that came before it. */
    private fun behind(q: Queue) = generateSequence(1) { it + 1 }.map { q.step(-it) }.takeWhile { it != 0 }.map { q.all()[it - 1].uri }.toList()

    @Test
    fun theDrawStaysAsTracksComeAndGo() {
        repeat(50) { // The draw is another each time
            val q = filled(12)
            q.shuffle = true
            repeat(5) { q.advance() }
            val playing = q.current!!.uri
            val heard = behind(q)
            val coming = ahead(q)
            // One still to come goes: what was heard, what plays and the rest keep their order
            q.remove(q.all().indexOfFirst { it.uri == coming[2] } + 1)
            assertEquals(playing, q.current!!.uri)
            assertEquals(heard, behind(q))
            assertEquals(coming - coming[2], ahead(q))
            // One heard goes: it alone is missing
            q.remove(q.all().indexOfFirst { it.uri == heard[1] } + 1)
            assertEquals(playing, q.current!!.uri)
            assertEquals(heard - heard[1], behind(q))
            assertEquals(coming - coming[2], ahead(q))
            // New ones, at the front of the queue: all of them still to come
            val left = ahead(q)
            q.add(items("x", "y", "z"), 1)
            assertEquals(playing, q.current!!.uri)
            assertEquals(heard - heard[1], behind(q))
            assertEquals(left, ahead(q).filter { it in left })
            assertEquals((left + items("x", "y", "z").map { it.uri }).toSet(), ahead(q).toSet())
            // The one that plays goes: the one that followed it in the draw takes its turn
            val next = ahead(q).first()
            q.remove(q.index)
            assertEquals(next, q.current!!.uri)
            assertEquals(heard - heard[1], behind(q))
        }
    }

    @Test
    fun removingTheEndOfTheDraw() {
        val q = filled(3)
        q.shuffle = true
        while (q.step(1) != 0) q.advance()
        val before = q.all()[q.step(-1) - 1].uri
        q.remove(q.index) // The last of the draw: back to the one before
        assertEquals(before, q.current!!.uri)
        q.remove(q.index)
        q.remove(q.index)
        assertEquals(0, q.index)
        assertEquals(1, q.add(items("a"), 0)) // Into an emptied queue, shuffle still on
        assertEquals(1, q.index)
    }

    /** Where a track goes is drawn: a few tries. */
    @Test
    fun tracksToPlayNextDoSoWithShuffleOn() = repeat(20) {
        val q = filled(10)
        q.shuffle = true
        repeat(3) { q.advance() }
        q.add(items("a", "b"), q.index + 1, next = true)
        q.add(items("c"), q.index + 3, next = true) // The rest of a long list
        val next = List(3) {
            q.advance()
            q.current?.uri
        }
        assertEquals(items("a", "b", "c").map { it.uri }, next)
    }

    @Test
    fun checkingTheEndDoesNotAdvanceTheQueue() {
        val q = filled(2)
        q.jump(2)
        assertEquals(0, q.next)
        assertEquals(2, q.index) // The final track can still resume before its output has drained.
        q.repeat = "one"
        assertEquals(2, q.next)
        q.repeat = "all"
        assertEquals(1, q.next)
        assertEquals(2, q.index)
        assertTrue(q.advance())
        assertEquals(1, q.index)
    }

    @Test
    fun pages() {
        val q = Queue()
        val meta = "<DIDL-Lite xmlns=\"x\"><item id=\"7\" parentID=\"-1\" restricted=\"1\"><dc:title>One</dc:title>" +
            "<res protocolInfo=\"http-get:*:audio/flac:*\">http://nas/1.flac</res></item></DIDL-Lite>"
        q.add(listOf(Item("http://nas/1.flac", meta), Item("http://nas/2&3.flac", "")), 0)
        val v = q.version
        val (all, n) = q.page(0, 0)
        assertEquals(2, n)
        assertTrue(all.startsWith("<DIDL-Lite ") && all.endsWith("</DIDL-Lite>"))
        assertTrue(all, "<item id=\"Q:0/1\" parentID=\"Q:0\" restricted=\"true\"><dc:title>One</dc:title><res protocolInfo=" in all)
        assertTrue(all, "<item id=\"Q:0/2\" parentID=\"Q:0\" restricted=\"true\"><res protocolInfo=\"http-get:*:*:*\">http://nas/2&amp;3.flac</res></item>" in all)
        assertEquals(1, q.page(1, 5).second)
        assertEquals(1, q.page(1, Int.MAX_VALUE).second)
        assertEquals(0, q.page(2, 5).second)
        assertEquals(1, q.page(0, 1).second)
        q.remove(1)
        assertTrue(q.version != v)
    }

    @Test
    fun aPageFromBeforeTheQueueRestartIsRefused() {
        val q = filled(1)
        val seen = q.version.toString()
        q.remove(1)
        q.add(items("replacement"), 0)
        val restored = Queue()
        read(restored, written(q))
        assertEquals("http://nas/replacement.flac", restored.current?.uri)
        assertFalse(asSeen(seen, restored.version))
    }

    /** Tracks whose descriptions would make an answer too large for SoDeck come in more than one page; none is lost. */
    @Test
    fun longDescriptionsTakeMoreThanOnePage() {
        val meta = "$DIDL_HEAD<item><dc:description>${"x".repeat(1_000_000)}</dc:description></item></DIDL-Lite>"
        val q = Queue()
        q.add((1..8).map { Item("http://nas/$it.flac", meta) }, 0)
        val (first, n) = q.page(0, 100)
        assertEquals(6, n)
        assertTrue(first.length <= 6 shl 20)
        val (next, rest) = q.page(n, 100)
        assertEquals(2, rest)
        assertTrue("id=\"Q:0/7\"" in next && "id=\"Q:0/8\"" in next)
    }

    @Test
    fun aDescriptionThatWouldGarbleTheListingIsLeftOut() {
        val container = "<DIDL-Lite><item><container id=\"x\"><dc:title>nested row</dc:title></container></item></DIDL-Lite>"
        val unclosed = "<DIDL-Lite><item><dc:title>unclosed</item></DIDL-Lite>"
        val ampersand = "<DIDL-Lite><item><dc:title>Folk & Rock</dc:title></item></DIDL-Lite>"
        val fine = "<DIDL-Lite><item id='a>b'><dc:title>fine</dc:title><upnp:albumArtURI dlna:profileID=\"JPEG_TN\">" +
            "http://x/a.jpg?a=1&amp;b=2</upnp:albumArtURI><res protocolInfo=\"http-get:*:*:*\" a='x>y'>" +
            "http://nas/4.flac</res></item ></DIDL-Lite>"
        val notes = "<DIDL-Lite><item><dc:description><![CDATA[An example: <res>]]></dc:description></item></DIDL-Lite>"
        val q = Queue()
        q.add(listOf(container, unclosed, ampersand, fine, notes).mapIndexed { i, meta -> Item("http://nas/${i + 1}.flac", meta) }, 0)
        val (all, count) = q.page(0, 0)
        val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(all.byteInputStream())
        assertEquals(5, count)
        assertEquals(5, xml.getElementsByTagName("item").length)
        assertEquals(1, xml.getElementsByTagName("dc:title").length)
        assertEquals("fine", xml.getElementsByTagName("dc:title").item(0).textContent)
        assertEquals(5, xml.getElementsByTagName("res").length)
        assertEquals("An example: <res>", xml.getElementsByTagName("dc:description").item(0).textContent)
    }

    @Test
    fun browsingTheSnapshotKeepsTheOldRowsAndPlaces() {
        val q = filled(3)
        val render = q.paging(1, 2)
        q.remove(1)
        val (didl, count) = render()
        assertEquals(2, count)
        assertTrue(didl, "id=\"Q:0/2\"" in didl && "http://nas/t2.flac" in didl)
        assertTrue(didl, "id=\"Q:0/3\"" in didl && "http://nas/t3.flac" in didl)
    }

    /** A track's description that holds another track, or a document of its own, is left out: its address stays. */
    @Test
    fun aDescriptionHoldingAnotherIsLeftOut() {
        val two = "<DIDL-Lite><item id=\"1\"><dc:title>A</dc:title></item><item id=\"2\"><dc:title>B</dc:title></item></DIDL-Lite>"
        val inner = "<DIDL-Lite><item id=\"1\"><dc:title>C</dc:title><desc><DIDL-Lite></DIDL-Lite></desc></item></DIDL-Lite>"
        val escaped = "<DIDL-Lite><item id=\"1\"><dc:title>Fav</dc:title>" +
            "<r:resMD>&lt;DIDL-Lite&gt;&lt;item id=&quot;x&quot;&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</r:resMD></item></DIDL-Lite>"
        val q = Queue()
        q.add(listOf(Item("http://nas/1.flac", two), Item("http://nas/2.flac", inner), Item("http://nas/3.flac", escaped)), 0)
        val (all, n) = q.page(0, 0)
        assertEquals(3, n)
        assertEquals(all, 3, Regex("<item ").findAll(all).count())
        assertTrue(all, "<item id=\"Q:0/1\" parentID=\"Q:0\" restricted=\"true\"><res protocolInfo=\"http-get:*:*:*\">http://nas/1.flac</res></item>" in all)
        assertTrue(all, "<item id=\"Q:0/2\" parentID=\"Q:0\" restricted=\"true\"><res protocolInfo=\"http-get:*:*:*\">http://nas/2.flac</res></item>" in all)
        assertTrue(all, "<dc:title>Fav</dc:title><r:resMD>&lt;DIDL-Lite&gt;" in all) // Escaped, it is text: kept
    }

    @Test
    fun descriptions() {
        val a = "<DIDL-Lite a=\"1\"><item>one two</item></DIDL-Lite>"
        val b = "<DIDL-Lite><item>three</item></DIDL-Lite>"
        assertEquals(listOf(a, b), Queue.metas("$a $b", 2))
        assertEquals(listOf(a, ""), Queue.metas(a, 2))
        assertEquals(listOf("", ""), Queue.metas("", 2))
        assertEquals(listOf(a), Queue.metas("$a $b", 1))
    }

    @Test
    fun searches() {
        val head = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\n"
        assertTrue(searchedFor(head + "ST: $SEARCH_TARGET\r\n\r\n"))
        assertTrue(searchedFor(head + "st:$SEARCH_TARGET\r\n\r\n"))
        assertFalse(searchedFor(head + "ST: ssdp:all\r\n\r\n"))
        assertFalse(searchedFor(head + "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"))
        assertFalse(searchedFor("NOTIFY * HTTP/1.1\r\nST: $SEARCH_TARGET\r\n\r\n"))
    }

    @Test
    fun announces() {
        val where = "http://192.168.8.103:1400/xml/device_description.xml"
        val alive = ssdpNotice("abc", where)
        assertTrue(alive.startsWith("NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"))
        assertTrue("LOCATION: $where\r\n" in alive)
        assertTrue("NT: $SEARCH_TARGET\r\nNTS: ssdp:alive\r\n" in alive)
        assertTrue("USN: uuid:abc::$SEARCH_TARGET\r\n" in alive)
        assertTrue(alive.endsWith("\r\n\r\n"))
        val bye = ssdpNotice("abc", null)
        assertTrue("NTS: ssdp:byebye\r\n" in bye)
        assertTrue("USN: uuid:abc::$SEARCH_TARGET\r\n\r\n" in bye)
        assertFalse("LOCATION" in bye)
        assertFalse("CACHE-CONTROL" in bye)
        assertFalse(searchedFor(alive)) // Its own notice is never a search it answers
        assertFalse(searchedFor(bye))
    }

    @Test
    fun onlyTheCurrentRoomStateSendsItsRemainingNotices() {
        val pending = mutableListOf<Pair<Long, () -> Unit>>()
        val sent = mutableListOf<String>()
        val schedule = NoticeSchedule { delay, send -> pending.add(delay to send) }
        fun runNext(delay: Long) {
            val i = pending.indexOfFirst { it.first == delay }
            pending.removeAt(i).second()
        }

        val first = schedule.change()
        schedule.burst(first, longArrayOf(0, 1_000, 3_000)) { sent.add("old alive") }
        runNext(0)
        schedule.burst(schedule.change(), longArrayOf(0, 200)) { sent.add("bye") }
        runNext(0)
        schedule.burst(schedule.change(), longArrayOf(0, 1_000, 3_000)) { sent.add("new alive") }
        runNext(0)
        runNext(200) // The old goodbye must not remove the room that just came back.
        for ((_, send) in pending.sortedBy { it.first }) send()

        assertEquals(listOf("old alive", "bye", "new alive", "new alive", "new alive"), sent)
    }
}
