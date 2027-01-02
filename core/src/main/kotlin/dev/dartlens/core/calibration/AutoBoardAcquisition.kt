package dev.dartlens.core.calibration

import kotlin.math.abs

/**
 * Decides when live board detections are good enough to become the active calibration without
 * user input. The board can be anywhere in the frame: [BoardAutoDetector] searches the whole
 * image, and this class only requires that two consecutive detections with sufficient quality
 * agree on where the board centre is. A single bad frame, a passing hand or a board that is
 * only partly visible therefore never replaces the calibration.
 */
class AutoBoardAcquisition(
    /** Minimum quality (0..1) for an automatic calibration. */
    val minQuality: Double = DEFAULT_MIN_QUALITY,
    /** Number of consecutive, consistent detections needed before the board is applied. */
    val confirmations: Int = 2,
    /** Maximum change of the normalised board centre between two detections of the same run. */
    val maxCenterShift: Double = 0.04,
    /** Maximum time between two detections of the same run. */
    val maxGapMs: Long = 4000L
) {
    data class Outcome(
        /** True when the confirmed board should be applied as the active calibration. */
        val apply: Boolean,
        /** Quality of the newest detection (0 when no board was found). */
        val quality: Double,
        /** Number of consistent detections in the current run (0 after a failed detection). */
        val streak: Int,
        val centerX: Double,
        val centerY: Double
    ) {
        /** True when the newest detection is good enough to show as a calibration candidate. */
        val usable: Boolean get() = quality >= BoardFraming.MIN_QUALITY
    }

    private var lastCenterX = Double.NaN
    private var lastCenterY = Double.NaN
    private var lastAtMs = 0L
    private var streak = 0

    val currentStreak: Int get() = streak

    /** Forget the current detection run (for example after the camera was switched off). */
    fun reset() {
        lastCenterX = Double.NaN
        lastCenterY = Double.NaN
        lastAtMs = 0L
        streak = 0
    }

    /**
     * Feed one detection attempt with its capture time. A missing board, a low-quality result or
     * a jump of the board centre breaks the run. After [confirmations] consistent results the
     * outcome has [Outcome.apply] set and the run starts again from zero.
     */
    fun offer(result: BoardAutoDetector.Result?, timestampMs: Long): Outcome {
        if (result == null) {
            reset()
            return Outcome(false, 0.0, 0, 0.5, 0.5)
        }
        val q = result.calibration.quality
        val px = result.points.center.x
        val py = result.points.center.y
        if (!(q >= minQuality) || !px.isFinite() || !py.isFinite()) {
            reset()
            return Outcome(false, if (q.isFinite() && q > 0.0) q else 0.0, 0, if (px.isFinite()) px else 0.5, if (py.isFinite()) py else 0.5)
        }
        val gap = timestampMs - lastAtMs
        val continuous = streak > 0 && gap in 0..maxGapMs &&
            abs(px - lastCenterX) <= maxCenterShift && abs(py - lastCenterY) <= maxCenterShift
        streak = if (continuous) streak + 1 else 1
        lastCenterX = px
        lastCenterY = py
        lastAtMs = timestampMs
        if (streak >= confirmations) {
            val out = Outcome(true, q, streak, px, py)
            reset()
            return out
        }
        return Outcome(false, q, streak, px, py)
    }

    companion object {
        /** Quality at or above which a board is applied automatically (two consistent frames). */
        const val DEFAULT_MIN_QUALITY = 0.65
    }
}
