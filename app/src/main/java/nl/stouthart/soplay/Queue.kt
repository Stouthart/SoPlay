package nl.stouthart.soplay

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.SAXParserFactory
import kotlin.random.Random
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** How a description (DIDL-Lite) opens, as a speaker writes it. */
private const val DIDL_NS = "urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/"
internal const val DIDL_HEAD = "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
    "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" " +
    "xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\" xmlns=\"$DIDL_NS\">"

/** An answer's most, in bytes once escaped: SoDeck refuses one over 8 MiB, and the envelope around it is small. */
private const val PAGE_BYTES = 6 shl 20

/** [s]'s bytes in an answer at most: UTF-8, once escaped as XML's text ([escape]). */
private fun weight(s: String): Int {
    var n = 0
    for (c in s) n += when (c) {
        '&' -> 5
        '<', '>' -> 4
        '"', '\'' -> 6
        in '\u0000'..'\u007F' -> 1
        in '\u0080'..'\u07FF' -> 2
        else -> 3 // A surrogate pair, 4 bytes, counts as 6
    }
    return n
}

private val ITEM_OPEN = Regex("""<item(?=[ \t\r\n>])(?:[^"'<>]++|"[^"<]*+"|'[^'<]*+')*+>""")
private val ITEM_CLOSE = Regex("""</item[ \t\r\n]*>""")
private val DIDL_ROWS = listOf("item", "container", "DIDL-Lite")

internal data class Description(val from: Int, val to: Int, val hasResource: Boolean)

/**
 * Where a track's own description has its inside, and whether that names an address of its own (res); null where it is
 * no well-formed XML in the namespaces the listing gives it, as a bare `&`, or where it holds another item, container
 * or description, so one controller's description can't garble the listing, or add rows to it, for every controller.
 * Read once per track; no copy of the text is kept.
 */
private fun description(meta: String): Description? {
    val from = ITEM_OPEN.find(meta)?.range?.last?.plus(1) ?: return null
    val to = ITEM_CLOSE.findAll(meta, from).lastOrNull()?.range?.first ?: return null
    val row = object : DefaultHandler() {
        var depth = 0
        var hasResource = false

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            if (++depth == 1) return
            if (DIDL_ROWS.any { it.equals(localName, ignoreCase = true) }) throw SAXException("Nested queue row")
            if (depth == 2 && uri == DIDL_NS && localName == "res") hasResource = true
        }

        override fun endElement(uri: String, localName: String, qName: String) { depth-- }
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External entity")
        override fun error(e: SAXParseException) { throw e }
        override fun fatalError(e: SAXParseException) { throw e }
    }
    return try {
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
        // The trusted root comes first: a fragment cannot add a document type declaration.
        parser.parse(InputSource(StringReader("$DIDL_HEAD${meta.substring(from, to)}</DIDL-Lite>")), row)
        Description(from, to, row.hasResource)
    } catch (_: SAXException) {
        Log.w(TAG, "Leaving malformed track metadata out of queue Browse")
        null
    }
}

/**
 * Where it is, kept for the app's next start: the track's address [uri] and the time [ms] in it, and the track's place
 * in the queue [index] and [repeat], which change without the queue (-1 and null: not kept, as before 3.0); and the
 * [number] of the queue's file it goes with (0: none, as before 3.0).
 */
class Place(val uri: String, val ms: Long, val index: Int = -1, val repeat: String? = null, val number: Long = 0)

/** A track waiting to play: its address, and its description (DIDL-Lite) as the controller gave it. */
class Item(val uri: String, val meta: String) {
    val chars get() = uri.length.toLong() + meta.length
    internal val description by lazy { description(meta) }
}

/**
 * The queue, as a controller sees a speaker's: tracks at places 1 to size, the one that plays, and the order they
 * follow each other in. In memory, and written out and read back by the player ([saving], [load]), which keeps it for
 * the app's next start. Not safe to share between threads: the player guards it.
 */
class Queue {
    private val items = ArrayList<Item>()
    private var chars = 0L // Of the tracks' addresses and descriptions: at most [MAX_CHARS]

