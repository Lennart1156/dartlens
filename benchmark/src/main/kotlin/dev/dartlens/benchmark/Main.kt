package dev.dartlens.benchmark

import dev.dartlens.core.calibration.AutoBoardAcquisition
import dev.dartlens.core.calibration.BoardAutoDetector
import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.scanner.CameraShiftDetector
import dev.dartlens.core.scanner.MultiViewFusion
import dev.dartlens.core.scanner.ScanConfig
import dev.dartlens.core.scanner.ScanEvent
import dev.dartlens.core.scanner.ScanFrameResult
import dev.dartlens.core.scanner.ScannerSession
import dev.dartlens.core.synthetic.SyntheticBoard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.time.Instant
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Runs the real DartLens scanner pipeline on labelled synthetic frames and writes the measured
 * results to benchmarks/latest.json and to the web UI asset data/benchmark.json.
 *
 * Every number in the output comes from a real run of ScannerSession -> DartDetector (or
 * BoardAutoDetector / MultiViewFusion) on frames rendered by SyntheticBoard. The data is
 * synthetic: it measures the pipeline against known ground truth under modelled lighting, noise,
 * shadows and camera poses. It does NOT measure accuracy on real cameras or real dartboards.
 */

private class Rig(
    val camera: SyntheticBoard.CameraSpec,
    val lighting: SyntheticBoard.Lighting = SyntheticBoard.Lighting(),
    val config: ScanConfig = ScanConfig(),
    seed: Long,
    calibration: CameraCalibration? = null
) {
    val session = ScannerSession(config)
    var time = 0L
    var seedCounter = seed
    val events = ArrayList<ScanEvent>()
    val results = ArrayList<ScanFrameResult>()
    val clean: SyntheticBoard.Rendered
    var cleanRenderedOnce = 0

    init {
        clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, lighting = lighting, seed = seedCounter++))
        val cal = calibration ?: run {
            val w = CameraShiftDetector.DEFAULT_WIDTH
            SyntheticBoard.exactCalibration(
                camera, SyntheticBoard.fingerprint(clean.frame.gray, w), w,
                (camera.height * w.toDouble() / camera.width).roundToInt()
            )
        }
        session.setCalibration(cal)
    }

    fun feed(rendered: SyntheticBoard.Rendered): ScanFrameResult {
        val r = session.process(ScanFrame(rendered.frame.gray, rendered.frame.rgb, time, "synthetic"))
        time += 100
        results.add(r)
        events.addAll(r.events)
        return r
    }

    fun frames(
        darts: List<SyntheticBoard.DartSpec>, count: Int,
        camera: SyntheticBoard.CameraSpec = this.camera,
        lighting: SyntheticBoard.Lighting = this.lighting,
        reuseWhenEmpty: Boolean = false
    ): List<ScanFrameResult> {
        val out = ArrayList<ScanFrameResult>()
        for (i in 0 until count) {
            val rendered = if (darts.isEmpty() && reuseWhenEmpty && cleanRenderedOnce > 0 && camera == this.camera && lighting == this.lighting) clean
            else SyntheticBoard.render(darts, SyntheticBoard.RenderOptions(camera = camera, lighting = lighting, seed = seedCounter++))
            if (darts.isEmpty()) cleanRenderedOnce++
            out.add(feed(rendered))
        }
        return out
    }

    fun throwDarts(darts: List<SyntheticBoard.DartSpec>, hold: Int = 5, baseline: Int = 3): ScanFrameResult {
        frames(emptyList(), baseline, reuseWhenEmpty = true)
        frames(darts, hold)
        return results.last()
    }

    val landed: List<ScanEvent.DartLanded> get() = events.filterIsInstance<ScanEvent.DartLanded>()
    val removed: List<ScanEvent.DartRemoved> get() = events.filterIsInstance<ScanEvent.DartRemoved>()
}

private fun errMm(obs: DevObservation, truth: SyntheticBoard.TruthDart): Double =
    hypot(obs.boardXmm - truth.tipXmm, obs.boardYmm - truth.tipYmm)

private data class DevObservation(
    val id: Long, val boardXmm: Double, val boardYmm: Double, val segment: Segment,
    val confidence: Double, val autoAccepted: Boolean, val boundaryDistanceMm: Double,
    val recovered: Boolean
)

private fun ScanEvent.DartLanded.dev() = DevObservation(
    dart.id, dart.boardXmm, dart.boardYmm, dart.segment, dart.confidence, dart.autoAccepted,
    dart.boundaryDistanceMm, dart.recovered
)

private fun percentile(sorted: DoubleArray, p: Double): Double {
    if (sorted.isEmpty()) return 0.0
    val idx = (p * (sorted.size - 1)).roundToInt().coerceIn(0, sorted.size - 1)
    return sorted[idx]
}

private fun allScoringSegments(): List<Segment> {
    val out = ArrayList<Segment>()
    for (n in 1..20) { out.add(Segment.single(n)); out.add(Segment.double(n)); out.add(Segment.triple(n)) }
    out.add(Segment.OUTER_BULL)
    out.add(Segment.INNER_BULL)
    out.add(Segment.MISS)
    return out
}

