package nl.stouthart.soplay

import android.content.Context
import android.media.AudioManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** The room's commands, as SoDeck sends them, and what the app hears of them. */
class RoomTest {
    private val nas = Nas()
    private val context = Context(tempDir()).apply {
        app = App().apply { getSharedPreferences("player", 0).edit().putBoolean("room", true).apply() }
    }
    private val player = Player(context, "RINCON_T", ::changed)
    private val speaker = Speaker(context, "RINCON_T", player)

    // The app's main thread, as App has it: one message for all the changes before it runs.
    private val main by lazy { Executors.newSingleThreadScheduledExecutor { Thread(it, "main").apply { isDaemon = true } } }
    private var message: ScheduledFuture<*>? = null
    private val shown = CopyOnWriteArrayList<String>() // Each time: the track, and whether it plays

    @Synchronized
    private fun changed(ms: Long) {
        if (ms <= 0) message?.cancel(false)
        if (message?.isDone != false) message = main.schedule({ shown += now() }, ms, TimeUnit.MILLISECONDS)
    }

    private fun now() = "${player.uri.substringAfterLast('/')} ${player.state}"

    @After
    fun down() {
        player.stop()
        nas.close()
        main.shutdownNow()
    }

    private fun send(action: String, vararg args: Pair<String, String>): Map<String, String> {
        val reply = speaker.handle(Call("AVTransport", action, args.joinToString("") { (k, v) -> "<$k>${escape(v)}</$k>" }))
        assertEquals(action, 0, reply.error)
        return reply.values.toMap()
    }

    private fun add(name: String, at: Int = 0, next: Boolean = false): Map<String, String> {
        val track = nas.put(name, 60_000)
        return send(
            "AddURIToQueue", "EnqueuedURI" to track.uri, "EnqueuedURIMetaData" to track.meta,
            "DesiredFirstTrackNumberEnqueued" to "$at", "EnqueueAsNext" to if (next) "1" else "0",
        )
    }

    private fun plays(name: String) {
        send("Play", "Speed" to "1")
        await("$name isn't shown as playing: $shown") { shown.lastOrNull() == "$name PLAYING" }
    }

    /** A favorite that is one track empties the queue, goes in and plays: the screen goes from the one to the other. */
    @Test(timeout = 20_000)
    fun anotherTrackInTheQueuesPlaceShowsNoEmptyRoom() {
        add("old")
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to "")
        plays("old")
        shown.clear()
        send("RemoveAllTracksFromQueue")
        Thread.sleep(20) // The network, between SoDeck's commands
        val at = add("new").getValue("FirstTrackNumberEnqueued")
        Thread.sleep(20)
        send("Seek", "Unit" to "TRACK_NR", "Target" to at)
        plays("new")
        assertTrue("Shown: $shown", shown.all { it.startsWith("new ") && !it.endsWith("STOPPED") })
        val told = send("GetPositionInfo")
        assertEquals("new", didl(told.getValue("TrackMetaData"), "dc:title"))
        assertEquals("By new", didl(told.getValue("TrackMetaData"), "dc:creator"))
    }

    @Test(timeout = 20_000)
    fun aClearedQueueIsShown() {
        add("old")
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to "")
        plays("old")
        send("RemoveAllTracksFromQueue")
        await("Shown: $shown") { shown.last() == " STOPPED" }
    }

    /** A long list takes more than one command: with shuffle on too, its tracks play next, in their order. */
    @Test(timeout = 20_000)
    fun playNextPlaysNextWithShuffleOn() {
        for (i in 1..10) add("t$i")
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to "")
        send("SetPlayMode", "NewPlayMode" to "SHUFFLE_NOREPEAT")
        add("n1", player.track + 1, next = true)
        add("n2", player.track + 2, next = true)
        val next = List(2) {
            player.jump(0, 1)
            player.uri.substringAfterLast('/')
        }
        assertEquals(listOf("n1", "n2"), next)
    }

    /** Its description tells it, as on SoPlay's own screen. */
    @Test(timeout = 20_000)
    fun aStoppedTrackHasItsLength() {
        add("a")
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to "")
        assertEquals("0:01:00", send("GetPositionInfo")["TrackDuration"])
    }

    /** A controller grays out what the room doesn't name: with nothing to play, all of its buttons, as a speaker's. */
    @Test(timeout = 20_000)
    fun anEmptyQueueHasNoButtons() {
        fun buttons() = send("GetCurrentTransportActions").getValue("Actions")
        assertEquals("Set", buttons())
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to "")
        assertEquals("Set", buttons())
        add("a")
        assertEquals("Set, Stop, Pause, Play, X_DLNA_SeekTime, Previous, X_DLNA_SeekTrackNr", buttons())
        add("b")
        assertEquals("Set, Stop, Pause, Play, X_DLNA_SeekTime, Next, Previous, X_DLNA_SeekTrackNr", buttons())
        send("RemoveAllTracksFromQueue")
        assertEquals("Set", buttons())
        send("SetAVTransportURI", "CurrentURI" to "http://stream.example.com/live", "CurrentURIMetaData" to "")
        assertEquals("Set, Stop, Pause, Play", buttons())
    }

    /**
     * A Play Android refuses the audio for, as while another app holds it, is an action that failed (501); one with
     * nothing to play is one the room can't take now (701), as a speaker answers.
     */
    @Test(timeout = 20_000)
    fun aPlayAndroidRefusesFailedWhereNothingToPlayIsNotAvailable() {
        fun play() = speaker.handle(Call("AVTransport", "Play", "<Speed>1</Speed>")).error
        assertEquals(701, play())
        add("a")
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to "")
        context.getSystemService(AudioManager::class.java).refuses = true
        assertEquals(501, play())
        assertEquals(PlayState.STOPPED, player.state)
    }

    /** The queue set to play has no description of its own, as at a speaker; an address keeps the one it came with. */
    @Test(timeout = 20_000)
    fun theQueueHasNoDescriptionAndAStationKeepsItsOwn() {
        val station = "<DIDL-Lite><item><dc:title>Radio</dc:title></item></DIDL-Lite>"
        send("SetAVTransportURI", "CurrentURI" to player.queueUri, "CurrentURIMetaData" to station)
        assertEquals("", send("GetMediaInfo").getValue("CurrentURIMetaData"))
        send("SetAVTransportURI", "CurrentURI" to "http://stream.example.com/live", "CurrentURIMetaData" to station)
        assertEquals(station, send("GetMediaInfo").getValue("CurrentURIMetaData"))
    }
}