    // The places in the order they play: 1..size, or with shuffle on a draw. A draw is made from the current one, when
    // shuffle goes on or a track is picked, and stays as tracks come and go, and over the app's next start: what has
    // played doesn't come again. Never changed in place, so [saving] can hold on to it.
    private var order: List<Int> = emptyList()
        set(drawn) {
            field = drawn
            stamp++
        }

    /** Goes up with every change to the tracks or to the order they play in: what [saving] writes is another then. The
     * place of the one that plays and repeat change without it ([resume]). */
    var stamp = 0
        private set

    /** The place of the track that plays or would play; 0 in an empty queue. */
    var index = 0
        private set

    /** Changes with every change, so a controller sees its page of the queue is old, also one from before a restart. */
    var version = revision()
        private set

    var shuffle = false
        set(on) {
            if (field == on) return // Set again, as with a change of repeat: the draw stays
            field = on
            reorder()
        }

    /** "" for none, "all" or "one". */
    var repeat = ""

    val size get() = items.size

    val current get() = items.getOrNull(index - 1)

    /** The tracks in their places, as they are now: a list of its own. */
    fun all(): List<Item> = ArrayList(items)

    /** The track that follows automatically, without moving yet; 0 at the end without repeat. */
    val next get() = if (repeat == "one" && index > 0) index else step(1)

    /** The track that plays is the last in play order: none follows it, but by coming round again with Repeat all. */
    val atLast get() = order.indexOf(index).let { it >= 0 && it == order.lastIndex }

    /**
     * Puts [added] at place [at], or at the end for 0 or a place past it; the place the first one took. The track
     * that plays keeps playing: its place moves along when the new ones come before it. None of them, and 0, where
     * the queue would hold more than it takes ([MAX_KEPT] tracks, [MAX_CHARS] of text), which is also the most it reads
     * back. With shuffle on, [next] has them play right after the track they were put behind.
     */
    fun add(added: List<Item>, at: Int, next: Boolean = false): Int {
        val more = added.sumOf { it.chars }
        if (added.size > MAX_KEPT - items.size || more > MAX_CHARS - chars) return 0
        val first = if (at in 1..items.size) at else items.size + 1
        items.addAll(first - 1, added)
        chars += more
        if (index >= first) index += added.size
        if (index == 0 && items.isNotEmpty()) index = 1
        version = revision()
        if (shuffle && order.isNotEmpty()) mix(first, added.size, next) else reorder()
        return first
    }

    /**
     * False for a place the queue hasn't got. Takes the playing track's place away too: what follows moves up, and
     * with shuffle on the one that follows in the draw is the current one then, or the one before at its end.
     */
    fun remove(place: Int): Boolean {
        if (place !in 1..items.size) return false
        val drawn = order.indexOf(place)
        val current = index == place
        chars -= items.removeAt(place - 1).chars
        version = revision()
        if (shuffle) {
            order = order.filter { it != place }.map { if (it > place) it - 1 else it }
            if (current) index = order.getOrNull(drawn) ?: order.lastOrNull() ?: 0 else if (index > place) index--
        } else {
            if (index > place || index > items.size) index--
            if (index == 0 && items.isNotEmpty()) index = 1
            reorder()
        }
        return true
    }

    fun clear() {
        items.clear()
        chars = 0
        index = 0
        changed()
    }

    /** False for a place the queue hasn't got. */
    fun jump(place: Int): Boolean {
        if (place !in 1..items.size) return false
        index = place
        if (shuffle) reorder() // The draw starts anew from the track picked
        return true
    }

    /** Moves [by] steps in play order; false when there is no such track. */
    fun move(by: Int): Boolean {
        val to = step(by)
        if (to == 0) return false
        index = to
        return true
    }

    /** The place [by] steps on in play order (1 next, -1 previous), around the ends with repeat all; 0 for none. */
    fun step(by: Int): Int {
        val at = order.indexOf(index)
        if (at < 0) return 0
        val to = at + by
        return when {
            to in order.indices -> order[to]
            repeat == "all" -> order[Math.floorMod(to, order.size)]
            else -> 0
        }
    }

