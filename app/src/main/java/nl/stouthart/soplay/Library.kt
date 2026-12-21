package nl.stouthart.soplay

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.provider.MediaStore.Audio.Media
import android.util.Log
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.CollationKey
import java.text.Collator
import java.util.TreeMap

/** The files of a folder and the folders in it, in Android's index: its volume and what its path is like ([Folder]). */
private const val IN_FOLDER = "${Media.VOLUME_NAME} = ? AND ${Media.RELATIVE_PATH} LIKE ? ESCAPE '\\'"

/** Where a file is on the device: to match what a playlist lists, nothing is opened by it. */
@Suppress("DEPRECATION")
private const val AT = MediaStore.MediaColumns.DATA

/** The address of the library's track [id]: its number in Android's index of the device's music. */
fun trackUri(id: Long) = "content://media/external/audio/media/$id"

/**
 * A file of the library, as its tags describe it; [rate] and [bits] 0 where Android's index doesn't say, and so is
 * [bitrate], in bits a second.
 */
data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val albumArtist: String,
    val genre: String,
    val durationMs: Long,
    val disc: Int,
    val number: Int,
    val year: Int,
    val mime: String,
    val rate: Int,
    val bits: Int,
    val bitrate: Int = 0,
) {
    val uri get() = trackUri(id)

    /** The track as the queue holds one. */
    fun item() = Item(uri, describe(this))
}

/** The row of [uri], or -1 if the track isn't in this list or is listed more than once. */
internal fun List<Track>.rowOf(uri: String): Int {
    val id = trackId(uri) ?: return -1
    if (trackUri(id) != uri) return -1
    var row = -1
    for (i in indices) {
        if (this[i].id != id) continue
        if (row >= 0) return -1
        row = i
    }
    return row
}

/**
 * [t]'s description (DIDL-Lite), as a music server writes a track's: what the screen here and a controller show of
 * it. The cover's address is the speaker's own kind, without a host: a controller asks this device for it.
 */
internal fun describe(t: Track): String = buildString {
    append(DIDL_HEAD).append("<item id=\"-1\" parentID=\"-1\" restricted=\"true\"><res protocolInfo=\"http-get:*:")
        .append(escape(t.mime.ifEmpty { "*" })).append(":*\"")
    if (t.durationMs > 0) append(" duration=\"").append(clock(t.durationMs)).append('"')
    if (t.rate > 0) append(" sampleFrequency=\"").append(t.rate).append('"')
    if (t.bits > 0) append(" bitsPerSample=\"").append(t.bits).append('"')
    if (t.bitrate > 0) append(" bitrate=\"").append(t.bitrate / 8).append('"') // In bytes a second, as a server writes it
    append('>').append(escape(t.uri)).append("</res><upnp:albumArtURI>").append(escape(coverPath(t.uri)))
        .append("</upnp:albumArtURI><dc:title>").append(escape(t.title))
        .append("</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class>")
    if (t.artist.isNotEmpty()) append("<dc:creator>").append(escape(t.artist)).append("</dc:creator>")
    if (t.album.isNotEmpty()) append("<upnp:album>").append(escape(t.album)).append("</upnp:album>")
    if (t.number > 0) append("<upnp:originalTrackNumber>").append(t.number).append("</upnp:originalTrackNumber>")
    append("</item></DIDL-Lite>")
}

/** Where a controller asks this device for the cover of the track at [uri]: a speaker's own path for one. */
internal fun coverPath(uri: String) = "/getaa?s=1&u=" + URLEncoder.encode(uri, "UTF-8")

/** The library track a request for [path] wants the cover of; null for any other path, or another kind of track. */
internal fun coverTrack(path: String): String? {
    if (!path.startsWith("/getaa?")) return null
    val u = path.substringAfter('?').split('&').firstOrNull { it.startsWith("u=") } ?: return null
    return try {
        URLDecoder.decode(u.substring(2), "UTF-8").takeIf(::localTrack)
    } catch (e: IllegalArgumentException) { // Not an encoded address
        null
    }
}