private fun benchmarkAllSegments(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val segs = allScoringSegments()
    var correct = 0
    var missed = 0
    var autoAccepted = 0
    var autoAcceptedCorrect = 0
    var extraEvents = 0
    val errs = DoubleArray(segs.size)
    var n = 0
    val failures = ArrayList<String>()
    val confs = ArrayList<Double>()
    for ((idx, seg) in segs.withIndex()) {
        val c = BoardModel.segmentCenter(seg) ?: Vec2(190.0, 0.0)
        val idxP = idx
        val spec = SyntheticBoard.DartSpec(
            c.x, c.y,
            flight = SyntheticBoard.FlightColor.values()[idxP % SyntheticBoard.FlightColor.values().size],
            barrel = SyntheticBoard.BarrelColor.values()[idxP % SyntheticBoard.BarrelColor.values().size],
            flightAngleDeg = (idxP * 23) % 90.0
        )
        val rig = Rig(camera, seed = 2063L + idx)
        rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
        val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        val landed = rig.landed
        if (landed.isEmpty()) { missed++; failures.add("${truth.segment.label}: not detected"); continue }
        if (landed.size > 1) { extraEvents += landed.size - 1; failures.add("${truth.segment.label}: ${landed.size} events") }
        val best = landed.maxByOrNull { it.dart.confidence }!!.dev()
        val e = errMm(best, truth)
        errs[n++] = e
        confs.add(best.confidence)
        if (best.segment == truth.segment) correct++ else failures.add("${truth.segment.label}: got ${best.segment.label} (err ${"%.1f".format(e)} mm)")
        if (best.autoAccepted) { autoAccepted++; if (best.segment == truth.segment) autoAcceptedCorrect++ }
    }
    val sorted = errs.copyOf(n).also { it.sort() }
    val mean = if (n > 0) (0 until n).sumOf { errs[it] } / n else 0.0
    return buildJsonObject {
        put("total", segs.size); put("detected", segs.size - missed); put("missed", missed)
        put("correct", correct); put("scoreAccuracy", correct.toDouble() / segs.size)
        put("extraEvents", extraEvents)
        put("autoAccepted", autoAccepted); put("autoAcceptedCorrect", autoAcceptedCorrect)
        put("autoAcceptCoverage", autoAccepted.toDouble() / segs.size)
        put("meanTipErrorMm", round2(mean))
        put("medianTipErrorMm", round2(percentile(sorted, 0.5)))
        put("p95TipErrorMm", round2(percentile(sorted, 0.95)))
        put("maxTipErrorMm", round2(percentile(sorted, 1.0)))
        put("meanConfidence", round2(confs.average()))
        putJsonArray("failures") { failures.forEach { add(JsonPrimitive(it)) } }
    }
}

private fun benchmarkBoundaries(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val distances = doubleArrayOf(0.4, 1.0, 2.0, 4.0)
    var total = 0; var correct = 0; var flagged = 0; var wrongAuto = 0; var notDetected = 0
    val rows = ArrayList<String>()
    for (d in distances) for (sign in doubleArrayOf(-1.0, 1.0)) {
        val ang = 9.0 + sign * Math.toDegrees(d / 72.0)
        val p = BoardModel.pointAt(72.0, ang)
        val spec = SyntheticBoard.DartSpec(p.x, p.y)
        val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        val rig = Rig(camera, seed = 5000L + (d * 10).toInt() + if (sign > 0) 1 else 0)
        rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
        val dets = rig.landed.map { it.dev() }
        total++
        val best = dets.maxByOrNull { it.confidence }
        if (best == null) { notDetected++; continue }
        if (best.segment == truth.segment) correct++
        if (!best.autoAccepted) flagged++
        if (best.autoAccepted && best.segment != truth.segment) wrongAuto++
        rows.add("${"%.1f".format(d)}mm ${truth.segment.label}: ${best.segment.label} conf=${"%.2f".format(best.confidence)} auto=${best.autoAccepted}")
    }
    return buildJsonObject {
        put("total", total); put("correct", correct); put("flaggedForReview", flagged)
        put("wrongAutoAccepted", wrongAuto); put("notDetected", notDetected)
        putJsonArray("rows") { rows.forEach { add(JsonPrimitive(it)) } }
    }
}

private fun benchmarkLighting(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val rig = Rig(camera, seed = 6000L)
    rig.frames(emptyList(), 3, reuseWhenEmpty = true)
    val brighter = SyntheticBoard.Lighting(brightness = 0.86, gain = 1.22, gradient = 0.12)
    rig.frames(emptyList(), 6, lighting = brighter)
    val falseOnLightChange = rig.landed.size
    val spec = SyntheticBoard.DartSpec(-30.0, 90.0)
    rig.frames(listOf(spec), 5, lighting = brighter)
    val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
    val det = rig.landed.lastOrNull()?.dev()
    val flickerA = SyntheticBoard.Lighting(brightness = 1.05, gain = 0.95, gradient = 0.22)
    val flickerB = SyntheticBoard.Lighting(brightness = 0.82, gain = 1.18, gradient = 0.10)
    val before = rig.landed.size
    rig.frames(listOf(spec), 5, lighting = flickerA)
    rig.frames(listOf(spec), 5, lighting = flickerB)
    rig.frames(listOf(spec), 5, lighting = brighter)
    val duplicates = rig.landed.size - before
    return buildJsonObject {
        put("falseDartsOnLightingChange", falseOnLightChange)
        put("dartDetectedAfterLightChange", det != null)
        put("scoreCorrectAfterLightChange", det?.segment == truth.segment)
        put("duplicateEventsDuringFlicker", duplicates)
    }
}

