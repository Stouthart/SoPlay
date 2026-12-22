package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Collator
import java.util.Locale

class LibraryTest {
    private val music = Folder("primary", "Music")

    private fun track(
        id: Long,
        title: String,
        album: Long,
        artist: String = "Artist",
        albumArtist: String = "",
        genre: String = "Jazz",
        place: Int = 0,
        year: Int = 0,
        name: String = "Album $album",
    ) = Track(id, title, artist, name, album, albumArtist, genre, 60_000, place / 1000, place % 1000, year, "audio/flac", 44100, 16)

    private fun library(vararg tracks: Track) = Library.of(music, tracks.asList(), String.CASE_INSENSITIVE_ORDER, "Various")

    @Test
    fun aRowTellsTheFormatAsDeckDoes() {
        assertEquals("FLAC 44.1 kHz 16-bit", quality("audio/flac", 44100, 16, 900))
        assertEquals("WAV 96 kHz 24-bit", quality("audio/x-wav", 96000, 24, 4608))
        assertEquals("MP3 320 kb/s 44.1 kHz", quality("audio/mpeg", 44100, 16, 320))
        assertEquals("M4A 256 kb/s 48 kHz", quality("audio/mp4", 48000, 0, 256))
        assertEquals("MP3 44.1 kHz", quality("audio/mpeg", 44100, 16, 0))
        assertEquals("FLAC", quality("audio/flac", 0, 0, 0))
        assertEquals("", quality("*", 0, 0, 0))
    }

    @Test
    fun aTrackReadsTheSameInTheQueue() {
        val t = Track(1, "T", "Miles", "Kind", 3, "", "Jazz", 225_000, 0, 3, 1959, "audio/mpeg", 44100, 0, 320_000)
        assertEquals("Miles · 3:45 · MP3 320 kb/s 44.1 kHz", detail(t))
        assertEquals(detail(t), detail(Item(trackUri(1), describe(t))))
        val lossless = t.copy(mime = "audio/flac", rate = 96000, bits = 24, bitrate = 2_304_000)
        assertEquals("Miles · 3:45 · FLAC 96 kHz 24-bit", detail(Item(trackUri(1), describe(lossless))))
        assertEquals("", detail(Item("", "")))
    }

    @Test
    fun aServiceTrackShowsNoFormatInTheQueue() {
        val url = "http://deck/file?u=x-sonos-http%3Atrack%253a1%253a5.mp3&s=ab"
        val meta = """<dc:creator>Miles</dc:creator><res protocolInfo="http-get:*:audio/mpeg:*" duration="0:03:45"></res>"""
        assertEquals("Miles · 3:45", detail(Item(url, meta)))
    }

    @Test
    fun aTrackIsDescribedAsAControllerReadsIt() {
        val t = Track(12, "Blue & <Green>", "Miles", "Kind", 3, "", "Jazz", 225_000, 0, 3, 1959, "audio/flac", 96000, 24, 2_304_000)
        val meta = describe(t)
        assertEquals("Blue & <Green>", didl(meta, "dc:title"))
        assertEquals("Miles", didl(meta, "dc:creator"))
        assertEquals("Kind", didl(meta, "upnp:album"))
        assertEquals("3", didl(meta, "upnp:originalTrackNumber"))
        assertEquals("content://media/external/audio/media/12", didl(meta, "res"))
        assertEquals(225_000, didlDuration(meta))
        assertTrue("protocolInfo=\"http-get:*:audio/flac:*\"" in meta)
        assertTrue("sampleFrequency=\"96000\"" in meta)
        assertTrue("bitsPerSample=\"24\"" in meta)
        assertTrue("bitrate=\"288000\"" in meta) // Bytes a second
        assertEquals(2304, didlKbps(meta))
    }

    @Test
    fun whatTheIndexDoesNotTellIsLeftOut() {
        val meta = describe(Track(1, "T", "", "", 1, "", "", 0, 0, 0, 0, "", 0, 0))
        assertFalse("sampleFrequency" in meta)
        assertFalse("bitsPerSample" in meta)
        assertFalse("bitrate" in meta)
        assertEquals(0, didlKbps(meta))
        assertFalse("duration=" in meta)
        assertNull(didl(meta, "dc:creator"))
        assertNull(didl(meta, "upnp:album"))
        assertEquals(0, didlDuration(meta))
    }

