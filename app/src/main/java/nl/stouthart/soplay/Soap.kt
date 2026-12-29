package nl.stouthart.soplay

import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

const val PORT = 1400 // A Sonos speaker's, so its controllers find the same addresses here.

/** The kind a description and a command's answer are sent as. */
const val XML = "text/xml; charset=\"utf-8\""

private const val MAX_HEAD = 16 * 1024
private const val MAX_BODY = 256 * 1024
private const val MAX_COMMANDS = 32 // At a time: a controller asks half a dozen things at once, per page that shows the room
private const val CALLER_COMMANDS = 8 // Of those, one caller's: a busy or hostile device leaves the others room

/** Commands under way per caller, [most] each at a time. */
internal class Callers(private val most: Int) {
    private val busy = HashMap<String, Int>()

    /** One of [caller]'s, if it has one left. */
    @Synchronized
    fun take(caller: String): Boolean {
        val n = busy[caller] ?: 0
        if (n >= most) return false
        busy[caller] = n + 1
        return true
    }

    @Synchronized
    fun give(caller: String) {
        val n = (busy[caller] ?: 1) - 1
        if (n > 0) busy[caller] = n else busy.remove(caller)
    }
}
private const val COMMAND_SECONDS = 10L // For one command, from its first byte to its answer

/**
 * One command: the service and action it names, and the body its arguments are read from. [local]: this device's
 * address as the caller reached it.
 */
class Call(val service: String, val action: String, private val body: String, val local: String = "") {
    /** The argument's text, unescaped; null when the command has none by that name. */
    fun arg(name: String): String? {
        val from = body.indexOf("<$name>").takeIf { it >= 0 } ?: return if ("<$name/>" in body) "" else null
        val to = body.indexOf("</$name>", from).takeIf { it >= 0 } ?: return null
        return unescape(body.substring(from + name.length + 2, to))
    }
}

/** A command's answer: its values in order, or a UPnP error code. */
class Reply private constructor(val values: List<Pair<String, String>>, val error: Int) {
    companion object {
        fun ok(vararg values: Pair<String, String>) = Reply(values.asList(), 0)

        fun error(code: Int) = Reply(emptyList(), code)
    }
}

/**
 * [s] as XML's text: its five named characters escaped, and the characters XML hasn't left out, as a control character
 * in a song's tag or a controller's &#1;: a reader refuses the whole answer for one.
 */
fun escape(s: String) = buildString(s.length + 16) {
    for (c in s) when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&apos;")
        else -> if (c in ' '..'\uFFFD' || c == '\t' || c == '\n' || c == '\r') append(c)
    }
}

/** XML's five named characters and its numbered ones, as &#34; and &#x22;, which some controllers send for quotes. */
fun unescape(s: String): String {
    if ('&' !in s) return s
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        var end = i + 1
        if (c == '&') {
            while (end <= i + 10 && end < s.length && s[end] != ';' && s[end] != '&') end++
            if (end >= s.length || s[end] != ';') end = -1
        }
        val name = if (end in i + 2..i + 10) s.substring(i + 1, end) else ""
        val char: Int? = when {
            name == "lt" -> '<'.code
            name == "gt" -> '>'.code
            name == "quot" -> '"'.code
            name == "apos" -> '\''.code
            name == "amp" -> '&'.code
            name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)
            name.startsWith("#") -> name.substring(1).toIntOrNull()
            else -> null
        }
        if (char != null && char != 0 && Character.isValidCodePoint(char)) { // No NUL: it would cut a C string short
            out.appendCodePoint(char)
            i = end + 1
        } else {
            out.append(c)
            i++
        }
    }
    return out.toString()
}

/** 83000 as "0:01:23", as a speaker tells a time. */
fun clock(ms: Long): String {
    val s = ms / 1000
    return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) // Plain digits in any language
}

