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
    fun guideIsGreenForAWellPlacedCamera() {
        val cam = SyntheticBoard.CameraSpec()
        val guide = BoardFraming.scan(render(cam).frame)
        println("BENCH framing default: ok=${guide.ok} code=${guide.code} center=${"%.2f,%.2f".format(guide.centerX, guide.centerY)} msg=${guide.message}")
        assertTrue("well placed camera must be green: ${guide.code} / ${guide.message}", guide.ok)
        assertEquals("board_ok", guide.code)
        assertTrue("board centre should be near the image centre", kotlin.math.abs(guide.centerX - 0.5) < 0.1)
    }

    @Test
    fun guideTurnsRedAndTellsHowToMoveTheCamera() {
        // Board too small in the frame: move closer.
        val far = BoardFraming.scan(render(SyntheticBoard.CameraSpec(camZ = 1000.0)).frame)
        println("BENCH framing far: ok=${far.ok} code=${far.code} msg=${far.message}")
        assertFalse(far.ok)
        assertEquals("too_far", far.code)

        // Camera aims left of the board, so the board sits on the right of the frame.
        val right = BoardFraming.scan(render(SyntheticBoard.CameraSpec(targetX = -80.0)).frame)
        println("BENCH framing off-centre: ok=${right.ok} code=${right.code} center=${"%.2f".format(right.centerX)} msg=${right.message}")
        assertFalse(right.ok)
        assertEquals("move_right", right.code)
        assertTrue(right.message.contains("right"))

        // Camera too close: the double ring is cut off by the top and bottom of the frame.
        val cut = BoardFraming.scan(render(SyntheticBoard.CameraSpec(camY = 320.0, camZ = 500.0, focal = 1400.0)).frame)
        println("BENCH framing cut: ok=${cut.ok} code=${cut.code} msg=${cut.message}")
        assertFalse(cut.ok)
        assertEquals("cut_off", cut.code)
        assertTrue(cut.message.contains("back"))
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
        println("BENCH framing calibrated: ok=${ok.ok} code=${ok.code} msg=${ok.message}")
        assertTrue("calibrated camera in place must be green: ${ok.code}", ok.ok)
        assertEquals("ok", ok.code)

        val moved = BoardFraming.forCalibration(auto, cam.width, cam.height, cameraMoved = true, correlation = 0.4)
        assertFalse(moved.ok)
        assertEquals("camera_moved", moved.code)

        val weak = BoardFraming.forCalibration(auto.copy(quality = 0.3), cam.width, cam.height, cameraMoved = false)
        assertFalse(weak.ok)
        assertEquals("weak_calibration", weak.code)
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
    }
}