    /**
     * Moves on when a track has played to its end: the same again with repeat one, else the next. False at the
     * queue's end: it is back at its first track then, to stop there.
     */
    fun advance(): Boolean {
        val to = next
        if (to == 0) {
            index = order.firstOrNull() ?: 0
            return false
        }
        index = to
        return true
    }

    /**
     * Places [from]+1 on (count of them; all for 0) as one DIDL-Lite document, and how many that is. Fewer where long
     * descriptions would make the answer pass [PAGE_BYTES], but always the first: a controller goes on from there.
     */
    fun page(from: Int, count: Int): Pair<String, Int> = paging(from, count)()

    /** The same, written later: the rows are taken now, the text made when it is called, outside the player's lock. */
    internal fun paging(from: Int, count: Int): () -> Pair<String, Int> {
        val start = from.coerceIn(0, items.size)
        val end = if (count <= 0) items.size else start + minOf(items.size - start, count) // A huge count can't wrap
        val rows = items.subList(start, end).toList()
        return {
            val text = StringBuilder(DIDL_HEAD)
            var bytes = weight(DIDL_HEAD) + weight("</DIDL-Lite>")
            var returned = 0
            for (item in rows) {
                val row = entry(item, start + returned + 1)
                bytes += weight(row)
                if (returned > 0 && bytes > PAGE_BYTES) break
                text.append(row)
                returned++
            }
            text.append("</DIDL-Lite>").toString() to returned
        }
    }

    /**
     * What writes the queue for [load] as it is now: shuffle and repeat, the place of the track that plays, the
     * tracks, as a list of their own (a track never changes), and with shuffle on the draw. Taken under the player's
     * lock, run after it.
     */
    fun saving(): (DataOutputStream) -> Unit {
        val mixed = shuffle
        val again = repeat
        val at = index
        val tracks = all()
        val drawn = if (mixed) order else emptyList()
        return { out ->
            out.writeBoolean(mixed)
            put(out, again)
            out.writeInt(at)
            out.writeInt(tracks.size)
            for (item in tracks) {
                put(out, item.uri)
                put(out, item.meta)
            }
            out.writeInt(drawn.size)
            for (place in drawn) out.writeInt(place)
        }
    }

    /**
     * Takes what [saving] wrote, in place of what the queue holds; without the draw where it was written without one
     * ([drawn] false, as before 3.0), which is then made anew. Anything else throws an IOException, what ends early as
     * what can't be a queue, and the queue is as it was.
     */
    fun load(src: DataInputStream, drawn: Boolean = true) {
        val mixed = src.readBoolean()
        val again = text(src)
        val at = src.readInt()
        val count = src.readInt()
        if (again !in arrayOf("", "all", "one") || count !in 0..MAX_KEPT || if (count == 0) at != 0 else at !in 1..count) bad()
        val read = ArrayList<Item>(count)
        var sum = 0L
        for (i in 0 until count) {
            val item = Item(text(src), text(src))
            sum += item.chars
            if (sum > MAX_CHARS) bad()
            read.add(item)
        }
        // The draw: every place once, the one that plays among them; none, or none with shuffle off, is made anew.
        val draw = if (!drawn) emptyList() else List(src.readInt().also { if (it != 0 && (!mixed || it != count)) bad() }) { src.readInt() }
        if (draw.isNotEmpty() && (draw.toSet().size != count || draw.any { it !in 1..count })) bad()
        items.clear()
        items.addAll(read)
        chars = sum
        index = at
        repeat = again
        shuffle = mixed
        version = revision()
        if (draw.isEmpty()) reorder() else order = draw
    }

    /** Takes the place of the track that plays and repeat as the player kept them, later than the queue ([stamp]):
     * each where it fits the queue. */
    fun resume(at: Int, again: String) {
        if (at in 1..items.size) index = at
        if (again in arrayOf("", "all", "one")) repeat = again
    }

    private fun changed() {
        version = revision()
        reorder()
    }

    private fun reorder() {
        val places = (1..items.size).toList()
        order = if (!shuffle) places else listOf(index).filter { it > 0 } + places.filter { it != index }.shuffled()
    }

