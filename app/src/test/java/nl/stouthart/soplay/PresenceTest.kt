package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceTest {
    @Test
    fun anUntitledStreamDoesNotShowItsCredentialsInMediaControls() {
        assertEquals("music.example", mediaTitle("", "https://user:test@music.example/private-token?token=private#part"))
        assertEquals("station.example", mediaTitle("", "x-rincon-mp3radio://station.example/?token=private"))
        assertEquals("radio_station.local", mediaTitle("", "http://radio_station.local:8000/live")) // A name URI refuses
        assertEquals("Station", mediaTitle("<dc:title>Station</dc:title>", "https://station.example/live?token=private"))
    }

    @Test
    fun musicAtAnotherRateStartsTheStandInAnew() {
        assertTrue(restartsStandIn(playing = true, started = true, rate = 48000, was = 44100))
        assertTrue(restartsStandIn(playing = true, started = true, rate = 96000, was = 48000))
    }

    @Test
    fun theSameRateOrNoneKnownLeavesItPlaying() {
        assertFalse(restartsStandIn(playing = true, started = true, rate = 44100, was = 44100)) // The next track alike
        assertFalse(restartsStandIn(playing = true, started = true, rate = 0, was = 44100)) // Loading: no rate yet
    }

    @Test
    fun theFirstKnownRateRestartsAStandInThatStartedWhileLoading() {
        assertTrue(restartsStandIn(playing = true, started = true, rate = 48000, was = 0))
    }

    @Test
    fun aPausedOrUnstartedOneIsLeftToPlayAndPause() {
        assertFalse(restartsStandIn(playing = false, started = true, rate = 48000, was = 44100)) // Paused: it pauses
        assertFalse(restartsStandIn(playing = true, started = false, rate = 48000, was = 44100)) // It starts anyway
    }

    /** A DAC's name without its class or its driver's word for what it does, as SoDeck shows it. */
    @Test
    fun aDeviceIsCalledByItsOwnName() {
        assertEquals("Cayin RU7", deviceName("USB-Audio - Cayin RU7 Playback"))
        assertEquals("Cayin RU7", deviceName("USB Audio - Cayin RU7"))
        assertEquals("Playback Pro", deviceName("Playback Pro"))
        assertEquals(null, deviceName(" Playback"))
    }
}
