package nl.stouthart.soplay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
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
    val c = URL(address).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 5_000
        c.readTimeout = 10_000
        c.setRequestProperty("Accept-Encoding", "identity")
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

/** [picture] at 128 pixels on its long side, or as it is where it is smaller. */
fun thumbnail(picture: Bitmap): Bitmap {
    val side = maxOf(picture.width, picture.height)
    if (side <= 128) return picture
    val scale = 128f / side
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

/**
 * The covers the lists show, one for an album and one for a track of the queue: read on threads of their own, a few
 * at a time, the one asked for last first, so after a fast scroll the rows in sight don't wait for those passed; and
 * kept while memory has room, so a list scrolled back has them at once. All else on the main thread.
 */
class Covers(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val kept = object : LruCache<Long, Bitmap>(LIST_BYTES) { // By album, and by a track as less than nothing
        override fun sizeOf(key: Long, picture: Bitmap) = picture.byteCount
    }
    private val none = HashSet<Long>() // Those found to have no cover
    private val old = HashSet<Long>() // Those kept from before the library was read again: to be read once more
    /** A cover being read: the views it is for, each once, from whose [tracks], and the [work] that reads it. */
    private class Reading(var tracks: () -> List<Long>) {
        val views = HashSet<ImageView>()
        lateinit var work: Runnable
    }

    private val waiting = HashMap<Long, Reading>() // The covers being read, or waiting to be
    private val readers = ThreadPoolExecutor(
        2, 2, 0, TimeUnit.SECONDS,
        object : LinkedBlockingDeque<Runnable>() {
            override fun offer(e: Runnable) = offerFirst(e) // The latest goes first
        },
    ) { work ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "covers").apply { isDaemon = true }
    }

    /**
     * Shows in [view] the cover of [album]: that of its first track that has one, as an album without a name of its
     * own is a folder of files that each have theirs, or none.
     */
    fun show(view: ImageView, album: Album) = show(view, album.id, TILE_SIDE) { album.tracks.map { it.id } }

    /** Shows in [view], a row's, the cover of the library track [track], its own. */
    fun show(view: ImageView, track: Long) = show(view, -track, ROW_SIDE) { listOf(track) }

    /**
     * Shows in [view] the cover kept as [key], the first that one of [tracks] has, at most [side] pixels a side; the
     * note stands there while it comes, and stays where there is none. One kept from before the library was read
     * again shows at once, and is read once more behind it. A view that shows another by the time it has come is left
     * alone.
     */
    private fun show(view: ImageView, key: Long, side: Int, tracks: () -> List<Long>) {
        view.tag = key
        val have = kept.get(key)
        if (have != null) view.setImageBitmap(have) else view.setImageResource(R.drawable.cover_none)
        waiting[key]?.let { // Asked for already: this view gets it too, and it is the latest asked for again
            it.tracks = tracks
            it.views.add(view)
            if (readers.remove(it.work)) readers.execute(it.work)
            return
        }
        val again = old.remove(key)
        if (!again && (have != null || key in none)) return
        val reading = Reading(tracks)
        reading.views.add(view)
        waiting[key] = reading
        read(key, side, reading)
    }

    /** Reads [reading]'s cover, and once more where the library was read again meanwhile. */
    private fun read(key: Long, side: Int, reading: Reading) {
        val from = reading.tracks()
        reading.work = Runnable {
            val picture = from.firstNotNullOfOrNull { localCover(context, trackUri(it), side) }
            main.post {
                if (old.remove(key)) {
                    read(key, side, reading)
                    return@post
                }
                waiting.remove(key)
                if (picture == null) {
                    none.add(key)
                    kept.remove(key)
                } else {
                    none.remove(key)
                    kept.put(key, picture)
                }
                for (v in reading.views) if (v.tag == key) {
                    if (picture != null) v.setImageBitmap(picture) else v.setImageResource(R.drawable.cover_none)
                }
            }
        }
        readers.execute(reading.work)
    }

    /** The library was read again, and a file may have got a cover, or another one: one being read now too. */
    fun again() {
        none.clear()
        old.addAll(kept.snapshot().keys)
        old.addAll(waiting.keys)
    }
}