private fun benchmarkNoiseAndShadow(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val harsh = SyntheticBoard.Lighting(shadowStrength = 0.5, lightX = -0.95, lightY = 0.75, gradient = 0.25)
    val flights = listOf(SyntheticBoard.FlightColor.RED, SyntheticBoard.FlightColor.BLACK, SyntheticBoard.FlightColor.WHITE)
    val points = listOf(Vec2(-40.0, 40.0), Vec2(0.0, 82.0), Vec2(50.0, -15.0))
    var correct = 0; var extra = 0; var detected = 0
    val rows = ArrayList<String>()
    points.forEachIndexed { i, p ->
        val rig = Rig(camera, lighting = harsh, seed = 7100L + i)
        rig.frames(emptyList(), 4, reuseWhenEmpty = true)
        val spec = SyntheticBoard.DartSpec(p.x, p.y, flight = flights[i], flightAngleDeg = 20.0 * i)
        rig.frames(listOf(spec), 6, lighting = harsh)
        val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        val landed = rig.landed
        if (landed.isNotEmpty()) detected++
        if (landed.size > 1) extra += landed.size - 1
        val best = landed.maxByOrNull { it.dart.confidence }?.dev()
        if (best?.segment == truth.segment) correct++
        rows.add("${truth.segment.label}: " + landed.joinToString(",") { "${it.dart.segment.label}@${"%.2f".format(it.dart.confidence)}" })
    }
    // Noise-only frames: 25 frames of an empty board with changing sensor noise and slight brightness steps.
    val noisy = Rig(camera, seed = 9000L)
    noisy.frames(emptyList(), 3)
    var falseNoise = 0
    for (k in 0 until 25) {
        val r = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, noiseSigma = 5.0, seed = 9100L + k, lighting = SyntheticBoard.Lighting(brightness = if (k % 2 == 0) 1.0 else 1.03)))
        val res = noisy.feed(r)
        falseNoise += res.events.count { it is ScanEvent.DartLanded }
    }
    return buildJsonObject {
        put("harshShadowDarts", points.size); put("harshShadowDetected", detected); put("harshShadowCorrect", correct); put("harshShadowExtraEvents", extra)
        put("noiseOnlyFrames", 25); put("noiseOnlyFalseDarts", falseNoise)
        putJsonArray("shadowRows") { rows.forEach { add(JsonPrimitive(it)) } }
    }
}

private fun benchmarkCameraMovement(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val rig = Rig(camera, seed = 4000L)
    rig.frames(emptyList(), 3, reuseWhenEmpty = true)
    val moved = camera.copy(camX = 24.0, camY = 332.0, rollDeg = 0.9)
    val spec = SyntheticBoard.DartSpec(0.0, 103.0)
    val before = rig.landed.size
    val res = rig.frames(listOf(spec), 8, camera = moved)
    val movedEvents = rig.events.count { it is ScanEvent.CameraMoved }
    val acceptedWhileMoved = rig.landed.size - before
    rig.frames(listOf(spec), 6, camera = camera)
    val restoredEvents = rig.events.count { it is ScanEvent.CameraRestored }
    val after = rig.landed.lastOrNull()?.dev()
    val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
    // Shift detector score: same view, one dart, moved camera.
    val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, seed = 61))
    val dart = SyntheticBoard.render(listOf(SyntheticBoard.DartSpec(30.0, -60.0)), SyntheticBoard.RenderOptions(camera = camera, seed = 62))
    val movedFrame = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera.copy(camX = 32.0, rollDeg = 1.3), seed = 63))
    val det = CameraShiftDetector.fromFrame(clean.frame.gray, CameraShiftDetector.DEFAULT_WIDTH)
    val same = det.update(clean.frame.gray)
    val withDart = det.update(dart.frame.gray)
    val shifted = det.update(movedFrame.frame.gray)
    return buildJsonObject {
        put("cameraMovedEvents", movedEvents)
        put("dartsAcceptedWhileMoved", acceptedWhileMoved)
        put("cameraRestoredEvents", restoredEvents)
        put("dartDetectedAfterRestore", after != null)
        put("scoreCorrectAfterRestore", after?.segment == truth.segment)
        put("shiftScoreSameView", round3(same))
        put("shiftScoreWithDart", round3(withDart))
        put("shiftScoreMovedCamera", round3(shifted))
        put("shiftThreshold", ScanConfig().cameraShiftThreshold)
        put("lastMovedCorrelation", round3(res.last().cameraCorrelation))
    }
}

private fun benchmarkOcclusion(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val a = SyntheticBoard.DartSpec(20.0, -70.0, flight = SyntheticBoard.FlightColor.GREEN, throwOrder = 0)
    val b = SyntheticBoard.DartSpec(22.0, -70.0, flight = SyntheticBoard.FlightColor.RED, throwOrder = 1)
    val rig = Rig(camera, seed = 4400L)
    rig.frames(emptyList(), 3, reuseWhenEmpty = true)
    rig.frames(listOf(a), 6)
    val aDetected = rig.landed.size
    rig.frames(listOf(a, b), 8)
    val visibleWhileBoth = rig.results.last().activeDarts.size
    rig.frames(listOf(b), 12)
    val after = rig.results.last().activeDarts
    val truthB = SyntheticBoard.truthFor(camera, listOf(b))[0]
    val bDart = after.maxByOrNull { it.confidence }
    val recovered = rig.landed.filter { it.dart.id != rig.landed[0].dart.id }
    return buildJsonObject {
        put("firstDartDetected", aDetected == 1)
        put("dartsVisibleWhileOverlapped", visibleWhileBoth)
        put("dartVisibleAfterFrontDartRemoved", bDart != null)
        put("revealedScoreCorrect", bDart?.segment == truthB.segment)
        put("revealedReportedAsRecovered", recovered.any { it.dart.recovered })
        put("recoveredAutoAccepted", recovered.any { it.dart.autoAccepted })
    }
}

