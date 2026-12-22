package nl.stouthart.soplay

import android.media.AudioFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class PackTest {
    /** The packing as it was, a sample at a time: what the bulk one must match, byte for byte. */
    private fun oneByOne(data: ByteBuffer, offset: Int, size: Int, encoding: Int): ByteArray {
        val from = data.duplicate().order(ByteOrder.nativeOrder())
        from.limit(offset + size).position(offset)
        val to = ByteBuffer.allocate(size)
        while (from.remaining() >= 4) {
            val v = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                Math.round(from.float * 8388608f).coerceIn(-8388608, 8388607)
            } else {
                from.int shr 8
            }
            to.put(v.toByte()).put((v shr 8).toByte()).put((v shr 16).toByte())
        }
        return to.array().copyOf(to.position())
    }

    private fun packed(packer: Packer, data: ByteBuffer, offset: Int, size: Int, encoding: Int): ByteArray {
        val to = ByteBuffer.allocateDirect(size)
        val n = packer.pack(data, offset, size, encoding, to)
        assertEquals(n, to.position())
        return ByteArray(n) { to.get(it) }
    }

    /** [samples] behind a byte that isn't the stream's, as an offset into a decoder's buffer; one stray byte after. */
    private fun block(samples: Int, put: (ByteBuffer, Int) -> Unit) =
        ByteBuffer.allocateDirect(1 + 4 * samples + 1).order(ByteOrder.nativeOrder()).also { b ->
            b.put(0, 99)
            repeat(samples) { put(b, 1 + 4 * it) }
        }

    @Test
    fun floatsAsTheyWere() {
        val edges = floatArrayOf(0f, -0f, 1f, -1f, 1.5f, -1.5f, 0.5f / 8388608f, -0.5f / 8388608f, 1.5f / 8388608f,
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MIN_VALUE, 8388607f / 8388608f)
        val r = Random(7)
        val samples = FloatArray(4096) { if (it < edges.size) edges[it] else r.nextFloat() * 2.2f - 1.1f }
        val data = block(samples.size) { b, at -> b.putFloat(at, samples[(at - 1) / 4]) }
        val packer = Packer()
        for (size in intArrayOf(4 * samples.size, 4 * 100, 4 * samples.size + 1, 0)) { // A partial sample is left out
            assertArrayEquals(oneByOne(data, 1, size, AudioFormat.ENCODING_PCM_FLOAT),
                packed(packer, data, 1, size, AudioFormat.ENCODING_PCM_FLOAT))
        }
    }

    @Test
    fun thirtyTwoBitAsItWas() {
        val r = Random(11)
        val edges = intArrayOf(0, -1, 1, 255, 256, -256, Int.MAX_VALUE, Int.MIN_VALUE)
        val samples = IntArray(4096) { if (it < edges.size) edges[it] else r.nextInt() }
        val data = block(samples.size) { b, at -> b.putInt(at, samples[(at - 1) / 4]) }
        val packer = Packer()
        for (size in intArrayOf(4 * samples.size, 4 * 3, 4 * samples.size)) {
            assertArrayEquals(oneByOne(data, 1, size, AudioFormat.ENCODING_PCM_32BIT),
                packed(packer, data, 1, size, AudioFormat.ENCODING_PCM_32BIT))
        }
    }
}
