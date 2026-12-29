package nl.stouthart.soplay

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputTest {
    /** Direct is bit-perfect: a lossless track of up to 24 bits reaches the direct output as it is. */
    @Test
    fun aLosslessTrackAsItIsIsDirect() {
        assertTrue(untouched("audio/flac", 16, 16))
        assertTrue(untouched("audio/flac", 24, 24)) // Decoded as float, which holds 24 bits exactly
        assertTrue(untouched("audio/raw", 24, 24)) // A WAV's packed 24-bit
        assertTrue(untouched("audio/raw", 16, 24)) // Widened: every sample as it is, a zero byte below it
    }

    @Test
    fun aLossyOrCutTrackIsNot() {
        assertFalse(untouched("audio/mpeg", 16, 16))
        assertFalse(untouched("audio/mp4a-latm", 16, 16))
        assertFalse(untouched("audio/vorbis", 16, 16))
        assertFalse(untouched("audio/opus", 16, 16))
        assertFalse(untouched("audio/raw", 32, 24)) // A WAV's 32-bit or float samples, packed to 24-bit
        assertFalse(untouched("audio/flac", 32, 24))
        assertFalse(untouched("audio/flac", 24, 16)) // A decoder that handed out 16-bit
        assertFalse(untouched("audio/flac", 0, 16)) // No STREAMINFO depth: 16-bit output proves nothing about the source
    }

    /** A DAC plugged in or headphones that connect pause the music; what Android had already doesn't. */
    @Test
    fun aNewOutputThatTakesTheMusicPausesIt() {
        val known = mutableSetOf(2, 5) // As the service starts: the speaker and a headset jack
        assertFalse(newOutput(known, 2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, sink = true)) // Named again at the start
        assertFalse(newOutput(known, 5, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, sink = true))
        assertTrue(newOutput(known, 31, AudioDeviceInfo.TYPE_USB_DEVICE, sink = true))
        assertFalse(newOutput(known, 31, AudioDeviceInfo.TYPE_USB_DEVICE, sink = true)) // Told twice: once
        assertTrue(newOutput(known, 40, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, sink = true))
        assertTrue(newOutput(known, 41, AudioDeviceInfo.TYPE_BLE_HEADSET, sink = true))
        assertTrue(newOutput(known, 6, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, sink = true)) // Plugged in anew: a new id
    }

    @Test
    fun aDeviceTheMusicDoesNotGoToPlaysOn() {
        val known = mutableSetOf<Int>()
        assertFalse(newOutput(known, 32, AudioDeviceInfo.TYPE_USB_DEVICE, sink = false)) // A DAC's microphone side
        assertFalse(newOutput(known, 42, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, sink = true)) // A call's headset
        assertFalse(newOutput(known, 50, AudioDeviceInfo.TYPE_REMOTE_SUBMIX, sink = true)) // A screen recording
    }
}