private fun benchmarkAutoCalibration(): JsonObject {
    val cameras = listOf(
        SyntheticBoard.CameraSpec(),
        SyntheticBoard.CameraSpec(camX = 110.0, camY = 300.0, camZ = 540.0, rollDeg = -5.0, focal = 700.0),
        SyntheticBoard.CameraSpec(camX = -90.0, camY = 270.0, camZ = 580.0, rollDeg = 4.0, focal = 690.0),
        // Off-centre: the camera aims left of the board, so the board sits right of centre.
        SyntheticBoard.CameraSpec(targetX = -110.0, focal = 700.0)
    )
    val rows = buildJsonArray {
        for ((idx, cam) in cameras.withIndex()) {
            val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 800L + idx))
            val t0 = System.nanoTime()
            val result = BoardAutoDetector.detect(clean.frame)
            val ms = (System.nanoTime() - t0) / 1e6
            if (result == null) { add(JsonPrimitive("camera $idx: detection failed")); continue }
            val auto = result.calibration
            val exact = SyntheticBoard.exactCalibration(cam)
            val hAuto = auto.homographyFor(cam.width, cam.height)
            val hExact = exact.homographyFor(cam.width, cam.height)
            var maxErr = 0.0
            val testPts = listOf(
                Vec2(0.0, 0.0), Vec2(0.0, BoardDimensions.DOUBLE_OUTER_RADIUS), Vec2(BoardDimensions.DOUBLE_OUTER_RADIUS, 0.0),
                Vec2(0.0, -BoardDimensions.DOUBLE_OUTER_RADIUS), Vec2(-BoardDimensions.DOUBLE_OUTER_RADIUS, 0.0),
                BoardModel.pointAt(70.0, 100.0), BoardModel.pointAt(140.0, 250.0)
            )
            for (p in testPts) {
                val pa = hAuto.map(p.x, p.y); val pe = hExact.map(p.x, p.y)
                val dPx = hypot(pa.x - pe.x, pa.y - pe.y)
                // Convert px error to board mm with the local scale of the exact homography.
                val pb = hExact.map(p.x + 1.0, p.y)
                val pxPerMm = hypot(pb.x - pe.x, pb.y - pe.y)
                if (pxPerMm > 1e-6) maxErr = maxOf(maxErr, dPx / pxPerMm)
            }
            // Dart score with the auto-calibrated profile.
            val rig = Rig(cam, seed = 850L + idx.toLong(), calibration = auto)
            val spec = SyntheticBoard.DartSpec(0.0, 166.0)
            rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
            val truth = SyntheticBoard.truthFor(cam, listOf(spec))[0]
            val det = rig.landed.maxByOrNull { it.dart.confidence }?.dart
            add(buildJsonObject {
                put("camera", idx); put("quality", round2(auto.quality)); put("maxBoardErrorMm", round2(maxErr))
                put("timeMs", round2(ms)); put("autoDetected", auto.autoDetected)
                put("notes", auto.notes)
                put("dartTruth", truth.segment.label); put("dartDetected", det?.segment?.label ?: "none")
                put("dartBedCorrect", det?.segment?.number == truth.segment.number)
            })
        }
    }
    // Automatic acquisition: two frames per camera, no user input, first frame must never apply.
    var appliedCount = 0
    var firstFrameAppliedCount = 0
    val acqRows = buildJsonArray {
        for ((idx, cam) in cameras.withIndex()) {
            val acq = AutoBoardAcquisition()
            val cleanA = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 810L + idx))
            val cleanB = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = cam, seed = 820L + idx))
            val d1 = BoardAutoDetector.detect(cleanA.frame)
            val d2 = BoardAutoDetector.detect(cleanB.frame)
            val first = d1?.let { acq.offer(it, 1000L) }
            val second = d2?.let { acq.offer(it, 2200L) }
            if (first?.apply == true) firstFrameAppliedCount++
            if (second?.apply == true) appliedCount++
            add(buildJsonObject {
                put("camera", idx)
                put("quality", round2(second?.quality ?: 0.0))
                put("centerX", round3(second?.centerX ?: 0.0)); put("centerY", round3(second?.centerY ?: 0.0))
                put("firstFrameApplied", first?.apply ?: false)
                put("applied", second?.apply ?: false)
                put("streak", second?.streak ?: 0)
            })
        }
    }
    return buildJsonObject {
        put("cameras", rows)
        putJsonObject("autoAcquire") {
            put("frames", 2); put("minQuality", AutoBoardAcquisition.DEFAULT_MIN_QUALITY)
            put("appliedCameras", appliedCount); put("cameras", cameras.size)
            put("firstFrameApplied", firstFrameAppliedCount)
            put("rows", acqRows)
        }
    }
}

private fun benchmarkFusion(): JsonObject {
    val truth = Vec2(42.0, -60.0)
    val obs = listOf(
        MultiViewFusion.ViewObservation("cam-a", 41.0, -58.0, 0.8, 1000, 16),
        MultiViewFusion.ViewObservation("cam-b", 43.5, -61.0, 0.7, 1000, 16),
        MultiViewFusion.ViewObservation("cam-c", 42.2, -60.5, 0.9, 1000, 16),
        MultiViewFusion.ViewObservation("cam-d", 46.5, -62.5, 0.65, 1000, 16),
        MultiViewFusion.ViewObservation("cam-e", -80.0, 40.0, 0.55, 1000, 0) // outlier: only this view saw it
    )
    val single = obs.filter { it.cameraId != "cam-d" && it.cameraId != "cam-e" }
    val singleMeanX = single.sumOf { it.boardXmm } / single.size
    val singleMeanY = single.sumOf { it.boardYmm } / single.size
    val fused = MultiViewFusion.fuse(obs)
    val main = fused.maxByOrNull { it.viewCount }!!
    return buildJsonObject {
        put("truthXmm", truth.x); put("truthYmm", truth.y)
        put("viewsAgreeing", main.viewCount)
        put("errorSingleViewMeanMm", round2(hypot(singleMeanX - truth.x, singleMeanY - truth.y)))
        put("errorFusedMm", round2(hypot(main.boardXmm - truth.x, main.boardYmm - truth.y)))
        put("fusedConfidence", round2(main.confidence))
        put("outlierViewsKeptSeparate", fused.count { it.viewCount == 1 })
    }
}