    @Test
    fun aCoverPathNamesItsTrack() {
        val uri = trackUri(42)
        assertEquals(uri, coverTrack(coverPath(uri)))
        assertEquals(coverPath(uri), didl(describe(Track(42, "T", "", "", 1, "", "", 0, 0, 0, 0, "", 0, 0)), "upnp:albumArtURI"))
        assertNull(coverTrack("/getaa?s=1&u=http%3A%2F%2Fhost%2Ftrack.flac"))
        assertNull(coverTrack("/getaa?s=1&u=content%3A%2F%2Fsettings%2Fsystem"))
        assertNull(coverTrack("/getaa?s=1&u=%zz"))
        assertNull(coverTrack("/getaa?s=1"))
        assertNull(coverTrack("/xml/device_description.xml"))
    }

    @Test
    fun onlyALibraryFileIsALocalTrack() {
        assertTrue(localTrack("content://media/external/audio/media/7"))
        assertEquals(7L, trackId("content://media/external/audio/media/7"))
        assertFalse(localTrack("content://media/external/audio/media/9223372036854775808")) // No number Android gives
        assertNull(trackId("http://nas/7"))
        assertFalse(localTrack("content://media/external/audio/media/7/../8"))
        assertFalse(localTrack("content://media/external/images/media/7"))
        assertFalse(localTrack("content://com.other.app/7"))
        assertFalse(localTrack("file:///sdcard/Music/a.flac"))
        assertEquals("content://media/external/audio/media/7", playable("content://media/external/audio/media/7"))
        assertEquals("http://host/a.flac", playable("http://host/a.flac"))
        assertNull(playable("x-file-cifs://nas/music/a.flac"))
    }

    @Test
    fun aFolderIsReadFromThePickersName() {
        assertEquals(Folder("primary", "Music/Jazz"), folderOf("primary:Music/Jazz"))
        assertEquals(Folder("primary", ""), folderOf("primary:"))
        assertEquals(Folder("1A2B-3C4D", "Music"), folderOf("1A2B-3C4D:Music/"))
        assertNull(folderOf("raw:/storage/emulated/0/Music"))
        assertNull(folderOf("Music"))
    }

    @Test
    fun aFolderMatchesItselfAndWhatIsInIt() {
        assertEquals("Music/%", Folder("primary", "Music").like)
        assertEquals("%", Folder("primary", "").like)
        assertEquals("My\\_Music/100\\%/%", Folder("primary", "My_Music/100%").like)
        assertEquals("external_primary", Folder("primary", "Music").indexed)
        assertEquals("1a2b-3c4d", Folder("1A2B-3C4D", "Music").indexed)
        assertEquals("Music", Folder("primary", "Music").name)
        assertEquals("/", Folder("primary", "").name)
        assertEquals("1A2B-3C4D: Music", Folder("1A2B-3C4D", "Music").name)
    }

    @Test
    fun tracksPlayByDiscAndNumber() {
        val l = library(track(1, "b", 1, place = 2001), track(2, "c", 1, place = 1002), track(3, "a", 1, place = 1001), track(4, "z", 1))
        assertEquals(listOf(4L, 3L, 2L, 1L), l.albums.single().tracks.map { it.id })
        assertTrue(l.albums.single().discs)
        assertEquals(4, l.tracks)
    }

    @Test
    fun songsAreAllTracksByTitleThenArtist() {
        val l = library(track(1, "b", 1, artist = "X"), track(2, "A", 2, artist = "Y"), track(3, "a", 1, artist = "X"), track(4, "c", 3))
        assertEquals(listOf(3L, 2L, 1L, 4L), l.songs.map { it.id })
    }

    @Test
    fun anAlbumsArtistIsItsOwnThenTheTracksThenVarious() {
        val l = library(
            track(1, "a", 1, artist = "X", albumArtist = "Own"),
            track(2, "b", 1, artist = "Y"),
            track(3, "a", 2, artist = "X"),
            track(4, "b", 2, artist = "X"),
            track(5, "a", 3, artist = "X"),
            track(6, "b", 3, artist = "Y"),
        )
        assertEquals(listOf("Own", "X", "Various"), l.albums.map { it.artist })
        assertEquals(listOf("Own", "Various", "X"), l.artists.map { it.name })
    }

