package nl.stouthart.soplay

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaParser
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MalformedURLException
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

const val TAG = "SoPlay"

private const val KEPT_FILE = "queue" // In the app's own files: what was set to play, and the queue (Player.write)
private const val KEPT_FORMAT = 4 // That file: this number first, so another make of it is told apart; 1 had no place in a
// track, 2 no draw, 3 no number its place's file goes by
private const val SKIP_BEFORE_SEEK_BLOCKS = 40
private const val SKIP_BEFORE_SEEK_MS = 400.0 // The first of a track read and dropped before it is sought to a kept place
private const val CLEARED_MS = 300L // From a clear to the app's word of it, where nothing plays by then
private const val RESUME_MIN_MS = 3000L // A place nearer the start than this isn't kept: the track starts over
private const val RESTART_S = 5 // Past this, Previous goes back to the track's start, as SoDeck's does
private const val KEEP_AFTER_MS = 1000L // A change is written this long after it, with those that came meanwhile
private const val SPARE_MS = 2000L // A stopped track's direct output is held this long for the next one (Spare)
private const val PLACE_FILE = "place" // Beside the queue's file: where it is, alone (Queue.keepPlace)
private const val PLACE_EVERY_MS = 5000L // That is written this often while a track plays: the most a sudden end loses
private const val LONG_MS = 15 * 60_000L // A track this long, as a podcast's episode, keeps its place (Places)
private const val NEAR_END_MS = 30_000L // Left this close to its end, it has been heard: it starts over
private const val REVIVES = 3 // A track's stream that Android lets go of is opened anew this often at most (revive)
private const val MAX_SAMPLE = 16 shl 20 // A sample of the track larger than this is no audio: a file made to break it
private const val RATE_EVERY_MS = 5000L // While a track plays, the output's rate is looked at this often (rateDue)

/** Whether the output's rate is to be looked at again, at [now], last looked at [at]: every RATE_EVERY_MS. */
internal fun rateDue(now: Long, at: Long) = now - at >= RATE_EVERY_MS

/**
 * What plays: the source's format, the rate the output behind it runs at (0: unknown), and whether that is the
 * direct output with the track on it as it is: bit-perfect (untouched).
 */
class Playing(val codec: String, val rate: Int, val bits: Int, val channels: Int, val outputRate: Int, val direct: Boolean)

/** Part of the queue as DIDL-Lite, how many tracks that is, the queue's size, and its version. */
class QueuePage(val didl: String, val returned: Int, val total: Int, val version: Int)
internal data class QueueAdd(val first: Int, val total: Int, val version: Int)

enum class PlayState(val upnp: String) {
    STOPPED("STOPPED"),
    LOADING("TRANSITIONING"),
    PLAYING("PLAYING"),
    PAUSED("PAUSED_PLAYBACK"),
}

/** Sonos's name for shuffle and repeat ("", "all" or "one") together. */
fun playMode(shuffle: Boolean, repeat: String) = when {
    shuffle && repeat == "all" -> "SHUFFLE"
    shuffle && repeat == "one" -> "SHUFFLE_REPEAT_ONE"
    shuffle -> "SHUFFLE_NOREPEAT"
    repeat == "all" -> "REPEAT_ALL"
    repeat == "one" -> "REPEAT_ONE"
    else -> "NORMAL"
}

/**
 * Plays what the screen or a controller set: one address, as a station's, or the queue ([queueUri]), whose tracks
 * follow each other by themselves. A track is a file of this device's library, read where it is, or one on the
 * network, fetched here; either is cut into samples by Android's parser, which leaves them as they are in
 * the file; Android's decoders turn them into sound, and that goes to the output unchanged, at the track's rate and
 * in its depth: 16-bit as it is, deeper as packed 24-bit.
 */