private fun benchmarkLatency(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val rig = Rig(camera, seed = 9500L)
    rig.frames(emptyList(), 4, reuseWhenEmpty = true)
    val darts = listOf(SyntheticBoard.DartSpec(6.0, 100.0), SyntheticBoard.DartSpec(-72.0, -36.0), SyntheticBoard.DartSpec(-166.0, 0.0))
    val times = ArrayList<Double>()
    for (k in 0 until 40) {
        val rendered = SyntheticBoard.render(darts.take(1 + k % 3), SyntheticBoard.RenderOptions(camera = camera, seed = 9510L + k))
        val t0 = System.nanoTime()
        rig.feed(rendered)
        times.add((System.nanoTime() - t0) / 1e6)
    }
    times.sort()
    return buildJsonObject {
        put("frames", times.size); put("resolution", "960x540 -> 640x360 processing")
        put("meanMs", round2(times.average())); put("medianMs", round2(times[times.size / 2]))
        put("p95Ms", round2(times[(times.size * 0.95).toInt().coerceAtMost(times.size - 1)])); put("maxMs", round2(times.last()))
        put("threads", Runtime.getRuntime().availableProcessors())
    }
}

private fun benchmarkRings(): JsonObject {
    // Each scoring ring at several sector positions: inner bull, outer bull, outer single,
    // inner single, triple and double.
    val camera = SyntheticBoard.CameraSpec()
    data class Ring(val name: String, val radii: DoubleArray, val angles: List<Double>, val label: (Double, Double) -> String)
    fun segLabel(x: Double, y: Double): String = BoardModel.scoreAt(x, y).segment.label
    val angles = listOf(0.0, 54.0, 108.0, 162.0, 216.0, 270.0)
    val rings = listOf(
        Ring("outerBull", doubleArrayOf(11.5), listOf(0.0), { _, _ -> "25" }),
        Ring("innerBull", doubleArrayOf(2.5), listOf(0.0), { _, _ -> "BULL" }),
        Ring("outerSingle", doubleArrayOf(57.45), angles) { x, y -> segLabel(x, y) },
        Ring("innerSingle", doubleArrayOf(134.5), angles) { x, y -> segLabel(x, y) },
        Ring("triple", doubleArrayOf(103.0), angles) { x, y -> segLabel(x, y) },
        Ring("double", doubleArrayOf(166.0), angles) { x, y -> segLabel(x, y) }
    )
    var total = 0; var detected = 0; var correct = 0; var autoAccepted = 0; var autoCorrect = 0
    val rows = buildJsonArray {
        var seedBase = 12000L
        for (ring in rings) {
            var rTotal = 0; var rDet = 0; var rCorrect = 0; var rAuto = 0; var rAutoCorrect = 0
            var errSum = 0.0; var errN = 0
            for (angle in ring.angles) for (radius in ring.radii) {
                val p = if (radius == 0.0) Vec2(0.0, 0.0) else BoardModel.pointAt(radius, angle)
                val spec = SyntheticBoard.DartSpec(p.x, p.y, flight = SyntheticBoard.FlightColor.values()[(total + 1) % 6])
                val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
                val rig = Rig(camera, seed = seedBase); seedBase += 3
                rig.throwDarts(listOf(spec), hold = 5, baseline = 3)
                total++; rTotal++
                val best = rig.landed.maxByOrNull { it.dart.confidence }?.dev()
                if (best == null) continue
                detected++; rDet++
                errSum += errMm(best, truth); errN++
                if (best.segment == truth.segment) { correct++; rCorrect++ }
                if (best.autoAccepted) { autoAccepted++; rAuto++; if (best.segment == truth.segment) { autoCorrect++; rAutoCorrect++ } }
            }
            add(buildJsonObject {
                put("ring", ring.name); put("attempts", rTotal); put("detected", rDet); put("correct", rCorrect)
                put("autoAccepted", rAuto); put("autoAcceptedCorrect", rAutoCorrect)
                put("meanTipErrorMm", round2(if (errN > 0) errSum / errN else 0.0))
            })
        }
    }
    return buildJsonObject {
        put("total", total); put("detected", detected); put("correct", correct)
        put("scoreAccuracy", correct.toDouble() / total)
        put("autoAccepted", autoAccepted); put("autoAcceptedCorrect", autoCorrect)
        put("rings", rows)
    }
}

private fun benchmarkRemoval(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    // Segment centres, so the removal check measures removal and not boundary rounding.
    val c0 = BoardModel.segmentCenter(Segment.double(20))!!
    val c1 = BoardModel.segmentCenter(Segment.single(5))!!
    val c2 = BoardModel.segmentCenter(Segment.double(13))!!
    val darts = listOf(
        SyntheticBoard.DartSpec(c0.x, c0.y, flight = SyntheticBoard.FlightColor.BLUE),
        SyntheticBoard.DartSpec(c1.x, c1.y, flight = SyntheticBoard.FlightColor.GREEN),
        SyntheticBoard.DartSpec(c2.x, c2.y, flight = SyntheticBoard.FlightColor.YELLOW)
    )
    val rig = Rig(camera, seed = 14000L)
    rig.frames(emptyList(), 3, reuseWhenEmpty = true)
    for (i in darts.indices) rig.frames(darts.take(i + 1), 6)
    val landedAfterThrow = rig.landed.size
    val activeAfterThrow = rig.results.last().activeDarts.size
    // Pull out the middle dart.
    val remaining = listOf(darts[0], darts[2])
    rig.frames(remaining, 10)
    val removedMiddle = rig.removed.map { it.dartId }
    val removedCorrect = removedMiddle.size == 1 && removedMiddle[0] == rig.landed[1].dart.id
    val activeAfterOneRemoval = rig.results.last().activeDarts.size
    val extraAfterRemoval = rig.landed.size - landedAfterThrow
    val remainingScoresCorrect = rig.results.last().activeDarts.map { it.segment.label }.toSet() ==
        SyntheticBoard.truthFor(camera, remaining).map { it.segment.label }.toSet()
    // Pull out the rest.
    rig.frames(emptyList(), 12)
    val allRemoved = rig.removed.size == 3
    val activeAfterAll = rig.results.last().activeDarts.size
    return buildJsonObject {
        put("darts", darts.size); put("landedAfterThrow", landedAfterThrow); put("activeAfterThrow", activeAfterThrow)
        put("removalEventsForOneRemovedDart", removedMiddle.size); put("removedDartCorrect", removedCorrect)
        put("activeAfterOneRemoval", activeAfterOneRemoval); put("extraLandingsOnRemoval", extraAfterRemoval)
        put("remainingScoresCorrect", remainingScoresCorrect)
        put("allThreeRemoved", allRemoved); put("activeAfterAllRemoved", activeAfterAll)
    }
}

