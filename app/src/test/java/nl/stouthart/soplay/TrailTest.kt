package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Test

class TrailTest {
    @Test
    fun bothNamesShowWholeWhileTheyFit() {
        assertEquals(100, aboveShare(900, 100, 200))
        assertEquals(400, aboveShare(900, 400, 500))
    }

    @Test
    fun theShorterNameStaysWhole() {
        assertEquals(100, aboveShare(900, 100, 2000)) // The page's own name ends in …
        assertEquals(800, aboveShare(900, 2000, 100)) // The level above does
        assertEquals(400, aboveShare(900, 400, 2000)) // As long as its share: whole
    }

    @Test
    fun twoLongNamesShareFourToFive() {
        assertEquals(400, aboveShare(900, 2000, 3000))
        assertEquals(400, aboveShare(900, 401, 3000))
        assertEquals(0, aboveShare(0, 100, 100))
    }

    @Test
    fun theAppsNameWholeOrNone() {
        assertEquals(300, wholeAbove(900, 300, 600))
        assertEquals(0, wholeAbove(900, 300, 601)) // The page's name alone
        assertEquals(0, wholeAbove(0, 300, 0))
    }
}
