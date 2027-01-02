package dev.dartlens.core.scanner

import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.ImageOps
import kotlin.math.sqrt

/**
 * Detects camera movement by comparing the edge layout of a live frame with the frame captured
 * at calibration time.
 *
 * A camera that stays aimed at the board can shift or roll without translating the board centre
 * in the image, so plain image correlation stays high. What does change is where the strong edges
 * (wires, ring boundaries, colour sector borders, numbers) land. The fingerprint is the grey
 * image captured at calibration; its strong gradient pixels form the reference edge set.
 *
 * [update] reads the gradient of the live frame at every reference edge pixel, normalised by the
 * live frame's own 90th percentile gradient. A reference edge that is still an edge scores 1, a
 * flat spot scores near 0. The score is the mean over all reference edges: it is 1 for the same
 * view, stays above 0.95 for one or two darts, and drops toward 0.3 when the camera moves.
 * Because the gradient is normalised, a brightness or exposure change does not look like camera
 * movement, and because it is sampled at the reference position, a small resampling blur (the live
 * frame may be downscaled from a different camera resolution than the fingerprint) costs almost
 * nothing while a real shift of several pixels costs a lot.
 */
class CameraShiftDetector private constructor(
    private val refEdgeX: IntArray,
    private val refEdgeY: IntArray,
    private val refWidth: Int,
    private val refHeight: Int
) {
    var lastCorrelation: Double = 1.0
        private set

    /**
     * Compare [frame] to the reference. Returns the mean normalised edge strength at the
     * reference edge positions (1 = identical edge layout).
     */
    fun update(frame: GrayImage): Double {
        val small = ImageOps.scaledToWidth(frame, refWidth)
        if (small.width != refWidth || small.height != refHeight) return 0.0
        val gm = gradient(small)
        val p90 = percentile(gm, 0.90)
        if (p90 < 1e-3 || refEdgeX.isEmpty()) {
            // Almost no edges at all (lens cap, blank wall): nothing matches a real board.
            lastCorrelation = if (refEdgeX.isEmpty()) 1.0 else 0.0
            return lastCorrelation
        }
        var sum = 0.0
        for (i in refEdgeX.indices) {
            val v = gm[refEdgeY[i] * refWidth + refEdgeX[i]] / p90
            sum += if (v > 1.0) 1.0 else v
        }
        val score = (sum / refEdgeX.size).coerceIn(0.0, 1.0)
        lastCorrelation = score
        return score
    }

    fun hasMoved(threshold: Double = 0.90): Boolean = lastCorrelation < threshold

    companion object {
        const val DEFAULT_WIDTH = 240

        /** A reference edge is a pixel whose gradient is above this multiple of the 90th percentile. */
        const val EDGE_FACTOR = 1.35

        fun fromFrame(reference: GrayImage, downWidth: Int = DEFAULT_WIDTH): CameraShiftDetector {
            val small = downscale(reference, downWidth)
            val w = small.width
            val h = small.height
            val gm = gradient(small)
            val p90 = percentile(gm, 0.90)
            val xs = IntArray(w * h)
            val ys = IntArray(w * h)
            var n = 0
            if (p90 > 1e-3) {
                val thr = p90 * EDGE_FACTOR
                for (y in 0 until h) for (x in 0 until w) {
                    if (gm[y * w + x] > thr) { xs[n] = x; ys[n] = y; n++ }
                }
            }
            return CameraShiftDetector(xs.copyOf(n), ys.copyOf(n), w, h)
        }

        /** Build from a stored fingerprint (already downscaled, see [referenceFingerprint]). */
        fun fromFingerprint(fingerprint: ByteArray, fpWidth: Int, fpHeight: Int): CameraShiftDetector {
            require(fingerprint.size == fpWidth * fpHeight) { "Fingerprint size mismatch" }
            return fromFrame(GrayImage(fpWidth, fpHeight, fingerprint), fpWidth)
        }

        /** Downsampled greyscale fingerprint stored with a calibration profile. */
        fun referenceFingerprint(reference: GrayImage, width: Int = DEFAULT_WIDTH): ByteArray =
            downscale(reference, width).data.copyOf()

        fun downscale(img: GrayImage, width: Int): GrayImage = ImageOps.scaledToWidth(img, width)

        fun gradientMagnitude(g: GrayImage): FloatArray = gradient(g)

        private fun gradient(g: GrayImage): FloatArray {
            val w = g.width
            val h = g.height
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val xm = if (x > 0) x - 1 else 0
                    val xp = if (x < w - 1) x + 1 else w - 1
                    val ym = if (y > 0) y - 1 else 0
                    val yp = if (y < h - 1) y + 1 else h - 1
                    val gx = (g[xp, y].toInt() and 0xFF) - (g[xm, y].toInt() and 0xFF)
                    val gy = (g[x, yp].toInt() and 0xFF) - (g[x, ym].toInt() and 0xFF)
                    out[y * w + x] = sqrt((gx * gx + gy * gy).toDouble()).toFloat()
                }
            }
            return out
        }

        private fun percentile(values: FloatArray, q: Double): Double {
            val sorted = values.sortedArray()
            val idx = (q * (sorted.size - 1)).toInt().coerceIn(0, sorted.size - 1)
            return sorted[idx].toDouble()
        }
    }
}
