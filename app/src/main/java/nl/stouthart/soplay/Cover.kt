package nl.stouthart.soplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The most bytes of a cover that are read: most are a few hundred KB, some are several MB, and what is bigger isn't one. */
private const val COVER_MAX_BYTES = 8 shl 20

/** The side the cover is kept at, at most: big enough for the media controls, small for memory. */
const val COVER_SIDE = 512

/**
 * The cover at [address], fetched as a track's own address is and made smaller as it is read; null when it can't be
 * had, isn't a picture or is too big. One whose connection fails is asked for again, [tries] times in all, while
 * [current] still wants it; checked before each attempt. Blocks: not for the main thread.
 */
fun cover(address: String, tries: Int = 3, current: () -> Boolean = { true }): Bitmap? = if (!current()) null else try {
    val c = fetched(address) {
        it.connectTimeout = 5_000
        it.readTimeout = 10_000
        it.setRequestProperty("Accept-Encoding", "identity")
    }
    try {
        if (c.responseCode != HttpURLConnection.HTTP_OK || c.contentLengthLong > COVER_MAX_BYTES) {
            null
        } else {
            val bytes = c.inputStream.use { it.readNBytes(COVER_MAX_BYTES + 1) } // One byte over tells a cover past the most from one of exactly it
            if (bytes.size > COVER_MAX_BYTES) null else smaller(bytes)
        }
    } finally {
        c.disconnect()
    }
} catch (e: IOException) {
    if (tries > 1) cover(address, tries - 1, current) else null // A speaker may break off a big one
} catch (e: RuntimeException) { // An address that isn't one.
    null
}

/** [picture] at [side] pixels on its long side, 128 unless said, or as it is where it is smaller. */
fun thumbnail(picture: Bitmap, side: Int = 128): Bitmap {
    val long = maxOf(picture.width, picture.height)
    if (long <= side) return picture
    val scale = side.toFloat() / long
    return Bitmap.createScaledBitmap(picture, maxOf(1, (picture.width * scale).toInt()), maxOf(1, (picture.height * scale).toInt()), true)
}

/** [bytes] as a picture of at most [COVER_SIDE] on its long side, the size halved while it is read; null if none. */
private fun smaller(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val side = maxOf(bounds.outWidth, bounds.outHeight)
    if (side <= 0) return null
    var halves = 1
    while ((side - 1) / halves >= COVER_SIDE) halves *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = halves })
}

/**
 * The cover of the library file at [uri], at most [side] pixels a side: the picture in the file or beside it, as
 * Android finds it; null where it finds none. Blocks: not for the main thread.
 */
fun localCover(context: Context, uri: String, side: Int): Bitmap? = try {
    context.contentResolver.loadThumbnail(Uri.parse(uri), Size(side, side), null)
} catch (e: IOException) { // No picture
    null
} catch (e: RuntimeException) { // A file that went meanwhile, or access taken back
    null
}

/** That cover as a JPEG file's bytes, for a controller that asks for it; null where there is none. */
fun localCoverFile(context: Context, uri: String): ByteArray? {
    val picture = localCover(context, uri, COVER_SIDE) ?: return null
    return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
}

private const val TILE_SIDE = 384 // An album's cover, on a tile: sharp at its width, small in memory
private const val ROW_SIDE = 144 // A track's cover in a row of a list: sharp at a row's 48dp, and a long list stays light
private const val LIST_BYTES = 48 shl 20 // What the lists' covers may take together
private const val REMOTE_RETRY_MS = 30_000L
private const val WAITING = 48 // Covers asked for and not yet read, at most: more than a tablet's screen of tiles

/**
 * The covers the lists show, one for an album and one for a track, a library track's own or the one a track a
 * controller queued points to: read on threads of their own, a few at a time, the one asked for last first, so after a
 * fast scroll the rows in sight don't wait for those passed; and kept while memory has room, so a list scrolled back has
 * them at once. All else on the main thread.
 */