class Player(private val context: Context, id: String, private val tell: (Long) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private var worker: Worker? = null

    @Volatile
    private var lastStream: ResyncStream? = null
    private val queue = Queue() // Under lock
    private val places = Places(context) // Where the long tracks were left
    private val spare = Spare { close -> keeper.schedule(close, SPARE_MS, TimeUnit.MILLISECONDS) }

    // The commands that change what plays run one at a time, in the order they came. A controller's, a headset's key
    // and the screen's button each come on a thread of their own, and most are two steps, a stop and a start, which
    // must not mix with another command's. What only asks, as for the position, doesn't wait for a turn.
    @Volatile
    private var turnThread: Thread? = null
    private val turns = Executors.newSingleThreadExecutor { work -> Thread(work, "turn").also { turnThread = it } }

    /**
     * [what] in its turn, and what it made. Inside a turn, at once: so a command of several steps, as one that reads
     * where the queue is and then adds to it, takes one turn for all.
     */
    fun <T> inTurn(what: () -> T): T {
        if (Thread.currentThread() === turnThread) return what()
        return try {
            turns.submit(Callable { what() }).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** [what] in its turn, without waiting for it: for the screen's thread, which may not wait. */
    fun soon(what: () -> Unit) = turns.execute {
        try {
            what()
        } catch (e: RuntimeException) {
            Log.w(TAG, "command", e)
        }
    }

    /**
     * Queues a pause where the sound moves to another output: Android warns it may go to the speaker, or a device came
     * that it goes to (PlayerService.newOutput).
     */
    fun outputMoves() = soon { pauseNow() }

    // What is set to play and the queue are kept in a file of the app's own, so they are there again the next time the
    // app starts, as a speaker has its queue after a power cut: the tracks, the place of the one that played, shuffle
    // and repeat, and where in that track it was, as it stood at a pause or a stop. Where Android's backup doesn't
    // look: the addresses are the home's own, some of them signed. Written a moment after a change of any of those
    // (keep), on a thread of their own, off those that play and answer, so a queue that fills in many steps is written
    // once.
    //
    // The place in the track has a small file of its own too, written with the queue's and every few seconds while a
    // track plays: the app can end without a word, as when it is installed anew or the device restarts, and the next
    // Play then starts where the music was, not where the track began. The queue's file is too large to write so often.
    private val kept = File(context.noBackupFilesDir, KEPT_FILE)
    private val placed = File(context.noBackupFilesDir, PLACE_FILE)
    private val keeper = Executors.newSingleThreadScheduledExecutor { work -> Thread(work, "keep") }
    private val unkept = AtomicBoolean() // A change waits to be written

    // Where in the track it was, for the first Play after the app started or was swiped away: the track's address and
    // the time in it. Empty: none, the track starts at its beginning. Under lock; taken by that Play, or dropped by a Stop, a jump
    // or another thing to play (halt).
    private var restUri = ""
    private var restMs = 0L

    /** Tells the app of a change: at once, but not that nothing plays just after a clear. A controller that plays
     * something else empties the queue first, and the screen and the media controls would go and come back. */
    private fun changed() = tell(if (state == PlayState.STOPPED) clearedAt + CLEARED_MS - SystemClock.elapsedRealtime() else 0)

    @Volatile
    private var clearedAt = -CLEARED_MS

    /** What is set to play, or the queue, changed: written a moment from now, with what changes meanwhile. */
    private fun keep() {
        if (!unkept.getAndSet(true)) keeper.schedule({ write() }, KEEP_AFTER_MS, TimeUnit.MILLISECONDS)
    }

    // What the queue's file holds, as last written: the queue's stamp, what was set to play, and its number, which the
    // place's file is written with, so a place is only ever read with the queue it was in. On the keeper's thread.
    private var keptStamp = -1
    private var keptSet = "" to ""
    private var keptNumber = 0L

    /** The queue, or what is set to play, isn't the one on the storage: a place in it waits for its write. Under lock. */
    private fun unwritten() = queue.stamp != keptStamp || (transport to transportMeta) != keptSet

    /** What [write] writes of the queue: taken under the lock, written after it. */
    private class Whole(val stamp: Int, val set: Pair<String, String>, val tracks: (DataOutputStream) -> Unit)

    private fun write() {
        if (!unkept.getAndSet(false)) return
        // Taken as it stands under the lock, and written after it: a queue of thousands takes milliseconds to write.
        // The queue's file only where the tracks, their order or what is set to play changed: a track's end, a pause,
        // a seek or repeat change only the place's file, which a queue of thousands would take megabytes to write.
        val (whole, where) = synchronized(lock) {
            val whole = if (unwritten()) Whole(queue.stamp, transport to transportMeta, queue.saving()) else null
            whole to place(if (whole == null) keptNumber else keptNumber + 1)
        }
        if (whole != null) try {
            val fresh = File(kept.path + ".new") // Whole, and on the storage itself, before it takes the name
            FileOutputStream(fresh).use { file ->
                val out = DataOutputStream(file.buffered(1 shl 16))
                out.writeInt(KEPT_FORMAT)
                out.writeLong(where.number)
                Queue.put(out, whole.set.first)
                Queue.put(out, whole.set.second)
                whole.tracks(out)
                Queue.put(out, where.uri)
                out.writeLong(where.ms)
                out.flush()
                file.fd.sync() // Else a sudden end of the device soon after can leave the name on an empty file
            }
            if (!fresh.renameTo(kept)) throw IOException("rename")
            keptStamp = whole.stamp
            keptSet = whole.set
            keptNumber = where.number
        } catch (e: IOException) {
            Log.w(TAG, "queue not kept", e)
            return // Its place would be read with the queue before: both go at the next change
        }
        keepPlace(where)
    }

    /** Writes [where] it is to the place's own file, which is the one read at the start. */
    private fun keepPlace(where: Place) {
        try {
            Queue.keepPlace(placed, where)
        } catch (e: IOException) {
            Log.w(TAG, "place not kept", e)
        }
    }

    /** While a track plays: where it is, written every few seconds, for a start after an end without a word. */
    private fun keepPlaying() {
        try {
            val where = synchronized(lock) {
                if (state != PlayState.PLAYING) return
                val where = place(keptNumber) // The settings aside (leave): the next start keeps it from this
                if (unwritten()) return // Not of the queue on the storage: it goes with that one's write, due
                where
            }
            keepPlace(where)
        } catch (e: RuntimeException) { // The next one still runs
            Log.w(TAG, "place", e)
        }
    }

    /**
     * Where it is, to be kept: the track's address and the time in it, its place in the queue, and repeat. While a
     * track plays or is paused, where it is now; with nothing playing, what the file said at the start, if no Play has
     * taken it yet. To be written, with [number], that of the queue's file it goes with. Under lock.
     */
    private fun place(number: Long = 0): Place {
        val w = worker ?: return Place(restUri, restMs, queue.index, queue.repeat, number)
        return Place(uri, w.positionMs(), queue.index, queue.repeat, number)
    }

    /** Notes where the track is left, for its next start (Places); under lock with the track and its length. */
    private fun leave(where: Place) {
        // The length its description tells goes first: it is the one of the track that is set.
        if (where.uri == uri && localTrack(uri)) places.leave(uri, where.ms, didlDuration(meta).takeIf { it > 0 } ?: durationMs)
    }

    /** What was kept, at the start; nothing where there is no file, or one that isn't what write wrote. */
    private fun restore() {
        try {
            DataInputStream(kept.inputStream().buffered()).use { src ->
                val format = src.readInt()
                if (format !in 1..KEPT_FORMAT) Queue.bad()
                val number = if (format >= 4) src.readLong() else 0L
                val set = Queue.text(src) to Queue.text(src)
                synchronized(lock) {
                    queue.load(src, drawn = format >= 3)
                    transport = set.first
                    transportMeta = set.second
                    if (format == KEPT_FORMAT) { // Else written anew at the first change, as this make writes it
                        keptStamp = queue.stamp
                        keptSet = set
                        keptNumber = number
                    }
                    // The place's own file is the later one, where it goes with this one: it is written after it, at
                    // every change, and while a track plays. One of another queue isn't, as where the device ended
                    // between the two writes, or this one's failed: this one's own place then.
                    val kept = if (format == 1) null else try {
                        Queue.keptPlace(placed).takeIf { it.number == number }
                    } catch (e: IOException) {
                        null
                    } ?: Place(Queue.text(src), src.readLong())
                    if (kept?.repeat != null) queue.resume(kept.index, kept.repeat)
                    sync()
                    // Only for the track that is still the one it was kept for.
                    if (kept != null && kept.uri.isNotEmpty() && kept.uri == uri && kept.ms >= RESUME_MIN_MS) {
                        restUri = kept.uri
                        restMs = kept.ms
                        Log.w(TAG, "kept place: ${kept.ms} ms in track $track")
                    }
                }
            }
        } catch (e: FileNotFoundException) { // The first start, or nothing was ever queued.
        } catch (e: IOException) {
            Log.w(TAG, "queue not read", e)
        }
    }

    /** The address a controller sets to play the queue, as a Sonos speaker's own. */
    val queueUri = "x-rincon-queue:$id#0"

    /** What was set to play: "", [queueUri], or an address, with its description (DIDL-Lite) kept to hand back. */
    @Volatile
    var transport = ""
        private set

    @Volatile
    var transportMeta = ""
        private set

    /** The track that plays or would: the queue's current one, or the address itself. Its place; 0 for none. */
    @Volatile
    var uri = ""
        private set

    @Volatile
    var meta = ""
        private set

    @Volatile
    var track = 0
        private set

    @Volatile
    var tracks = 0
        private set

    @Volatile
    var state = PlayState.STOPPED
        private set

    @Volatile
    var playing: Playing? = null
        private set

    @Volatile
    var durationMs = 0L
        private set

    /**
     * The track's cover, small: a library file's own, as Android has it, or what a track's description
     * (upnp:albumArtURI) points to, fetched by the app as the track is. Null while it comes, and where the track has
     * none. [artUrl] is the address it is for; under lock.
     */
    @Volatile
    var art: Bitmap? = null
        private set

    /** The cover small, for the notification: a picture of 128 pixels where the media controls get the whole one. */
    @Volatile
    var artSmall: Bitmap? = null
        private set
    private var artUrl: String? = null
    private val covers = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        // In the background: the picture's work doesn't compete with the track that starts beside it.
        { work -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "cover").apply { isDaemon = true } },
    )

    /** The times the output ran out of what it was handed, in the track that plays: from its first sample. */
    @Volatile
    var underruns = 0
        private set

    /**
     * Why the last track couldn't be played, as far as the error told ([Failure.Kind.UNKNOWN] where it didn't); null
     * while it can.
     */
    @Volatile
    var failure: Failure? = null
        private set

    /** The last track couldn't be played. */
    val failed get() = failure != null

    val queued get() = transport == queueUri

    /** Where the track is; stopped, where the next Play starts it, when a place is kept for it. */
    val positionMs get() = synchronized(lock) { worker?.positionMs() ?: if (restUri == uri) restMs else places.get(uri) }

    /** The track's length: as the player found it while the track is loaded, else as its description says; 0 for none. */
    fun lengthMs() = synchronized(lock) { durationMs.takeIf { it > 0 } ?: didlDuration(meta) }

    // A call or a sound for a moment: pause, and stay paused. Another app that plays on: pause and let go of the
    // output, keeping the place (rest), as a device may have a single direct output and that app's sound needs it;
    // Play goes on from there. Each grant has a request of its own: a loss that comes late, after a Play took the
    // audio again, is one of a request given up, and passes. Under lock.
    private var focus: AudioFocusRequest? = null

    /** Asks Android for the audio; false where it refuses. Under lock. */
    private fun requestFocus(): Boolean {
        abandonFocus()
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(MUSIC)
            .setOnAudioFocusChangeListener { change -> // On the screen's thread: not to wait there
                if (change < 0) soon {
                    if (synchronized(lock) { focus !== request }) return@soon
                    if (change == AudioManager.AUDIOFOCUS_LOSS) restNow(PlayState.PAUSED) else pauseNow()
                }
            }
            .build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            audio.abandonAudioFocusRequest(request) // Refused, its listener stays with Android until given up
            return false
        }
        focus = request
        return true
    }

    /** Gives the audio back. Under lock. */
    private fun abandonFocus() {
        focus?.let(audio::abandonAudioFocusRequest)
        focus = null
    }

    /** The track fields, from the queue or the address; under lock. */
    private fun sync() {
        if (queued) {
            val c = queue.current
            uri = c?.uri.orEmpty()
            meta = c?.meta.orEmpty()
            track = queue.index
            tracks = queue.size
        } else {
            uri = transport
            meta = transportMeta
            track = if (transport.isEmpty()) 0 else 1
            tracks = track
        }
        fetchCover()
    }

    /** The cover of the track [meta] describes, when it is another than the one held: fetched on a thread of its own. */
    private fun fetchCover() {
        val own = localTrack(uri)
        val url = if (own) uri else didlCover(meta)
        if (url == artUrl) return
        artUrl = url
        if (!own) { // The device's own is there in a moment: until then the one before stays, mostly the same album's
            art = null
            artSmall = null
        }
        covers.queue.clear() // Only the current request may wait behind the one already running.
        if (url == null) return
        covers.execute {
            if (synchronized(lock) { artUrl != url }) return@execute
            val picture = if (own) localCover(context, url, COVER_SIDE) else cover(url) { synchronized(lock) { artUrl == url } }
            val small = picture?.let(::thumbnail)
            val current = synchronized(lock) { (artUrl == url).also { if (it) { art = picture; artSmall = small } } }
            if (current && (own || picture != null)) changed()
        }
    }

    fun set(uri: String, meta: String) = inTurn { setNow(uri, meta) }

    private fun setNow(uri: String, meta: String) {
        halt()
        synchronized(lock) {
            transport = uri
            // The queue's has none, as a speaker's: its tracks have theirs. An address keeps the controller's, which
            // SoDeck reads back for a station.
            transportMeta = if (uri == queueUri) "" else meta
            sync()
        }
        failure = null
        keep()
        changed()
    }

    /** False when there is nothing to play or Android refuses audio focus. */
    fun play(): Boolean = inTurn { playNow() }

    private fun playNow(): Boolean {
        val started = synchronized(lock) {
            val w = worker
            val url = if (w == null) playable(uri) ?: return false else null
            if ((w == null || w.paused) && !requestFocus()) {
                Log.w(TAG, "audio focus not granted")
                failure = Failure(Failure.Kind.AUDIO_BUSY)
                return@synchronized false
            }
            failure = null
            if (w != null) {
                w.goOn()
            } else {
                state = PlayState.LOADING
                // The place kept for this track, once; else where a long one was left.
                val at = if (restUri == uri) restMs else places.get(uri)
                restUri = ""
                restMs = 0
                worker = Worker(checkNotNull(url), at).also { it.start() }
            }
            true
        }
        changed()
        return started
    }

    fun pause() = inTurn { pauseNow() }

    private fun pauseNow() {
        synchronized(lock) { worker?.pause() }
        keep() // Where it paused
        changed()
    }

    /** Reads again what the output runs at, for the screen as it comes to the front; a resume does so itself. */
    fun reread() {
        if (synchronized(lock) { worker }?.reread() == true) changed()
    }

    fun stop() = inTurn { stopNow() }

    private fun stopNow() {
        halt()
        keep() // A stopped track starts over, a long one aside: it goes on from where it was left
        changed()
    }

    /**
     * Ends what plays, and waits until its thread has let go of the output. A direct one stays open a moment for a
     * track that may follow; not for a rest, which keeps the place for the next Play and leaves the player [restAs]:
     * STOPPED as the app closes, PAUSED as another app takes the audio over. False for a rest with nothing loaded.
     */
    private fun halt(restAs: PlayState? = null): Boolean {
        val w = synchronized(lock) {
            if (restAs != null && state == PlayState.STOPPED) return false // A place kept before stays
            // Read with the thread taken off: a track that ends meanwhile can't move the queue on under it.
            val where = place().also(::leave)
            val at = where.uri
            val ms = where.ms
            // What plays next isn't where a kept place was. Paused, the place is kept wherever it is.
            val kept = restAs != null && at == uri && (restAs == PlayState.PAUSED || ms >= RESUME_MIN_MS)
            restUri = if (kept) at else ""
            restMs = if (kept) ms else 0
            worker.also { worker = null }
        }
        w?.quit(hold = restAs == null)
        synchronized(lock) {
            abandonFocus()
            state = restAs ?: PlayState.STOPPED
            playing = null
            if (restAs != PlayState.PAUSED) durationMs = 0 // Paused, its length still bounds a seek
            underruns = 0
        }
        return true
    }

    /**
     * Stops, lets go of the output and keeps the place: the next Play starts the track from where it was. For an app
     * that was closed; it doesn't wait.
     */
    fun rest() = soon { restNow(PlayState.STOPPED) }

    /** Lets go of the output and keeps the place, left [restAs] (see halt). */
    private fun restNow(restAs: PlayState) {
        spare.close() // Nothing follows soon: the output held for a next track goes too
        if (!halt(restAs)) return
        keep()
        changed()
    }

    /**
     * The screen's own: [tracks] in place of the queue, and the one at [place] played. Nothing plays where they are
     * more than the queue takes. It doesn't wait: the tracks' descriptions are made in its turn too, not on the
     * screen's thread, which a long list of songs would hold up.
     */
    fun playList(tracks: List<Track>, place: Int) = soon {
        val items = tracks.map { it.item() }
        halt()
        val fits = synchronized(lock) {
            queue.clear()
            (queue.add(items, 0) != 0).also {
                transport = queueUri
                transportMeta = ""
                queue.jump(place)
                sync()
            }
        }
        failure = null
        keep()
        if (fits) playNow() else changed()
    }

    /** False when nothing is loaded and there is nothing a Play would start. */
    fun seek(ms: Long): Boolean = inTurn { seekNow(ms) }

    /** Relative to the track that is current in this turn, including any pending seek. */
    fun quickSkip(seconds: Int) = soon {
        synchronized(lock) {
            val length = lengthMs()
            if (length > 0) seekNow((positionMs + seconds * 1000L).coerceIn(0, length))
        }
    }

    private fun seekNow(ms: Long): Boolean {
        synchronized(lock) {
            worker?.let { return it.seek(ms) }
            if (playable(uri) == null) return false
            restUri = uri // Stopped: the place the next Play starts from, kept as one over the app's end is
            restMs = ms
        }
        keep()
        changed()
        return true
    }

    /**
     * To another track of the queue: place [place], or with [by] the next (1) or the one before (-1) in play
     * order. It plays at once when a track was playing. False when the queue isn't what plays or has no such track.
     */
    fun jump(place: Int, by: Int = 0): Boolean = inTurn { jumpNow(place, by) }

    private fun jumpNow(place: Int, by: Int): Boolean {
        val active = synchronized(lock) {
            if (!queued || (if (by == 0) place !in 1..queue.size else queue.step(by) == 0)) return false
            worker != null && state != PlayState.PAUSED
        }
        val paused = state == PlayState.PAUSED
        halt() // First: a track that ends meanwhile would move the queue on
        synchronized(lock) {
            if (by == 0) queue.jump(place) else queue.move(by)
            if (paused) state = PlayState.PAUSED // Its media controls stay
            sync()
        }
        keep()
        if (active) playNow() else changed()
        return true
    }

    /** Whether the queue has a track [by] steps on from the one that plays. */
    fun has(by: Int) = synchronized(lock) { queued && queue.step(by) != 0 }

    /** Whether Previous has somewhere to go: a track before, or this one's start. */
    fun hasPrevious() = synchronized(lock) { has(-1) || lengthMs() > 0 }

    /** To the track's start past RESTART_S seconds, or with none before it; else to the one before. */
    fun previous() = soon {
        val start = synchronized(lock) { lengthMs() > 0 && (positionMs / 1000 > RESTART_S || !has(-1)) }
        if (start) seekNow(0) else jumpNow(0, -1)
    }

    /** Adds to the queue at place [at] (0: its end): the place the first one took (0 for more than the queue takes), and
     * the queue's size and version after it, read in the same turn. */
    internal fun add(items: List<Item>, at: Int, next: Boolean = false): QueueAdd = inTurn {
        synchronized(lock) {
            val first = queue.add(items, at, next)
            sync()
            QueueAdd(first, queue.size, queue.version)
        }.also {
            keep()
            changed()
        }
    }

    /**
     * False for a place the queue hasn't got. The track that plays, taken out, makes way for the next, which plays on
     * as a Sonos speaker's does; paused, or the last in play order, it stops there.
     */
    fun remove(place: Int): Boolean = inTurn { removeNow(place) }

    private fun removeNow(place: Int): Boolean {
        val (loaded, goesOn) = synchronized(lock) {
            val loaded = queued && place == queue.index && state != PlayState.STOPPED
            loaded to (loaded && worker != null && state != PlayState.PAUSED && !queue.atLast)
        }
        if (loaded) halt() // First: a track that ends meanwhile would move the queue on
        val removed = synchronized(lock) {
            // Stopped, its place in the track goes with it, not to the same song further on.
            if (queued && state == PlayState.STOPPED && place == queue.index) {
                restUri = ""
                restMs = 0
            }
            queue.remove(place).also { sync() }
        }
        keep()
        if (removed && goesOn) playNow() else changed()
        return removed
    }

    fun clear() = inTurn { clearNow() }

    private fun clearNow() {
        if (queued) halt()
        synchronized(lock) {
            queue.clear()
            sync()
        }
        clearedAt = SystemClock.elapsedRealtime()
        keep()
        changed()
    }

    /** The queue's tracks in their places, as they are now, and its version: for the screen's list of them. */
    val queueTracks get() = synchronized(lock) { queue.all() }
    val queueVersion get() = synchronized(lock) { queue.version }

    /** Shuffle, and repeat ("", "all" or "one"), as the screen's buttons show them. */
    val shuffle get() = synchronized(lock) { queue.shuffle }
    val repeat get() = synchronized(lock) { queue.repeat }

    /**
     * A page of the queue: places [from]+1 on, [count] of them (all for 0), or fewer where long descriptions would
     * make the answer too large (Queue.page).
     */
    fun page(from: Int, count: Int): QueuePage {
        val (render, total, version) = synchronized(lock) { Triple(queue.paging(from, count), queue.size, queue.version) }
        val (text, n) = render()
        return QueuePage(text, n, total, version)
    }

    /** Sonos's names for shuffle and repeat together. */
    var mode: String
        get() = synchronized(lock) { playMode(queue.shuffle, queue.repeat) }
        set(m) = inTurn {
            synchronized(lock) {
                queue.shuffle = m.startsWith("SHUFFLE")
                queue.repeat = when (m) {
                    "REPEAT_ALL", "SHUFFLE" -> "all"
                    "REPEAT_ONE", "SHUFFLE_REPEAT_ONE" -> "one"
                    else -> ""
                }
            }
            keep()
            changed()
        }

    /** A track has played to its end: the address of the one that follows in the queue, or null when none does. */
    private fun following(from: Worker): String? {
        val url = synchronized(lock) {
            if (!queued || worker !== from) return null
            keep() // The place moves: on, or back to the first track
            if (!queue.advance()) return null // Back at its first track; shown once the last one has played out
            durationMs = 0 // The old output may still drain, but its length is not the next track's.
            sync()
            from.betweenTracks(places.get(uri))
            underruns = 0 // The next track starts with none, also while it loads
            playable(uri)
        }
        changed()
        return url
    }

    init {
        restore() // Last: every field above has its start by now
        keeper.scheduleWithFixedDelay(::keepPlaying, PLACE_EVERY_MS, PLACE_EVERY_MS, TimeUnit.MILLISECONDS)
    }

    private inner class Worker(private var url: String, @Volatile private var startAt: Long = 0) : Thread("player") {
        @Volatile
        private var quit = false

        @Volatile
        private var hold = false // Told to quit for a track that may follow: a direct output is held for it

        @Volatile
        var paused = false
            private set

        @Volatile
        private var seekTo = -1L

        @Volatile
        private var seekable = false // The track can be sought in: a resume can then start from where it was heard

        // The output and the clock, changed and read under gate: pause, resume and the position come from elsewhere.
        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") // Java's Object, for wait and notifyAll: Any has neither.
        private val gate = Object()
        private var seeking = false // A seek taken from seekTo is still being handled; under gate
        private var ending = false // The parser has finished; no seek may carry over into the next track.
        private var pendingPositionMs = startAt // Kept until the requested position has playable samples.
        private var out: Output? = null
        private var outRate = 0
        private var rateAt = 0L // When the output's rate was last looked at, as it plays (rateDue)
        private var outBits = 0
        private var outChannels = 0
        private var openedFor: OpenedFor? = null // What out was opened for
        private var exact = false // The track reaches out as it is: on the direct output, bit-perfect (untouched)
        private var baseMs = 0L // Where in the track the output last started from
        private var writtenBytes = 0L
        private val writtenMs: Long
            get() = if (outRate == 0) 0 else writtenBytes * 1000 / (outRate.toLong() * outChannels * (outBits / 8))
        private var ranMs = 0L // Played since, up to the last pause
        private var since = 0L // The uptime playing resumed at; 0 while it doesn't
        private var lagMs = 0L // What the output still held of the track before, when this one followed without a gap
        private var latencyMs = 0L // From a sample handed over to the same sample heard
        @Volatile
        private var startMs = 0L // The time of the track's first sample here: 0, or where a seek landed
        private var underBase = 0 // The output's count as the track's own begins: less what the track had before it
        private var between = false // The track before has ended; this one's first samples aren't here yet

        /** What is heard of what was sent, in ms; under gate. Never ahead of it: the clock runs on in a stall. */
        private fun played(): Long {
            val ran = ranMs + if (since == 0L) 0 else SystemClock.elapsedRealtime() - since
            return (ran - lagMs - latencyMs).coerceIn(0, writtenMs)
        }

        fun positionMs() = synchronized(gate) {
            when {
                pendingPositionMs >= 0 -> pendingPositionMs
                between -> 0
                else -> (baseMs + played()).coerceAtLeast(startMs.coerceAtLeast(0))
            }
        }

        /**
         * Called while the queue moves under Player.lock, so the new track never inherits the old one's time. [at]:
         * where it starts, as a long one that was left; 0 for its beginning.
         */
        fun betweenTracks(at: Long) = synchronized(gate) {
            between = true
            ending = false
            startAt = at
            startSought = false
            pendingPositionMs = if (at > 0) at else -1
        }

        fun pause() {
            synchronized(gate) {
                if (paused || quit) return
                paused = true
                halt()
                this@Player.state = PlayState.PAUSED
            }
        }

        fun goOn() { // Not resume: Thread has a final one, and Android refuses a class that overrides it
            val route = audio.outputRoute() // Asked of Android's audio service before the gate, as the player waits on it
            synchronized(gate) {
                if (!paused || quit) return
                paused = false
                val o = out
                val seekPending = seekTo >= 0 || seeking || pendingPositionMs >= 0
                if (o != null && seekable && !between &&
                    (seekPending || source?.canSeek == true && resync(o, route).ms > 0 && seek(positionMs()))
                ) {
                    // A seek already asked for starts the output when its first playable samples are ready.
                    // The output still holds what was written before the pause, which would play before the silence:
                    // it is dropped, and the track is read again from where it was heard, as for a seek. The sound
                    // starts, behind its silence, with the first sample of that (see sample). Without silence, as on
                    // a DAC at the same rate, the output plays on with what it holds, as at a track that can't be
                    // sought in: nothing is read again.
                    this@Player.state = PlayState.PLAYING
                    gate.notifyAll()
                    return
                }
                if (o == null) {
                    this@Player.state = PlayState.LOADING
                    gate.notifyAll()
                    return
                }
                o.start()
                since = SystemClock.elapsedRealtime()
                this@Player.state = PlayState.PLAYING
                gate.notifyAll()
            }
            reread()
        }

        /**
         * Reads again what the output runs at: it may have changed since the track began, as with the headphones'
         * codec set to another rate. True when it has. Not by a thread told to quit, as one a stop gave up waiting for:
         * what it read would go to the track after it.
         */
        fun reread(): Boolean = synchronized(gate) {
            if (quit) return false
            val o = out ?: return false
            val p = playing ?: return false
            // shut() may free the native stream as soon as the gate is let go.
            val rate = o.outputRate
            val direct = exact && o.direct
            if (rate == p.outputRate && direct == p.direct) return false
            playing = Playing(p.codec, p.rate, p.bits, p.channels, rate, direct)
            true
        }

        fun seek(ms: Long): Boolean {
            synchronized(gate) {
                if (quit || ending) {
                    Log.w(TAG, "seek on a stopped track")
                    return false
                }
                startAt = 0
                startSought = false
                pendingPositionMs = ms
                seekTo = ms
                gate.notifyAll()
                return true
            }
        }

        /** Ends the thread and waits for it to let go of the output: the next track may need the same one. */
        fun quit(hold: Boolean) {
            synchronized(gate) {
                this.hold = hold
                quit = true
                halt()
                gate.notifyAll()
            }
            source?.close() // A read that waits for the network ends at once
            if (currentThread() !== this) join(3000)
        }

        private fun halt() {
            out?.pause()
            if (since != 0L) ranMs += SystemClock.elapsedRealtime() - since
            since = 0
        }

        // The reading half, all on this thread and anew for each track: the file's bytes, the samples the parser cuts
        // them into, the decoder.
        @Volatile
        private var source: Source? = null
        private var parser: MediaParser? = null
        private var map: MediaParser.SeekMap? = null
        private var track = -1
        private var codec: MediaCodec? = null
        private var trackFormat: MediaFormat? = null // What the decoder was configured with, to make it anew
        private var mime = ""
        private var rate = 0
        private var channels = 0
        private var encoding = AudioFormat.ENCODING_PCM_16BIT // Of the samples that go to the output's side
        private var sourceBits = 16
        private var rebase = true // The next sample's time is where the output starts from: at first, after a seek
        private var restart = false // A seek halted the output: start it when the first playable samples are ready
        private var skipToUs = -1L // After a seek: sound before this time in the track is dropped; -1 for none
        // An MP3's samples after a seek come with the times of where the parser was reading before it, not of the place
        // sought to: Android's parser keeps counting on (its MP3 reader takes the time from a place in the file that
        // the parser doesn't move at a seek). The first sample after a seek is at the place sought to, so its time is
        // that place's (landUs), and the samples after it are off by as much (shiftUs). Other kinds of file carry
        // their own times.
        private var landUs = -1L // After a seek: the time of the place sought to, until the first sample from there
        private var shiftUs = 0L // Added to an MP3's sample times since the last seek
        private var skippedMs = 0.0 // How much of the track's first has been dropped for a kept place
        private var skippedBlocks = 0 // And in how many pieces
        @Volatile
        private var startSought = false // The track was sought to that place and no sound has come of it yet
        private var again = false // The place couldn't be reached: the track plays again from its beginning
        private var first = true // Nothing of this track has gone to the output yet
        private var revived = 0 // The times this track's stream was opened anew (revive)
        private var held = ByteArray(1 shl 16) // Sample bytes the parser has handed over, up to the sample's end
        private var heldSize = 0
        private val passed by lazy { ByteArray(4096) } // Where another track's bytes go
        private var direct = ByteBuffer.allocateDirect(1 shl 16).order(ByteOrder.nativeOrder())
        private var packed = ByteBuffer.allocateDirect(1 shl 16)
        private val packer = Packer()
        private val zeros by lazy { ByteBuffer.allocateDirect(1 shl 16) } // Silence: direct buffers start as zeros, and stay
        private val info = MediaCodec.BufferInfo()

        private val consumer = object : MediaParser.OutputConsumer {
            override fun onSeekMapFound(m: MediaParser.SeekMap) {
                map = m
                seekable = m.isSeekable
                durationMs = m.durationMicros.coerceAtLeast(0) / 1000
            }

            override fun onTrackCountFound(n: Int) = Unit

            override fun onTrackDataFound(i: Int, data: MediaParser.TrackData) {
                val f = data.mediaFormat
                if (track < 0 && f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    begin(f)
                }
            }

            override fun onSampleDataFound(i: Int, input: MediaParser.InputReader) {
                val length = input.length
                // What is held of the sample with this, not this alone: a sample may come in many pieces.
                if (i == track && heldSize + length > MAX_SAMPLE) throw IOException("Sample of ${heldSize + length} bytes")
                var left = length.toInt()
                if (i == track && heldSize + left > held.size) {
                    held = held.copyOf(minOf(MAX_SAMPLE, maxOf(held.size * 2, heldSize + left)))
                }
                while (left > 0) {
                    // Another track's bytes are read too, the parser wants them taken, but not over what is held.
                    val n = if (i == track) input.read(held, heldSize, left) else input.read(passed, 0, minOf(left, passed.size))
                    if (n < 0) break
                    if (i == track) heldSize += n
                    left -= n
                }
            }

            override fun onSampleCompleted(i: Int, timeUs: Long, flags: Int, size: Int, offset: Int, c: MediaCodec.CryptoInfo?) {
                if (i != track) return
                val from = heldSize - offset - size
                if (landUs >= 0) {
                    if (parser?.parserName == MediaParser.PARSER_NAME_MP3) shiftUs = landUs - timeUs
                    landUs = -1
                }
                if (from >= 0 && !quit && seekTo < 0) sample(from, size, timeUs + shiftUs)
                System.arraycopy(held, heldSize - offset, held, 0, offset) // What follows belongs to the next sample
                heldSize = offset
            }
        }

        override fun run() {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) // Ahead of the screen's drawing and the fetches
            } catch (e: Exception) { // Android may not let an app have it: it plays all the same
                Log.w(TAG, "playing: priority", e)
            }
            try {
                while (!quit) {
                    if (!one()) break // Stopped, not ended
                    if (again) { // The track again, from its beginning
                        again = false
                        continue
                    }
                    places.forget(url) // Heard to its end: the next time it starts over
                    url = following(this) ?: break
                    // A place in the new track is sought to, which drops what the output holds: the one before plays
                    // out first, and the new one gets an output of its own, with its silence ahead.
                    if (startAt > 0) {
                        drain()
                        shut()
                    }
                }
                if (!quit) drain()
            } catch (e: Throwable) { // OutOfMemoryError too: a broken file can ask Android's parser for any amount
                if (!quit) {
                    Log.w(TAG, "playing", e) // The reason as it is: it may name the server, which is what tells why
                    synchronized(lock) {
                        if (worker === this) {
                            failure = failureOf(e, url)
                            val at = positionMs() // Where it broke off: the next Play goes on from there
                            if (at >= RESUME_MIN_MS) {
                                restUri = uri
                                restMs = at
                            }
                        }
                    }
                }
            } finally {
                release()
                shut()
                // The end of what there was to play, or a failure: nothing replaced this thread, so the player is
                // stopped.
                val stopped = synchronized(lock) {
                    if (worker !== this) return@synchronized false
                    worker = null
                    sync() // The queue's end has put it back at its first track
                    abandonFocus()
                    this@Player.state = PlayState.STOPPED
                    playing = null
                    durationMs = 0
                    underruns = 0 // Of the track that played, not of what comes
                    true
                }
                if (stopped) {
                    keep() // A track set to play, played to its end, starts over: its place goes
                    changed()
                }
            }
        }

        /** Plays the track at [url] up to its end (true), or until the thread is told to quit (false). */
        private fun one(): Boolean {
            release()
            // A library file where it is; one on the network with the read-ahead as set now: a new choice counts from
            // this track on. A music service's track from SoDeck with the highest rate the output takes now, which
            // SoDeck chooses its quality by (outputMaxRate); above 96 kHz, up to twice the bytes a second, with twice
            // the read-ahead: as many seconds of it. A station is an address of its own without a length: the queue
            // holds songs.
            val s = if (localTrack(url)) FileSource(context, url) else {
                val rate = if (deckService(url)) outputMaxRate(audio) else null
                HttpSource(url, ReadAhead.get(context) * 1024 * (if ((rate ?: 0) > 96_000) 2 else 1), rate) {
                    !queued && durationMs <= 0
                }
            }
            source = s
            if (quit) return false
            val p = MediaParser.create(consumer)
            parser = p
            map = null
            seekable = false
            track = -1
            mime = ""
            sourceBits = 16
            encoding = AudioFormat.ENCODING_PCM_16BIT
            heldSize = 0
            rebase = true
            restart = false
            skipToUs = -1
            landUs = -1
            shiftUs = 0
            skippedMs = 0.0
            skippedBlocks = 0
            startSought = false
            trackFormat = null
            first = true
            revived = 0
            durationMs = 0
            // A file without an index of its own is still sought in, by its bit rate.
            p.setParameter(MediaParser.PARAMETER_MP3_ENABLE_CBR_SEEKING, true)
            p.setParameter(MediaParser.PARAMETER_ADTS_ENABLE_CBR_SEEKING, true)
            while (!quit) {
                val m = map
                val to = synchronized(gate) {
                    if (m == null) -1L else seekTo.also {
                        seekTo = -1
                        seeking = it >= 0 && m.isSeekable
                        if (it >= 0 && !m.isSeekable) {
                            pendingPositionMs = -1
                            Log.w(TAG, "track cannot be sought in")
                        }
                    }
                }
                if (to >= 0 && m != null && m.isSeekable) {
                    // A file's own index has a place every so many seconds, and the reader starts at the one before the
                    // time asked for: what is decoded from there up to that time is dropped, not played.
                    val point = m.getSeekPoints(to * 1000).first
                    // Android's parser counts on from the place it read last, which a seek doesn't change (see landUs).
                    // Its MP4 reader goes from there to the sample itself: it skips ahead up to 256 KB, or asks for the
                    // place. So an MP4 file stays where it is: moved, its reader skips as far past the sample, and
                    // every sample after it is the wrong bytes, which the decoder turns into silence.
                    if (p.parserName != MediaParser.PARSER_NAME_MP4) s.seekToPosition(point.position)
                    p.seek(point)
                    resetDecoder()
                    heldSize = 0
                    rebase = true
                    restart = true
                    skipToUs = to * 1000
                    landUs = point.timeMicros
                    synchronized(gate) {
                        halt()
                        out?.flush()
                        baseMs = to
                        writtenBytes = 0
                        ranMs = 0
                        lagMs = 0
                        seeking = false
                    }
                    if (paused) keep() // Where it was sought to: while paused nothing else writes the place
                    changed()
                }
                if (waitWhilePaused()) continue
                val more = try {
                    p.advance(s)
                } catch (e: MediaParser.ParsingException) {
                    if (!retryStart(e)) throw e
                    return true
                }
                if (!more) {
                    if (map == null) synchronized(gate) {
                        if (seekTo >= 0) {
                            seekTo = -1
                            pendingPositionMs = -1
                            Log.w(TAG, "no seek map at the end of the track")
                        }
                    }
                    finish()
                    if (first && startAt > 0 && seekable && s.canSeek) {
                        seekStart() // A short track can end before the warmup reaches its usual block count.
                        continue
                    }
                    if (first && retryStart()) return true
                    // Keep the last track's parser while its output drains: a resume there can still seek back.
                    // Tracks with a successor don't wait, so a same-format pair still joins without a gap.
                    if (synchronized(lock) { !queued || queue.next == 0 }) drain()
                    val again = synchronized(gate) {
                        if (seekTo >= 0) true else {
                            seekable = false
                            ending = true
                            false
                        }
                    }
                    if (again) continue
                    return !quit
                }
            }
            return false
        }

        /**
         * Gets the decoder ready for another place in the track: made anew from the format it was given. A flush would
         * do on paper, but a FLAC decoder that is flushed forgets the track's header on this phone (the log says "no
         * streaminfo metadata block" for every frame after, and the sound is noise), whether it has been through the
         * end of the stream or not.
         */
        private fun resetDecoder() {
            val c = codec ?: return
            val f = trackFormat
            if (f == null) {
                c.flush()
                return
            }
            codec = null
            try {
                c.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "release decoder", e)
            }
            val d = MediaCodec.createDecoderByType(mime)
            codec = d
            d.configure(f, null, null, 0)
            d.start()
        }

        /** Lets go of a track's reader and decoder; the output stays, for the track that follows. */
        private fun release() {
            try {
                codec?.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "release decoder", e)
            }
            codec = null
            try {
                parser?.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "release parser", e)
            }
            parser = null
            source?.close()
        }

        /** The track's format is known: plain samples go on as they are, anything else gets Android's decoder. */
        private fun begin(f: MediaFormat) {
            mime = f.getString(MediaFormat.KEY_MIME)!!
            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            Log.w(TAG, "track: $f") // One line a track: what the file says it is
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                // The parser's own key first: Android's has no value for packed 24-bit, and is left out for it.
                encoding = f.getInteger("exo-pcm-encoding", f.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT))
                if (encoding == PARSER_24BIT) encoding = AudioFormat.ENCODING_PCM_24BIT_PACKED
                if (encoding == PARSER_32BIT) encoding = AudioFormat.ENCODING_PCM_32BIT
                if (encoding !in PLAYABLE) throw IllegalStateException("sample encoding $encoding")
                sourceBits = sourceBitsOf(encoding)
                spare.only(rate, bitsOf(encoding), channels)
                return
            }
            if (mime == MediaFormat.MIMETYPE_AUDIO_FLAC) sourceBits = flacBits(f) ?: 0
            // An output held for another format closes now: Android lets go of it while the first samples are made.
            // Not for AAC: its decoder can put out another rate or channel count than the file names.
            if (mime != MediaFormat.MIMETYPE_AUDIO_AAC) spare.only(rate, if (sourceBits > 16) 24 else 16, channels)
            // Deeper than 16-bit: as float, which holds 24 bits exactly; a decoder hands out 16-bit otherwise.
            if (sourceBits > 16) f.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 0), 1 shl 18))
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder // Kept for release also when configure or start refuses it.
            trackFormat = f
            decoder.configure(f, null, null, 0)
            decoder.start()
        }

        /** One sample of the track, [size] bytes of [held] from [from]: to the decoder, or straight on. */
        private fun sample(from: Int, size: Int, timeUs: Long) {
            if (rebase) {
                rebase = false
                startMs = maxOf(timeUs, skipToUs) / 1000 // After a seek: the time asked for, where the sound starts
            }
            val c = codec
            if (c == null) {
                val drop = dropped(timeUs, size)
                if (drop >= size) return
                if (direct.capacity() < size) direct = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
                direct.clear()
                direct.put(held, from, size)
                play(direct, drop, size - drop)
                return
            }
            while (!quit && seekTo < 0) {
                val i = c.dequeueInputBuffer(5_000)
                if (i >= 0) {
                    c.getInputBuffer(i)!!.put(held, from, size)
                    c.queueInputBuffer(i, 0, size, timeUs, 0)
                    break
                }
                decoded(c) // No room: it waits for its output to be taken
            }
            decoded(c)
        }

        /** Takes what the decoder has ready; true once it has given its last. */
        private fun decoded(c: MediaCodec, wait: Long = 0): Boolean {
            while (!quit && seekTo < 0) {
                val o = c.dequeueOutputBuffer(info, wait)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val made = c.outputFormat
                    rate = made.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = made.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    encoding = made.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                } else if (o >= 0) {
                    val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val drop = dropped(info.presentationTimeUs, info.size)
                    if (info.size > drop) play(c.getOutputBuffer(o)!!, info.offset + drop, info.size - drop)
                    c.releaseOutputBuffer(o, false)
                    if (last) return true
                } else {
                    break
                }
            }
            return false
        }

        /**
         * How many of the [size] bytes of samples that start at [timeUs] lie before the time a seek asked for: all of
         * them, or the first part of the block that reaches it, cut at a whole frame. 0 once that time is reached.
         */
        private fun dropped(timeUs: Long, size: Int): Int {
            if (skipToUs < 0) return 0
            val frame = frameBytes(channels, encoding)
            if (frame == 0 || rate == 0) return 0
            val frames = (skipToUs - timeUs) * rate / 1_000_000
            if (frames <= 0) {
                skipToUs = -1
                return 0
            }
            if (frames >= size / frame) return size
            skipToUs = -1
            return frames.toInt() * frame
        }

        /** The file has ended: the decoder still holds its last samples. */
        private fun finish() {
            val c = codec ?: return
            while (!quit && seekTo < 0) {
                val i = c.dequeueInputBuffer(5_000)
                if (i >= 0) {
                    c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                decoded(c)
            }
            val until = SystemClock.elapsedRealtime() + 2000
            while (!quit && seekTo < 0 && !decoded(c, 10_000) && SystemClock.elapsedRealtime() < until) {}
        }

        /** Samples to the output: 16-bit and packed 24-bit as they are, float and 32-bit packed to 24-bit first. */
        private fun play(samples: ByteBuffer, from: Int, length: Int) {
            var data = samples
            var offset = from
            var size = length
            if (first && startAt > 0) {
                // A kept place: the first of the track isn't heard. It is read and dropped, as far as a few frames
                // in, so the parser is where it is mid-track (a seek right after the first frame leaves it with bytes
                // of the frame before it, and it stops on "malformed"), and then the track is sought to where it was,
                // as for any seek, and plays from there.
                if (!seekable || source?.canSeek != true) {
                    synchronized(gate) {
                        startAt = 0
                        if (seekTo < 0) pendingPositionMs = 0
                    }
                } else {
                    val frame = frameBytes(channels, encoding)
                    if (rate > 0 && frame > 0) skippedMs += length * 1000.0 / (rate.toDouble() * frame)
                    skippedBlocks++
                    if (skippedMs < SKIP_BEFORE_SEEK_MS || skippedBlocks < SKIP_BEFORE_SEEK_BLOCKS) return
                    seekStart()
                    return
                }
            }
            if (first || out == null) { // Or after a stream Android let go of (revive)
                first = false
                startSought = false
                restart = false
                open()
            } else if (restart) {
                restart = false
                var lead: Lead? = null
                val route = audio.outputRoute()
                synchronized(gate) {
                    baseMs = startMs
                    val o = out
                    if (!quit && seekTo < 0 && o != null && !paused && since == 0L) {
                        o.start()
                        since = SystemClock.elapsedRealtime()
                        lead = resync(o, route)
                        baseMs = startMs - lead.ms
                    }
                    if (seekTo < 0) pendingPositionMs = -1
                }
                if (lead != null) reread() // The headphones' codec may have changed while the output was halted.
                silence(lead)
            }
            if (encoding == AudioFormat.ENCODING_PCM_FLOAT || encoding == AudioFormat.ENCODING_PCM_32BIT) {
                if (packed.capacity() < size) packed = ByteBuffer.allocateDirect(size)
                size = packer.pack(data, offset, size, encoding, packed)
                data = packed
                offset = 0
            }
            write(data, offset, size)
        }

        /** The parser has warmed up, or reached the end of a short track: request the kept place once. */
        private fun seekStart() {
            synchronized(gate) {
                val to = startAt
                if (to <= 0 || quit) return
                startAt = 0
                Log.w(TAG, "start at $to ms after $skippedBlocks blocks")
                startSought = true
                seekTo = to
            }
        }

        /** A kept seek produced no audio: retry once, without advancing the queue or replacing a newer seek. */
        private fun retryStart(cause: MediaParser.ParsingException? = null): Boolean = synchronized(gate) {
            if (!startSought || seekTo >= 0 || quit) return false
            Log.w(TAG, "kept place not reached, from the start", cause)
            startSought = false
            pendingPositionMs = 0
            again = true
            true
        }

        /** True after a pause that a seek or the end broke: the loop looks at those first. */
        private fun waitWhilePaused(): Boolean {
            synchronized(gate) {
                if (!paused || quit || seekTo >= 0) return false
                gate.wait() // A resume, a seek and the end tell it
                return true
            }
        }

        /**
         * The track's first samples are here: an output for them. The one the track before left open, when that had
         * the same rate, depth and channels, so the two follow each other without a gap; else that one plays out
         * first and a new one opens. A track that takes the place of a stopped one starts on that one's direct output
         * where it is held and fits (Spare).
         */
        private fun open() {
            if (channels > 2) throw IllegalStateException("$channels channels")
            if (encoding !in PLAYABLE) throw IllegalStateException("sample encoding $encoding")
            val bits = if (bitsOf(encoding) == 16) 16 else 24
            var o = out
            val same = o != null && rate == outRate && bits == outBits && channels == outChannels
            if (o != null && !same) {
                drain()
                shut()
                o = null
            }
            if (quit) return
            var format = openedFor
            var route: OutputRoute? = null
            if (o == null) {
                route = audio.outputRoute()
                format = route?.let { OpenedFor(rate, bits, channels, it.devices) }
                if (format == null) spare.close()
                o = format?.let(spare::take)
                if (o == null) {
                    o = Output.open(audio, rate, bits, channels) { quit }
                        ?: if (quit) return else throw IllegalStateException("no output for $rate Hz, $bits-bit")
                    route = audio.outputRoute() // The route may have changed while Android freed a direct output.
                    format = route?.let { OpenedFor(rate, bits, channels, it.devices) }
                }
            }
            val name = if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) containerName(parser!!.parserName) else codecName(mime)
            // What reaches the output: a decoder that hands out 16-bit for a deeper source has cut it down already.
            val depth = minOf(sourceBits, bits).coerceAtLeast(16)
            // Direct where it also reaches it as it is: a lossy track, or one cut down, plays on the direct output all
            // the same, but isn't bit-perfect.
            val whole = untouched(mime, sourceBits, bits)
            val sound = Playing(name, rate, depth, channels, o.outputRate, whole && o.direct)
            var lead: Lead? = null
            synchronized(gate) {
                out = o // Also when the thread was told to quit meanwhile: it still has to let go of it
                openedFor = format
                exact = whole
                if (quit) return // Paused by then, and to stay so
                playing = sound
                // What the output still holds of the track before plays first.
                lagMs = if (same) {
                    val elapsed = ranMs + if (since == 0L) 0 else SystemClock.elapsedRealtime() - since
                    (lagMs + writtenMs - elapsed).coerceAtLeast(0)
                } else 0
                outRate = rate
                outBits = bits
                outChannels = channels
                latencyMs = o.latencyMs
                baseMs = startMs
                writtenBytes = 0
                ranMs = 0
                between = false
                // An output kept from the track before counts on: this track's are from here. One opened anew for the
                // same track (revive) goes on from its count: a change of track has set that to 0 (following, halt).
                underBase = o.underruns - this@Player.underruns
                if (!paused) {
                    o.start() // Nothing new to one that plays on; one a seek has halted meanwhile starts again
                    since = SystemClock.elapsedRealtime()
                    this@Player.state = PlayState.PLAYING
                    if (!same) { // A stream that starts anew: its silence first (resyncMs), counted as played
                        lead = resync(o, route)
                        baseMs = startMs - lead.ms
                    }
                } else {
                    since = 0
                    this@Player.state = PlayState.PAUSED
                }
                if (seekTo < 0) pendingPositionMs = -1
            }
            changed()
            silence(lead)
        }

        /** The Resync delay's silence for a stream that starts on [o], going where [route] says, and that stream. */
        private fun resync(o: Output, route: OutputRoute?): Lead {
            val rate = o.outputRate
            val stream = if (route != null && rate > 0) ResyncStream(route, rate) else null
            return Lead(resyncMs(ResyncDelay.get(context), stream, lastStream), stream)
        }

        /**
         * [lead]'s silence to the output, before the sound that follows; written like sound, so the counts hold. Its
         * stream is kept for the next once the silence is written whole: one let go of before that (revive), or the
         * next, has it again.
         */
        private fun silence(lead: Lead?) {
            lead ?: return
            val o = out
            val frame = outChannels * (outBits / 8)
            val most = if (frame > 0) zeros.capacity() / frame * frame else 0 // Whole frames
            var left = silenceBytes(outRate, outChannels, outBits, lead.ms)
            // Forgotten as its silence starts, as the device may take the new stream before a write fails
            if (left > 0) lastStream = null
            while (left > 0 && !quit && seekTo < 0 && out != null) {
                val n = minOf(left, most)
                write(zeros, 0, n)
                left -= n
            }
            // Whole: not cut short by a quit or a seek, nor by Android letting go of the stream
            if (left <= 0 && out === o && !quit && seekTo < 0) lastStream = lead.stream
        }

        private fun write(data: ByteBuffer, from: Int, size: Int) {
            var offset = from
            var left = size
            while (left > 0 && !quit && seekTo < 0) {
                if (waitWhilePaused()) continue
                val o = out ?: return // Let go of (revive): the next samples open another
                val n = o.write(data, offset, left)
                if (quit) return // Told to quit while it wrote: nothing of it is told any more (reread, dried)
                if (n == Output.DEAD && revive()) return
                if (n < 0) throw IllegalStateException("write $n")
                if (n == 0) sleep(10) // Paused in between: the wait above takes over
                offset += n
                left -= n
                synchronized(gate) { writtenBytes += n }
                val dry = o.underruns - underBase
                // Shown on the screen, once for each time
                if (dry != this@Player.underruns && dry > 0 && dried(dry)) changed()
                // The output's rate, as the headphones' codec set to another rate mid-track: the rate alone, a number
                // Android keeps in this process; the full read (reread), which asks the audio server whether the
                // output is still direct, only where it moved. Shown here and told to a controller at once.
                val now = SystemClock.elapsedRealtime()
                if (rateDue(now, rateAt)) {
                    rateAt = now
                    if (o.outputRate != this@Player.playing?.outputRate && reread()) changed()
                }
            }
        }

        /**
         * [dry] as the track's count of underruns, where this thread still plays it: not one a stop gave up waiting
         * for (quit), whose count would go to the track after it. False where it doesn't.
         */
        private fun dried(dry: Int): Boolean = synchronized(lock) {
            (worker === this).also { if (it) this@Player.underruns = dry }
        }

        /**
         * Android let go of the stream, as when it moves the music to a direct output another app has just let go of:
         * the next samples open another, which waits for that output (Output.open). A track that can be sought in goes
         * on from where it was heard, as at a resume: what the old stream held went with it. False after [REVIVES].
         */
        private fun revive(): Boolean {
            if (++revived > REVIVES) return false
            Log.w(TAG, "stream let go of: opened anew")
            val at = positionMs() // Before shut, which stops the clock it counts by
            shut()
            // A seek asked meanwhile, as on the screen, wins: its place is the one wanted.
            if (seekable && source?.canSeek == true) synchronized(gate) { if (seekTo < 0) seek(at) }
            return true
        }

        /**
         * Lets go of the output. Of a track given up, what still waits is dropped first: left there, it plays before
         * the next track. Here and not at the pause, as a write under way then still adds to it. A direct one of a
         * track stopped for what may follow is then held for it instead of closed (Spare).
         */
        private fun shut() {
            synchronized(gate) {
                out?.let {
                    if (quit) it.flush()
                    val format = openedFor
                    if (quit && hold && format != null && it.direct) spare.put(it, format) else it.close()
                }
                out = null
                since = 0
            }
        }

        /** Lets the output play what it still holds. */
        private fun drain() {
            while (!quit && seekTo < 0 && synchronized(gate) { out != null && played() < writtenMs }) sleep(50)
        }
    }
}

