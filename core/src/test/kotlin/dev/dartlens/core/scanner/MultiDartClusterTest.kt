package dev.dartlens.core.scanner

import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Overlapping darts: one dart lands on top of darts that are already on the board, so several
 * darts share one connected silhouette. The scanner must split the silhouette into its tips and
 * report every dart, instead of treating the whole cluster as a single (wrong) dart.
 */
class MultiDartClusterTest {

    private val camera = SyntheticBoard.CameraSpec()

    private class Rig(val camera: SyntheticBoard.CameraSpec, seed: Long) {
        val session = ScannerSession()
        var time = 0L
        var seedCounter = seed
        val events = ArrayList<ScanEvent>()
        val results = ArrayList<ScanFrameResult>()
        val clean: SyntheticBoard.Rendered

        init {
            clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, seed = seedCounter++))
            val w = CameraShiftDetector.DEFAULT_WIDTH
            val fp = SyntheticBoard.fingerprint(clean.frame.gray, w)
            val cal = SyntheticBoard.exactCalibration(camera, fp, w, (camera.height * w.toDouble() / camera.width).roundToInt())
            session.setCalibration(cal)
        }

        fun frames(darts: List<SyntheticBoard.DartSpec>, count: Int) {
            for (i in 0 until count) {
                val rendered = if (darts.isEmpty() && i > 0) clean else SyntheticBoard.render(darts, SyntheticBoard.RenderOptions(camera = camera, seed = seedCounter++))
                val r = session.process(ScanFrame(rendered.frame.gray, rendered.frame.rgb, time, "synthetic"))
                time += 100
                results.add(r)
                events.addAll(r.events)
            }
        }

        val landed: List<ScanEvent.DartLanded> get() = events.filterIsInstance<ScanEvent.DartLanded>()
        val removed: List<ScanEvent.DartRemoved> get() = events.filterIsInstance<ScanEvent.DartRemoved>()
    }

    @Test
    fun threeDartsThatShareOneSilhouetteAreAllReported() {
        val rig = Rig(camera, 13000L)
        rig.frames(emptyList(), 3)
        val darts = listOf(
            SyntheticBoard.DartSpec(0.0, 166.0, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0),
            SyntheticBoard.DartSpec(9.0, 148.0, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1),
            SyntheticBoard.DartSpec(-10.0, 186.0, flight = SyntheticBoard.FlightColor.WHITE, throwOrder = 2)
        )
        val truths = SyntheticBoard.truthFor(camera, darts)
        // Dart 1 lands and is detected as a normal single dart.
        rig.frames(darts.take(1), 7)
        assertEquals(1, rig.landed.size)
        // Dart 2 touches dart 1: both must be tracked.
        rig.frames(darts.take(2), 7)
        assertEquals("landed=" + rig.landed.joinToString { "${it.dart.segment.label}(${"%.0f".format(it.dart.boardXmm)},${"%.0f".format(it.dart.boardYmm)})c${"%.2f".format(it.dart.confidence)}" }, 2, rig.landed.size)
        // Dart 3 touches both: all three must be tracked, no duplicates.
        rig.frames(darts, 7)
        assertEquals("landed=" + rig.landed.joinToString { "${it.dart.segment.label}(${"%.0f".format(it.dart.boardXmm)},${"%.0f".format(it.dart.boardYmm)})c${"%.2f".format(it.dart.confidence)}" }, 3, rig.landed.size)
        assertEquals(0, rig.removed.size)
        val active = rig.results.last().activeDarts
        assertEquals(3, active.size)
        for (t in truths) {
            val match = active.minByOrNull { hypot(it.boardXmm - t.tipXmm, it.boardYmm - t.tipYmm) }
            assertTrue("dart ${t.segment.label} missing", match != null)
            val err = hypot(match!!.boardXmm - t.tipXmm, match.boardYmm - t.tipYmm)
            assertTrue("dart ${t.segment.label} tip error $err mm", err < 8.0)
            assertEquals(t.segment, match.segment)
        }
        // Overlapping darts are flagged as occluded and keep a reduced confidence, so a doubtful
        // cluster can always be checked by hand.
        assertTrue(active.all { it.occluded })
        assertTrue(active.all { it.confidence < 0.90 })
    }

    @Test
    fun normalDartAfterAClusterIsNotMergedIntoIt() {
        val rig = Rig(camera, 13500L)
        rig.frames(emptyList(), 3)
        val darts = listOf(
            SyntheticBoard.DartSpec(0.0, 166.0, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0),
            SyntheticBoard.DartSpec(9.0, 148.0, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1),
            SyntheticBoard.DartSpec(-10.0, 186.0, flight = SyntheticBoard.FlightColor.WHITE, throwOrder = 2),
            SyntheticBoard.DartSpec(-140.0, 20.0, flight = SyntheticBoard.FlightColor.GREEN, throwOrder = 3)
        )
        for (i in darts.indices) rig.frames(darts.take(i + 1), 7)
        assertEquals("landed=" + rig.landed.joinToString { "${it.dart.segment.label}(${"%.0f".format(it.dart.boardXmm)},${"%.0f".format(it.dart.boardYmm)})c${"%.2f".format(it.dart.confidence)}" }, 4, rig.landed.size)
        val active = rig.results.last().activeDarts
        assertEquals(4, active.size)
        // Every dart that is well inside its segment is scored correctly.
        val center = BoardModel.segmentCenter(Segment.single(11))!!
        val fourth = active.minByOrNull { hypot(it.boardXmm - center.x, it.boardYmm - center.y) }!!
        assertTrue(hypot(fourth.boardXmm - (-140.0), fourth.boardYmm - 20.0) < 6.0)
    }
}
