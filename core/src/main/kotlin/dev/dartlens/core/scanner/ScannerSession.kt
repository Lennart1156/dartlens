package dev.dartlens.core.scanner

import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.image.ImageOps
import dev.dartlens.core.image.ScanFrame

/**
 * Entry point used by the Android service, the web server and the benchmark: scales incoming
 * frames to the configured processing width, keeps the active calibration and forwards to
 * [DartDetector]. The calibration is stored in normalised coordinates, so it is valid for any
 * frame size (preview, processing, snapshot).
 */
class ScannerSession(config: ScanConfig = ScanConfig()) {
    var config: ScanConfig = config
        set(value) {
            val widthChanged = field.processingWidth != value.processingWidth
            field = value
            detector.config = value
            if (widthChanged) detector.resetState()
        }

    private val detector = DartDetector(config)
    private var calibration: CameraCalibration? = null
    private var lastResult: ScanFrameResult? = null

    fun setCalibration(cal: CameraCalibration?) {
        calibration = cal
        detector.setCalibration(cal)
        lastResult = null
    }

    fun activeCalibration(): CameraCalibration? = calibration

    /** Drop the background model and tracks (e.g. when scanning starts on a clear board). */
    fun reset() {
        detector.resetState()
        lastResult = null
    }

    fun resetBackground() = detector.resetState()

    val isCameraMoved: Boolean get() = detector.isCameraMoved
    val calibrationQuality: Double get() = detector.calibrationQuality

    fun lastResult(): ScanFrameResult? = lastResult

    /** Foreground mask of the last processed frame (diagnostics only). */
    /** Debug prints of component matching (tests only). */
    var detectorDebug: Boolean
        get() = detector.debugLog
        set(value) { detector.debugLog = value }

    fun lastMask(): BooleanArray? = detector.lastMask

    /** Weak foreground mask of the last processed frame (diagnostics only). */
    fun lastWeak(): BooleanArray? = detector.lastWeak

    fun process(frame: ScanFrame): ScanFrameResult {
        val cal = calibration
        if (cal == null) {
            val r = ScanFrameResult(
                frame.timestampMs, emptyList(), emptyList(), emptyList(),
                listOf("No calibration. Calibrate the board before scanning."),
                false, 1.0, 0.0, false, false, frame.width, frame.height
            )
            lastResult = r
            return r
        }
        val targetW = minOf(config.processingWidth, frame.width)
        val gray = ImageOps.scaledToWidth(frame.gray, targetW)
        val rgb = frame.rgb?.let { ImageOps.scaledRgbToWidth(it, targetW) }
        val result = detector.process(gray, rgb, frame.timestampMs)
        lastResult = result
        return result
    }
}

/**
 * Fuses detections of the same dart from several calibrated views. Every view maps its image
 * coordinates to board millimetres, so fusion happens in the board plane. Observations within
 * [clusterRadiusMm] of each other are treated as one dart; the fused position is the
 * confidence-weighted mean, and view agreement raises confidence. Outlier views (detections with
 * no nearby partner in any other view) are kept as separate single-view darts so that a view
 * seeing an occluded dart still contributes.
 */
object MultiViewFusion {

    data class ViewObservation(
        val cameraId: String,
        val boardXmm: Double,
        val boardYmm: Double,
        val confidence: Double,
        val timestampMs: Long,
        val segmentScore: Int
    )

    data class FusedDart(
        val boardXmm: Double,
        val boardYmm: Double,
        val confidence: Double,
        val viewCount: Int,
        val cameraIds: List<String>,
        val agreement: Double,
        val segmentScore: Int
    )

    fun fuse(observations: List<ViewObservation>, clusterRadiusMm: Double = 14.0): List<FusedDart> {
        if (observations.isEmpty()) return emptyList()
        // Per camera keep only the highest confidence observation so a view cannot vote twice.
        val perCamera = observations.groupBy { it.cameraId }.mapValues { (_, list) -> list.maxByOrNull { it.confidence }!! }.values.toList()
        val used = BooleanArray(perCamera.size)
        val out = ArrayList<FusedDart>()
        for (i in perCamera.indices) {
            if (used[i]) continue
            val cluster = ArrayList<ViewObservation>()
            cluster.add(perCamera[i])
            used[i] = true
            var changed = true
            while (changed) {
                changed = false
                for (j in perCamera.indices) {
                    if (used[j]) continue
                    val o = perCamera[j]
                    if (cluster.any { hypot(it.boardXmm - o.boardXmm, it.boardYmm - o.boardYmm) <= clusterRadiusMm }) {
                        cluster.add(o)
                        used[j] = true
                        changed = true
                    }
                }
            }
            val totalW = cluster.sumOf { it.confidence.coerceAtLeast(0.01) }
            val x = cluster.sumOf { it.boardXmm * it.confidence.coerceAtLeast(0.01) } / totalW
            val y = cluster.sumOf { it.boardYmm * it.confidence.coerceAtLeast(0.01) } / totalW
            val meanConf = cluster.sumOf { it.confidence } / cluster.size
            val agreement = if (cluster.size == 1) 0.0 else {
                val spread = cluster.maxOf { hypot(it.boardXmm - x, it.boardYmm - y) }
                (1.0 - spread / clusterRadiusMm).coerceIn(0.0, 1.0)
            }
            // Multi-view agreement boosts confidence but never above 0.99.
            val fusedConf = if (cluster.size == 1) meanConf else (meanConf + (1.0 - meanConf) * 0.45 * agreement).coerceAtMost(0.99)
            val cell = dev.dartlens.core.geometry.BoardModel.scoreAt(x, y)
            out.add(
                FusedDart(
                    boardXmm = x, boardYmm = y, confidence = fusedConf, viewCount = cluster.size,
                    cameraIds = cluster.map { it.cameraId }, agreement = agreement, segmentScore = cell.segment.score
                )
            )
        }
        return out
    }

    private fun hypot(a: Double, b: Double) = kotlin.math.hypot(a, b)
}
