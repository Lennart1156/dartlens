package dev.dartlens.core.geometry

import dev.dartlens.core.calibration.CalibrationPoints
import dev.dartlens.core.calibration.CalibrationQuality
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class HomographyAndCalibrationTest {

    private val camera = SyntheticBoard.CameraSpec(
        width = 960, height = 540, focal = 760.0, camX = 70.0, camY = 210.0, camZ = 600.0,
        targetX = 0.0, targetY = 0.0, rollDeg = 0.0
    )

    @Test
    fun homographyRoundTripUnderPerspective() {
        val h = SyntheticBoard.homography(camera)
        val inv = h.inverse()
        assertNotNull(inv)
        for (p in listOf(Vec2(0.0, 0.0), Vec2(100.0, 60.0), Vec2(-150.0, -80.0), Vec2(40.0, -160.0))) {
            val img = h.map(p)
            val back = inv!!.map(img)
            assertEquals(p.x, back.x, 1e-6)
            assertEquals(p.y, back.y, 1e-6)
        }
        // The camera sits above the board centre, so the top of the board is closer and appears wider.
        val topLeft = h.map(-50.0, 80.0)
        val topRight = h.map(50.0, 80.0)
        val botLeft = h.map(-50.0, -80.0)
        val botRight = h.map(50.0, -80.0)
        val topWidth = hypot(topRight.x - topLeft.x, topRight.y - topLeft.y)
        val bottomWidth = hypot(botRight.x - botLeft.x, botRight.y - botLeft.y)
        assertTrue("top should be wider than bottom (camera above centre)", topWidth > bottomWidth)
    }

    @Test
    fun fourPointDltIsExact() {
        val src = listOf(Vec2(0.0, 170.0), Vec2(170.0, 0.0), Vec2(0.0, -170.0), Vec2(-170.0, 0.0))
        val dst = src.map { Vec2(300.0 + 1.3 * it.x + 0.12 * it.y + 0.0004 * it.x * it.y, 270.0 - 1.25 * it.y + 0.05 * it.x) }
        val h = Homography.fromPoints(src, dst)
        assertNotNull(h)
        val rms = Homography.reprojectionRms(h!!, src, dst)
        assertTrue("rms=$rms", rms < 1e-6)
    }

    @Test
    fun exactCalibrationReproducesCameraGeometry() {
        val cal = SyntheticBoard.exactCalibration(camera)
        val h = cal.homographyFor(camera.width, camera.height)
        val truth = SyntheticBoard.homography(camera)
        var maxErr = 0.0
        for (x in -160..160 step 40) for (y in -160..160 step 40) {
            val a = h.map(x.toDouble(), y.toDouble())
            val b = truth.map(x.toDouble(), y.toDouble())
            maxErr = maxOf(maxErr, hypot(a.x - b.x, a.y - b.y))
        }
        assertTrue("max reprojection error $maxErr px", maxErr < 0.05)
        assertTrue("calibration quality ${cal.quality}", cal.quality > 0.85)
        assertTrue(cal.geometryReport().convex)
        // Inverse maps an image point back to the board millimetres it came from.
        val img = truth.map(60.0, -40.0)
        val back = cal.toBoardMm(img.x, img.y, camera.width, camera.height)!!
        assertEquals(60.0, back.x, 0.05)
        assertEquals(-40.0, back.y, 0.05)
    }

    @Test
    fun rotatedBySectorsShiftsTheNumbers() {
        val cal = SyntheticBoard.exactCalibration(camera)
        val h = cal.homographyFor(camera.width, camera.height)
        val img = h.map(0.0, 60.0) // centre of the S20 single
        assertEquals(20, cal.toBoardMm(img.x, img.y, camera.width, camera.height)!!.let { BoardModel.scoreAt(it.x, it.y).segment.number })
        val rotated = cal.rotatedBySectors(1)
        val p = rotated.toBoardMm(img.x, img.y, camera.width, camera.height)!!
        // Rotating labels by one sector clockwise makes this point the number 5 single.
        assertEquals(5, BoardModel.scoreAt(p.x, p.y).segment.number)
        val rotatedBack = rotated.rotatedBySectors(19)
        val p2 = rotatedBack.toBoardMm(img.x, img.y, camera.width, camera.height)!!
        assertEquals(20, BoardModel.scoreAt(p2.x, p2.y).segment.number)
        assertTrue(rotatedBack.points.center.distanceTo(cal.points.center) < 1e-6)
    }

    @Test
    fun qualityDropsForBadMarkerPlacement() {
        val cal = SyntheticBoard.exactCalibration(camera)
        val good = CalibrationQuality.evaluate(cal.points, camera.width, camera.height)
        assertTrue(good.score > 0.85)

        // Swap 6 and 11: markers are crossed.
        val swapped = cal.points.copy(right6 = cal.points.left11, left11 = cal.points.right6)
        val r1 = CalibrationQuality.evaluate(swapped, camera.width, camera.height)
        assertFalse(r1.convex)
        assertTrue(r1.score < 0.15)

        // Move the centre marker far away from the diagonals.
        val offCentre = cal.points.copy(center = Vec2(cal.points.center.x + 0.12, cal.points.center.y + 0.08))
        val r2 = CalibrationQuality.evaluate(offCentre, camera.width, camera.height)
        assertTrue(r2.score < good.score - 0.15)

        // Move one marker by 8 % of the frame: inconsistent with a planar board.
        val bump = cal.points.copy(top20 = Vec2(cal.points.top20.x + 0.05, cal.points.top20.y - 0.03))
        val r3 = CalibrationQuality.evaluate(bump, camera.width, camera.height)
        assertTrue(r3.residualPx > 4.0)
        assertTrue(r3.score < good.score)
    }
}