private fun benchmarkMultipleDarts(): JsonObject {
    val camera = SyntheticBoard.CameraSpec()
    val rig = Rig(camera, seed = 13000L)
    rig.frames(emptyList(), 3, reuseWhenEmpty = true)
    // Three darts in the same sector cluster (close together, different rings) plus one in another sector.
    val s11 = BoardModel.segmentCenter(Segment.single(11))!!
    val darts = listOf(
        SyntheticBoard.DartSpec(0.0, 166.0, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0),
        SyntheticBoard.DartSpec(9.0, 148.0, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1),
        SyntheticBoard.DartSpec(-10.0, 186.0, flight = SyntheticBoard.FlightColor.WHITE, throwOrder = 2),
        SyntheticBoard.DartSpec(s11.x, s11.y, flight = SyntheticBoard.FlightColor.GREEN, throwOrder = 3)
    )
    val truths = SyntheticBoard.truthFor(camera, darts)
    for (i in darts.indices) rig.frames(darts.take(i + 1), 7)
    val landed = rig.landed
    val eventsForFourDarts = landed.size
    val active = rig.results.last().activeDarts
    var correct = 0
    val details = buildJsonArray {
        for (i in darts.indices) {
            val t = truths[i]
            // Match each truth to the closest active dart position.
            val match = active.minByOrNull { hypot(it.boardXmm - t.tipXmm, it.boardYmm - t.tipYmm) }
            val err = match?.let { hypot(it.boardXmm - t.tipXmm, it.boardYmm - t.tipYmm) } ?: 999.0
            if (match != null && match.segment == t.segment && err < 8.0) correct++
            add(buildJsonObject {
                put("truth", t.segment.label); put("detected", match?.segment?.label ?: "none")
                put("errorMm", round2(err)); put("confidence", round2(match?.confidence ?: 0.0))
                put("recovered", match?.recovered ?: false)
            })
        }
    }
    // Tracking robustness: jitter of a resting dart, a short loss, two close darts and a pull-out
    // from the middle of an overlapping cluster (measured on fresh rigs, separate from the four).
    val jr = Rig(camera, seed = 16000L)
    jr.frames(emptyList(), 3, reuseWhenEmpty = true)
    val c5 = BoardModel.segmentCenter(Segment.single(5))!!
    val stableSpec = SyntheticBoard.DartSpec(c5.x, c5.y)
    jr.frames(listOf(stableSpec), 24)
    val series = jr.results.drop(4).mapNotNull { it.activeDarts.firstOrNull() }
    val meanX = series.map { it.boardXmm }.average(); val meanY = series.map { it.boardYmm }.average()
    val jitterX = if (series.isEmpty()) 0.0 else sqrt(series.sumOf { (it.boardXmm - meanX) * (it.boardXmm - meanX) } / series.size)
    val jitterY = if (series.isEmpty()) 0.0 else sqrt(series.sumOf { (it.boardYmm - meanY) * (it.boardYmm - meanY) } / series.size)
    val stableId = jr.results.last().activeDarts.singleOrNull()?.id
    val landedBeforeLoss = jr.landed.size
    jr.frames(emptyList(), 2)
    jr.frames(listOf(stableSpec), 6)
    val briefLossSameTrack = stableId != null && jr.results.last().activeDarts.singleOrNull()?.id == stableId
    val briefLossExtra = jr.landed.size - landedBeforeLoss
    val briefLossRemovals = jr.removed.size

    val cr = Rig(camera, seed = 17000L)
    cr.frames(emptyList(), 3, reuseWhenEmpty = true)
    val s20c = BoardModel.segmentCenter(Segment.single(20))!!
    val s1c = BoardModel.segmentCenter(Segment.single(1))!!
    val cd1 = SyntheticBoard.DartSpec(s20c.x, s20c.y, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0)
    val cd2 = SyntheticBoard.DartSpec(s1c.x, s1c.y, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1)
    cr.frames(listOf(cd1), 7)
    cr.frames(listOf(cd1, cd2), 12)
    val closeDetected = cr.landed.size
    val closeActive = cr.results.last().activeDarts.size
    val closeGapMm = hypot(s1c.x - s20c.x, s1c.y - s20c.y)

    val pr = Rig(camera, seed = 17500L)
    pr.frames(emptyList(), 3, reuseWhenEmpty = true)
    val cluster = listOf(
        SyntheticBoard.DartSpec(0.0, 166.0, flight = SyntheticBoard.FlightColor.RED, throwOrder = 0),
        SyntheticBoard.DartSpec(9.0, 148.0, flight = SyntheticBoard.FlightColor.BLUE, throwOrder = 1),
        SyntheticBoard.DartSpec(-10.0, 186.0, flight = SyntheticBoard.FlightColor.WHITE, throwOrder = 2)
    )
    pr.frames(listOf(cluster[0]), 7)
    pr.frames(cluster.take(2), 7)
    pr.frames(cluster, 7)
    val clusterLanded = pr.landed.size
    val clusterActive = pr.results.last().activeDarts.size
    val pulledId = pr.landed.getOrNull(1)?.dart?.id
    pr.frames(listOf(cluster[0], cluster[2]), 12)
    val removedIds = pr.removed.map { it.dartId }
    val clusterRemovedCorrect = removedIds.size == 1 && removedIds[0] == pulledId
    val clusterActiveAfter = pr.results.last().activeDarts.size
    val clusterExtra = pr.landed.size - clusterLanded

    return buildJsonObject {
        put("darts", darts.size); put("landingEvents", eventsForFourDarts); put("activeDarts", active.size)
        put("correctDarts", correct); put("duplicates", landed.size - active.size)
        put("details", details)
        putJsonObject("tracking") {
            put("jitterStdXmm", round3(jitterX)); put("jitterStdYmm", round3(jitterY)); put("jitterFrames", series.size)
            put("briefLossSameTrack", briefLossSameTrack); put("briefLossExtraLandings", briefLossExtra)
            put("briefLossRemovals", briefLossRemovals)
            put("closeDartGapMm", round2(closeGapMm)); put("closeDartsDetected", closeDetected); put("closeDartsActive", closeActive)
            put("clusterLanded", clusterLanded); put("clusterActive", clusterActive)
            put("clusterRemovedCorrect", clusterRemovedCorrect); put("clusterActiveAfterPull", clusterActiveAfter)
            put("clusterExtraLandings", clusterExtra)
        }
    }
}