/** An album: its tracks in the order they play, by disc and number. [artist] is the album's own, not each track's. */
class Album(val id: Long, val title: String, val artist: String, val year: Int, val tracks: List<Track>) {
    val discs get() = tracks.last().disc != tracks.first().disc

    /** Whether [other], read at another time, is this album as it is: the same tracks, each as it was. */
    fun same(other: Album) = id == other.id && title == other.title && artist == other.artist && year == other.year && tracks == other.tracks
}

/** An artist and their albums. */
class Artist(val name: String, val albums: List<Album>) {
    /** Whether [other], read at another time, has this one's albums, each as it is ([Album.same]). */
    fun same(other: Artist) =
        name == other.name && albums.size == other.albums.size && albums.indices.all { albums[it].same(other.albums[it]) }
}

/** A genre and its tracks, by title as all songs are. */
class Genre(val name: String, val tracks: List<Track>) {
    /** Whether [other], read at another time, has this one's tracks, each as it was. */
    fun same(other: Genre) = name == other.name && tracks == other.tracks
}

/** A playlist file at [path]: the library's tracks it lists, in its order. */
class Playlist(val path: String, val name: String, val tracks: List<Track>) {
    /** Whether [other], read at another time, is this file with these tracks, each as it was. */
    fun same(other: Playlist) = path == other.path && tracks == other.tracks
}

/** The list in groups of those whose [name] is the same in [order], as names that differ in case alone are. */
private fun <T> List<T>.same(order: Comparator<String>, name: (T) -> String): Collection<List<T>> =
    groupByTo(TreeMap<String, MutableList<T>>(order), name).values

/** An artist's name as the list of artists sorts it: a leading "The" is passed over. */
private fun pastThe(name: String) =
    if (name.startsWith("The ", ignoreCase = true)) name.substring(4).trim().ifEmpty { name } else name

/**
 * [order]'s comparison of names, by each name's key, made once: two keys compare as their bytes, far faster than the
 * collator compares two names. For one thread.
 */
internal fun keyed(order: Collator): Comparator<String> {
    val keys = HashMap<String, CollationKey>()
    return Comparator { a, b -> keys.getOrPut(a) { order.getCollationKey(a) }.compareTo(keys.getOrPut(b) { order.getCollationKey(b) }) }
}

/**
 * The folder the library is read from, with the folders in it: [volume] is "primary" for the device's own storage, or
 * a card's or drive's id as Android writes it; [path] has no slash at either end, and is "" for all of the volume.
 */
data class Folder(val volume: String, val path: String) {
    /** The folder as the screen names it. */
    val name get() = (if (volume == "primary") "" else "$volume: ") + path.ifEmpty { "/" }

    /** The volume's name in Android's index. */
    val indexed get() = if (volume == "primary") "external_primary" else volume.lowercase()

    /** What a file's folder is like when it is this one or in it (SQL's LIKE, with \ before its own signs). */
    val like get() = if (path.isEmpty()) "%" else path.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%"

    /** The folder as a path among the device's files; null for a volume that isn't there, as a card taken out. */
    fun file(context: Context): File? {
        val volumes = context.getSystemService(StorageManager::class.java)
        val root = if (volume == "primary") {
            volumes.primaryStorageVolume.directory
        } else {
            volumes.storageVolumes.firstOrNull { it.uuid.equals(volume, ignoreCase = true) }?.directory
        }
        return root?.let { if (path.isEmpty()) it else File(it, path) }
    }

    /**
     * Whether the files with the numbers [ids] in Android's index are all in this folder or the folders in it: the
     * room gives a controller no other file of the device. False where the index can't be read. Blocks: not for the
     * main thread.
     */
    fun holds(context: Context, ids: Set<Long>): Boolean = try {
        val all = ids.toList()
        (all.indices step 256).all { from ->
            val some = all.subList(from, minOf(all.size, from + 256))
            context.contentResolver.query(
                Media.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(Media._ID),
                "$IN_FOLDER AND ${Media._ID} IN (${some.joinToString(",")})", arrayOf(indexed, like), null,
            )?.use { it.count == some.size } == true
        }
    } catch (e: RuntimeException) { // Access taken back meanwhile, or a volume that went
        Log.w(TAG, "folder", e)
        false
    }
}

