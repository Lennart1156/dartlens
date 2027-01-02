package dev.dartlens.core.scanner

import dev.dartlens.core.calibration.BoardAutoDetector
import dev.dartlens.core.calibration.LensDistortion
import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.synthetic.SyntheticBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class DistortionAndSelfTest {

    @Test
    fun lensDistortionIsInvertibleAndZeroIsIdentity() {
        val w = 640; val h = 360
        val p = Vec2(123.0, 77.5)
        assertEquals(p, LensDistortion.distort(p.x, p.y, w, h, 0.0, 0.0))
        assertEquals(p, LensDistortion.undistort(p.x, p.y, w, h, 0.0, 0.0))
        var maxErr = 0.0
        for (k1 in doubleArrayOf(-0.3, -0.2, -0.08, 0.1, 0.22)) for (k2 in doubleArrayOf(-0.05, 0.0, 0.05)) {
            for (q in listOf(Vec2(60.0, 40.0), Vec2(590.0, 330.0), Vec2(320.0, 181.0), Vec2(450.0, 90.0))) {
                val d = LensDistortion.distort(q.x, q.y, w, h, k1, k2)
                val u = LensDistortion.undistort(d.x, d.y, w, h, k1, k2)
                maxErr = maxOf(maxErr, hypot(u.x - q.x, u.y - q.y))
            }
        }
        assertTrue("distortion round trip max error $maxErr px", maxErr < 0.01)
    }

    @Test
    fun exactDistortionCalibrationScoresDartsThatUncorrectedCalibrationMisplaces() {
        val cam = SyntheticBoard.CameraSpec(distortionK1 = -0.45, distortionK2 = 0.05)
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 300L))
        val fpW = 240
        val fp = SyntheticBoard.fingerprint(clean.frame.gray, fpW)
        val cal = SyntheticBoard.exactCalibration(cam, fp, fpW, (cam.height * fpW.toDouble() / cam.width).roundToInt())
        assertEquals(-0.45, cal.distortionK1, 0.0)
        // Board points map to the camera image with distortion and back without error.
        for (n in intArrayOf(20, 6, 3, 11, 13)) for (r in doubleArrayOf(30.0, 103.0, 166.0)) {
            val pt = BoardModel.pointAt(r, BoardDimensions.sectorIndexForNumber(n) * 18.0)
            val px = cal.toImagePx(pt.x, pt.y, cam.width, cam.height)
            val back = cal.toBoardMm(px.x, px.y, cam.width, cam.height)!!
            assertTrue("round trip at $n r=$r", hypot(back.x - pt.x, back.y - pt.y) < 0.01)
        }
        // Coordinate accuracy against the real distorted camera: with and without the model.
        val uncorrected = cal.copy(distortionK1 = 0.0, distortionK2 = 0.0)
        var geoWith = 0.0; var geoWithout = 0.0; var geoN = 0
        for (deg in 0 until 360 step 15) for (r in doubleArrayOf(60.0, 120.0, 166.0)) {
            val pt = BoardModel.pointAt(r, deg.toDouble())
            val px = cal.toImagePx(pt.x, pt.y, cam.width, cam.height)
            val bw = cal.toBoardMm(px.x, px.y, cam.width, cam.height)!!
            val bn = uncorrected.toBoardMm(px.x, px.y, cam.width, cam.height)!!
            geoWith += hypot(bw.x - pt.x, bw.y - pt.y)
            geoWithout += hypot(bn.x - pt.x, bn.y - pt.y)
            geoN++
        }
        geoWith /= geoN; geoWithout /= geoN
        println("BENCH distortion coordinates: withModel mean=${"%.2f".format(geoWith)}mm, withoutModel mean=${"%.2f".format(geoWithout)}mm over $geoN board points")
        assertTrue("distortion model should make coordinates exact (mean ${geoWith}mm)", geoWith < 0.01)
        assertTrue("without the model the coordinates must show the distortion error (mean ${geoWithout}mm)", geoWithout > 1.0)

        // Real rendered frames with distortion: detect and score darts with and without the model.
        fun run(spec: SyntheticBoard.DartSpec, calibration: dev.dartlens.core.calibration.CameraCalibration, seed: Long): DartObservation? {
            val session = ScannerSession()
            session.setCalibration(calibration)
            var t = 0L
            for (i in 0 until 3) session.process(ScanFrame(clean.frame.gray, clean.frame.rgb, t, "synthetic")).also { t += 100 }
            val rendered = SyntheticBoard.render(listOf(spec), SyntheticBoard.RenderOptions(camera = cam, seed = seed))
            var best: DartObservation? = null
            for (i in 0 until 5) {
                val r = session.process(ScanFrame(rendered.frame.gray, rendered.frame.rgb, t, "synthetic")); t += 100
                r.events.filterIsInstance<ScanEvent.DartLanded>().forEach { if (best == null || it.dart.confidence > best!!.confidence) best = it.dart }
            }
            return best
        }

        // Diagonal sector centres are where a missing distortion model hurts most.
        val points = listOf(Segment.double(13), Segment.double(10), Segment.double(7), Segment.double(4)).map { BoardModel.segmentCenter(it)!! }
        val withModel = ArrayList<Double>()
        val withoutModel = ArrayList<Double>()
        var correctWith = 0
        var correctWithout = 0
        points.forEachIndexed { i, p ->
            val spec = SyntheticBoard.DartSpec(p.x, p.y, flight = SyntheticBoard.FlightColor.values()[i % 6])
            val truth = SyntheticBoard.truthFor(cam, listOf(spec))[0]
            val a = run(spec, cal, 400L + i)
            assertNotNull("dart $i must be detected with the distortion calibration", a)
            withModel.add(hypot(a!!.boardXmm - p.x, a.boardYmm - p.y))
            if (a.segment == truth.segment) correctWith++
            val b = run(spec, cal.copy(distortionK1 = 0.0, distortionK2 = 0.0), 400L + i)
            if (b != null) {
                withoutModel.add(hypot(b.boardXmm - p.x, b.boardYmm - p.y))
                if (b.segment == truth.segment) correctWithout++
            }
        }
        val meanWith = withModel.average()
        val meanWithout = if (withoutModel.isEmpty()) 0.0 else withoutModel.average()
        println("BENCH distortion: withModel mean=${"%.2f".format(meanWith)}mm correct=$correctWith/${points.size}; withoutModel mean=${"%.2f".format(meanWithout)}mm correct=$correctWithout/${points.size}")
        assertTrue("darts should be scored correctly with the distortion model ($correctWith/${points.size})", correctWith == points.size)
        assertTrue("mean tip error with distortion model $meanWith mm", meanWith < 4.0)
        assertEquals(points.size, correctWith)
    }

    @Test
    fun selfTestPassesWithAGoodCalibrationAndFailsWithoutOne() {
        val cam = SyntheticBoard.CameraSpec()
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 500L))
        val fpW = 240
        val fp = SyntheticBoard.fingerprint(clean.frame.gray, fpW)
        val cal = SyntheticBoard.exactCalibration(cam, fp, fpW, (cam.height * fpW.toDouble() / cam.width).roundToInt())
        val report = ScannerSelfTest.run(cal = cal)
        report.items.forEach { println("BENCH selftest ${it.id}: passed=${it.passed} (${it.detail}) ${"%.0f".format(it.durationMs)}ms") }
        assertTrue("self-test should pass: ${report.items.filter { !it.passed }.map { it.id to it.detail }}", report.passed)
        assertTrue("self-test must contain the pipeline check", report.items.any { it.id == "pipeline" && it.passed })
        val noCal = ScannerSelfTest.run(cal = null)
        assertTrue("self-test must report the missing calibration", noCal.items.first { it.id == "calibration" }.passed == false)
        assertTrue(noCal.items.first { it.id == "pipeline" }.passed)
    }
}
