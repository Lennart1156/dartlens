package dev.dartlens.core.scanner

import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Tracking robustness on synthetic frames from the real pipeline (ScannerSession -> DartDetector):
 * a resting dart stays still and keeps its track over a short loss, two darts in neighbouring
 * beds are both kept, and pulling one dart out of an overlapping cluster removes only that dart.
 */
class TrackingRobustnessTest {

    private val camera = SyntheticBoard.CameraSpec()

    private class Rig(seed: Long) {
        val camera = SyntheticBoard.CameraSpec()
        val session = ScannerSession()
        var time = 0L
        var seedCounter = seed
        val events = ArrayList<ScanEvent>()
        val results = ArrayList<ScanFrameResult>()
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, seed = seedCounter++))

        init {
            val w = CameraShiftDetector.DEFAULT_WIDTH
            val fp = SyntheticBoard.fingerprint(clean.frame.gray, w)
            session.setCalibration(SyntheticBoard.exactCalibration(camera, fp, w, (camera.height * w.toDouble() / camera.width).toInt()))
        }

        fun frames(darts: List<SyntheticBoard.DartSpec>, count: Int) {
            for (i in 0 until count) {
                val rendered = SyntheticBoard.render(darts, SyntheticBoard.RenderOptions(camera = camera, seed = seedCounter++))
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
    fun restingDartStaysStableAndSurvivesAShortLoss() {
        val rig = Rig(16000L)
        rig.frames(emptyList(), 3)
        val c = BoardModel.segmentCenter(Segment.single(5))!!
        val spec = SyntheticBoard.DartSpec(c.x, c.y)
        rig.frames(listOf(spec), 24)
        val active = rig.results.drop(4).mapNotNull { it.activeDarts.firstOrNull() }
        val xs = active.map { it.boardXmm }
        val ys = active.map { it.boardYmm }
        val mx = xs.average()
        val my = ys.average()
        val sx = sqrt(xs.sumOf { (it - mx) * (it - mx) } / xs.size)
        val sy = sqrt(ys.sumOf { (it - my) * (it - my) } / ys.size)
        val labels = rig.results.mapNotNull { it.activeDarts.firstOrNull()?.segment?.label }.distinct()
        println("BENCH tracking stable: frames=${active.size} stdX=${"%.3f".format(sx)}mm stdY=${"%.3f".format(sy)}mm rangeX=${"%.3f".format(xs.max() - xs.min())}mm labels=$labels")
        assertEquals("exactly one landing event", 1, rig.landed.size)
        assertEquals(Segment.single(5), rig.landed[0].dart.segment)
        assertTrue("tip jitter on a resting dart must be small: stdX=$sx stdY=$sy", sx < 0.15 && sy < 0.15)
        assertEquals(listOf("S5"), labels)

        // The dart disappears for two frames (below removeFrames), then comes back: same track, no new dart.
        val before = rig.results.last().activeDarts.single().id
        rig.frames(emptyList(), 2)
        rig.frames(listOf(spec), 6)
        val now = rig.results.last().activeDarts
        println("BENCH tracking brief loss: idBefore=$before idAfter=${now.singleOrNull()?.id} landed=${rig.landed.size} removed=${rig.removed.size} active=${now.size}")
        assertEquals("a short loss must not add a dart", 1, rig.landed.size)
        assertEquals("a short loss must not remove the dart", 0, rig.removed.size)
        assertEquals("the same track must continue", before, now.single().id)
    }

    @Test
    fun dartsInNeighbouringBedsAreBothTracked() {
        val rig = Rig(17000L)
        rig.frames(emptyList(), 3)
        val s20 = BoardModel.segmentCenter(Segment.single(20))!!
        val s1 = BoardModel.segmentCenter(Segment.single(1))!!
        val d1 = SyntheticBoard.DartSpec(s20.x, s20.y, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0)
        val d2 = SyntheticBoard.DartSpec(s1.x, s1.y, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1)
        rig.frames(listOf(d1), 7)
        rig.frames(listOf(d1, d2), 12)
        val active = rig.results.last().activeDarts
        println("BENCH tracking close darts: gap=${"%.1f".format(hypot(s1.x - s20.x, s1.y - s20.y))}mm landed=${rig.landed.map { "${it.dart.segment.label}@${"%.1f".format(it.dart.boardXmm)},${"%.1f".format(it.dart.boardYmm)}" }} active=${active.map { "${it.segment.label}@${"%.1f".format(it.boardXmm)},${"%.1f".format(it.boardYmm)}" }}")
        assertEquals("two landing events", 2, rig.landed.size)
        assertEquals("both darts stay on the board", 2, active.size)
        assertEquals(setOf(Segment.single(20), Segment.single(1)), active.map { it.segment }.toSet())
    }

    @Test
    fun pullingADartOutOfAClusterRemovesOnlyThatDart() {
        val rig = Rig(17500L)
        rig.frames(emptyList(), 3)
        val darts = listOf(
            SyntheticBoard.DartSpec(0.0, 166.0, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0),
            SyntheticBoard.DartSpec(9.0, 148.0, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1),
            SyntheticBoard.DartSpec(-10.0, 186.0, flight = SyntheticBoard.FlightColor.WHITE, throwOrder = 2)
        )
        rig.frames(listOf(darts[0]), 7)
        rig.frames(darts.take(2), 7)
        rig.frames(darts, 7)
        println("BENCH tracking cluster: landed=${rig.landed.map { "${it.dart.segment.label}@${"%.1f".format(it.dart.boardXmm)},${"%.1f".format(it.dart.boardYmm)}" }}")
        assertEquals(3, rig.landed.size)
        assertEquals(3, rig.results.last().activeDarts.size)
        // Pull the middle dart out of the cluster; the other two stay on the board.
        val remaining = listOf(darts[0], darts[2])
        rig.frames(remaining, 12)
        val active = rig.results.last().activeDarts
        val removedIds = rig.removed.map { it.dartId }
        println("BENCH tracking cluster removal: removed=$removedIds expectedId=${rig.landed[1].dart.id} landed=${rig.landed.size} active=${active.map { "${it.segment.label}@${"%.1f".format(it.boardXmm)},${"%.1f".format(it.boardYmm)} id=${it.id}" }}")
        assertEquals("exactly one removal event", 1, removedIds.size)
        assertEquals("the pulled dart is reported removed", rig.landed[1].dart.id, removedIds[0])
        assertEquals("no new dart appears on removal", 3, rig.landed.size)
        assertEquals("the two remaining darts stay tracked", 2, active.size)
        assertEquals(setOf(Segment.double(20), Segment.MISS), active.map { it.segment }.toSet())
        // Their positions stay close to where they were thrown.
        val d20 = active.first { it.segment == Segment.double(20) }
        val miss = active.first { it.segment == Segment.MISS }
        assertTrue("D20 position drifted: ${d20.boardXmm},${d20.boardYmm}", hypot(d20.boardXmm - 0.0, d20.boardYmm - 166.0) < 4.0)
        assertTrue("MISS position drifted: ${miss.boardXmm},${miss.boardYmm}", hypot(miss.boardXmm + 10.0, miss.boardYmm - 186.0) < 6.0)
    }
}