/** "0:01:23", "1:23" or "83" as milliseconds; null for anything else. */
fun millis(clock: String): Long? {
    val parts = clock.trim().split(':')
    if (parts.size > 3 || parts.any { it.isEmpty() || it.length > 6 || !it.all(Char::isDigit) }) return null
    return parts.fold(0L) { total, part -> total * 60 + part.toLong() } * 1000
}

/**
 * The http or https address behind what a controller sends: itself, or a radio address
 * (x-rincon-mp3radio://host/…, aac://https://host/…). Null for anything else, such as a file share.
 */
fun streamUrl(uri: String): String? {
    for (scheme in arrayOf("x-rincon-mp3radio://", "aac://")) {
        if (!uri.startsWith(scheme)) continue
        val rest = uri.substring(scheme.length)
        return (if (rest.startsWith("http://") || rest.startsWith("https://")) rest else "http://$rest").takeUnless(::loopback)
    }
    return uri.takeIf { (it.startsWith("http://") || it.startsWith("https://")) && !loopback(it) }
}

/** Set by tests alone, whose own servers run on the computer itself; never in the app. */
@Volatile
internal var hereAllowed = false

/**
 * An address that names this device itself: refused at once, so a controller hears it can't be played. Only the plain
 * names; what an address leads to, by any name or number, is checked as it is fetched ([here]).
 */
fun loopback(url: String): Boolean {
    if (hereAllowed) return false
    val host = try {
        java.net.URL(url).host
    } catch (e: java.net.MalformedURLException) {
        return true // Not one to fetch at all
    }.lowercase().removePrefix("[").removeSuffix("]").removeSuffix(".")
    return host.isEmpty() || host == "localhost" || host.endsWith(".localhost") || host == "::1" || host == "0.0.0.0" ||
        (host.startsWith("127.") && host.all { it in '0'..'9' || it == '.' })
}

private val LOCAL_TRACK = Regex("""content://media/external/audio/media/\d+""")

/** The number in Android's index of the file [uri] names as the library names one; null for anything else. */
fun trackId(uri: String): Long? = if (LOCAL_TRACK.matches(uri)) uri.substringAfterLast('/').toLongOrNull() else null

/** Whether [uri] is a file of this device's own library, as the library names one: by its number in Android's index. */
fun localTrack(uri: String) = trackId(uri) != null

private val DECK_SERVICE = Regex("""^https?://[^/?#]+/file\?(?:[^#]*&)?u=x-sonos-http%3A""", RegexOption.IGNORE_CASE)

/** Whether [url] is SoDeck's address for a music service's track, as Qobuz's (/file?u=x-sonos-http:…): it takes a quality. */
fun deckService(url: String) = DECK_SERVICE.containsMatchIn(url)

/** What the player opens for [uri]: the address [streamUrl] finds behind it, or a library file's own. Null: neither. */
fun playable(uri: String): String? = streamUrl(uri) ?: uri.takeIf(::localTrack)

// Plain-text fields, also with attributes such as a cover's dlna:profileID or a title's xml:lang.
// Possessive repeats bound the stack; excluding '<' keeps incomplete tags from rescanning the remaining document.
private val DIDL_TEXT = Regex("""<([\w:.-]++)(?:\s(?:[^'"><]++|"[^"<]*+"|'[^'<]*+')*+)?>([^<]*+)</\1\s*+>""")

/** The text of [tag] in a track's description (DIDL-Lite), as <dc:title>; null when it has none or an empty one. */
fun didl(meta: String, tag: String): String? {
    val field = DIDL_TEXT.findAll(meta).firstOrNull { it.groupValues[1] == tag } ?: return null
    return unescape(field.groupValues[2]).takeIf { it.isNotBlank() }
}

/** The address of the cover the track's description points to, where it is a web address; null where it isn't. */
fun didlCover(meta: String): String? =
    didl(meta, "upnp:albumArtURI")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