    @Test
    fun albumsGoByTitleAndAnArtistsByYear() {
        val l = library(
            track(1, "a", 2, year = 1990),
            track(2, "a", 1, year = 2001),
            track(3, "a", 3, year = 1985),
        )
        assertEquals(listOf("Album 1", "Album 2", "Album 3"), l.albums.map { it.title })
        assertEquals(listOf(1985, 1990, 2001), l.artists.single().albums.map { it.year })
    }

    @Test
    fun aGenreHasItsTracksByTitle() {
        val l = library(track(1, "b", 1, genre = "Jazz"), track(2, "b", 1, genre = "Blues"), track(3, "a", 2, genre = "jazz"), track(4, "c", 3, genre = "Jazz"))
        assertEquals(listOf("Blues", "Jazz"), l.genres.map { it.name }) // "Jazz" and "jazz" are one genre
        assertEquals(listOf(2L), l.genres[0].tracks.map { it.id })
        assertEquals(listOf(3L, 1L, 4L), l.genres[1].tracks.map { it.id })
    }

    @Test
    fun playlistsGoByNameAndOneIsTheSameUntilItListsAnother() {
        val t = track(1, "a", 1)
        val named = listOf(Playlist("/b.m3u", "b", listOf(t)), Playlist("/a.m3u", "A", listOf(t)))
        val l = Library.of(music, listOf(t), String.CASE_INSENSITIVE_ORDER, "Various", named)
        assertEquals(listOf("A", "b"), l.playlists.map { it.name })
        assertTrue(named[0].same(Playlist("/b.m3u", "b", listOf(t.copy()))))
        assertFalse(named[0].same(Playlist("/b.m3u", "b", listOf(t, t))))
    }

    @Test
    fun aGenreInTwoSpellingsIsOne() {
        val l = library(track(1, "a", 1, genre = "Podcast"), track(2, "b", 1, genre = "podcast"))
        assertEquals(listOf("Podcast"), l.genres.map { it.name })
        assertEquals(listOf(1L, 2L), l.genres.single().tracks.map { it.id })
    }

    @Test
    fun anArtistsLeadingTheIsPassedOverInTheirOrder() {
        val names = listOf("Tangent", "The Beacons", "Aurora", "THE Cobalts", "Thea")
        val l = library(*names.mapIndexed { i, n -> track(i + 1L, "t$i", i + 1L, artist = n) }.toTypedArray())
        assertEquals(listOf("Aurora", "The Beacons", "THE Cobalts", "Tangent", "Thea"), l.artists.map { it.name })
    }

    @Test
    fun anArtistInTwoSpellingsIsOne() {
        val l = library(
            track(1, "a", 1, artist = "Some Band", year = 2001),
            track(2, "b", 2, artist = "SOME BAND", year = 1999),
            track(3, "c", 3, artist = "Other"),
        )
        assertEquals(listOf("Other", "SOME BAND"), l.artists.map { it.name })
        assertEquals(listOf(2L, 1L), l.artists[1].albums.map { it.id }) // Both, by year
    }

    @Test
    fun albumsOfOneTitleAndArtistAreOneAlbum() {
        // As Android's index has them for files in two folders: two album numbers, one name.
        val l = library(
            track(1, "Episode 2", 7, artist = "X", name = "Radio", year = 2026),
            track(2, "Episode 1", 4, artist = "X", name = "Radio", year = 2025),
            track(3, "Episode 3", 7, artist = "X", name = "radio"),
            track(4, "Hits", 8, artist = "Y", name = "Radio"),
        )
        assertEquals(listOf(4L, 8L), l.albums.map { it.id }) // X's under the lower number; Y's of that title stays its own
        assertEquals(listOf(2L, 1L, 3L), l.albums[0].tracks.map { it.id })
        assertEquals(2026, l.albums[0].year)
        assertEquals(listOf(1, 1), l.artists.map { it.albums.size })
    }