/** The folder Android's folder picker names as [document], as "primary:Music/Jazz"; null for what isn't one. */
fun folderOf(document: String): Folder? {
    val volume = document.substringBefore(':', "")
    if (volume.isEmpty() || volume == "raw") return null // "raw:/…" is a file path, not a volume's folder
    return Folder(volume, document.substringAfter(':').trim('/'))
}

/** The Music folder setting: the device's own Music folder until another is chosen. */
object MusicFolder {
    private fun prefs(c: Context) = c.getSharedPreferences("library", Context.MODE_PRIVATE)

    fun get(c: Context) = Folder(prefs(c).getString("volume", null) ?: "primary", prefs(c).getString("path", null) ?: "Music")

    fun set(c: Context, f: Folder) = prefs(c).edit().putString("volume", f.volume).putString("path", f.path).apply()
}

/**
 * The music in [folder], by album, artist, song and genre, and the playlist files there. Android's own index of the
 * device's music tells what there is and what the tags say, so nothing is scanned here, and a file added shows once
 * Android has seen it. A playlist's file is read here: Android's own list of its tracks is made when that file is read,
 * and need not have what arrived after.
 */
class Library(
    val folder: Folder,
    val albums: List<Album>,
    val artists: List<Artist>,
    val songs: List<Track>,
    val genres: List<Genre>,
    val playlists: List<Playlist>,
) {
    val tracks get() = songs.size

    companion object {
        /**
         * [tracks] as a library: the albums and the songs by title, each artist's by year, and names in [order]. An album's artist
         * is the one its files name for it; without that, the tracks' own when they agree, else [various].
         *
         * Android's index keeps an album apart for each folder its files are in, where they name no artist for it:
         * here the albums of one title and one artist are one album. A genre's or an artist's name written in more
         * than one way, as "Podcast" and "podcast", is one, under the first of those names. [playlists] go by name.
         */
        fun of(
            folder: Folder, tracks: List<Track>, order: Comparator<String>, various: String, playlists: List<Playlist> = emptyList(),
        ): Library {
            fun album(id: Long, of: List<Track>): Album {
                val sorted = of.sortedWith(compareBy<Track> { it.disc }.thenBy { it.number }.thenBy(order) { it.title })
                val artist = sorted.firstOrNull { it.albumArtist.isNotBlank() }?.albumArtist
                    ?: sorted.map { it.artist }.distinct().singleOrNull() ?: various
                return Album(id, sorted[0].album, artist, sorted.maxOf { it.year }, sorted)
            }
            val albums = tracks.groupBy { it.albumId }.map { (id, of) -> album(id, of) }
                .same(order) { it.title }.flatMap { titled -> titled.same(order) { it.artist } }
                .map { parts -> parts.singleOrNull() ?: album(parts.minOf { it.id }, parts.flatMap { it.tracks }) }
                .sortedWith(compareBy<Album, String>(order) { it.title }.thenBy(order) { it.artist })
            val byYear = compareBy<Album> { it.year }.thenBy(order) { it.title }
            val artists = albums.same(order) { it.artist }.map { of -> Artist(of.minOf { it.artist }, of.sortedWith(byYear)) }
                .sortedWith(compareBy<Artist, String>(order) { pastThe(it.name) })
            val songs = tracks.sortedWith(compareBy<Track, String>(order) { it.title }.thenBy(order) { it.artist }.thenBy(order) { it.album })
            val genres = songs.same(order) { it.genre }.map { of -> Genre(of.minOf { it.genre }, of) } // In [order], as its map is
            val named = playlists.sortedWith(compareBy<Playlist, String>(order) { it.name }.thenBy { it.path })
            return Library(folder, albums, artists, songs, genres, named)
        }

        /**
         * Reads the library from Android's index; null where that can't be read, which is not an empty library.
         * [unknown]: the name for an artist or a genre a file doesn't tell. Blocks: not for the main thread.
         */
        fun read(context: Context, folder: Folder, unknown: String, various: String): Library? {
            // A track's rate and depth are in Android's index from a later update of it on: asked for only where it
            // has them, as a column it doesn't know fails the whole question.
            val quality = if (SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 15) {
                arrayOf(Media.SAMPLERATE, Media.BITS_PER_SAMPLE)
            } else {
                emptyArray()
            }
            val columns = arrayOf(
                Media._ID, Media.TITLE, Media.ARTIST, Media.ALBUM, Media.ALBUM_ID, Media.ALBUM_ARTIST, Media.GENRE,
                Media.DURATION, Media.TRACK, Media.YEAR, Media.MIME_TYPE, Media.BITRATE, AT,
            ) + quality
            val tracks = ArrayList<Track>()
            val files = ArrayList<Pair<String, Track>>()
            val playlists: List<Playlist>
            try {
                val found = context.contentResolver.query(
                    Media.getContentUri(MediaStore.VOLUME_EXTERNAL), columns, IN_FOLDER, arrayOf(folder.indexed, folder.like), null,
                )
                if (found == null) { // Android's index didn't answer
                    Log.w(TAG, "library: no answer")
                    return null
                }
                found.use { c ->
                    // What a file doesn't tell is null, or Android's own "<unknown>".
                    fun text(i: Int) = c.getString(i)?.takeIf { it.isNotBlank() && it != MediaStore.UNKNOWN_STRING }
                    while (c.moveToNext()) {
                        val place = c.getInt(8) // The disc in its thousands: 2003 is the second disc's third
                        val track = Track(
                            c.getLong(0), text(1).orEmpty(), text(2) ?: unknown, text(3).orEmpty(), c.getLong(4), text(5).orEmpty(),
                            text(6) ?: unknown, c.getLong(7), place / 1000, place % 1000, c.getInt(9), text(10).orEmpty(),
                            if (quality.isEmpty()) 0 else c.getInt(13), if (quality.isEmpty()) 0 else c.getInt(14), c.getInt(11),
                        )
                        tracks.add(track)
                        c.getString(12)?.let { files.add(it to track) }
                    }
                }
                playlists = playlists(context, folder, lazy { TrackFiles(files) }) ?: run {
                    Log.w(TAG, "playlists: no answer")
                    return null
                }
            } catch (e: RuntimeException) { // Access taken back meanwhile, or a volume that went
                Log.w(TAG, "library", e)
                return null
            }
            val order = Collator.getInstance().apply { strength = Collator.PRIMARY } // Without case and accents
            return of(folder, tracks, keyed(order), various, playlists)
        }

        /**
         * The playlist files of [folder] and the folders in it, each with the tracks of [files] it lists, made only
         * once a playlist is there. One that lists none of them is left out, as is one that can't be read. Null where
         * Android's index doesn't answer.
         */
        private fun playlists(context: Context, folder: Folder, files: Lazy<TrackFiles>): List<Playlist>? {
            val all = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            @Suppress("DEPRECATION") // Deprecated with Android's own playlists; still what marks a playlist file.
            val found = context.contentResolver.query(
                all, arrayOf(MediaStore.Files.FileColumns._ID, AT),
                "$IN_FOLDER AND ${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_PLAYLIST}",
                arrayOf(folder.indexed, folder.like), null,
            ) ?: return null
            return found.use { c ->
                ArrayList<Playlist>().apply {
                    while (c.moveToNext()) {
                        val path = c.getString(1) ?: continue
                        val file = path.substringAfterLast('/')
                        val tracks = try {
                            context.contentResolver.openInputStream(ContentUris.withAppendedId(all, c.getLong(0)))
                                ?.use { files.value.listed(entries(file, it), path.substringBeforeLast('/')) }
                        } catch (e: Exception) { // Gone meanwhile, or not what its name says
                            Log.w(TAG, "playlist $file", e)
                            null
                        }
                        if (!tracks.isNullOrEmpty()) add(Playlist(path, file.substringBeforeLast('.'), tracks))
                    }
                }
            }
        }
    }
}