/** The parser's own numbers for packed 24-bit and 32-bit on some Androids, as a Legion Tab's: the same samples. */
private const val PARSER_24BIT = 0x20000000
private const val PARSER_32BIT = 0x30000000

private val PLAYABLE = setOf(
    AudioFormat.ENCODING_PCM_16BIT,
    AudioFormat.ENCODING_PCM_24BIT_PACKED,
    AudioFormat.ENCODING_PCM_32BIT,
    AudioFormat.ENCODING_PCM_FLOAT,
)

private fun bitsOf(encoding: Int) = when (encoding) {
    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT -> 24
    else -> 16
}

/** The depth of a file's plain samples in [encoding]: 32 for float and 32-bit, which go out as 24. */
private fun sourceBitsOf(encoding: Int) = when (encoding) {
    AudioFormat.ENCODING_PCM_16BIT -> 16
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
    else -> 32
}

/**
 * Whether a track of [mime] and [sourceBits] reaches an output of [bits] as it is, bit-perfect where that output is
 * the direct one: plain samples or FLAC, whose depth the file tells, no deeper than the output. A lossy track never
 * does, nor one of more than 24 bits: packed to 24, it is cut.
 */
internal fun untouched(mime: String, sourceBits: Int, bits: Int) =
    (mime == MediaFormat.MIMETYPE_AUDIO_RAW || mime == MediaFormat.MIMETYPE_AUDIO_FLAC) &&
        sourceBits in 1..minOf(bits, 24)