class Covers(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    // By album, by a library track as less than nothing, and by a cover's address: one for all the tracks it is of
    private val kept = object : LruCache<Any, Bitmap>(LIST_BYTES) {
        override fun sizeOf(key: Any, picture: Bitmap) = picture.byteCount
    }
    private val none = HashSet<Any>() // Library entries found to have no cover
    private val remoteMisses = LruCache<String, Long>(128) // A remote failure holds only until its retry time
    private val old = HashSet<Any>() // Those kept from before the library was read again: to be read once more
    /** A cover being read: the views it is for, each once, from whose [tracks], and the [work] that reads it. */
    private class Reading(var tracks: () -> List<Long>, val refresh: Boolean) {
        val views = HashSet<ImageView>()
        lateinit var work: Runnable
    }

    // The covers being read, or waiting to be: the one asked for longest ago first
    private val waiting = LinkedHashMap<Any, Reading>(16, 0.75f, true)
    private val localReaders = readers("covers")
    private val remoteReaders = readers("remote covers")

    private fun readers(name: String) = ThreadPoolExecutor(
        2, 2, 30, TimeUnit.SECONDS,
        object : LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable) = offerFirst(e) // The latest goes first
        },
    ) { work ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }, name).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    private fun readerFor(key: Any) = if (key is String) remoteReaders else localReaders

    /**
     * Shows in [view] the cover of [album]: that of its first track that has one, as an album without a name of its
     * own is a folder of files that each have theirs, or none.
     */
    fun show(view: ImageView, album: Album) = show(view, album.id, TILE_SIDE) { album.tracks.map { it.id } }

    /** Shows in [view], a row's, the cover of the library track [track], its own. */
    fun show(view: ImageView, track: Long) = show(view, -track, ROW_SIDE) { listOf(track) }

    /** Shows in [view], a row's, the cover at [address], as a track a controller queued has: fetched as Now Playing's. */
    fun show(view: ImageView, address: String) = show(view, address, ROW_SIDE) { emptyList() }

    /**
     * Shows in [view] the cover kept as [key], the first that one of [tracks] has, at most [side] pixels a side; the
     * note stands there while it comes, and stays where there is none. One kept from before the library was read
     * again shows at once, and is read once more behind it. A view that shows another by the time it has come is left
     * alone.
     */
    private fun show(view: ImageView, key: Any, side: Int, tracks: () -> List<Long>) {
        view.tag = key
        val have = kept.get(key)
        if (have != null) view.setImageBitmap(have) else view.setImageResource(R.drawable.cover_none)
        waiting[key]?.let { // Asked for already: this view gets it too, and it is the latest asked for again
            it.tracks = tracks
            it.views.add(view)
            val pool = readerFor(key)
            if (pool.remove(it.work)) pool.execute(it.work)
            return
        }
        val again = old.remove(key)
        val missing = if (key is String) (remoteMisses.get(key) ?: 0L) > SystemClock.elapsedRealtime() else key in none
        if (!again && (have != null || missing)) return
        val reading = Reading(tracks, refresh = have != null)
        reading.views.add(view)
        waiting[key] = reading
        read(key, side, reading)
        if (waiting.size > WAITING) drop()
    }

    /**
     * Lets go of the covers asked for longest ago that wait still, down to [WAITING]: rows a long fast scroll passed
     * long since. One being read is left to come. A row that shows again asks for its cover anew.
     */
    private fun drop() {
        val each = waiting.entries.iterator()
        while (waiting.size > WAITING && each.hasNext()) {
            val (key, reading) = each.next()
            if (readerFor(key).remove(reading.work)) {
                if (reading.refresh) old.add(key) // The cached cover is still from before the rescan.
                each.remove()
            }
        }
    }

    /** Reads [reading]'s cover, and once more where the library was read again meanwhile. */
    private fun read(key: Any, side: Int, reading: Reading) {
        val from = reading.tracks()
        reading.work = Runnable {
            val picture = if (key is String) {
                cover(key)?.let { thumbnail(it, side) }
            } else {
                from.firstNotNullOfOrNull { localCover(context, trackUri(it), side) }
            }
            main.post {
                if (old.remove(key)) {
                    read(key, side, reading)
                    return@post
                }
                waiting.remove(key)
                if (picture == null) {
                    if (key is String) remoteMisses.put(key, SystemClock.elapsedRealtime() + REMOTE_RETRY_MS) else none.add(key)
                    kept.remove(key)
                } else {
                    if (key is String) remoteMisses.remove(key) else none.remove(key)
                    kept.put(key, picture)
                }
                for (v in reading.views) if (v.tag == key) {
                    if (picture != null) v.setImageBitmap(picture) else v.setImageResource(R.drawable.cover_none)
                }
            }
        }
        readerFor(key).execute(reading.work)
    }

    /**
     * The library was read again, and a file may have got a cover, or another one: one being read now too. A cover at
     * an address isn't the library's, and stays; one that didn't come is asked for again.
     */
    fun again() {
        none.clear()
        remoteMisses.evictAll()
        kept.snapshot().keys.filterTo(old) { it !is String }
        waiting.keys.filterTo(old) { it !is String }
    }
}
