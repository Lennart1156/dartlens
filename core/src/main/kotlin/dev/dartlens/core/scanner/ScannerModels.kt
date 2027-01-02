package dev.dartlens.core.scanner

import dev.dartlens.core.geometry.Segment

/** Tuning parameters for the scanner pipeline. Lengths are defined for a 640 px wide processing frame. */
data class ScanConfig(
    val processingWidth: Int = 640,
    /** Grey-level difference that starts a foreground pixel. */
    val diffThreshold: Double = 20.0,
    /** Extra threshold added on strong background edges (board wires) to suppress registration ghosts. */
    val edgeSuppression: Double = 18.0,
    val minAreaAt640: Int = 70,
    val minLengthAt640: Double = 22.0,
    val maxAreaFraction: Double = 0.08,
    /** Near the top of the board a dart seen from above is only slightly longer than its wide
     *  flight, so the elongation gate is deliberately low. */
    val minAspect: Double = 1.12,
    /** Consecutive frames a new dart must be seen before it is reported. */
    val confirmFrames: Int = 3,
    /** Consecutive missing frames before a visible dart is reported as removed. */
    val removeFrames: Int = 6,
    val warmupFrames: Int = 2,
    val adaptiveBackground: Boolean = true,
    val backgroundAlpha: Double = 0.012,
    /** Remove pixels whose colour ratio matches the background (cast shadows). */
    val shadowFilter: Boolean = true,
    val shadowChromaMax: Double = 0.06,
    /** Normalised colour distance from the background above which a pixel is foreground even
     *  when its grey-level difference is small (bright or coloured objects on a similar bed). */
    val chromaForegroundThreshold: Double = 0.20,
    /** Pixels above this fraction of [diffThreshold] are linked to form one dart (hysteresis). */
    val weakThresholdFactor: Double = 0.42,
    /** Mean absolute residual over the frame that triggers a background re-sync. */
    val illuminationTolerance: Double = 14.0,
    /** Edge-layout agreement below which the camera is treated as moved (see CameraShiftDetector). */
    val cameraShiftThreshold: Double = 0.92,
    /** Detections at or above this confidence are accepted without manual confirmation. */
    val acceptConfidence: Double = 0.70,
    /** Maximum tip movement (at 640 px width) between frames for a candidate to keep counting.
     *  A hand or shadow moving across the board resets the count instead of confirming a dart. */
    val maxTipDriftPxAt640: Double = 3.5,
    /** Score is not auto-accepted closer than this to a wire unless confidence is very high. */
    val boundaryGuardMm: Double = 2.5
)

/** Per-factor confidence values for one detection, each in 0..1 (final in 0..1 as well). */
data class ConfidenceBreakdown(
    val shape: Double,
    val contrast: Double,
    val tipCue: Double,
    val persistence: Double,
    val scoreMargin: Double,
    val calibration: Double,
    val occlusion: Double,
    val final: Double
)

/** Immutable snapshot of one dart on the board, in processing-frame coordinates or millimetres. */
data class DartObservation(
    val id: Long,
    val tipImageX: Double,
    val tipImageY: Double,
    val flightImageX: Double,
    val flightImageY: Double,
    val boardXmm: Double,
    val boardYmm: Double,
    val radiusMm: Double,
    val segment: Segment,
    val score: Int,
    val boundaryDistanceMm: Double,
    val nearestBoundary: String,
    val confidence: Double,
    val confidenceBreakdown: ConfidenceBreakdown,
    val createdAtMs: Long,
    val lastSeenMs: Long,
    val visible: Boolean,
    val occluded: Boolean,
    val recovered: Boolean,
    val autoAccepted: Boolean,
    val calibrationId: Long,
    val calibrationStatus: String,
    val bboxLeft: Int,
    val bboxTop: Int,
    val bboxRight: Int,
    val bboxBottom: Int,
    val areaPx: Int,
    val lengthPx: Double,
    val aspect: Double,
    val frameWidth: Int,
    val frameHeight: Int
) {
    /** Coordinates normalised to 0..1 of the processing frame (resolution independent for the UI). */
    val tipNormX: Double get() = tipImageX / frameWidth
    val tipNormY: Double get() = tipImageY / frameHeight
    val flightNormX: Double get() = flightImageX / frameWidth
    val flightNormY: Double get() = flightImageY / frameHeight

    /** Confidence that the detected object is a dart (shape, contrast and temporal persistence). */
    val detectionConfidence: Double
        get() = (0.40 * confidenceBreakdown.shape + 0.40 * confidenceBreakdown.contrast + 0.20 * confidenceBreakdown.persistence).coerceIn(0.0, 1.0)
    /** Confidence that the localized point is the steel tip (not the flight or shaft). */
    val tipConfidence: Double get() = confidenceBreakdown.tipCue.coerceIn(0.0, 1.0)
    /** Confidence factor of the board calibration used for this observation. */
    val calibrationConfidence: Double get() = confidenceBreakdown.calibration.coerceIn(0.0, 1.0)
    /** Final confidence of the reported score (all factors combined). */
    val scoreConfidence: Double get() = confidence
}

sealed class ScanEvent {
    abstract val timestampMs: Long

    data class DartLanded(val dart: DartObservation, override val timestampMs: Long) : ScanEvent()
    data class DartRemoved(val dartId: Long, override val timestampMs: Long) : ScanEvent()
    data class CameraMoved(val correlation: Double, override val timestampMs: Long) : ScanEvent()
    data class CameraRestored(val correlation: Double, override val timestampMs: Long) : ScanEvent()
    data class BackgroundReset(val reason: String, override val timestampMs: Long) : ScanEvent()
}

/** A dart candidate that is visible but not yet confirmed (or not yet scored). */
data class PendingCandidate(
    val tipImageX: Double,
    val tipImageY: Double,
    val tipNormX: Double,
    val tipNormY: Double,
    val boardXmm: Double,
    val boardYmm: Double,
    val segment: Segment,
    val confidence: Double,
    val hits: Int,
    val recovered: Boolean
)

data class ScanFrameResult(
    val timestampMs: Long,
    val events: List<ScanEvent>,
    val activeDarts: List<DartObservation>,
    val pending: List<PendingCandidate>,
    val warnings: List<String>,
    val cameraMoved: Boolean,
    val cameraCorrelation: Double,
    val processingMs: Double,
    val backgroundReady: Boolean,
    val calibrationAvailable: Boolean,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0
)
