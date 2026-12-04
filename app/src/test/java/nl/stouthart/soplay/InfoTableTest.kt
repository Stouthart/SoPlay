package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Test

class InfoTableTest {
    /** A file's first bytes: [before] of an ID3 tag (0 for none), then a frame with [name] and [flags] where a reader looks. */
    private fun file(before: Int, name: String, flags: Int, mono: Boolean = false, half: Boolean = false): ByteArray {
        val side = if (half) (if (mono) 9 else 17) else (if (mono) 17 else 32)
        val bytes = ByteArray(before + 4 + side + 8)
        if (before > 0) {
            val size = before - 10
            "ID3".toByteArray().copyInto(bytes)
            for (i in 0..3) bytes[6 + i] = (size shr (7 * (3 - i)) and 0x7F).toByte()
        }
        bytes[before] = 0xFF.toByte()
        bytes[before + 1] = (if (half) 0xF3 else 0xFB).toByte() // Layer III, of MPEG-2 or MPEG-1
        bytes[before + 2] = 0xE0.toByte()
        bytes[before + 3] = (if (mono) 0xC0 else 0x40).toByte()
        name.toByteArray(Charsets.ISO_8859_1).copyInto(bytes, before + 4 + side)
        bytes[before + 4 + side + 7] = flags.toByte()
        return bytes
    }

    private fun table(bytes: ByteArray) = infoTable { at, into ->
        val n = minOf(into.size.toLong(), bytes.size - at).toInt().coerceAtLeast(0)
        bytes.copyInto(into, 0, at.toInt(), at.toInt() + n)
        n
    }

    @Test
    fun theTablesBitIsFoundAfterTheFramesStart() {
        assertEquals(4L + 32 + 7, table(file(0, "Info", 0x0F)))
        assertEquals(4L + 17 + 7, table(file(0, "Info", 0x0F, mono = true)))
        assertEquals(4L + 17 + 7, table(file(0, "Info", 0x0F, half = true)))
        assertEquals(4L + 9 + 7, table(file(0, "Info", 0x0F, mono = true, half = true)))
    }

    @Test
    fun anId3TagIsSkipped() {
        assertEquals(47634L + 4 + 32 + 7, table(file(47634, "Info", 0x0F)))
    }

    @Test
    fun otherFilesAreLeftAsTheyAre() {
        assertEquals(-1L, table(file(0, "Xing", 0x0F))) // A changing bit rate: its table is all there is to seek by
        assertEquals(-1L, table(file(0, "Info", 0x03))) // No table
        assertEquals(-1L, table(file(0, "\u0000\u0000\u0000\u0000", 0))) // A frame of sound
        assertEquals(-1L, table("fLaC".toByteArray() + ByteArray(60)))
        assertEquals(-1L, table(ByteArray(3)))
    }
}
