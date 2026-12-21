package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class PlaylistsTest {
    private fun listed(name: String, text: String) = entries(name, text.byteInputStream())

    @Test
    fun anM3uListsItsLinesThatAreNoComments() {
        assertEquals(listOf("b.mp3", "sub/a.mp3"), listed("A.M3U", "\uFEFF#EXTM3U\r\n#EXTINF:-1,B\r\nb.mp3\r\n\r\nsub\\a.mp3\r\n"))
        assertEquals(listOf("a.mp3"), listed("a.m3u8", "a.mp3"))
        assertEquals(emptyList<String>(), listed("a.txt", "a.mp3"))
    }

    @Test
    fun aPlsListsByItsNumbers() {
        val pls = "[playlist]\nFile10=c.mp3\nFile2=b.mp3\nTitle1=One\nFile1=a.mp3\nNumberOfEntries=3\n"
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), listed("a.pls", pls))
    }

    @Test
    fun aWplAndAnXspfListWhatTheirElementsName() {
        val wpl = "<?wpl version=\"1.0\"?><smil><head><title>T</title></head><body><seq>" +
            "<media src=\"..\\A &amp; B\\one.mp3\"/><media src=\"two.mp3\"/></seq></body></smil>"
        assertEquals(listOf("../A & B/one.mp3", "two.mp3"), listed("a.wpl", wpl))
        val xspf = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><playlist version=\"1\" xmlns=\"http://xspf.org/ns/0/\">" +
            "<trackList><track><location>one.mp3</location></track><track><location>two.mp3</location></track></trackList></playlist>"
        assertEquals(listOf("one.mp3", "two.mp3"), listed("a.xspf", xspf))
    }

    @Test
    fun aPlaylistOver4MiBIsNotReadAtAll() {
        val song = "one.mp3\n"
        val full = song + "#" + "x".repeat(4 * 1024 * 1024 - song.length - 1)
        assertEquals(listOf("one.mp3"), listed("a.m3u", full))
        assertThrows(IOException::class.java) { listed("a.m3u", full + "x") }
    }

    @Test
    fun anEntryIsMatchedByItsPathThenByANameThatOneTrackHas() {
        fun track(id: Long) = Track(id, "T$id", "", "", 1, "", "", 0, 0, 0, 0, "", 0, 0)
        val files = TrackFiles(
            listOf("/s/Music/P/a.mp3" to track(1), "/s/Music/P/Old/b.mp3" to track(2), "/s/Music/x/c.mp3" to track(3), "/s/Music/y/c.mp3" to track(4)),
        )
        fun ids(vararg entries: String) = files.listed(entries.asList(), "/s/Music/P").map { it.id }
        assertEquals(listOf(2L, 1L, 1L), ids("Old/b.mp3", "./a.mp3", "A.MP3")) // In the file's order, a track as often as listed
        assertEquals(listOf(3L, 4L), ids("../x/c.mp3", "/s/Music/y/c.mp3"))
        assertEquals(listOf(2L), ids("C:/Music/b.mp3")) // Another computer's path: by the file's name
        assertEquals(emptyList<Long>(), ids("c.mp3", "gone.mp3")) // Two have that name; none has the other
        assertEquals(listOf(1L, 2L), ids("a.mp3", "x\u0000y.mp3", "Old/b.mp3")) // A line that is no path costs itself alone
    }

    @Test
    fun followingAPlaylistDoesNotPickTheFirstCopyOfARepeatedTrack() {
        val one = Track(1, "One", "", "", 1, "", "", 0, 0, 0, 0, "", 0, 0)
        val two = one.copy(id = 2)
        val playlist = listOf(one, two, one)

        assertEquals(-1, playlist.rowOf(one.uri))
        assertEquals(1, playlist.rowOf(two.uri))
        assertEquals(-1, playlist.rowOf("http://nas/two.mp3"))
        assertEquals(-1, playlist.rowOf(two.uri.replaceAfterLast('/', "02")))
    }
}