    @Test
    fun playModesAreSonoss() {
        assertEquals("NORMAL", playMode(false, ""))
        assertEquals("REPEAT_ALL", playMode(false, "all"))
        assertEquals("REPEAT_ONE", playMode(false, "one"))
        assertEquals("SHUFFLE_NOREPEAT", playMode(true, ""))
        assertEquals("SHUFFLE", playMode(true, "all"))
        assertEquals("SHUFFLE_REPEAT_ONE", playMode(true, "one"))
    }

    @Test
    fun aLengthIsReadFromADescription() {
        assertEquals(225_000, didlDuration("<res protocolInfo=\"http-get:*:audio/flac:*\" duration=\"0:03:45.000\">http://h/a</res>"))
        assertEquals(0, didlDuration("<res protocolInfo=\"x\">http://h/a</res>"))
        assertEquals(0, didlDuration("<res duration=\"soon\">http://h/a</res>"))
    }

    @Test
    fun aBitRateIsReadFromADescription() {
        assertEquals(320, didlKbps("<res protocolInfo=\"http-get:*:audio/mpeg:*\" bitrate=\"40000\">http://h/a</res>"))
        assertEquals(245, didlKbps("<res bitrate=\"30662\" duration=\"0:03:45\">http://h/a</res>"))
        assertEquals(0, didlKbps("<res bitrate=\"soon\">http://h/a</res>"))
        assertEquals(0, didlKbps("<res protocolInfo=\"x\">http://h/a</res>"))
    }

    @Test
    fun aQueuedTracksCoverIsItsWebAddress() {
        val art = "http://192.168.8.2:9790/minimserver/*/music/A*20B/Folder.jpg?x=1&amp;y=2"
        assertEquals("http://192.168.8.2:9790/minimserver/*/music/A*20B/Folder.jpg?x=1&y=2",
            didlCover("<dc:title>Birdland</dc:title><upnp:albumArtURI>$art</upnp:albumArtURI>"))
        assertEquals("https://h/art", didlCover("<upnp:albumArtURI dlna:profileID=\"JPEG_TN\">https://h/art</upnp:albumArtURI>"))
        assertEquals(null, didlCover("<upnp:albumArtURI>/getaa?s=1&amp;u=x</upnp:albumArtURI>")) // A speaker's own, without a host
        assertEquals(null, didlCover("<upnp:albumArtURI></upnp:albumArtURI>"))
        assertEquals(null, didlCover("<dc:title>Birdland</dc:title>"))
    }

    @Test
    fun anAlbumReadAnewIsTheSameUntilATrackChanges() {
        val was = library(track(1, "One", 7, place = 1), track(2, "Two", 7, place = 2))
        val again = library(track(1, "One", 7, place = 1), track(2, "Two", 7, place = 2))
        assertTrue(was.albums[0].same(again.albums[0]))
        assertTrue(was.artists[0].same(again.artists[0]))
        assertTrue(was.genres[0].same(again.genres[0]))
        val more = library(track(1, "One", 7, place = 1), track(2, "Two", 7, place = 2), track(3, "Three", 7, place = 3))
        assertFalse(was.albums[0].same(more.albums[0]))
        assertFalse(was.artists[0].same(more.artists[0]))
        assertFalse(was.genres[0].same(more.genres[0]))
        val renamed = library(track(1, "One", 7, place = 1), track(2, "Deux", 7, place = 2))
        assertFalse(was.albums[0].same(renamed.albums[0]))
    }

    @Test
    fun timesShowAsAClockDoes() {
        assertEquals("0:00", time(0))
        assertEquals("3:45", time(225_999))
        assertEquals("1:02:03", time(3_723_000))
        assertEquals("44.1 kHz", khz(44100))
        assertEquals("96 kHz", khz(96000))
    }

    @Test
    fun namesByTheirKeysGoAsTheCollatorHasThem() {
        val order = Collator.getInstance(Locale.US).apply { strength = Collator.PRIMARY } // As the library's
        val names = listOf("Zoë", "zoe", "Émile", "emile", "The Who", "Ábba", "abba", "Abba", "", "10cc", "2Pac", "Øystein")
        assertEquals(names.sortedWith(order), names.sortedWith(keyed(order)))
    }
}
