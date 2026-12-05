package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlacesTest {
    private val hour = 3_600_000L

    @Test
    fun aLongTrackKeepsThePlaceItWasLeftAt() {
        assertEquals(1_200_000L, placeLeft(1_200_000, hour))
        assertEquals(60_000L, placeLeft(60_000, 15 * 60_000L)) // Long from 15 minutes on
    }

    @Test
    fun aTrackLeftNearItsStartOrItsEndStartsOver() {
        assertEquals(0L, placeLeft(2_999, hour))
        assertEquals(0L, placeLeft(hour - 29_999, hour))
        assertEquals(hour - 30_000, placeLeft(hour - 30_000, hour))
    }

    @Test
    fun aSongKeepsNone() {
        assertNull(placeLeft(120_000, 15 * 60_000L - 1))
        assertNull(placeLeft(0, 0))
    }
}
