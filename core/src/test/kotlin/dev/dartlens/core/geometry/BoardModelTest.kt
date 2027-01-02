package dev.dartlens.core.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoardModelTest {

    @Test
    fun everyScoringSegmentIsMappedAtItsCentre() {
        var count = 0
        for (number in 1..20) {
            for (mult in 1..3) {
                val seg = Segment(number, mult)
                val c = BoardModel.segmentCenter(seg)
                assertNotNull("centre for $seg", c)
                val hit = BoardModel.scoreAt(c!!.x, c.y)
                assertEquals("segment at centre of ${seg.label}", seg, hit.segment)
                assertEquals(seg.score, hit.segment.score)
                assertTrue(hit.onBoard)
                count++
            }
        }
        assertEquals(60, count)
        assertEquals(Segment(25, 1), BoardModel.scoreAt(11.0, 0.0).segment)
        assertEquals(Segment(25, 1), BoardModel.scoreAt(-9.0, 9.0).segment)
        assertEquals(Segment(25, 2), BoardModel.scoreAt(0.0, 0.0).segment)
        assertEquals(50, BoardModel.scoreAt(3.0, -2.0).segment.score)
        assertEquals(25, BoardModel.scoreAt(12.0, 0.0).segment.score)
    }

    @Test
    fun sectorOrderAndOrientationFollowTheStandardBoard() {
        // Clockwise from the top: 20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5
        val expected = intArrayOf(20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5)
        for (i in 0 until 20) {
            val angle = i * 18.0
            val p = BoardModel.pointAt(60.0, angle)
            val hit = BoardModel.scoreAt(p.x, p.y)
            assertEquals("sector $i", expected[i], hit.segment.number)
            assertEquals(1, hit.segment.multiplier)
        }
        // 90 degrees clockwise from the top is sector 6, 180 is 3, 270 is 11.
        assertEquals(6, BoardModel.scoreAt(60.0, 0.0).segment.number)
        assertEquals(3, BoardModel.scoreAt(0.0, -60.0).segment.number)
        assertEquals(11, BoardModel.scoreAt(-60.0, 0.0).segment.number)
    }

    @Test
    fun ringBoundariesUseStandardDimensions() {
        val top = 0.0
        fun at(r: Double, deg: Double = top): BoardHit {
            val p = BoardModel.pointAt(r, deg)
            return BoardModel.scoreAt(p.x, p.y)
        }
        assertEquals(Segment.INNER_BULL, at(6.34).segment)
        assertEquals(Segment.OUTER_BULL, at(6.36).segment)
        assertEquals(Segment.OUTER_BULL, at(15.89).segment)
        assertEquals(Segment.single(20), at(15.91).segment)
        assertEquals(Segment.single(20), at(98.99).segment)
        assertEquals(Segment.triple(20), at(99.01).segment)
        assertEquals(Segment.triple(20), at(106.99).segment)
        assertEquals(Segment.single(20), at(107.01).segment)
        assertEquals(Segment.single(20), at(161.99).segment)
        assertEquals(Segment.double(20), at(162.01).segment)
        assertEquals(Segment.double(20), at(169.99).segment)
        val miss = at(170.01)
        assertEquals(0, miss.segment.score)
        assertFalse(miss.onBoard)
        assertEquals(Segment.MISS, at(260.0).segment)
    }

    @Test
    fun wireAndBoundaryDistancesAreReported() {
        // 0.2 mm off the 20/1 wire at radius 60 mm.
        val wireAngle = 9.0
        val deltaDeg = Math.toDegrees(0.2 / 60.0)
        val justLeft = BoardModel.pointAt(60.0, wireAngle - deltaDeg)
        val justRight = BoardModel.pointAt(60.0, wireAngle + deltaDeg)
        val hl = BoardModel.scoreAt(justLeft.x, justLeft.y)
        val hr = BoardModel.scoreAt(justRight.x, justRight.y)
        assertEquals(20, hl.segment.number)
        assertEquals(1, hr.segment.number)
        assertEquals(0.2, hl.boundaryDistanceMm, 0.02)
        assertEquals(0.2, hr.boundaryDistanceMm, 0.02)
        assertEquals("wire", hl.nearestBoundary)
        // 2 mm outside the double ring.
        val out = BoardModel.scoreAt(172.0, 0.0)
        assertEquals(0, out.segment.score)
        assertEquals(2.0, out.boundaryDistanceMm, 1e-6)
    }

    @Test
    fun segmentLabelsParseRoundTrip() {
        val samples = listOf(
            Segment.single(1), Segment.single(20), Segment.double(16), Segment.triple(20),
            Segment.OUTER_BULL, Segment.INNER_BULL, Segment.MISS
        )
        for (s in samples) {
            val parsed = Segment.fromLabel(s.label)
            assertEquals("parse ${s.label}", s, parsed)
        }
        assertEquals(Segment.triple(19), Segment.fromLabel("t19"))
        assertEquals(Segment.single(5), Segment.fromLabel("5"))
        assertEquals(Segment.INNER_BULL, Segment.fromLabel("50"))
        assertEquals(Segment.OUTER_BULL, Segment.fromLabel("25"))
        assertEquals(null, Segment.fromLabel("T21"))
        assertEquals(null, Segment.fromLabel("Q5"))
        assertEquals("T20", Segment.triple(20).label)
        assertEquals("BULL", Segment.INNER_BULL.label)
        assertEquals(50, Segment.INNER_BULL.score)
        assertEquals(0, Segment.MISS.score)
        assertTrue(Segment.double(1).isDouble)
        assertTrue(!Segment.triple(1).isDouble)
        assertEquals(25, Segment.OUTER_BULL.score)
        assertEquals(2, Segment.INNER_BULL.cricketMarks)
        assertEquals(1, Segment.OUTER_BULL.cricketMarks)
        assertEquals(3, Segment.triple(20).cricketMarks)
        assertEquals(5, Segment.single(5).score)
    }
}