/** The bytes of one frame of [channels] in [encoding]: two for 16-bit, three for packed 24-bit, four otherwise. */
private fun frameBytes(channels: Int, encoding: Int) = channels * when (encoding) {
    AudioFormat.ENCODING_PCM_16BIT -> 2
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
    else -> 4
}

/**
 * Float or 32-bit samples as packed 24-bit, a decoder's block at a time: read in bulk, made in an array and put in
 * bulk, not a sample at a time. Its arrays are kept for the next block, as a track's blocks are alike in size.
 */
internal class Packer {
    private var floats = FloatArray(0)
    private var ints = IntArray(0)
    private var bytes = ByteArray(0)

    /** The samples in [size] bytes from [offset] of [data], in [encoding], as packed 24-bit in [to]; the bytes it made. */
    fun pack(data: ByteBuffer, offset: Int, size: Int, encoding: Int, to: ByteBuffer): Int {
        val from = data.duplicate().order(ByteOrder.nativeOrder())
        from.limit(offset + size).position(offset)
        val n = size / 4
        if (bytes.size < 3 * n) bytes = ByteArray(3 * n)
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            if (floats.size < n) floats = FloatArray(n)
            from.asFloatBuffer().get(floats, 0, n)
            for (i in 0 until n) put(i, Math.round(floats[i] * 8388608f).coerceIn(-8388608, 8388607))
        } else {
            if (ints.size < n) ints = IntArray(n)
            from.asIntBuffer().get(ints, 0, n)
            for (i in 0 until n) put(i, ints[i] shr 8)
        }
        to.clear()
        to.put(bytes, 0, 3 * n)
        return 3 * n
    }

    private fun put(i: Int, v: Int) {
        bytes[3 * i] = v.toByte()
        bytes[3 * i + 1] = (v shr 8).toByte()
        bytes[3 * i + 2] = (v shr 16).toByte()
    }
}

