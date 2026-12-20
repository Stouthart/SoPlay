package nl.stouthart.soplay

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The services a controller can follow here: what plays, and the volume. */
const val TRANSPORT = "AVTransport"
const val RENDERING = "RenderingControl"

// At the addresses a Sonos speaker has for their events.
private val EVENTED = mapOf("/MediaRenderer/AVTransport/Event" to TRANSPORT, "/MediaRenderer/RenderingControl/Event" to RENDERING)

private const val MAX_SECONDS = 3600 // A following's time at most, as a speaker grants it
private const val PER_CALLER = 8 // A caller's followings at a time: past them its oldest goes
private const val MAX_FOLLOWING = 32 // In all: past them a new one is refused
private const val MAX_PATH = 256
private const val SEND_MS = 2000 // An event's whole way: the connection, the request and the answer's first line
private const val STATUS_MAX = 64 // Of that line, read: its code is in the first few
private const val MISSES = 3 // Events in a row a controller doesn't take: then it's told no more
private const val SENDERS = 4 // Events on their way at a time, to as many followings: a slow controller holds up no other
private const val KEPT_FORMAT = 1 // Of the file the followings are kept in

/**
 * A controller at [caller] following [service] under [sid]: told of each change at [to] and [path], until [until]
 * (ms, of [Events]' clock), the events numbered from 0 ([seq]).
 */
class Following(
    val sid: String,
    val service: String,
    val caller: InetAddress,
    val to: InetSocketAddress,
    val path: String,
    var until: Long,
) {
    var seq = 0L // Under the Events
    var misses = 0 // Events in a row not taken; under the Events
    var due = false // A change to tell; under the Events
    var sending = false // Its events are on their way, one at a time: a change meanwhile goes next; under the Events
}

/** A SUBSCRIBE's or an UNSUBSCRIBE's answer, whole; [greet]: a new following, told at once once this is sent. */
class Answered(val text: String, val greet: Following? = null)

/**
 * Where a controller at [caller] asked for its events, from a CALLBACK header (<http://…>, one or more): the first
 * address at that caller itself, on the local network as it is, and its path. Null when there is none: events go to no
 * other machine, nor by a name.
 */
internal fun callback(header: String?, caller: InetAddress): Pair<InetSocketAddress, String>? {
    if (header == null || caller !is Inet4Address) return null
    for (part in header.split('<').drop(1)) {
        val uri = try {
            URI(part.substringBefore('>', ""))
        } catch (_: URISyntaxException) {
            continue
        }
        if (uri.scheme != "http" || uri.host != caller.hostAddress || uri.rawUserInfo != null) continue
        val port = if (uri.port == -1) 80 else uri.port
        val path = uri.rawPath.orEmpty().ifEmpty { "/" } + uri.rawQuery?.let { "?$it" }.orEmpty()
        if (port !in 1..65535 || path.length > MAX_PATH || path.any { it <= ' ' || it > '~' }) continue
        return InetSocketAddress(caller, port) to path
    }
    return null
}

/** "Second-1800" as 1800; [MAX_SECONDS] for more, for none or for "infinite". */
internal fun seconds(timeout: String?): Int =
    timeout?.trim()?.lowercase()?.removePrefix("second-")?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(MAX_SECONDS) ?: MAX_SECONDS

/**
 * The room's events (UPnP eventing): a controller follows what plays and the volume here, as at a Sonos speaker, and
 * is told of each change, so it reads the room then rather than every few seconds. An event says nothing but that
 * something changed: its body is empty, as SoDeck reads the room for what. They go out on threads of their own, never
 * the player's, to [SENDERS] followings at a time, one at a time to each and in turn, each within [SEND_MS] of setting
 * out; and while one waits to go, further changes go with it. The
 * followings last through the room going off and on, and, kept in a file ([keep]), over a new start of the app or the
 * device: while the room is off ([open] false), no events go. A controller that doesn't take [MISSES] events in a row,
 * or answers that it holds no such following, is told no more.
 */