private fun benchmarkLensDistortion(): JsonObject {
    // Phone-like lens with visible radial distortion. The board is rendered through the distorted lens.
    val camera = SyntheticBoard.CameraSpec(distortionK1 = -0.45, distortionK2 = 0.05)
    val clean = SyntheticBoard.render(emptyList(), SyntheticBoard.RenderOptions(camera = camera, seed = 15000L))
    val fpW = CameraShiftDetector.DEFAULT_WIDTH
    val fp = SyntheticBoard.fingerprint(clean.frame.gray, fpW)
    val exact = SyntheticBoard.exactCalibration(camera, fp, fpW, (camera.height * fpW.toDouble() / camera.width).roundToInt())
    val uncorrected = exact.copy(distortionK1 = 0.0, distortionK2 = 0.0)
    // Coordinate accuracy over the board with and without the distortion model.
    var geoWith = 0.0; var geoWithout = 0.0; var geoN = 0
    for (deg in 0 until 360 step 15) for (r in doubleArrayOf(60.0, 120.0, 166.0)) {
        val pt = BoardModel.pointAt(r, deg.toDouble())
        val px = exact.toImagePx(pt.x, pt.y, camera.width, camera.height)
        val bw = exact.toBoardMm(px.x, px.y, camera.width, camera.height) ?: continue
        val bn = uncorrected.toBoardMm(px.x, px.y, camera.width, camera.height) ?: continue
        geoWith += hypot(bw.x - pt.x, bw.y - pt.y); geoWithout += hypot(bn.x - pt.x, bn.y - pt.y); geoN++
    }
    val darts = listOf(Segment.double(13), Segment.double(10), Segment.double(7), Segment.double(4))
    var correctWith = 0; var correctWithout = 0; var detectedWith = 0; var detectedWithout = 0
    var errWith = 0.0; var errWithout = 0.0; var nWith = 0; var nWithout = 0
    darts.forEachIndexed { i, seg ->
        val p = BoardModel.segmentCenter(seg)!!
        val spec = SyntheticBoard.DartSpec(p.x, p.y, flight = SyntheticBoard.FlightColor.values()[i % 6])
        val truth = SyntheticBoard.truthFor(camera, listOf(spec))[0]
        for ((useModel, cal) in listOf(true to exact, false to uncorrected)) {
            val session = ScannerSession()
            session.setCalibration(cal)
            var time = 0L
            for (k in 0 until 3) { session.process(ScanFrame(clean.frame.gray, clean.frame.rgb, time, "synthetic")); time += 100 }
            val rendered = SyntheticBoard.render(listOf(spec), SyntheticBoard.RenderOptions(camera = camera, seed = 15100L + i))
            var best: DevObservation? = null
            for (k in 0 until 5) {
                val res = session.process(ScanFrame(rendered.frame.gray, rendered.frame.rgb, time, "synthetic")); time += 100
                res.events.filterIsInstance<ScanEvent.DartLanded>().forEach { e -> if (best == null || e.dart.confidence > best!!.confidence) best = e.dev() }
            }
            val b = best
            if (useModel) {
                if (b != null) { detectedWith++; nWith++; errWith += hypot(b.boardXmm - p.x, b.boardYmm - p.y) }
                if (b?.segment == truth.segment) correctWith++
            } else {
                if (b != null) { detectedWithout++; nWithout++; errWithout += hypot(b.boardXmm - p.x, b.boardYmm - p.y) }
                if (b?.segment == truth.segment) correctWithout++
            }
        }
    }
    // Auto calibration on the distorted frame (the auto detector assumes a rectilinear lens).
    val auto = BoardAutoDetector.detect(clean.frame)
    var autoMaxErr = -1.0; var autoQuality = 0.0
    if (auto != null) {
        autoQuality = auto.calibration.quality
        var worst = 0.0
        for (n in BoardDimensions.NUMBERS) for (r in doubleArrayOf(30.0, 103.0, 166.0)) {
            val pt = BoardModel.pointAt(r, BoardDimensions.sectorIndexForNumber(n) * 18.0)
            val px = exact.toImagePx(pt.x, pt.y, camera.width, camera.height)
            val back = auto.calibration.toBoardMm(px.x, px.y, camera.width, camera.height) ?: continue
            worst = maxOf(worst, hypot(back.x - pt.x, back.y - pt.y))
        }
        autoMaxErr = worst
    }
    return buildJsonObject {
        put("k1", camera.distortionK1); put("k2", camera.distortionK2)
        put("coordinatePoints", geoN)
        put("coordinateMeanErrorWithModelMm", round2(geoWith / geoN)); put("coordinateMeanErrorWithoutModelMm", round2(geoWithout / geoN))
        put("darts", darts.size)
        put("detectedWithModel", detectedWith); put("correctWithModel", correctWith)
        put("meanTipErrorWithModelMm", round2(if (nWith > 0) errWith / nWith else 0.0))
        put("detectedWithoutModel", detectedWithout); put("correctWithoutModel", correctWithout)
        put("meanTipErrorWithoutModelMm", round2(if (nWithout > 0) errWithout / nWithout else 0.0))
        put("autoDetected", auto != null); put("autoQuality", round2(autoQuality)); put("autoMaxBoardErrorMm", round2(autoMaxErr))
    }
}

