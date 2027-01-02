package dev.dartlens.core.calibration

import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.scanner.ScanEvent
import dev.dartlens.core.scanner.ScannerSession
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * Automatic board acquisition: the board is found by [BoardAutoDetector] wherever it is in the
 * frame (no centring), and [AutoBoardAcquisition] applies it after two consistent good
 * detections without any button press. All frames come from the synthetic renderer.
 */
class AutoBoardAcquisitionTest {

    private fun detect(cam: SyntheticBoard.CameraSpec, seed: Long): BoardAutoDetector.Result? {
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = seed))
        return BoardAutoDetector.detect(clean.frame)
    }

    @Test
    fun boardIsFoundOffCentreAndAppliedWithoutUserInput() {
        val cams = listOf(
            SyntheticBoard.CameraSpec(targetX = -110.0, focal = 700.0),
            SyntheticBoard.CameraSpec(camX = 110.0, camY = 300.0, camZ = 540.0, rollDeg = -5.0, focal = 700.0),
            SyntheticBoard.CameraSpec(camX = -90.0, camY = 270.0, camZ = 580.0, rollDeg = 4.0, focal = 690.0)
        )
        for ((idx, cam) in cams.withIndex()) {
            val res = detect(cam, 810L + idx)
            assertNotNull("board must be found for camera $idx", res)
            val r = res!!
            val acq = AutoBoardAcquisition()
            val first = acq.offer(r, 1000L)
            println("BENCH autoAcquire[$idx]: quality=${"%.2f".format(r.calibration.quality)} center=${"%.2f".format(r.points.center.x)},${"%.2f".format(r.points.center.y)} firstApply=${first.apply} usable=${first.usable} notes=${r.notes}")
            assertTrue("detection must be usable", first.usable)
            assertFalse("one detection must not apply yet", first.apply)
            // Second consistent detection of the same camera with different sensor noise.
            val r2 = detect(cam, 820L + idx)!!
            val second = acq.offer(r2, 2200L)
            println("BENCH autoAcquire[$idx]: second quality=${"%.2f".format(r2.calibration.quality)} apply=${second.apply} streak=${second.streak}")
            assertTrue("two consistent detections must apply the board (camera $idx, q=${r2.calibration.quality})", second.apply)
            assertTrue("quality must reach the automatic threshold", second.quality >= AutoBoardAcquisition.DEFAULT_MIN_QUALITY)
            if (idx == 0) assertTrue("test camera must place the board off centre: x=${r.points.center.x}", r.points.center.x > 0.58)
        }
    }

    @Test
    fun boardOffCentreScoresWithAutoCalibration() {
        // End to end: off-centre camera, automatic detection + acquisition, then a real dart scan.
        val cam = SyntheticBoard.CameraSpec(targetX = -110.0, focal = 700.0)
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 830L))
        val first = BoardAutoDetector.detect(clean.frame)!!
        val acq = AutoBoardAcquisition()
        acq.offer(first, 1000L)
        val second = acq.offer(BoardAutoDetector.detect(clean.frame)!!, 1900L)
        assertTrue(second.apply)
        val cal = first.calibration.copy(name = "Auto board", autoDetected = true)
        val session = ScannerSession()
        session.setCalibration(cal)
        var t = 0L
        repeat(3) {
            session.process(ScanFrame(clean.frame.gray, clean.frame.rgb, t, "synthetic"))
            t += 100
        }
        val spec = SyntheticBoard.DartSpec(0.0, 166.0) // D20
        val truth = SyntheticBoard.truthFor(cam, listOf(spec))[0]
        val rendered = SyntheticBoard.render(listOf(spec), SyntheticBoard.RenderOptions(camera = cam, seed = 840L))
        var landed: ScanEvent.DartLanded? = null
        repeat(6) {
            val res = session.process(ScanFrame(rendered.frame.gray, rendered.frame.rgb, t, "synthetic"))
            t += 100
            landed = landed ?: res.events.filterIsInstance<ScanEvent.DartLanded>().maxByOrNull { it.dart.confidence }
        }
        val d = landed?.dart
        println("BENCH autoAcquire off-centre dart: truth=${truth.segment.label} detected=${d?.segment?.label} xy=${d?.let { "%.1f,%.1f".format(it.boardXmm, it.boardYmm) }} err=${d?.let { "%.1f".format(hypot(it.boardXmm - truth.tipXmm, it.boardYmm - truth.tipYmm)) }}mm conf=${d?.let { "%.2f".format(it.confidence) }}")
        assertNotNull("dart must be detected with the automatically acquired calibration", landed)
        assertEquals("20 bed", truth.segment.number, d!!.segment.number)
    }

    @Test
    fun inconsistentOrWeakDetectionsDoNotApply() {
        val camA = SyntheticBoard.CameraSpec(camX = 110.0, camY = 300.0, camZ = 540.0, rollDeg = -5.0, focal = 700.0)
        // This camera aims left of the board, so its board centre is clearly off centre.
        val camB = SyntheticBoard.CameraSpec(targetX = -110.0, focal = 700.0)
        val a = detect(camA, 851L)!!
        val b = detect(camB, 852L)!!
        assertTrue("test cameras must place the board at clearly different centres", kotlin.math.abs(b.points.center.x - a.points.center.x) > AutoBoardAcquisition().maxCenterShift)
        val acq = AutoBoardAcquisition()
        assertFalse(acq.offer(a, 1000L).apply)
        // A detection of a different board position breaks the run; it needs its own 2 frames.
        val jump = acq.offer(b, 2000L)
        assertFalse("moved board must not be applied on the first frame", jump.apply)
        assertEquals(1, jump.streak)
        assertTrue(acq.offer(b, 3000L).apply)
        // Low quality (between candidate and automatic threshold) never applies, even when repeated.
        val weak = a.copy(calibration = a.calibration.copy(quality = 0.60))
        val acq2 = AutoBoardAcquisition()
        assertFalse(acq2.offer(weak, 1000L).apply)
        val weakAgain = acq2.offer(weak, 2000L)
        assertFalse(weakAgain.apply)
        assertTrue("a usable but weak detection is still shown as a candidate", weakAgain.usable)
        // A long gap between detections restarts the run.
        val acq3 = AutoBoardAcquisition()
        assertFalse(acq3.offer(a, 1000L).apply)
        assertFalse(acq3.offer(a, 11_000L).apply)
        assertTrue(acq3.offer(a, 12_000L).apply)
        // A missing board breaks the run.
        val acq4 = AutoBoardAcquisition()
        assertFalse(acq4.offer(a, 1000L).apply)
        assertFalse(acq4.offer(null, 2000L).apply)
        assertFalse(acq4.offer(a, 3000L).apply)
        assertTrue(acq4.offer(a, 4000L).apply)
    }
}
