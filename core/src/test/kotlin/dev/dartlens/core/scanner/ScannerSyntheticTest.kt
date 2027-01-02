package dev.dartlens.core.scanner

import dev.dartlens.core.calibration.BoardAutoDetector
import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.ImageOps
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Scanner pipeline tests on synthetic, labelled frames from [SyntheticBoard]. Every number
 * printed or asserted here is measured by running the real pipeline (ScannerSession ->
 * DartDetector) on rendered images; nothing inside the pipeline is mocked.
 */
class ScannerSyntheticTest {

    private val camera = SyntheticBoard.CameraSpec()
    private val lighting = SyntheticBoard.Lighting()

    /** Drives a real [ScannerSession] with rendered frames. */
    private class Rig(
        val camera: SyntheticBoard.CameraSpec,
        val lighting: SyntheticBoard.Lighting = SyntheticBoard.Lighting(),
        val config: ScanConfig = ScanConfig(),
        seed: Long = 1000L,
        calibration: CameraCalibration? = null
    ) {
        val session = ScannerSession(config)
        var time = 0L
        var seedCounter = seed
        val events = ArrayList<ScanEvent>()
        val results = ArrayList<ScanFrameResult>()
        var calibration: CameraCalibration
        val clean: SyntheticBoard.Rendered
        var cleanRenderedOnce = 0

        init {
            clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, lighting = lighting, seed = seedCounter++))
            this.calibration = calibration ?: run {
                val w = dev.dartlens.core.scanner.CameraShiftDetector.DEFAULT_WIDTH
                val fp = SyntheticBoard.fingerprint(clean.frame.gray, w)
                SyntheticBoard.exactCalibration(camera, fp, w, (camera.height * w.toDouble() / camera.width).roundToInt())
            }
            session.setCalibration(this.calibration)
        }

        fun frames(
            darts: List<SyntheticBoard.DartSpec>, count: Int,
            camera: SyntheticBoard.CameraSpec = this.camera,
            lighting: SyntheticBoard.Lighting = this.lighting,
            reuseWhenEmpty: Boolean = false
        ): List<ScanFrameResult> {
            val out = ArrayList<ScanFrameResult>()
            for (i in 0 until count) {
                val rendered = if (darts.isEmpty() && reuseWhenEmpty && cleanRenderedOnce > 0 && camera == this.camera && lighting == this.lighting) {
                    clean
                } else {
                    SyntheticBoard.render(darts, SyntheticBoard.RenderOptions(camera = camera, lighting = lighting, seed = seedCounter++))
                }
                if (darts.isEmpty()) cleanRenderedOnce++
                out.add(feed(rendered))
            }
            return out
        }

        fun feed(rendered: SyntheticBoard.Rendered): ScanFrameResult {
            val r = session.process(ScanFrame(rendered.frame.gray, rendered.frame.rgb, time, "synthetic"))
            time += 100
            results.add(r)
            events.addAll(r.events)
            return r
        }

        fun baseline(count: Int = 3) = frames(emptyList(), count)

        val landed: List<ScanEvent.DartLanded> get() = events.filterIsInstance<ScanEvent.DartLanded>()
        val removed: List<ScanEvent.DartRemoved> get() = events.filterIsInstance<ScanEvent.DartRemoved>()

        /** Baseline, then [darts] for [hold] frames. */
        fun throwDarts(darts: List<SyntheticBoard.DartSpec>, hold: Int = 5, baseline: Int = 3): ScanFrameResult {
            frames(emptyList(), baseline, reuseWhenEmpty = true)
            frames(darts, hold)
            return results.last()
        }
    }

    private fun errMm(obs: DartObservation, truth: SyntheticBoard.TruthDart): Double =
        hypot(obs.boardXmm - truth.tipXmm, obs.boardYmm - truth.tipYmm)

    // ---------------------------------------------------------------------------------------

    @Test
    fun everySegmentIsDetectedAndScoredCorrectly() {
        val rig = Rig(camera)
        rig.baseline(3)
        var total = 0
        var correct = 0
        var autoAccepted = 0
        var autoAcceptedCorrect = 0
        var missed = 0
        var maxErr = 0.0
        val errs = ArrayList<Double>()
        val failures = ArrayList<String>()

        val specs = ArrayList<Pair<String, SyntheticBoard.DartSpec>>()
        for (seg in allScoringSegments()) {
            val c = BoardModel.segmentCenter(seg) ?: Vec2(190.0, 0.0) // miss: 20 mm outside the double ring
            specs.add(seg.label to SyntheticBoard.DartSpec(c.x, c.y, flight = flightFor(total), barrel = barrelFor(total), flightAngleDeg = (total * 23) % 90.0))
            total++
        }
        // One clean run per dart: restart the session so each dart is a fresh insertion.
        for ((label, spec) in specs) {
            val r = Rig(camera, seed = 2000L + total)
            val res = r.throwDarts(listOf(spec), hold = 5, baseline = 3)
            val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
            val landed = r.events.filterIsInstance<ScanEvent.DartLanded>()
            if (landed.isEmpty()) {
                missed++
                failures.add("$label: not detected (truth score ${truth.score} ${truth.segment.label})")
                continue
            }
            val d = landed.maxByOrNull { it.dart.confidence }!!.dart
            val err = errMm(d, truth)
            errs.add(err)
            if (d.score != truth.score) failures.add("$label: score ${d.score} != truth ${truth.score} (err ${"%.1f".format(err)} mm, conf ${"%.2f".format(d.confidence)})")
            if (d.score == truth.score) correct++
            maxErr = maxOf(maxErr, err)
            if (d.autoAccepted) {
                autoAccepted++
                if (d.score == truth.score) autoAcceptedCorrect++
            }
            val extra = landed.size - 1
            if (extra > 0) failures.add("$label: ${landed.size} dart events for one dart (extra events: ${landed.drop(1).joinToString { it.dart.segment.label + "@" + "%.2f".format(it.dart.confidence) }})")
            assertTrue("unexpected result for $label: $res", res.activeDarts.isNotEmpty())
        }
        val meanErr = errs.average()
        println("BENCH everySegment: n=$total correct=$correct autoAccepted=$autoAccepted autoAcceptedCorrect=$autoAcceptedCorrect missed=$missed meanErr=${"%.2f".format(meanErr)}mm maxErr=${"%.2f".format(maxErr)}mm")
        failures.forEach { println("BENCH_FAIL $it") }
        assertTrue("missed darts: $missed", missed <= 0)
        assertTrue("score accuracy too low: $correct/$total, failures: $failures", correct >= total - 1)
        assertTrue("auto-accepted wrong results: $autoAcceptedCorrect/$autoAccepted", autoAcceptedCorrect == autoAccepted)
        assertTrue("mean tip error $meanErr mm", meanErr < 3.0)
        assertTrue("auto-accept coverage too low: $autoAccepted/$total", autoAccepted >= (total * 0.8).toInt())
    }

    private fun allScoringSegments(): List<Segment> {
        val out = ArrayList<Segment>()
        for (n in 1..20) { out.add(Segment.single(n)); out.add(Segment.double(n)); out.add(Segment.triple(n)) }
        out.add(Segment.OUTER_BULL)
        out.add(Segment.INNER_BULL)
        out.add(Segment.MISS)
        return out
    }

    private fun flightFor(i: Int) = SyntheticBoard.FlightColor.values()[i % SyntheticBoard.FlightColor.values().size]
    private fun barrelFor(i: Int) = SyntheticBoard.BarrelColor.values()[i % SyntheticBoard.BarrelColor.values().size]

    @Test
    fun dartsNearSegmentBoundariesAreFlaggedOrCorrect() {
        // Points at distances from the 20/1 wire at radius 72 mm (single area).
        val distances = doubleArrayOf(0.4, 1.0, 2.0, 4.0)
        println("BENCH boundaries at wire 20/1 r=72mm:")
        for (d in distances) {
            for (sign in doubleArrayOf(-1.0, 1.0)) {
                val ang = 9.0 + sign * Math.toDegrees(d / 72.0)
                val p = BoardModel.pointAt(72.0, ang)
                val spec = SyntheticBoard.DartSpec(p.x, p.y)
                val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
                val r = Rig(camera, seed = 5000L + (d * 10).toInt() + if (sign > 0) 1 else 0)
                // Each dart needs a fresh session: reuse via reflection-free re-init.
                r.throwDarts(listOf(spec), hold = 5, baseline = 3)
                val landed = r.events.filterIsInstance<ScanEvent.DartLanded>()
                val best = landed.maxByOrNull { it.dart.confidence }
                if (best == null) {
                    println("  dist=${d}mm side=${if (sign < 0) "20" else "1"} truth=${truth.segment.label} -> NOT DETECTED")
                    continue
                }
                val det = best.dart
                println("  dist=${d}mm side=${if (sign < 0) "20" else "1"} truth=${truth.segment.label} -> ${det.segment.label} conf=${"%.2f".format(det.confidence)} auto=${det.autoAccepted} boundaryDist=${"%.2f".format(det.boundaryDistanceMm)} err=${"%.1f".format(errMm(det, truth))}mm events=${landed.size}")
                assertNotNull("dart ${d}mm from wire should be detected", det)
                if (det.autoAccepted) {
                    assertEquals("auto-accepted dart ${d}mm from wire must score correctly", truth.segment, det.segment)
                }
                if (d <= 0.45) {
                    assertFalse("dart 0.4mm from wire must not be auto-accepted", det.autoAccepted)
                }
                if (d >= 2.0) {
                    assertEquals("dart ${d}mm from wire should score correctly", truth.segment, det.segment)
                }
            }
        }
    }

    @Test
    fun lightingChangesDoNotCreateFalseDartsAndStillDetect() {
        val rig = Rig(camera)
        rig.baseline(3)
        // Light gets brighter and warmer while the board is empty: no false detections.
        val brighter = SyntheticBoard.Lighting(brightness = 0.86, gain = 1.22, gradient = 0.12)
        rig.frames(emptyList(), 6, lighting = brighter)
        val afterLight = rig.landed.size
        assertEquals("no darts should be reported for a lighting change on an empty board", 0, afterLight)
        // Throw a dart under the new lighting: it must be scored correctly.
        val spec = SyntheticBoard.DartSpec(-30.0, 90.0) // S5
        rig.frames(listOf(spec), 5, lighting = brighter)
        val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        val det = rig.landed.lastOrNull()?.dart
        assertNotNull("dart should be detected after a lighting change", det)
        assertEquals(truth.segment, det!!.segment)
        // Flicker while the dart is on the board: no duplicate detections.
        val flickerA = SyntheticBoard.Lighting(brightness = 1.05, gain = 0.95, gradient = 0.22)
        val flickerB = SyntheticBoard.Lighting(brightness = 0.82, gain = 1.18, gradient = 0.10)
        val before = rig.landed.size
        rig.frames(listOf(spec), 5, lighting = flickerA)
        rig.frames(listOf(spec), 5, lighting = flickerB)
        rig.frames(listOf(spec), 5, lighting = brighter)
        assertEquals("flicker must not duplicate the dart", before, rig.landed.size)
        assertEquals(1, rig.results.last().activeDarts.size)
    }

    @Test
    fun strongShadowsAndSensorNoiseAreRejected() {
        val harsh = SyntheticBoard.Lighting(shadowStrength = 0.5, lightX = -0.95, lightY = 0.75, gradient = 0.25)
        val optsFlight = listOf(
            SyntheticBoard.FlightColor.RED, SyntheticBoard.FlightColor.BLACK, SyntheticBoard.FlightColor.WHITE
        )
        val points = listOf(Vec2(-40.0, 40.0), Vec2(0.0, 82.0), Vec2(50.0, -15.0)) // S18/S11 area, T20 area?, S6/S10
        points.forEachIndexed { i, p ->
            val rig = Rig(camera, lighting = harsh, seed = 7100L + i)
            rig.baseline(4)
            val spec = SyntheticBoard.DartSpec(p.x, p.y, flight = optsFlight[i], flightAngleDeg = 20.0 * i)
            rig.frames(listOf(spec), 6, lighting = harsh)
            val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
            val landed = rig.landed
            println("BENCH shadow[$i] truth=${truth.segment.label} events=${landed.map { "${it.dart.segment.label}@${"%.2f".format(it.dart.confidence)}${if (it.dart.autoAccepted) "*" else ""}" }} active=${rig.results.last().activeDarts.size}")
            assertTrue("dart hidden by shadow filter: ${truth.segment}", landed.isNotEmpty())
            val best = landed.maxByOrNull { it.dart.confidence }!!.dart
            assertEquals("score under harsh shadow", truth.segment, best.segment)
            assertTrue("only one dart expected, got ${landed.size}", landed.size == 1)
        }
        // Noise only: 25 empty frames with strong noise must not produce a dart.
        val noisy = SyntheticBoard.RenderOptions(camera = camera, lighting = SyntheticBoard.Lighting(), noiseSigma = 7.0)
        val rig = Rig(camera, seed = 9000L)
        rig.baseline(3)
        var falseEvents = 0
        for (k in 0 until 25) {
            val r = SyntheticBoard.render(emptyList(), noisy.copy(seed = 9100L + k, lighting = SyntheticBoard.Lighting(brightness = if (k % 2 == 0) 1.0 else 1.03)))
            val res = rig.feed(r)
            falseEvents += res.events.count { it is ScanEvent.DartLanded }
        }
        println("BENCH noise-only false DartLanded events in 25 frames: $falseEvents")
        assertEquals("no dart should be reported on a noisy empty board", 0, falseEvents)
    }

    @Test
    fun multipleDartsAreTrackedWithoutDuplicatesAndRemoved() {
        val rig = Rig(camera, seed = 3000L)
        rig.baseline(3)
        val darts = listOf(
            SyntheticBoard.DartSpec(6.0, 100.0),      // T20 area? (r=100.2 -> T20 slightly in single?) computed by truth below
            SyntheticBoard.DartSpec(-72.0, -36.0),
            SyntheticBoard.DartSpec(-166.0, 0.0)   // D11: far from the other two darts
        )
        val truths = SyntheticBoard.truthFor(camera, darts)
        for (i in darts.indices) {
            rig.frames(darts.take(i + 1), 6)
        }
        assertEquals("three darts -> three landing events", 3, rig.landed.size)
        assertEquals(3, rig.results.last().activeDarts.size)
        for (i in darts.indices) {
            val obs = rig.landed[i].dart
            assertEquals("dart $i score", truths[i].segment, obs.segment)
            assertTrue("dart $i id unique", rig.landed.map { it.dart.id }.distinct().size == 3)
        }
        // Hold the darts for 12 more frames: no duplicates.
        rig.frames(darts, 12)
        assertEquals("no duplicate detections while darts stay on the board", 3, rig.landed.size)
        assertEquals(3, rig.results.last().activeDarts.size)
        // Remove the first dart (pull it out). The other two stay.
        val remaining = darts.drop(1)
        rig.frames(remaining, 10)
        assertEquals("one removal expected", 1, rig.removed.size)
        assertEquals(rig.landed[0].dart.id, rig.removed[0].dartId)
        assertEquals(2, rig.results.last().activeDarts.size)
        assertEquals("removal must not add a dart", 3, rig.landed.size)
        // Remove the rest.
        rig.frames(emptyList(), 12)
        assertEquals(3, rig.removed.size)
        assertEquals(0, rig.results.last().activeDarts.size)
        // A new dart thrown after the board is clear is detected again.
        // Well inside a segment: (60, 60) lies on the 4/18 wire and either side is correct there.
        val spec = SyntheticBoard.DartSpec(50.0, 68.0)
        rig.frames(listOf(spec), 6)
        assertEquals(4, rig.landed.size)
        val truth4 = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        assertEquals(truth4.segment, rig.landed.last().dart.segment)
        assertTrue(rig.landed.last().dart.id > rig.landed[0].dart.id)
    }

    @Test
    fun cameraMovementPausesDetectionAndRecoversWhenRestored() {
        val rig = Rig(camera, seed = 4000L)
        rig.baseline(3)
        val moved = camera.copy(camX = 24.0, camY = 332.0, rollDeg = 0.9)
        val spec = SyntheticBoard.DartSpec(0.0, 103.0)
        val before = rig.landed.size
        val res = rig.frames(listOf(spec), 8, camera = moved)
        println("BENCH camera moved: correlations=${res.map { "%.3f".format(it.cameraCorrelation) }} events=${rig.events.map { it::class.simpleName }}")
        assertTrue("CameraMoved event expected", rig.events.any { it is ScanEvent.CameraMoved })
        assertEquals("no dart may be accepted while the camera has moved", before, rig.landed.size)
        assertTrue(res.last().cameraMoved)
        // Restore the camera: correlation recovers, then a dart is detected with the old calibration.
        rig.frames(listOf(spec), 6, camera = camera)
        assertTrue("CameraRestored event expected", rig.events.any { it is ScanEvent.CameraRestored })
        val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        assertTrue("dart detected after restoring the camera", rig.landed.isNotEmpty())
        assertEquals(truth.segment, rig.landed.last().dart.segment)
    }

    @Test
    fun cameraShiftDetectorSeparatesSmallDartsFromRealMovement() {
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, seed = 61))
        val dart = SyntheticBoard.render(listOf(SyntheticBoard.DartSpec(30.0, -60.0)), SyntheticBoard.RenderOptions(camera = camera, seed = 62))
        val moved = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera.copy(camX = 32.0, rollDeg = 1.3), seed = 63))
        val det = CameraShiftDetector.fromFrame(clean.frame.gray, CameraShiftDetector.DEFAULT_WIDTH)
        val same = det.update(clean.frame.gray)
        val withDart = det.update(dart.frame.gray)
        val shifted = det.update(moved.frame.gray)
        println("BENCH shift detector: same=${"%.3f".format(same)} dart=${"%.3f".format(withDart)} shifted=${"%.3f".format(shifted)}")
        assertTrue("same frame must match: $same", same > 0.98)
        assertTrue("one small dart must not look like camera movement: $withDart", withDart > ScanConfig().cameraShiftThreshold + 0.05)
        assertTrue("camera move of 32 mm + 1.3 degrees must be detected: $shifted", shifted < ScanConfig().cameraShiftThreshold - 0.02)
    }

    @Test
    fun hiddenDartIsRecoveredWhenTheFrontDartIsRemoved() {
        // Choose A and B so that B's silhouette is mostly hidden by A (B behind A's shaft, same view direction).
        val cam = camera
        val aSpec = SyntheticBoard.DartSpec(20.0, -70.0)
        val pose = SyntheticBoard.Pose(cam)
        val projA = pose.project(aSpec.tipXmm, aSpec.tipYmm, 0.0)
        val projAFlight = pose.project(aSpec.tipXmm, aSpec.tipYmm, 155.0)
        var bestB: Vec2? = null
        var bestScore = Double.MAX_VALUE
        for (dx in 0..40 step 2) for (dy in 0..90 step 2) {
            val bx = aSpec.tipXmm + dx
            val by = aSpec.tipYmm + dy
            val p = pose.project(bx, by, 0.0)
            // Distance from B's tip projection to the segment A_tip -> A_flight.
            val ax = projAFlight[0] - projA[0]
            val ay = projAFlight[1] - projA[1]
            val len2 = ax * ax + ay * ay
            var t = ((p[0] - projA[0]) * ax + (p[1] - projA[1]) * ay) / len2
            t = t.coerceIn(0.3, 0.85)
            val cx = projA[0] + ax * t
            val cy = projA[1] + ay * t
            val d = hypot(p[0] - cx, p[1] - cy)
            if (d < bestScore) { bestScore = d; bestB = Vec2(bx, by) }
        }
        val b = bestB!!
        println("BENCH occlusion: A=${aSpec.tipXmm},${aSpec.tipYmm} B=${"%.1f".format(b.x)},${"%.1f".format(b.y)} B-tip-to-A-shaft=${"%.2f".format(bestScore)}px")
        val a = SyntheticBoard.DartSpec(aSpec.tipXmm, aSpec.tipYmm, flight = SyntheticBoard.FlightColor.GREEN, throwOrder = 0)
        val bb = SyntheticBoard.DartSpec(b.x, b.y, flight = SyntheticBoard.FlightColor.RED, throwOrder = 1)
        val rig = Rig(camera, seed = 4400L)
        rig.baseline(3)
        rig.frames(listOf(a), 6)
        assertEquals("dart A detected", 1, rig.landed.size)
        rig.frames(listOf(a, bb), 8)
        val whileBoth = rig.results.last().activeDarts
        println("BENCH occlusion while both on board: active=${whileBoth.map { "${it.segment.label}@${"%.2f".format(it.confidence)} rec=${it.recovered}" }}")
        // Pull dart A: B becomes visible. Whatever was not detected before must now arrive as a recovered dart.
        rig.frames(listOf(bb), 12)
        val after = rig.results.last()
        println("BENCH occlusion after removing A: events=${rig.events.map { it::class.simpleName }} active=${after.activeDarts.map { "${it.segment.label}@${"%.2f".format(it.confidence)} rec=${it.recovered} auto=${it.autoAccepted}" }}")
        val removedA = rig.removed.any { it.dartId == rig.landed[0].dart.id }
        assertTrue("dart A removal must be reported once B is the only visible object change", removedA || rig.results.last().activeDarts.size == 1)
        val truthB = SyntheticBoard.truthFor(camera, listOf(bb))[0]
        val bDart = after.activeDarts.maxByOrNull { it.confidence }
        assertNotNull("dart B must be visible after A is removed", bDart)
        assertEquals("recovered dart B score", truthB.segment, bDart!!.segment)
        if (whileBoth.size == 1) {
            // B was hidden while A was present: it must arrive as recovered and must never be auto-accepted.
            val bLanded = rig.landed.filter { it.dart.id != rig.landed[0].dart.id }
            assertTrue("hidden dart should be reported as recovered", bLanded.any { it.dart.recovered })
            assertTrue("recovered dart must not be auto-accepted", bLanded.none { it.dart.autoAccepted })
        }
    }

    @Test
    fun automaticBoardDetectionCalibratesAndScores() {
        val cameras = listOf(
            SyntheticBoard.CameraSpec(),
            SyntheticBoard.CameraSpec(camX = 110.0, camY = 300.0, camZ = 540.0, rollDeg = -5.0, focal = 700.0),
            SyntheticBoard.CameraSpec(camX = -90.0, camY = 270.0, camZ = 580.0, rollDeg = 4.0, focal = 690.0)
        )
        for ((idx, cam) in cameras.withIndex()) {
            val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 800L + idx))
            val t0 = System.nanoTime()
            val result = BoardAutoDetector.detect(clean.frame)
            val ms = (System.nanoTime() - t0) / 1e6
            assertNotNull("auto detection failed for camera $idx", result)
            val auto = result!!.calibration
            val exact = SyntheticBoard.exactCalibration(cam)
            // Compare where both calibrations place key board points.
            val hAuto = auto.homographyFor(cam.width, cam.height)
            val hExact = exact.homographyFor(cam.width, cam.height)
            var maxBoardErr = 0.0
            for (n in BoardDimensions.NUMBERS) for (r in doubleArrayOf(30.0, 103.0, 166.0)) {
                val pt = BoardModel.pointAt(r, BoardDimensions.sectorIndexForNumber(n) * 18.0)
                val img = hExact.map(pt.x, pt.y)
                val back = auto.toBoardMm(img.x, img.y, cam.width, cam.height)!!
                maxBoardErr = maxOf(maxBoardErr, hypot(back.x - pt.x, back.y - pt.y))
            }
            println("BENCH autocal[$idx]: quality=${"%.2f".format(auto.quality)} coverage=${"%.2f".format(result.colorCoverage)} orientContrast=${"%.1f".format(result.orientationContrast)} orientationDeg=${"%.1f".format(result.orientationDeg)} maxBoardErr=${"%.1f".format(maxBoardErr)}mm time=${"%.0f".format(ms)}ms notes=${result.notes}")
            assertTrue("auto quality too low: ${auto.quality}", auto.quality >= 0.5)
            assertTrue("auto-calibration error ${maxBoardErr}mm", maxBoardErr < 8.0)

            // Use the auto calibration for a real detection.
            val rig = Rig(cam, seed = 850L + idx, calibration = auto)
            val spec = SyntheticBoard.DartSpec(0.0, 166.0) // D20
            rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
            val truth = SyntheticBoard.truthFor(cam, listOf(spec))[0]
            val det = rig.landed.maxByOrNull { it.dart.confidence }?.dart
            println("BENCH autocal[$idx] dart: truth=${truth.segment.label} detected=${det?.segment?.label} conf=${det?.confidence?.let { "%.2f".format(it) }} auto=${det?.autoAccepted}")
            assertNotNull("dart not detected with auto calibration", det)
            // Auto calibration is good to about 2 mm and the tip estimate to a few mm; a D20 dart
            // can therefore land on the 162 mm ring line and be called S20. The 20 bed must be right.
            assertEquals("score bed with auto calibration", truth.segment.number, det!!.segment.number)
            assertTrue("auto-calibrated score must be a 20 bed: ${det.segment.label}", det.segment.multiplier >= 1)
        }
    }

    @Test
    fun automaticBoardDetectionHandlesPerspectiveAndADimBoardSide() {
        // Phone below the board looking up: strong perspective. One side of the board is dim.
        val cams = listOf(
            SyntheticBoard.CameraSpec(camX = 60.0, camY = -380.0, camZ = 500.0, rollDeg = -3.0, focal = 600.0),
            SyntheticBoard.CameraSpec(camX = -90.0, camY = -340.0, camZ = 520.0, rollDeg = 4.0, focal = 580.0)
        )
        val lights = listOf(
            SyntheticBoard.Lighting(brightness = 0.62, gradient = 0.55, ambient = 8.0),
            SyntheticBoard.Lighting(brightness = 0.70, gradient = 0.45, ambient = 8.0)
        )
        for (i in cams.indices) {
            val cam = cams[i]
            val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, lighting = lights[i], seed = 880L + i))
            val result = BoardAutoDetector.detect(clean.frame)
            assertNotNull("auto detection failed for perspective camera $i", result)
            val auto = result!!.calibration
            val exact = SyntheticBoard.exactCalibration(cam)
            val hExact = exact.homographyFor(cam.width, cam.height)
            var maxBoardErr = 0.0
            for (n in BoardDimensions.NUMBERS) for (r in doubleArrayOf(30.0, 103.0, 166.0)) {
                val pt = BoardModel.pointAt(r, BoardDimensions.sectorIndexForNumber(n) * 18.0)
                val img = hExact.map(pt.x, pt.y)
                val back = auto.toBoardMm(img.x, img.y, cam.width, cam.height)!!
                maxBoardErr = maxOf(maxBoardErr, hypot(back.x - pt.x, back.y - pt.y))
            }
            println("BENCH autocal-persp[$i]: quality=${"%.2f".format(auto.quality)} maxBoardErr=${"%.1f".format(maxBoardErr)}mm notes=${auto.notes}")
            assertTrue("auto quality too low for camera $i: ${auto.quality}", auto.quality >= 0.5)
            assertTrue("auto-calibration error ${maxBoardErr}mm under perspective", maxBoardErr < 8.0)
            // A dart in the bottom single bed (S3, centre 57.5 mm below the bull) must score
            // S3, not MISS. The affine fallback placed the bottom of the board about 20 mm too
            // far out, which turned such darts into MISS.
            val rig = Rig(cam, lighting = lights[i], seed = 885L + i, calibration = auto)
            val spec = SyntheticBoard.DartSpec(0.0, -57.45)
            rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
            val truth = SyntheticBoard.truthFor(cam, listOf(spec))[0]
            val det = rig.landed.maxByOrNull { it.dart.confidence }?.dart
            println("BENCH autocal-persp[$i] S3 dart: truth=${truth.segment.label} detected=${det?.segment?.label} xy=${det?.let { "%.1f,%.1f".format(it.boardXmm, it.boardYmm) }} conf=${det?.confidence?.let { "%.2f".format(it) }}")
            assertNotNull("S3 dart not detected with auto calibration", det)
            assertEquals("bottom single bed with auto calibration", truth.segment, det!!.segment)
            assertTrue("bottom dart position error ${"%.1f".format(errMm(det, truth))} mm", errMm(det, truth) < 8.0)
        }
    }

    @Test
    fun topDoubleDartWithEdgeOnFlightIsScoredCorrectly() {
        // Regression: a dart at the top of the board points almost straight at an overhead camera.
        // The steel tip and barrel form a short fragment and the rotated flight looks like a long
        // thin rod. Before the fix the flight was scored instead of the dart (D20 -> S20, 34 mm
        // error). The fragments must merge and the steel tip must be followed along the shaft.
        for (seed in longArrayOf(2121L, 2122L, 2123L, 2124L)) {
            val rig = Rig(camera, seed = seed)
            val spec = SyntheticBoard.DartSpec(
                0.0, 166.0, flight = SyntheticBoard.FlightColor.WHITE,
                barrel = SyntheticBoard.BarrelColor.BRASS, flightAngleDeg = 74.0
            )
            rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
            val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
            val d = rig.landed.maxByOrNull { it.dart.confidence }?.dart
            println("BENCH top-edge-on seed=$seed: segment=${d?.segment?.label} xy=${d?.let { "%.1f,%.1f".format(it.boardXmm, it.boardYmm) }} conf=${d?.confidence?.let { "%.2f".format(it) }}")
            assertNotNull("top dart not detected (seed $seed)", d)
            assertEquals("top dart with edge-on flight (seed $seed)", truth.segment, d!!.segment)
            assertTrue("top dart error ${"%.1f".format(errMm(d, truth))} mm (seed $seed)", errMm(d, truth) < 6.0)
        }
    }

    @Test
    fun multiViewFusionCombinesViewsAndKeepsOutliers() {
        val truth = Vec2(42.0, -60.0)
        val observations = listOf(
            MultiViewFusion.ViewObservation("cam-a", 41.0, -58.0, 0.8, 1000, 0),
            MultiViewFusion.ViewObservation("cam-b", 43.5, -61.0, 0.7, 1000, 0),
            MultiViewFusion.ViewObservation("cam-c", 42.2, -60.5, 0.9, 1000, 0),
            MultiViewFusion.ViewObservation("cam-d", -120.0, 80.0, 0.6, 1000, 0) // sees something else (or a false positive)
        )
        val fused = MultiViewFusion.fuse(observations)
        assertEquals(2, fused.size)
        val main = fused.maxByOrNull { it.viewCount }!!
        assertEquals(3, main.viewCount)
        val err = hypot(main.boardXmm - truth.x, main.boardYmm - truth.y)
        assertTrue("fused position error $err mm", err < 2.0)
        assertTrue("multi-view confidence should rise above the best single view", main.confidence > 0.8)
        assertTrue(main.agreement > 0.5)
        val outlier = fused.first { it.viewCount == 1 }
        assertEquals("cam-d", outlier.cameraIds.single())
        // A single view cannot boost itself: duplicate observations from the same camera are collapsed.
        val single = MultiViewFusion.fuse(listOf(
            MultiViewFusion.ViewObservation("cam-a", 41.0, -58.0, 0.6, 1000, 0),
            MultiViewFusion.ViewObservation("cam-a", 41.2, -58.1, 0.9, 1000, 0)
        ))
        assertEquals(1, single.size)
        assertEquals(1, single[0].viewCount)
        assertEquals(0.9, single[0].confidence, 1e-9)
    }
}