private fun round2(v: Double) = Math.round(v * 100.0) / 100.0
private fun round3(v: Double) = Math.round(v * 1000.0) / 1000.0

private fun findRepoRoot(): File {
    var dir: File? = File(System.getProperty("user.dir")).absoluteFile
    while (dir != null) {
        if (File(dir, "settings.gradle.kts").exists()) return dir
        dir = dir.parentFile
    }
    return File(System.getProperty("user.dir")).absoluteFile
}

fun main() {
    val started = System.currentTimeMillis()
    println("DartLens benchmark: running the real scanner pipeline on synthetic labelled frames...")
    val all = benchmarkAllSegments(); println("  all segments done")
    val boundaries = benchmarkBoundaries(); println("  boundaries done")
    val lightingM = benchmarkLighting(); println("  lighting done")
    val noise = benchmarkNoiseAndShadow(); println("  noise/shadows done")
    val cameraMove = benchmarkCameraMovement(); println("  camera movement done")
    val occlusion = benchmarkOcclusion(); println("  occlusion done")
    val autoCal = benchmarkAutoCalibration(); println("  auto calibration done")
    val fusion = benchmarkFusion(); println("  fusion done")
    val rings = benchmarkRings(); println("  rings done")
    val removal = benchmarkRemoval(); println("  removal done")
    val multiple = benchmarkMultipleDarts(); println("  multiple darts done")
    val distortion = benchmarkLensDistortion(); println("  lens distortion done")
    val latency = benchmarkLatency(); println("  latency done")
    val root = buildJsonObject {
        put("schema", 1)
        put("generatedAt", Instant.now().toString())
        put("dataKind", "synthetic")
        put("note", "Measured by running the real scanner pipeline on frames rendered by SyntheticBoard. Synthetic data only: it does not measure accuracy on real cameras or real boards.")
        put("environment", buildJsonObject {
            put("jvm", System.getProperty("java.version")); put("os", System.getProperty("os.name")); put("cpus", Runtime.getRuntime().availableProcessors())
        })
        put("durationMs", System.currentTimeMillis() - started)
        put("allSegments", all)
        put("nearBoundaries", boundaries)
        put("lighting", lightingM)
        put("noiseAndShadow", noise)
        put("cameraMovement", cameraMove)
        put("occlusion", occlusion)
        put("autoCalibration", autoCal)
        put("multiViewFusion", fusion)
        put("rings", rings)
        put("removal", removal)
        put("multipleDarts", multiple)
        put("lensDistortion", distortion)
        put("latency", latency)
    }
    val json = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), root)
    val outDir = File(rootDir(), "benchmarks"); outDir.mkdirs()
    File(outDir, "latest.json").writeText(json)
    val asset = File(rootDir(), "app/src/main/assets/web/data/benchmark.json")
    asset.parentFile.mkdirs()
    asset.writeText(json)
    // Compact console summary.
    println("=== DartLens benchmark (synthetic data) ===")
    println("score accuracy: ${all["correct"]}/${all["total"]}, missed=${all["missed"]}, auto-accepted=${all["autoAccepted"]} (correct ${all["autoAcceptedCorrect"]})")
    println("tip error mm: mean=${all["meanTipErrorMm"]} median=${all["medianTipErrorMm"]} p95=${all["p95TipErrorMm"]} max=${all["maxTipErrorMm"]}")
    println("noise-only false darts: ${noise["noiseOnlyFalseDarts"]}, harsh shadow correct ${noise["harshShadowCorrect"]}/${noise["harshShadowDarts"]}")
    println("camera moved events: ${cameraMove["cameraMovedEvents"]}, restored: ${cameraMove["cameraRestoredEvents"]}, shift scores: same=${cameraMove["shiftScoreSameView"]} dart=${cameraMove["shiftScoreWithDart"]} moved=${cameraMove["shiftScoreMovedCamera"]}")
    println("rings: ${rings["correct"]}/${rings["total"]}, removal ok=${removal["removedDartCorrect"]}, multiple darts: ${multiple["correctDarts"]}/${multiple["darts"]} (events ${multiple["landingEvents"]})")
    val aq = autoCal["autoAcquire"] as JsonObject
    println("auto acquire: applied ${aq["appliedCameras"]}/${aq["cameras"]} cameras after ${aq["frames"]} frames, first-frame applies=${aq["firstFrameApplied"]}")
    val trk = multiple["tracking"] as JsonObject
    println("tracking: jitter std ${trk["jitterStdXmm"]}/${trk["jitterStdYmm"]} mm, brief loss same track=${trk["briefLossSameTrack"]}, close darts ${trk["closeDartsDetected"]} detected/${trk["closeDartsActive"]} active, cluster pull-out correct=${trk["clusterRemovedCorrect"]} active=${trk["clusterActiveAfterPull"]} extra=${trk["clusterExtraLandings"]}")
    println("lens distortion: coords with=${distortion["coordinateMeanErrorWithModelMm"]}mm without=${distortion["coordinateMeanErrorWithoutModelMm"]}mm; darts with=${distortion["correctWithModel"]}/${distortion["darts"]} without=${distortion["correctWithoutModel"]}/${distortion["darts"]}")
    println("latency mean ms: ${latency["meanMs"]}, p95: ${latency["p95Ms"]}")
    println("written: ${File(outDir, "latest.json").absolutePath}")
}

private fun rootDir() = findRepoRoot()