/** The depth a FLAC stream says it has, from the stream description the parser hands on with the format. */
private fun flacBits(f: MediaFormat): Int? {
    val b = f.getByteBuffer("csd-0") ?: return null
    // "fLaC", a 4-byte block header, then the description: 10 bytes of sizes, 20 bits of rate, 3 of channels, 5 of depth
    if (b.remaining() < 22) return null
    val at = b.position() + 20
    return (((b.get(at).toInt() and 0x01) shl 4) or ((b.get(at + 1).toInt() and 0xF0) shr 4)) + 1
}

/**
 * Where each long track of the library was left, so that its next start goes on from there: a podcast's episode or a
 * mix of [LONG_MS] or more, not a song. A track played to its end, or left that close to it or to its start, starts
 * over. Kept by the track's address, in the app's own settings.
 */
internal class Places(context: Context) {
    private val prefs = context.getSharedPreferences("places", Context.MODE_PRIVATE)

    fun get(uri: String) = prefs.getLong(uri, 0)

    fun leave(uri: String, ms: Long, lengthMs: Long) {
        if (!localTrack(uri)) return
        val keep = placeLeft(ms, lengthMs) ?: return
        if (keep > 0) prefs.edit().putLong(uri, keep).apply() else forget(uri)
    }

    fun forget(uri: String) {
        if (prefs.contains(uri)) prefs.edit().remove(uri).apply()
    }
}

