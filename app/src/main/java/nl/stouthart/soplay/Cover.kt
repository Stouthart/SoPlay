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
import java.util.concurrent.Executors

/** The most bytes of a cover that are read: a cover is a few hundred KB at most, and what is bigger isn't one. */
private const val COVER_MAX_BYTES = 4 shl 20

/** The side the cover is kept at, at most: big enough for the media controls, small for memory. */
const val COVER_SIDE = 512

/**
 * The cover at [address], fetched as a track's own address is and made smaller as it is read; null when it can't be
 * had, isn't a picture or is too big. Blocks: not for the main thread.
 */
fun cover(address: String): Bitmap? = try {
    val c = URL(address).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 5_000
        c.readTimeout = 10_000
        c.setRequestProperty("Accept-Encoding", "identity")
        if (c.responseCode != HttpURLConnection.HTTP_OK) {
            null
        } else {
            val bytes = c.inputStream.use { it.readNBytes(COVER_MAX_BYTES) }
            if (bytes.size >= COVER_MAX_BYTES) null else smaller(bytes)
        }
    } finally {
        c.disconnect()
    }
} catch (e: java.io.IOException) {
    null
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

private const val TILE_SIDE = 384 // An album's cover, on a tile or its page: sharp at a tile's width, small in memory
private const val ROW_SIDE = 144 // A track's cover in a row of a list: sharp at a row's 48dp, and a long list stays light
private const val LIST_BYTES = 48 shl 20 // What the lists' covers may take together

/**
 * The covers the lists show, one for an album and one for a track of the queue: read on threads of their own, a few
 * at a time, and kept while memory has room, so a list scrolled back has them at once. All else on the main thread.
 */
class Covers(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val kept = object : LruCache<Long, Bitmap>(LIST_BYTES) { // By album, and by a track as less than nothing
        override fun sizeOf(key: Long, picture: Bitmap) = picture.byteCount
    }
    private val none = HashSet<Long>() // Those found to have no cover
    private val waiting = HashMap<Long, ArrayList<ImageView>>() // The views a cover, being read, is for
    private val readers = Executors.newFixedThreadPool(2) { work ->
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
     * note stands there while it comes, and stays where there is none. A view that shows another by the time it has
     * come is left alone.
     */
    private fun show(view: ImageView, key: Long, side: Int, tracks: () -> List<Long>) {
        view.tag = key
        val have = kept.get(key)
        if (have != null) {
            view.setImageBitmap(have)
            return
        }
        view.setImageResource(R.drawable.cover_none)
        if (key in none) return
        waiting[key]?.let { // Being read already: this view gets it too
            it.add(view)
            return
        }
        waiting[key] = arrayListOf(view)
        val from = tracks()
        readers.execute {
            val picture = from.firstNotNullOfOrNull { localCover(context, trackUri(it), side) }
            main.post {
                val views = waiting.remove(key).orEmpty()
                if (picture == null) {
                    none.add(key)
                } else {
                    kept.put(key, picture)
                    for (v in views) if (v.tag == key) v.setImageBitmap(picture)
                }
            }
        }
    }

    /** Forgets which have none: the library was read again, and a file may have got one. */
    fun again() = none.clear()
}