class Events(
    private val wall: () -> Long = { System.currentTimeMillis() }, // For a following's time over a new start of the device
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val following = LinkedHashMap<String, Following>() // By sid, oldest first; under this
    private var kept: File? = null // Where the followings are kept; under this
    // Its threads end after a while with nothing to send.
    private val sender = ThreadPoolExecutor(SENDERS, SENDERS, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
        Thread(work, "events").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    /** The room is up: changes are told. */
    @Volatile
    var open = false

    /** A SUBSCRIBE (a new following, or a following's renewal) or an UNSUBSCRIBE to [path], from [caller]. */
    fun answer(method: String, path: String, headers: Map<String, String>, caller: InetAddress): Answered {
        val service = EVENTED[path] ?: return status("404 Not Found")
        val sid = headers["sid"]
        val timeout = seconds(headers["timeout"])
        synchronized(this) {
            prune()
            val known = sid?.let { following[it] }?.takeIf { it.service == service && it.caller == caller }
            return when {
                method == "UNSUBSCRIBE" -> {
                    if (known == null) return status("412 Precondition Failed")
                    following.remove(known.sid)
                    save()
                    status("200 OK")
                }
                sid != null -> when {
                    "callback" in headers || "nt" in headers -> status("400 Bad Request")
                    known == null -> status("412 Precondition Failed") // Not one held here (the app started anew)
                    else -> {
                        known.until = now() + timeout * 1000L
                        save()
                        granted(known.sid, timeout)
                    }
                }
                else -> {
                    if (headers["nt"] != "upnp:event") return status("412 Precondition Failed")
                    val (to, at) = callback(headers["callback"], caller) ?: return status("412 Precondition Failed")
                    following.values.filter { it.caller == caller }.let { own ->
                        if (own.size >= PER_CALLER) following.remove(own.first().sid)
                    }
                    if (following.size >= MAX_FOLLOWING) return status("503 Service Unavailable")
                    val f = Following("uuid:${UUID.randomUUID()}", service, caller, to, at, now() + timeout * 1000L)
                    following[f.sid] = f
                    save()
                    Answered(granted(f.sid, timeout).text, f)
                }
            }
        }
    }

    /** Tells those following [service] of a change, or all followings when the room comes up or goes off. */
    fun tell(service: String? = null) {
        if (!open) return
        val due = synchronized(this) {
            prune()
            following.values.filter { service == null || it.service == service }
        }
        for (f in due) send(f)
    }

    /** A new following's first event, numbered 0: it tells its controller what changed so far, which is all. */
    fun greet(f: Following) = send(f)

    private fun send(f: Following) {
        synchronized(this) {
            f.due = true
            if (f.sending) return
            f.sending = true
        }
        sender.execute { turn(f) }
    }

    /**
     * One event of [f]'s; where a change came while it went, the next, as one, behind the followings that wait: one at
     * a time to each, and none keeps a thread from the others.
     */
    private fun turn(f: Following) {
        synchronized(this) { f.due = false }
        deliver(f)
        synchronized(this) {
            if (!f.due) {
                f.sending = false
                return
            }
        }
        sender.execute { turn(f) }
    }

    private fun deliver(f: Following) {
        val seq = synchronized(this) {
            if (following[f.sid] !== f || now() >= f.until) return
            val sent = f.seq
            f.seq = if (sent >= 0xFFFFFFFFL) 1 else sent + 1
            save() // Keep the next number before the controller can see this one.
            sent
        }
        val status = try {
            notify(f, seq)
        } catch (_: Exception) {
            "" // Not there now, too slow, or not to be reached: told of the next change, while the following holds
        }
        synchronized(this) {
            if (following[f.sid] !== f) return
            when {
                status == "412" -> following.remove(f.sid).also { save() } // The controller holds no such following (it started anew)
                status.startsWith('2') -> f.misses = 0
                ++f.misses >= MISSES -> following.remove(f.sid).also { save() }
            }
        }
    }

    /** Sends [f]'s event number [seq], and reads the answer's status code ("" for none), all within [SEND_MS]. */
    private fun notify(f: Following, seq: Long): String {
        val end = System.nanoTime() + SEND_MS * 1_000_000L
        fun left() = ((end - System.nanoTime()) / 1_000_000).toInt().also { if (it <= 0) throw SocketTimeoutException() }
        Socket().use { s ->
            s.connect(f.to, left())
            val out = s.getOutputStream()
            out.write(
                ("NOTIFY ${f.path} HTTP/1.1\r\nHOST: ${f.to.address.hostAddress}:${f.to.port}\r\nCONTENT-TYPE: $XML\r\n" +
                    "NT: upnp:event\r\nNTS: upnp:propchange\r\nSID: ${f.sid}\r\nSEQ: $seq\r\nCONTENT-LENGTH: 0\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
            )
            out.flush()
            val input = s.getInputStream()
            val line = ByteArray(STATUS_MAX)
            var n = 0
            while (n < line.size) { // Up to the line's end, or as much of it as tells the code
                s.soTimeout = left()
                val k = input.read(line, n, line.size - n)
                if (k < 0) break
                n += k
                if (line.indexOf('\n'.code.toByte()) in 0 until n) break
            }
            return String(line, 0, n, Charsets.ISO_8859_1).substringBefore('\n').split(' ').getOrNull(1).orEmpty()
        }
    }

    /**
     * The followings kept in [file] by the app before this one, read back where their time isn't up, as their
     * controllers hold them still and wait for their events; kept there from then on at each change to them. The
     * room's first event, as it comes up ([open]), goes to them too: their controllers read the room then, which may
     * have changed meanwhile. A file that can't be read is as none.
     */
    fun keep(file: File) = synchronized(this) {
        kept = file
        val back = ArrayList<Following>()
        try {
            DataInputStream(file.inputStream().buffered()).use { d ->
                if (d.readInt() != KEPT_FORMAT) return@use
                val (t, w) = now() to wall()
                repeat(d.readInt().coerceIn(0, MAX_FOLLOWING)) {
                    val sid = d.readUTF()
                    val service = d.readUTF()
                    val caller = InetAddress.getByAddress(ByteArray(4).also(d::readFully))
                    val port = d.readUnsignedShort()
                    val path = d.readUTF()
                    val left = d.readLong() - w
                    val seq = d.readLong()
                    if (service !in EVENTED.values || port == 0 || left <= 0 || left > MAX_SECONDS * 1000L ||
                        path.length > MAX_PATH || path.any { it <= ' ' || it > '~' }
                    ) {
                        return@repeat
                    }
                    back += Following(sid, service, caller, InetSocketAddress(caller, port), path, t + left).also { it.seq = seq }
                }
            }
        } catch (_: IOException) {
            back.clear() // None kept yet, or cut short
        }
        for (f in back) following[f.sid] = f
    }

    /**
     * Writes the followings to their file, whole or not at all: anew beside it, then under its name. Not to the storage
     * itself at once, as the queue is: one lost to a sudden end of the device is found out at its renewal, as before.
     * Under this.
     */
    private fun save() {
        val file = kept ?: return
        val fresh = File(file.path + ".new")
        try {
            FileOutputStream(fresh).use { out ->
                val d = DataOutputStream(out.buffered())
                val (t, w) = now() to wall()
                d.writeInt(KEPT_FORMAT)
                d.writeInt(following.size)
                for (f in following.values) {
                    d.writeUTF(f.sid)
                    d.writeUTF(f.service)
                    d.write(f.caller.address)
                    d.writeShort(f.to.port)
                    d.writeUTF(f.path)
                    d.writeLong(w + (f.until - t)) // Its end on the clock, as the device's own time starts anew with it
                    d.writeLong(f.seq)
                }
                d.flush()
            }
            if (!fresh.renameTo(file)) throw IOException("rename")
        } catch (_: IOException) {
            fresh.delete() // The file as it was: read back, its followings told, and those gone found out at renewal
        }
    }

    /** Followings whose time is up go. Under this. */
    private fun prune() {
        val t = now()
        following.values.removeAll { t >= it.until }
    }

    private fun status(line: String) = Answered("HTTP/1.1 $line\r\nCONTENT-LENGTH: 0\r\nConnection: close\r\n\r\n")

    private fun granted(sid: String, timeout: Int) = Answered(
        "HTTP/1.1 200 OK\r\nSID: $sid\r\nTIMEOUT: Second-$timeout\r\nSERVER: Android UPnP/1.0 SoPlay/${BuildConfig.VERSION_NAME}\r\n" +
            "CONTENT-LENGTH: 0\r\nConnection: close\r\n\r\n",
    )
}