/** What a track of [lengthMs] left at [ms] keeps: that place; 0 to start over; null for a track too short to keep one. */
internal fun placeLeft(ms: Long, lengthMs: Long): Long? = when {
    lengthMs < LONG_MS -> null
    ms < RESUME_MIN_MS || ms > lengthMs - NEAR_END_MS -> 0
    else -> ms
}

/** A setting of the player's that is one of a few [choices], kept as [key]; [default] until one is chosen. */
open class Numbers(private val key: String, val choices: IntArray, private val default: Int) {
    private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)

    fun get(c: Context) = prefs(c).getInt(key, default).takeIf { it in choices } ?: default

    fun set(c: Context, n: Int) = prefs(c).edit().putInt(key, n).apply()
}

/** The Quick skip setting: how far Now Playing's two skip buttons go, in seconds; 0, as at first, for no buttons. */
object QuickSkip : Numbers("quick_skip_s", intArrayOf(0, 5, 10, 15, 30), 0)

/**
 * The Read-ahead buffer setting: how much of a track is fetched ahead of what plays, in KB. At first 1024: about three
 * seconds of a 96 kHz 24-bit FLAC, nine of a 44.1 kHz 16-bit one.
 */
object ReadAhead : Numbers("read_ahead_kb", intArrayOf(512, 1024, 2048, 4096), 1024)

