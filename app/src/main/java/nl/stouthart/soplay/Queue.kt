package nl.stouthart.soplay

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/** How a description (DIDL-Lite) opens, as a speaker writes it. */
internal const val DIDL_HEAD = "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
    "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" " +
    "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">"

/** A track waiting to play: its address, and its description (DIDL-Lite) as the controller gave it. */
class Item(val uri: String, val meta: String)

/**
 * The queue, as a controller sees a speaker's: tracks at places 1 to size, the one that plays, and the order they
 * follow each other in. In memory, and written out and read back by the player ([saving], [load]), which keeps it for
 * the app's next start. Not safe to share between threads: the player guards it.
 */
class Queue {
    private val items = ArrayList<Item>()

    // The places in the order they play: 1..size, or with shuffle on a draw. A draw is made from the current one, when
    // shuffle goes on or a track is picked, and stays as tracks come and go: what has played doesn't come again.
    private var order: List<Int> = emptyList()

    /** The place of the track that plays or would play; 0 in an empty queue. */
    var index = 0
        private set

    /** Goes up with every change, so a controller sees its page of the queue is old. */
    var version = 1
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

    /**
     * Puts [added] at place [at], or at the end for 0 or a place past it; the place the first one took. The track
     * that plays keeps playing: its place moves along when the new ones come before it. None of them, and 0, where
     * the queue would hold more than it takes ([MAX_KEPT]), which is also the most it reads back.
     */
    fun add(added: List<Item>, at: Int): Int {
        if (added.size > MAX_KEPT - items.size) return 0
        val first = if (at in 1..items.size) at else items.size + 1
        items.addAll(first - 1, added)
        if (index >= first) index += added.size
        if (index == 0 && items.isNotEmpty()) index = 1
        version++
        if (shuffle && order.isNotEmpty()) mix(first, added.size) else reorder()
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
        items.removeAt(place - 1)
        version++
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

    /** Places [from]+1 on (count of them; all for 0) as one DIDL-Lite document, and how many that is. */
    fun page(from: Int, count: Int): Pair<String, Int> {
        val start = from.coerceIn(0, items.size)
        val end = if (count <= 0) items.size else start + minOf(items.size - start, count) // A huge count can't wrap
        val text = StringBuilder(DIDL_HEAD)
        for (i in start until end) text.append(entry(items[i], i + 1))
        return text.append("</DIDL-Lite>").toString() to end - start
    }

    /**
     * What writes the queue for [load] as it is now: shuffle and repeat, the place of the track that plays, and the
     * tracks, as a list of their own (a track never changes). Taken under the player's lock, run after it.
     */
    fun saving(): (DataOutputStream) -> Unit {
        val mixed = shuffle
        val again = repeat
        val at = index
        val tracks = all()
        return { out ->
            out.writeBoolean(mixed)
            put(out, again)
            out.writeInt(at)
            out.writeInt(tracks.size)
            for (item in tracks) {
                put(out, item.uri)
                put(out, item.meta)
            }
        }
    }

    /**
     * Takes what [saving] wrote, in place of what the queue holds. Anything else throws an IOException, what ends
     * early as what can't be a queue, and the queue is as it was.
     */
    fun load(src: DataInputStream) {
        val mixed = src.readBoolean()
        val again = text(src)
        val at = src.readInt()
        val count = src.readInt()
        if (again !in arrayOf("", "all", "one") || count !in 0..MAX_KEPT || if (count == 0) at != 0 else at !in 1..count) bad()
        val read = ArrayList<Item>(count)
        for (i in 0 until count) read.add(Item(text(src), text(src)))
        items.clear()
        items.addAll(read)
        index = at
        repeat = again
        shuffle = mixed
        changed()
    }

    private fun changed() {
        version++
        reorder()
    }

    private fun reorder() {
        val places = (1..items.size).toList()
        order = if (!shuffle) places else listOf(index).filter { it > 0 } + places.filter { it != index }.shuffled()
    }

    /** The draw after [count] tracks came in at place [first]: those it had keep their order, and the new ones go
     * anywhere among those still to come. */
    private fun mix(first: Int, count: Int) {
        val drawn = order.mapTo(ArrayList(items.size)) { if (it >= first) it + count else it }
        val ahead = drawn.indexOf(index) + 1
        for (place in first until first + count) drawn.add((ahead..drawn.size).random(), place)
        order = drawn
    }

    companion object {
        /** The most tracks a queue takes and reads back: far more than a controller queues, and a bound on a file
         * that isn't one. */
        const val MAX_KEPT = 10_000

        private const val MAX_TEXT = 1 shl 20 // A description is kilobytes

        /** A text as [text] reads it: its length in bytes, then the bytes. */
        fun put(out: DataOutputStream, s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            out.writeInt(b.size)
            out.write(b)
        }

        fun text(src: DataInputStream): String {
            val n = src.readInt()
            if (n !in 0..MAX_TEXT) bad()
            return String(ByteArray(n).also { src.readFully(it) }, Charsets.UTF_8)
        }

        /** What is read isn't what [saving] wrote. */
        fun bad(): Nothing = throw IOException("not a kept queue")

        /** Writes where in a track it is to [file]: the track's address [uri] and the time [ms] in it. Whole before
         * it takes the name, so a file cut short is never read. */
        fun keepPlace(file: File, uri: String, ms: Long) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).let {
                put(it, uri)
                it.writeLong(ms)
            }
            val fresh = File(file.path + ".new")
            fresh.writeBytes(bytes.toByteArray())
            if (!fresh.renameTo(file)) throw IOException("rename")
        }

        /** What [keepPlace] wrote to [file]; an IOException for anything else, and where there is no file. */
        fun keptPlace(file: File): Pair<String, Long> = DataInputStream(file.inputStream().buffered()).use { text(it) to it.readLong() }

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

        /** The item inside a track's description, with the queue's own id for [place]; its address added when the
         * description names none. */
        private fun entry(item: Item, place: Int): String {
            val open = "<item id=\"Q:0/$place\" parentID=\"Q:0\" restricted=\"true\">"
            val from = item.meta.indexOf("<item")
            val body = item.meta.indexOf('>', from.coerceAtLeast(0))
            val to = item.meta.lastIndexOf("</item>")
            val inner = if (from >= 0 && body in from until to) item.meta.substring(body + 1, to) else ""
            val res = if ("<res" in inner) "" else "<res protocolInfo=\"http-get:*:*:*\">${escape(item.uri)}</res>"
            return "$open$inner$res</item>"
        }
    }
}