    /** The draw after [count] tracks came in at place [first]: those it had keep their order, and the new ones go
     * anywhere among those still to come; [next], together behind the track at the place before. */
    private fun mix(first: Int, count: Int, next: Boolean) {
        val drawn = order.mapTo(ArrayList(items.size)) { if (it >= first) it + count else it }
        val ahead = drawn.indexOf(index) + 1
        val new = first until first + count
        if (next) drawn.addAll(maxOf(ahead, drawn.indexOf(first - 1) + 1), new.toList())
        else for (place in new) drawn.add((ahead..drawn.size).random(), place)
        order = drawn
    }

    companion object {
        /** The versions, from a start of their own in each run of the app, as a controller's page of the queue can
         * outlive the run it was read in; never 0, which a controller sends for no check (asSeen). */
        private val versions = AtomicInteger(Random.nextInt(1, Int.MAX_VALUE))
        private fun revision() = versions.updateAndGet { if (it == Int.MAX_VALUE) 1 else it + 1 }

        /** The most tracks a queue takes and reads back: far more than a controller queues, and a bound on a file
         * that isn't one. */
        const val MAX_KEPT = 10_000

        /** The most text its tracks' addresses and descriptions take: room for 3,000 characters a track, where a
         * library track's take 600, and a bound on the memory a controller can fill. */
        const val MAX_CHARS = 32L shl 20

        private const val MAX_TEXT = 1 shl 20 // A description is kilobytes

        /** A text as [text] reads it: its length in bytes, then the bytes. */
        fun put(out: DataOutputStream, s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            out.writeInt(b.size)
            out.write(b)
        }

        fun text(src: DataInputStream, n: Int = src.readInt()): String {
            if (n !in 0..MAX_TEXT) bad()
            return String(ByteArray(n).also { src.readFully(it) }, Charsets.UTF_8)
        }

        /** What is read isn't what [saving] wrote. */
        fun bad(): Nothing = throw IOException("not a kept queue")

        /** Writes [where] it is to [file]. Whole before it takes the name, so a file cut short is never read. */
        fun keepPlace(file: File, where: Place) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).let {
                it.writeInt(PLACE_MARK)
                it.writeLong(where.number)
                it.writeInt(where.index)
                put(it, where.repeat.orEmpty())
                put(it, where.uri)
                it.writeLong(where.ms)
            }
            val fresh = File(file.path + ".new")
            fresh.writeBytes(bytes.toByteArray())
            if (!fresh.renameTo(file)) throw IOException("rename")
        }

        /** What [keepPlace] wrote to [file], or a file of before 3.0, which held the track and the time alone; an
         * IOException for anything else, and where there is no file. */
        fun keptPlace(file: File): Place = DataInputStream(file.inputStream().buffered()).use { src ->
            val first = src.readInt()
            if (first != PLACE_MARK) return@use Place(text(src, first), src.readLong())
            val number = src.readLong()
            val at = src.readInt()
            val again = text(src)
            Place(text(src), src.readLong(), at, again, number)
        }

        // Where a place's file starts with this, the number of the queue's file it goes with, the place in the queue and
        // repeat come first; a text's length, which a file of before 3.0 starts with, is never below 0.
        private const val PLACE_MARK = -4

        /**
         * The descriptions of several tracks sent as one text, one DIDL-Lite document each, with spaces between
         * them: [count] of them, "" where one is missing.
         */
        fun metas(text: String, count: Int): List<String> {
            val end = "</DIDL-Lite>"
            val out = ArrayList<String>(count)
            var from = 0
            while (out.size < count) {
                val to = text.indexOf(end, from)
                if (to < 0) break
                out.add(text.substring(from, to + end.length).trim())
                from = to + end.length
            }
            while (out.size < count) out.add("")
            return out
        }

        /** The item with the queue's own id for [place], the inside of its description where that is whole, and its address
         * where the description names none. */
        private fun entry(item: Item, place: Int): String {
            val open = "<item id=\"Q:0/$place\" parentID=\"Q:0\" restricted=\"true\">"
            val desc = item.description
            val inner = desc?.let { item.meta.substring(it.from, it.to) }.orEmpty()
            val res = if (desc?.hasResource == true) "" else "<res protocolInfo=\"http-get:*:*:*\">${escape(item.uri)}</res>"
            return "$open$inner$res</item>"
        }
    }
}