/**
 * The Resync delay setting: how much digital silence the output plays ahead of the sound where its stream starts anew
 * and the device has to lock onto it (resyncMs), in ms. What comes in that moment can crackle or be lost; with the
 * silence in front, it locks unheard.
 */
object ResyncDelay : Numbers("silence_ms", intArrayOf(125, 250, 500, 1000), 250)

internal data class ResyncStream(val route: OutputRoute, val rate: Int)

/** A stream that starts anew: its silence first, in ms, and where it goes (resync, silence). */
private class Lead(val ms: Int, val stream: ResyncStream?)

/**
 * The silence ahead of a stream's sound, of the Resync delay's [setting] ms. Over Bluetooth at each start (a first
 * track, a resume, a seek): headphones lock onto every stream anew, as Android lets a paused one go. Elsewhere, as on a
 * USB DAC, only where the [stream] goes to another output or at another rate than the one [before] it (null for none
 * yet): a DAC locks anew only then. Where Android can't tell the output, always. None where it needs none.
 */
internal fun resyncMs(setting: Int, stream: ResyncStream?, before: ResyncStream?) =
    if (stream == null || stream.route.bluetooth || stream != before) setting else 0

/** The bytes of [ms] of silence for an output of [rate] Hz, [channels] and [bits] (16 or packed 24): whole frames. */
internal fun silenceBytes(rate: Int, channels: Int, bits: Int, ms: Int): Int {
    val frame = channels * (bits / 8)
    return if (rate <= 0 || frame <= 0 || ms <= 0) 0 else (rate.toLong() * ms / 1000).toInt() * frame
}

/** The 16-bit samples of [from] as packed 24-bit at the start of [to], each with a zero byte below it. */
internal fun widen(from: ByteBuffer, offset: Int, length: Int, to: ByteBuffer) {
    for (i in 0 until length / 2) {
        to.put(3 * i, 0)
        to.put(3 * i + 1, from.get(offset + 2 * i))
        to.put(3 * i + 2, from.get(offset + 2 * i + 1))
    }
}

/** How long a station plays since it was opened before a break opens it again (HttpSource); a test sets it lower. */
@Volatile
internal var stationRetryMs = 10_000L

/** The name SoPlay's requests go out under. */
internal const val AGENT = "SoPlay/${BuildConfig.VERSION_NAME}"

/** Whether a fetch follows a server's move from [from] to [to]: to https, or within http. */
internal fun hop(from: URL, to: URL): Boolean = to.protocol == "https" || to.protocol == "http" && from.protocol == "http"

/**
 * Whether [url]'s server is this device itself, by any name or number (localhost., 2130706433, ::ffff:127.0.0.1, a
 * name that resolves there, its own Wi-Fi address): its own services answer there, and neither a controller's
 * address nor a server's move may reach them.
 */
internal fun here(url: URL): Boolean {
    if (hereAllowed) return false
    val all = try {
        InetAddress.getAllByName(url.host)
    } catch (e: IOException) {
        return false // Not found: the fetch fails by itself
    }
    return all.any { it.isLoopbackAddress || it.isAnyLocalAddress || ownAddress(it) }
}

/**
 * The answer at [address], its redirects followed here, five at most: to https, or from http to http, never from https
 * down to http. Android's own following stops at one from http to https, as a station that has moved gives on its old
 * address. Each request names SoPlay, as some stations and CDNs turn away Java's own name; [ready] sets it up further
 * before it goes out.
 */
internal inline fun fetched(address: String, ready: (HttpURLConnection) -> Unit): HttpURLConnection {
    var url = URL(address)
    var hops = 0
    while (true) {
        if (here(url)) throw IOException("${url.host} is this device itself")
        val c = url.openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", AGENT)
        ready(c)
        val code = c.responseCode
        val to = if (code in 301..308 && code !in 304..306 && hops++ < 5) c.getHeaderField("Location") else null
        val next = try {
            to?.let { URL(url, it) }
        } catch (e: MalformedURLException) {
            null
        }
        if (next == null || !hop(url, next)) return c
        c.disconnect()
        url = next
    }
}

/** The server reached by a fetch, after redirects; only its host is kept for the screen. */
internal class HttpFailure(val host: String, cause: IOException) : IOException("HTTP fetch failed" + if (host.isEmpty()) "" else " at $host", cause)

/** A server that answered with something else than the file, for what the screen says: its status. */
internal class HttpStatus(val code: Int, from: Long) : IOException("HTTP $code for byte $from")

private val BYTE_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

/** Returns the representation's total size (-1 if unknown), not just this response's length. */
internal fun streamSize(code: Int, range: String?, length: Long, from: Long): Long {
    if (code == HttpURLConnection.HTTP_OK && from == 0L) return length
    if (code != HttpURLConnection.HTTP_PARTIAL) {
        throw if (code >= 300) HttpStatus(code, from) else IOException("HTTP $code for byte $from")
    }
    val match = range?.let(BYTE_RANGE::matchEntire) ?: throw IOException("Missing or invalid Content-Range")
    val start = match.groupValues[1].toLongOrNull() ?: throw IOException("Invalid range start")
    val end = match.groupValues[2].toLongOrNull() ?: throw IOException("Invalid range end")
    val total = match.groupValues[3].let {
        if (it == "*") -1L else it.toLongOrNull() ?: throw IOException("Invalid range size")
    }
    if (start != from || end < start || end == Long.MAX_VALUE ||
        (total >= 0 && end >= total) || (length >= 0 && length != end - start + 1)
    ) throw IOException("Unexpected Content-Range")
    return total
}

/** A track's bytes as the parser reads them, from wherever they are. */
internal interface Source : MediaParser.SeekableInputReader {
    /** Another place in the track can be read from: a resume or a seek may ask for one. */
    val canSeek: Boolean

    /** Ends a read that waits, from any thread, and lets go of what it holds. */
    fun close()
}

/**
 * Where an MP3 file of one bit rate says that its first frame holds a table of places: the byte with that bit, or -1
 * for a file without one, or of another kind. The frame is the one named "Info", right where the sound starts: after
 * an ID3 tag, if the file begins with one. [read] fills its array from a place in the file, and says how many bytes.
 */
internal fun infoTable(read: (at: Long, into: ByteArray) -> Int): Long {
    val tag = ByteArray(10)
    var at = 0L
    if (read(0, tag) == tag.size && tag[0] == 'I'.code.toByte() && tag[1] == 'D'.code.toByte() && tag[2] == '3'.code.toByte()) {
        // Its length in four bytes of seven bits; a footer, where flagged, is as long as the header.
        val size = (6..9).fold(0L) { n, i -> n shl 7 or (tag[i].toLong() and 0x7F) }
        at = 10 + size + if (tag[5].toInt() and 0x10 != 0) 10 else 0
    }
    val frame = ByteArray(4)
    if (read(at, frame) != frame.size) return -1
    val version = frame[1].toInt() shr 3 and 3 // 3: MPEG-1; 2 and 0: the half rates; 1: none
    val layer3 = frame[1].toInt() shr 1 and 3 == 1
    if (frame[0] != 0xFF.toByte() || frame[1].toInt() and 0xE0 != 0xE0 || version == 1 || !layer3) return -1
    val mono = frame[3].toInt() shr 6 and 3 == 3
    val name = at + 4 + if (version == 3) (if (mono) 17 else 32) else (if (mono) 9 else 17) // After the frame's own start
    val info = ByteArray(8) // The name, and four bytes of what follows it: the table is bit 4 of the last
    if (read(name, info) != info.size || String(info, 0, 4, Charsets.ISO_8859_1) != "Info") return -1
    return if (info[7].toInt() and INFO_TABLE != 0) name + 7 else -1
}

