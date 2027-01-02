package dev.dartlens.core.calibration

import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.RgbImage
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the camera position guide (red/green ring). All frames are rendered by the
 * synthetic board with known camera geometry; the guide runs on those real frames.
 */
class BoardFramingTest {

    private fun render(cam: SyntheticBoard.CameraSpec) =
        SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 42L))

    @Test
    fun guideIsGreenForAWellPlacedCameraAndFitsTheBoard() {
        val cam = SyntheticBoard.CameraSpec()
        val guide = BoardFraming.scan(render(cam).frame)
        println("BENCH framing default: ok=${guide.ok} code=${guide.code} center=${"%.3f,%.3f".format(guide.centerX, guide.centerY)} radius=${"%.3f,%.3f".format(guide.radiusX, guide.radiusY)} fitted=${guide.fitted} msg=${guide.message}")
        assertTrue("well placed camera must be green: ${guide.code} / ${guide.message}", guide.ok)
        assertEquals("board_ok", guide.code)
        assertTrue("board centre should be near the image centre", kotlin.math.abs(guide.centerX - 0.5) < 0.1)
        assertTrue("the guide must carry the auto-fitted board ring", guide.fitted && guide.radiusX > 0.15 && guide.radiusY > 0.25)
        assertTrue(
            "fitted ring must stay inside the frame: center=${guide.centerX},${guide.centerY} r=${guide.radiusX},${guide.radiusY}",
            guide.centerX - guide.radiusX > 0.0 && guide.centerX + guide.radiusX < 1.0 && guide.centerY - guide.radiusY > 0.0 && guide.centerY + guide.radiusY < 1.0
        )
    }

    @Test
    fun guideTurnsRedForABoardThatIsTooSmallOrCutOff() {
        // Board too small in the frame: move closer.
        val far = BoardFraming.scan(render(SyntheticBoard.CameraSpec(camZ = 1000.0)).frame)
        println("BENCH framing far: ok=${far.ok} code=${far.code} fitted=${far.fitted} radius=${"%.3f,%.3f".format(far.radiusX, far.radiusY)} msg=${far.message}")
        assertFalse(far.ok)
        assertEquals("too_far", far.code)
        assertTrue("the small board ring is still fitted and shown red", far.fitted)

        // Camera too close: the double ring is cut off by the top and bottom of the frame.
        val cut = BoardFraming.scan(render(SyntheticBoard.CameraSpec(camY = 320.0, camZ = 500.0, focal = 1400.0)).frame)
        println("BENCH framing cut: ok=${cut.ok} code=${cut.code} msg=${cut.message}")
        assertFalse(cut.ok)
        assertEquals("cut_off", cut.code)
        assertTrue(cut.message.contains("back"))
    }

    @Test
    fun offCentreBoardIsAcceptedAndTheGuideRingAutoFitsIt() {
        // Camera aims left of the board, so the board sits on the right of the frame. The board
        // does not need to be centred: the guide accepts it and its ring moves and scales to it.
        val cam = SyntheticBoard.CameraSpec(targetX = -80.0)
        val guide = BoardFraming.scan(render(cam).frame)
        println("BENCH framing off-centre: ok=${guide.ok} code=${guide.code} center=${"%.3f,%.3f".format(guide.centerX, guide.centerY)} radius=${"%.3f,%.3f".format(guide.radiusX, guide.radiusY)} fitted=${guide.fitted} msg=${guide.message}")
        assertTrue("an off-centre board must be accepted: ${guide.code} / ${guide.message}", guide.ok)
        assertEquals("board_ok", guide.code)
        assertTrue("the fitted ring must move to the board on the right: ${guide.centerX}", guide.centerX > 0.58)
        assertTrue("the fitted ring must be sized to the board", guide.fitted && guide.radiusX > 0.12 && guide.radiusY > 0.25)
        // Every projected point of the double ring must lie inside the fitted ellipse.
        val pose = SyntheticBoard.Pose(cam)
        var maxNorm = 0.0
        for (k in 0 until 72) {
            val p = dev.dartlens.core.geometry.BoardModel.pointAt(dev.dartlens.core.geometry.BoardDimensions.DOUBLE_OUTER_RADIUS, k * 5.0)
            val proj = pose.project(p.x, p.y, 0.0)
            val nx = (proj[0] / cam.width - guide.centerX) / guide.radiusX
            val ny = (proj[1] / cam.height - guide.centerY) / guide.radiusY
            maxNorm = maxOf(maxNorm, kotlin.math.sqrt(nx * nx + ny * ny))
        }
        println("BENCH framing off-centre ring containment: maxNorm=${"%.3f".format(maxNorm)}")
        assertTrue("the fitted ring must enclose the whole double ring: maxNorm=$maxNorm", maxNorm <= 1.0)
        assertTrue("the fitted ring must be tight around the board: maxNorm=$maxNorm", maxNorm > 0.75)
    }

    @Test
    fun guideReportsNoBoardOnABlankFrame() {
        val w = 480; val h = 270
        val gray = GrayImage(w, h, ByteArray(w * h) { 40 })
        val rgb = RgbImage(w, h, ByteArray(w * h * 3) { 40 })
        val guide = BoardFraming.scan(ScanFrame(gray, rgb, 0L, "test"))
        assertFalse(guide.ok)
        assertEquals("no_board", guide.code)
    }

    @Test
    fun calibratedGuideTurnsGreenWhenTheCameraStaysInPlace() {
        val cam = SyntheticBoard.CameraSpec()
        val frame = render(cam).frame
        // Use a real auto-detected calibration, not the ground truth, to cover the stored data.
        val auto = BoardAutoDetector.detect(frame)!!.calibration
        val ok = BoardFraming.forCalibration(auto, cam.width, cam.height, cameraMoved = false)
        println("BENCH framing calibrated: ok=${ok.ok} code=${ok.code} center=${"%.3f,%.3f".format(ok.centerX, ok.centerY)} radius=${"%.3f,%.3f".format(ok.radiusX, ok.radiusY)} fitted=${ok.fitted} msg=${ok.message}")
        assertTrue("calibrated camera in place must be green: ${ok.code}", ok.ok)
        assertEquals("ok", ok.code)
        assertTrue("the calibrated guide must carry the auto-fitted ring", ok.fitted && ok.radiusX > 0.15 && ok.radiusY > 0.25)

        val moved = BoardFraming.forCalibration(auto, cam.width, cam.height, cameraMoved = true, correlation = 0.4)
        assertFalse(moved.ok)
        assertEquals("camera_moved", moved.code)
        assertFalse("a moved camera has no valid fitted ring", moved.fitted)

        val weak = BoardFraming.forCalibration(auto.copy(quality = 0.3), cam.width, cam.height, cameraMoved = false)
        assertFalse(weak.ok)
        assertEquals("weak_calibration", weak.code)
        assertFalse(weak.fitted)
    }

    @Test
    fun calibratedGuideTurnsRedWhenTheBoardLeavesTheView() {
        val cam = SyntheticBoard.CameraSpec()
        val exact = SyntheticBoard.exactCalibration(cam)
        val p = exact.points
        fun shift(v: Vec2) = Vec2(v.x + 0.32, v.y)
        val shifted = exact.copy(
            points = CalibrationPoints(shift(p.center), shift(p.top20), shift(p.right6), shift(p.bottom3), shift(p.left11)),
            quality = 0.9
        )
        val guide = BoardFraming.forCalibration(shifted, cam.width, cam.height, cameraMoved = false)
        println("BENCH framing out-of-frame: ok=${guide.ok} code=${guide.code} msg=${guide.message}")
        assertFalse(guide.ok)
        assertEquals("out_of_frame", guide.code)
        assertTrue("board on the right side means the camera must move right: ${guide.message}", guide.message.contains("right"))
        assertFalse("no fitted ring is shown when the board is outside the view", guide.fitted)
    }
}