private val DIDL_DURATION = Regex("""<res\s[^<>]*?\bduration="([^"<]*)"""")

/** The track's length as its description says it, "0:03:45" or "0:03:45.000", in ms; 0 where it doesn't. */
fun didlDuration(meta: String): Long = DIDL_DURATION.find(meta)?.let { millis(it.groupValues[1].substringBefore('.')) } ?: 0

private val DIDL_BITRATE = Regex("""<res\s[^<>]*?\bbitrate="(\d{1,9})"""")

/** The track's bit rate as its description says it, which counts bytes a second, in kbit/s; 0 where it doesn't. */
fun didlKbps(meta: String): Int = DIDL_BITRATE.find(meta)?.let { (it.groupValues[1].toInt() * 8L + 500) / 1000 }?.toInt() ?: 0

private val DIDL_MIME = Regex("""<res\s[^<>]*?\bprotocolInfo="[^"<:]*:[^"<:]*:([^"<:;]*)""")
private val DIDL_RATE = Regex("""<res\s[^<>]*?\bsampleFrequency="(\d{1,9})"""")
private val DIDL_BITS = Regex("""<res\s[^<>]*?\bbitsPerSample="(\d{1,3})"""")

/** The track's type as its description names it, as "audio/flac"; "" where it doesn't. */
fun didlMime(meta: String): String = DIDL_MIME.find(meta)?.groupValues?.get(1)?.lowercase().orEmpty()

/** The track's sample rate in Hz, and its bit depth, as its description says them; 0 where it doesn't. */
fun didlRate(meta: String): Int = DIDL_RATE.find(meta)?.groupValues?.get(1)?.toInt() ?: 0

fun didlBits(meta: String): Int = DIDL_BITS.find(meta)?.groupValues?.get(1)?.toInt() ?: 0

/** "FLAC" for audio/flac: the name people know a format by. */
fun codecName(mime: String) = when (mime) {
    "audio/mpeg" -> "MP3"
    "audio/mp4a-latm", "audio/aac-adts" -> "AAC"
    "audio/mp4" -> "M4A"
    "audio/raw" -> "PCM"
    else -> mime.substringAfter('/').removePrefix("x-").uppercase()
}

/** "WAV" for a parser named android.media.mediaparser.WavParser: the kind of file plain samples came in. */
fun containerName(parser: String) = parser.substringAfterLast('.').removeSuffix("Parser").uppercase()

/** The answer as a speaker words it: controllers match these texts to the letter. */
fun envelope(call: Call, reply: Reply): String {
    val head = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
        "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
    if (reply.error != 0) {
        return head + "<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>" +
            "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>${reply.error}</errorCode></UPnPError>" +
            "</detail></s:Fault></s:Body></s:Envelope>"
    }
    return buildString {
        append(head).append("<u:").append(call.action).append("Response xmlns:u=\"urn:schemas-upnp-org:service:")
            .append(call.service).append(":1\">")
        for ((name, value) in reply.values) append('<').append(name).append('>').append(escape(value)).append("</").append(name).append('>')
        append("</u:").append(call.action).append("Response></s:Body></s:Envelope>")
    }
}

/**
 * The command in a request: POST /…/<Service>/Control with a SOAPACTION header naming the service and the action.
 * Null for anything else.
 */
fun callOf(method: String, path: String, soapAction: String?, body: String, local: String = ""): Call? {
    if (method != "POST" || !path.endsWith("/Control")) return null
    val named = soapAction?.trim()?.trim('"') ?: return null
    val action = named.substringAfter('#', "")
    val service = named.substringBefore('#').removeSuffix(":1").substringAfterLast(':')
    if (action.isEmpty() || !action.all(Char::isLetterOrDigit) || service != path.removeSuffix("/Control").substringAfterLast('/')) return null
    return Call(service, action, body, local)
}

/** What a plain GET is answered with: the bytes and their kind, as text/xml or image/jpeg. */
class Document(val bytes: ByteArray, val type: String)

private val IPV4_HOST = Regex("""\d{1,3}(\.\d{1,3}){3}(:\d+)?""")
private val LOCAL_HOST = Regex("""[a-z0-9-]+(\.[a-z0-9-]+)*\.local(:\d+)?""", RegexOption.IGNORE_CASE)

/**
 * Whether a request's Host is an address, an IPv6 one in brackets, or a name of the local network's own (mDNS), as
 * phone.local: a web page that has a name of its own point at this device (DNS rebinding) sends that name, and no
 * name of the internet ends in .local. None at all comes from no browser.
 */
internal fun addressed(host: String?) =
    host.isNullOrEmpty() || host.startsWith("[") || IPV4_HOST.matches(host) || LOCAL_HOST.matches(host)

/**
 * Answers commands on [PORT], one connection each, from the local network's other devices only ([outside]) and not to
 * this device's addresses that are [shut], [MAX_COMMANDS] at a time ([CALLER_COMMANDS] of one caller's) and each within
 * [COMMAND_SECONDS]: a caller past either is hung up on, as is one that asks for this device by a name of the
 * internet's ([addressed]). And a plain GET for a document ([page]: what a path has, or null), and a controller's
 * following of the room's [events]: those are told as the room comes up, and as it goes.
 */
class Server(
    private val shut: (InetAddress) -> Boolean,
    private val page: (String) -> Document?,
    private val events: Events,
    private val handle: (Call) -> Reply,
) {
    private var binding: Binding? = null

    private class Binding(val socket: ServerSocket) {
        val clients = ConcurrentHashMap.newKeySet<Socket>()
        val callers = Callers(CALLER_COMMANDS)
        val commands = ThreadPoolExecutor(
            0, MAX_COMMANDS, 30, TimeUnit.SECONDS, SynchronousQueue(), // A thread a command, let go when idle
            { work -> Thread(work, "command") },
        )
        val deadlines = ScheduledThreadPoolExecutor(1) { work -> Thread(work, "command deadline") }
            .apply { removeOnCancelPolicy = true }
    }

    /** False when the port is taken. */
    fun start(): Boolean {
        if (binding != null) return true
        val s = try {
            ServerSocket(PORT)
        } catch (e: Exception) {
            Log.w(TAG, "port $PORT", e)
            return false
        }
        val b = Binding(s)
        binding = b
        Thread({
            while (!s.isClosed) {
                val client = try {
                    s.accept()
                } catch (e: IOException) {
                    if (!s.isClosed) Log.w(TAG, "accept command", e)
                    break
                }
                val caller = client.inetAddress.hostAddress.orEmpty()
                if (!outside(client.inetAddress, client.localAddress) || shut(client.localAddress) || !b.callers.take(caller)) {
                    client.close()
                    continue
                }
                b.clients.add(client)
                try {
                    b.commands.execute {
                        try {
                            val deadline = b.deadlines.schedule({ client.close() }, COMMAND_SECONDS, TimeUnit.SECONDS)
                            try {
                                serve(client)
                            } finally {
                                deadline.cancel(false)
                            }
                        } catch (_: RejectedExecutionException) {
                            client.close() // stop() has shut down the deadline timer.
                        } finally {
                            b.clients.remove(client)
                            b.callers.give(caller)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    b.clients.remove(client)
                    b.callers.give(caller)
                    client.close() // All command slots are in use, or the server is stopping.
                }
            }
        }, "server").start()
        events.open = true
        events.tell()
        return true
    }

    fun stop() {
        val b = binding ?: return
        binding = null
        events.tell() // Its controllers read the room, and find it gone
        events.open = false
        b.socket.close()
        b.commands.shutdown()
        for (client in b.clients) client.close()
        b.deadlines.shutdownNow()
    }

    private fun serve(client: Socket) {
        try {
            client.use {
                it.soTimeout = 5000
                val input = BufferedInputStream(it.getInputStream())
                val head = head(input) ?: return
                val lines = head.split("\r\n")
                val request = lines[0].split(' ')
                if (request.size != 3) return
                val headers = lines.drop(1).associate { l -> l.substringBefore(':').trim().lowercase() to l.substringAfter(':', "").trim() }
                if (!addressed(headers["host"])) return
                val length = headers["content-length"]?.let { value -> value.toIntOrNull() ?: return } ?: 0
                if (length !in 0..MAX_BODY) return
                val bytes = input.readNBytes(length)
                if (bytes.size != length) return
                val out = it.getOutputStream()
                if (request[0] == "SUBSCRIBE" || request[0] == "UNSUBSCRIBE") {
                    val answered = events.answer(request[0], request[1], headers, it.inetAddress)
                    out.write(answered.text.toByteArray(Charsets.ISO_8859_1))
                    out.flush()
                    answered.greet?.let(events::greet)
                    return
                }
                val body = String(bytes, Charsets.UTF_8)
                val call = callOf(request[0], request[1], headers["soapaction"], body, it.localAddress.hostAddress.orEmpty())
                if (call == null) {
                    val found = if (request[0] == "GET") page(request[1]) else null
                    val status = if (found == null) "404 Not Found" else "200 OK"
                    out.write(
                        ("HTTP/1.1 $status\r\nCONTENT-LENGTH: ${found?.bytes?.size ?: 0}\r\nCONTENT-TYPE: ${found?.type ?: XML}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(),
                    )
                    if (found != null) out.write(found.bytes)
                    out.flush()
                    return
                }
                val reply = try {
                    handle(call)
                } catch (e: Exception) {
                    Log.w(TAG, call.action, e)
                    Reply.error(501) // Action failed
                }
                val text = envelope(call, reply).toByteArray()
                val status = if (reply.error == 0) "200 OK" else "500 Internal Server Error"
                out.write(
                    ("HTTP/1.1 $status\r\nCONTENT-LENGTH: ${text.size}\r\nCONTENT-TYPE: $XML\r\n" +
                        "EXT:\r\nServer: Android UPnP/1.0 SoPlay/${BuildConfig.VERSION_NAME}\r\nConnection: close\r\n\r\n").toByteArray(),
                )
                out.write(text)
                out.flush()
            }
        } catch (e: Throwable) { // A caller that hung up or sent half a request; or no memory left for its answer.
            Log.w(TAG, "command", e)
        }
    }

    /** The request line and headers, up to the blank line; null when there is none within [MAX_HEAD]. */
    private fun head(input: InputStream): String? {
        val bytes = ByteArray(MAX_HEAD)
        var n = 0
        while (n < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            bytes[n++] = b.toByte()
            if (n >= 4 && bytes[n - 1] == '\n'.code.toByte() && bytes[n - 2] == '\r'.code.toByte() &&
                bytes[n - 3] == '\n'.code.toByte() && bytes[n - 4] == '\r'.code.toByte()
            ) {
                return String(bytes, 0, n - 4, Charsets.ISO_8859_1)
            }
        }
        return null
    }
}

/**
 * Whether a caller at [remote], reaching this device at [local], is another device of the local network: a private
 * address that isn't one of this device's own, of any of its networks. An app on this device, by loopback or by an
 * address of the device's own (which it then calls from, or binds to), is refused: it would read the queue and the
 * library's covers without asking for the music. Where the device's addresses can't be read, no one is let in.
 */
internal fun outside(remote: InetAddress, local: InetAddress, owned: (InetAddress) -> Boolean = ::ownAddress) =
    (remote.isSiteLocalAddress || remote.isLinkLocalAddress) && remote != local && !owned(remote)

internal fun ownAddress(address: InetAddress) = try {
    NetworkInterface.getByInetAddress(address) != null
} catch (e: SocketException) {
    Log.w(TAG, "checking a local address", e)
    true // Don't admit a connection where the local addresses couldn't be checked.
}