private const val INFO_TABLE = 4

/**
 * A file of this device's library, read where it is: nothing to fetch ahead, and any place in it at once.
 *
 * An MP3 file of one bit rate may have a table of a hundred places in its first frame, each a 256th of the file at
 * its finest: a reader that seeks by it lands seconds off in an hour's file, and a resume, which seeks to where the
 * track was heard, jumps. Without the table the reader counts the place from the bit rate, which is exact to a frame.
 * So the bit that says the table is there reads as unset; the rest of that frame, with what it says of the track's
 * first and last samples, is read as it is.
 */
internal class FileSource(context: Context, uri: String) : Source {
    private val file = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: throw FileNotFoundException(uri)
    private val channel = FileInputStream(file.fileDescriptor).channel
    private val table = try {
        infoTable { at, into -> channel.read(ByteBuffer.wrap(into), at) }
    } catch (e: IOException) {
        -1L
    }

    override val canSeek get() = true

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val at = channel.position()
        val n = channel.read(ByteBuffer.wrap(buffer, offset, length))
        if (table >= at && table - at < n) {
            val i = offset + (table - at).toInt()
            buffer[i] = (buffer[i].toInt() and INFO_TABLE.inv()).toByte()
        }
        return n
    }

    override fun getPosition() = channel.position()

    override fun getLength() = channel.size()

    override fun seekToPosition(position: Long) {
        channel.position(position)
    }

    override fun close() {
        try {
            channel.close() // A read under way on the player's thread ends with it
            file.close()
        } catch (e: IOException) {
            Log.w(TAG, "close file", e)
        }
    }
}

/**
 * The file over HTTP, as the parser reads it, fetched ahead of it: a thread of its own keeps up to [capacity] bytes
 * waiting, so a pause in the network isn't heard until those have played. A seek to a place that is waiting already
 * costs nothing; one elsewhere asks the server for the file from there, as a range. A fetch the network drops is
 * tried once more from where it was. A station ([live], and the server gives no length) is opened again as it plays
 * now if it was still sending sound [stationRetryMs] after it opened. It is asked for without a range.
 * [rate], the highest the output takes, is told SoDeck at each fetch, where given (X-Deck-Rate): the same for all of
 * the track's, as another quality would be another file.
 */
internal class HttpSource(
    private val url: String, capacity: Int, private val rate: Int? = null, private val live: () -> Boolean = { false },
) : Source {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") // Java's Object, for wait and notifyAll: Any has neither.
    private val lock = Object()
    private val ring = ByteArray(capacity)
    private val room = (capacity / 4).coerceIn(1, 16 * 1024) // Free before the fetch is woken: not at each small read
    private var head = 0 // Where in ring the next byte to hand over is
    private var count = 0 // Bytes waiting
    private var at = 0L // The place in the file of the next byte to hand over
    private var size = -1L
    private var answered = false // The server has answered once: the file's size is known, if it tells
    private var ended = false // The fetch reached the file's end
    private var failed: IOException? = null
    private var turn = 0 // Counts the fetches: one a seek has replaced sees it and stops
    @Volatile
    private var wav = false // It began with a possible WAV signature: don't splice a live restart onto it
    private var fetching = false
    private var connection: HttpURLConnection? = null
    private var closed = false

    /** The server confirms byte ranges; without that, a resume must not turn into an unsolicited rewind. */
    @Volatile
    override var canSeek = false
        private set

    /** Starts a fetch from [from], in place of any other; under lock. */
    private fun fetch(from: Long) {
        val mine = ++turn
        head = 0
        count = 0
        ended = false
        failed = null
        fetching = true
        connection?.disconnect() // A fetch waiting for the network ends at once
        Thread({ run(from, mine) }, "fetch").start()
    }

    private fun run(from: Long, mine: Int) {
        var place = from
        var tries = 0
        var opened = 0L // When a station's fetch was answered; 0 before, and as it is opened again
        var lastData = -1L
        var again = false // A station opened again: from its start, as it plays now
        var stream: InputStream? = null
        var own: HttpURLConnection? = null
        val chunk = ByteArray(16 * 1024)
        val signature = ByteArray(4)
        fun station() = opened > 0 && live() && synchronized(lock) { size < 0 }
        fun ran() = lastData >= opened && lastData - opened >= stationRetryMs
        try {
            while (true) {
                try {
                    if (stream == null) {
                        var hop = 0
                        val c = fetched(url) { c ->
                            own = c
                            synchronized(lock) {
                                if (mine != turn || closed) return
                                connection = c // Each hop's: close() and a seek end the one that waits
                            }
                            c.connectTimeout = 10_000
                            c.readTimeout = 15_000
                            c.setRequestProperty("Accept-Encoding", "identity") // As it is: a packed reply's length isn't the file's
                            if (place > 0 && !again) c.setRequestProperty("Range", "bytes=$place-")
                            if (hop++ == 0) rate?.let { c.setRequestProperty("X-Deck-Rate", it.toString()) } // SoDeck's alone
                        }
                        val code = c.responseCode
                        val length = c.contentLengthLong
                        // A server that sends all of it when asked for it from a place: a file, whose size this answer
                        // or the first tells, from its start, read up to there and let go; a station, whose size
                        // neither tells, as it plays now, its start doesn't come again: on from what it sends.
                        val anew = code == HttpURLConnection.HTTP_OK && place > 0
                        val whole = !again && anew && (length >= 0 || synchronized(lock) { size >= 0 })
                        // Not a WAV stream's: its samples go on cut at the wrong byte, which is noise as loud as it gets.
                        if (anew && !whole && wav) throw IOException("WAV stream from its start again")
                        val total = streamSize(code, c.getHeaderField("Content-Range"), length, if (again || anew) 0 else place)
                        if (again && (code != HttpURLConnection.HTTP_OK || total >= 0)) {
                            throw IOException("Station didn't return a live stream")
                        }
                        synchronized(lock) {
                            if (mine != turn || closed) return
                            if (size >= 0 && total >= 0 && size != total) throw IOException("Stream size changed")
                            if (total >= 0) size = total
                            canSeek = code == HttpURLConnection.HTTP_PARTIAL ||
                                c.getHeaderField("Accept-Ranges")?.trim()?.equals("bytes", ignoreCase = true) == true
                            answered = true
                            lock.notifyAll()
                        }
                        opened = SystemClock.elapsedRealtime()
                        again = false
                        stream = c.inputStream.also { if (whole) it.skipNBytes(place) }
                    }
                    val n = stream!!.read(chunk)
                    if (n > 0) {
                        lastData = SystemClock.elapsedRealtime()
                    } else if (n < 0 && !wav && ran() && station()) {
                        throw IOException("Station closed")
                    }
                    synchronized(lock) {
                        if (mine != turn || closed) return
                        if (n < 0) {
                            if (size >= 0 && place < size) throw IOException("Incomplete stream")
                            ended = true
                            lock.notifyAll()
                            return
                        }
                        if (from == 0L && place < signature.size && n > 0) {
                            val seen = place.toInt()
                            val added = minOf(n, signature.size - seen)
                            chunk.copyInto(signature, seen, 0, added)
                            val prefix = String(signature, 0, seen + added, Charsets.US_ASCII)
                            wav = "RIFF".startsWith(prefix) || "RF64".startsWith(prefix)
                        }
                        var put = 0
                        while (put < n) {
                            // Full: until a good part is taken (room), not a few bytes at each of the parser's reads
                            while (ring.size - count < minOf(room, n - put) && mine == turn && !closed) lock.wait()
                            if (mine != turn || closed) return
                            val tail = (head + count) % ring.size
                            val k = minOf(n - put, ring.size - count, ring.size - tail)
                            System.arraycopy(chunk, put, ring, tail, k)
                            count += k
                            put += k
                            lock.notifyAll()
                        }
                    }
                    place += n
                    tries = 0
                } catch (e: IOException) {
                    own?.disconnect()
                    stream = null
                    // A station opens again where it ran long enough, from its start; a file is tried once more.
                    val station = again || station()
                    val ends = if (station) wav || !ran() else ++tries > 1
                    opened = 0
                    lastData = -1
                    again = station
                    synchronized(lock) {
                        if (mine != turn || closed) return
                        if (ends) {
                            failed = HttpFailure(own?.url?.host.orEmpty(), e)
                            answered = true
                            lock.notifyAll()
                            return
                        }
                    }
                }
            }
        } catch (e: RuntimeException) {
            // What Android's own fetching throws beyond its errors, as for an address with a port no network has:
            // the track fails as it does on an error, where the thread's end would leave the reader waiting, or
            // take the app with it.
            synchronized(lock) {
                if (mine != turn || closed) return
                failed = HttpFailure(own?.url?.host.orEmpty(), IOException("Stream fetch failed", e))
                answered = true
                lock.notifyAll()
            }
        } finally {
            own?.disconnect()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        synchronized(lock) {
            if (!fetching) fetch(at)
            while (count == 0) {
                if (closed) throw IOException("closed")
                failed?.let { throw it }
                if (ended) return -1
                lock.wait()
            }
            val k = minOf(length, count, ring.size - head)
            System.arraycopy(ring, head, buffer, offset, k)
            val free = ring.size - count
            head = (head + k) % ring.size
            count -= k
            at += k
            if (free < room && free + k >= room) lock.notifyAll() // Room for the fetch, as it waits for
            return k
        }
    }

    override fun getPosition() = synchronized(lock) { at }

    override fun getLength(): Long {
        synchronized(lock) {
            if (!fetching) fetch(at)
            while (!answered && !closed) lock.wait()
            return size
        }
    }

    override fun seekToPosition(position: Long) {
        synchronized(lock) {
            if (fetching && position >= at && position - at <= count) { // Fetched already: on from there
                val skip = (position - at).toInt()
                head = (head + skip) % ring.size
                count -= skip
                at = position
                lock.notifyAll()
            } else {
                at = position
                fetch(position)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            turn++
            connection?.disconnect()
            lock.notifyAll()
        }
    }
}
