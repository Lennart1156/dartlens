package dev.dartlens.core.scanner

import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.calibration.LensDistortion
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.synthetic.SyntheticBoard
import kotlin.math.hypot

/** One check of the scanner self-test. */
data class SelfTestItem(
    val id: String,
    val name: String,
    val passed: Boolean,
    val detail: String,
    val durationMs: Double
)

data class SelfTestReport(
    val passed: Boolean,
    val items: List<SelfTestItem>,
    val totalMs: Double
) {
    val passedCount: Int get() = items.count { it.passed }
}

/**
 * Built-in scanner self-test. Runs the real detection pipeline on small synthetic frames rendered
 * on the device and checks the calibration round trip and the lens distortion model. No network,
 * camera or stored data is needed, so it can be run from the diagnostics screen at any time.
 */
object ScannerSelfTest {

    private fun fmt(v: Double): String = String.format(java.util.Locale.US, "%.2f", v)

    fun run(config: ScanConfig = ScanConfig(), cal: CameraCalibration? = null): SelfTestReport {
        val startedNs = System.nanoTime()
        val items = ArrayList<SelfTestItem>()

        fun timed(id: String, name: String, block: () -> Pair<Boolean, String>) {
            val t0 = System.nanoTime()
            val (ok, detail) = try {
                block()
            } catch (e: Exception) {
                false to "error: ${e.message ?: e.javaClass.simpleName}"
            }
            items.add(SelfTestItem(id, name, ok, detail, (System.nanoTime() - t0) / 1_000_000.0))
        }

        timed("calibration", "Board calibration") {
            if (cal == null) {
                false to "No calibration loaded"
            } else {
                val report = cal.geometryReport()
                val w = cal.calibWidth
                val h = cal.calibHeight
                var maxErr = 0.0
                for (p in listOf(Vec2(0.0, 103.0), Vec2(80.0, -60.0), Vec2(-140.0, 50.0))) {
                    val px = cal.toImagePx(p.x, p.y, w, h)
                    val back = cal.toBoardMm(px.x, px.y, w, h)
                    if (back == null) maxErr = 1e9 else maxErr = maxOf(maxErr, hypot(back.x - p.x, back.y - p.y))
                }
                val ok = cal.quality >= 0.5 && maxErr < 1.0
                ok to "quality ${fmt(cal.quality)}, round trip error ${fmt(maxErr)} mm"
            }
        }

        timed("distortion", "Lens distortion model") {
            val w = 640; val h = 360
            var maxErr = 0.0
            for (k1 in doubleArrayOf(-0.25, -0.1, 0.12, 0.25)) {
                for (k2 in doubleArrayOf(0.0, 0.04)) {
                    for (p in listOf(Vec2(120.0, 80.0), Vec2(520.0, 300.0), Vec2(321.0, 181.0))) {
                        val d = LensDistortion.distort(p.x, p.y, w, h, k1, k2)
                        val u = LensDistortion.undistort(d.x, d.y, w, h, k1, k2)
                        maxErr = maxOf(maxErr, hypot(u.x - p.x, u.y - p.y))
                    }
                }
            }
            (maxErr < 0.01) to "max round trip error ${fmt(maxErr)} px"
        }

        // Small synthetic camera (same field of view as the 960x540 test camera, half resolution).
        val cam = SyntheticBoard.CameraSpec(width = 480, height = 270, focal = 320.0, camY = 160.0, camZ = 500.0)
        val lighting = SyntheticBoard.Lighting()
        val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, lighting = lighting, seed = 42L))
        val fpW = 160
        val fp = SyntheticBoard.fingerprint(clean.frame.gray, fpW)
        val synthCal = SyntheticBoard.exactCalibration(cam, fp, fpW, (cam.height * fpW.toDouble() / cam.width).toInt())
        val testConfig = config.copy(processingWidth = 480)

        timed("pipeline", "Dart detection and scoring (synthetic)") {
            val session = ScannerSession(testConfig)
            session.setCalibration(synthCal)
            var t = 0L
            for (i in 0 until 3) {
                session.process(ScanFrame(clean.frame.gray, clean.frame.rgb, t, "selftest")); t += 100
            }
            val seg = Segment.triple(19)
            val c = BoardModel.segmentCenter(seg)!!
            val dart = SyntheticBoard.render(
                listOf(SyntheticBoard.DartSpec(c.x, c.y)),
                SyntheticBoard.RenderOptions(camera = cam, lighting = lighting, seed = 43L)
            )
            var landed: ScanEvent.DartLanded? = null
            for (i in 0 until 5) {
                val r = session.process(ScanFrame(dart.frame.gray, dart.frame.rgb, t, "selftest")); t += 100
                if (landed == null) landed = r.events.filterIsInstance<ScanEvent.DartLanded>().firstOrNull()
            }
            val d = landed
            val ok = d != null && d.dart.segment == seg
            ok to if (d == null) "no dart detected" else "target ${seg.label}, detected ${d.dart.segment.label}, confidence ${fmt(d.dart.confidence)}"
        }

        timed("noise", "Empty board / noise rejection") {
            val session = ScannerSession(testConfig)
            session.setCalibration(synthCal)
            var t = 0L
            for (i in 0 until 3) {
                session.process(ScanFrame(clean.frame.gray, clean.frame.rgb, t, "selftest")); t += 100
            }
            var falseEvents = 0
            for (i in 0 until 5) {
                val r = SyntheticBoard.render(
                    emptyList(),
                    SyntheticBoard.RenderOptions(camera = cam, lighting = lighting, seed = 100L + i, noiseSigma = 5.0)
                )
                val res = session.process(ScanFrame(r.frame.gray, r.frame.rgb, t, "selftest")); t += 100
                falseEvents += res.events.count { it is ScanEvent.DartLanded }
            }
            (falseEvents == 0) to "$falseEvents false detections in 5 noisy empty frames"
        }

        val totalMs = (System.nanoTime() - startedNs) / 1_000_000.0
        return SelfTestReport(items.all { it.passed }, items, totalMs)
    }
}
