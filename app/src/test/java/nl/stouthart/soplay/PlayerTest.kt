package nl.stouthart.soplay

import android.content.Context
import android.media.AudioTrack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player as it is, with this folder's stand-ins for Android's own classes (android/). */
class PlayerTest {
    private val nas = Nas()
    private val context = Context(tempDir())
    private val player = Player(context, "RINCON_T") {}

    @After
    fun down() {
        player.stop()
        nas.close()
    }

    private fun queue(ms: Int, vararg names: String) {
        player.add(names.map { nas.put(it, ms) }, 0)
        player.set(player.queueUri, "")
    }

    private fun plays() {
        assertTrue(player.play())
        await("It doesn't play") { player.state == PlayState.PLAYING }
    }

    @Test(timeout = 20_000)
    fun theQueuePlaysToItsEnd() {
        queue(1_000, "a", "b")
        plays()
        await("Not the second track") { player.track == 2 }
        await("No end") { player.state == PlayState.STOPPED }
        assertNull(player.failure)
        assertEquals(1, player.track)
    }

    /** The Wi-Fi drops in a track's middle: the next Play goes on from where it broke off, not from the start. */
    @Test(timeout = 30_000)
    fun aTrackThatBreaksOffKeepsItsPlace() {
        context.getSharedPreferences("player", 0).edit().putInt("read_ahead_kb", 512).apply()
        nas.breaksOffAt = 4_000
        queue(60_000, "mix")
        plays()
        nas.breaksOffAt = 0
        val end = System.nanoTime() + 20_000_000_000
        while (player.state != PlayState.STOPPED && System.nanoTime() < end) Thread.sleep(20)
        assertTrue(player.failed)
        val at = player.positionMs
        assertTrue("Stopped at $at ms", at > 3_000)
        nas.breaksOffAt = -1
        plays()
        assertTrue("Goes on at ${player.positionMs} ms, not $at", player.positionMs >= at)
    }

    /** Stopped, a track taken out takes its place in it along: the same song after it starts at its beginning. */
    @Test(timeout = 20_000)
    fun aStoppedTrackTakenOutTakesItsPlaceAlong() {
        queue(10_000, "same", "other", "same")
        assertTrue(player.seek(4_500))
        assertTrue(player.remove(2))
        assertEquals(4_500L, player.positionMs)
        assertTrue(player.remove(1))
        assertEquals(1, player.tracks)
        assertEquals(0L, player.positionMs)
    }

    @Test(timeout = 20_000)
    fun aPausedTrackHearsWhatFollows() {
        queue(5_000, "a")
        plays()
        player.pause()
        Thread.sleep(200)
        val at = player.positionMs
        plays()
        await("It doesn't go on") { player.positionMs > at }
        player.pause()
        assertTrue(player.seek(4_500))
        plays()
        await("No end") { player.state == PlayState.STOPPED }
        plays()
        player.pause()
        Thread.sleep(200)
        val before = System.nanoTime()
        player.stop()
        assertTrue("A stop waited for the pause", System.nanoTime() - before < 400_000_000)
    }

    /** Android lets go of the stream mid-track: the output opened anew counts on from the track's count. */
    @Test(timeout = 30_000)
    fun underrunsStayWithTheTrackWhenItsOutputIsReopened() {
        queue(30_000, "a", "b")
        plays()
        try {
            AudioTrack.UNDERRUN_NEXT_WRITE.set(true)
            await("First underrun not shown") { player.underruns == 1 }
            AudioTrack.LOSE_NEXT_WRITE.set(true)
            await("The first output did not fail") { !AudioTrack.LOSE_NEXT_WRITE.get() }
            AudioTrack.UNDERRUN_NEXT_WRITE.set(true)
            await("Replacement output lost the first underrun") { player.underruns == 2 }
            assertTrue(player.jump(0, 1))
            await("Not playing the second track") { player.track == 2 && player.state == PlayState.PLAYING }
            assertEquals(0, player.underruns)
        } finally {
            AudioTrack.UNDERRUN_NEXT_WRITE.set(false)
            AudioTrack.LOSE_NEXT_WRITE.set(false)
        }
    }

    /** As from the lock screen, whose controls stay for a paused track. */
    @Test(timeout = 20_000)
    fun nextWhilePausedStaysPaused() {
        queue(5_000, "a", "b")
        plays()
        player.pause()
        assertTrue(player.jump(0, 1))
        assertEquals(2 to PlayState.PAUSED, player.track to player.state)
        plays()
    }
}
