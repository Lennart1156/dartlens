package dev.dartlens.core.calibration

import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Homography
import dev.dartlens.core.geometry.Vec2
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

/**
 * The five calibration markers, stored normalised (0..1) relative to the calibration frame size.
 *  - center: bullseye centre
 *  - top20: centre of the D20 double on the outer edge of the double ring
 *  - right6: centre of the D6 double (90 degrees clockwise from D20)
 *  - bottom3: centre of the D3 double
 *  - left11: centre of the D11 double
 */
data class CalibrationPoints(
    val center: Vec2,
    val top20: Vec2,
    val right6: Vec2,
    val bottom3: Vec2,
    val left11: Vec2
) {
    fun scaled(width: Double, height: Double): CalibrationPoints = CalibrationPoints(
        Vec2(center.x * width, center.y * height),
        Vec2(top20.x * width, top20.y * height),
        Vec2(right6.x * width, right6.y * height),
        Vec2(bottom3.x * width, bottom3.y * height),
        Vec2(left11.x * width, left11.y * height)
    )

    /** Ordered [id, point] pairs: ids are "center", "20", "6", "3", "11". */
    fun labeled(): List<Pair<String, Vec2>> = listOf(
        "center" to center, "20" to top20, "6" to right6, "3" to bottom3, "11" to left11
    )

    fun withPoint(id: String, x: Double, y: Double): CalibrationPoints = when (id) {
        "center" -> copy(center = Vec2(x, y))
        "20" -> copy(top20 = Vec2(x, y))
        "6" -> copy(right6 = Vec2(x, y))
        "3" -> copy(bottom3 = Vec2(x, y))
        "11" -> copy(left11 = Vec2(x, y))
        else -> this
    }

    fun withPoint(id: String, p: Vec2): CalibrationPoints = withPoint(id, p.x, p.y)

    /** True if all points lie inside the unit square (with a small tolerance). */
    fun isInsideUnitSquare(margin: Double = 0.02): Boolean = labeled().all {
        it.second.x >= -margin && it.second.x <= 1 + margin && it.second.y >= -margin && it.second.y <= 1 + margin
    }

    companion object {
        fun fromPx(pointsPx: Map<String, Vec2>, width: Int, height: Int): CalibrationPoints? {
            val c = pointsPx["center"] ?: return null
            val a = pointsPx["20"] ?: return null
            val b = pointsPx["6"] ?: return null
            val d = pointsPx["3"] ?: return null
            val e = pointsPx["11"] ?: return null
            fun n(p: Vec2) = Vec2(p.x / width, p.y / height)
            return CalibrationPoints(n(c), n(a), n(b), n(d), n(e))
        }
    }
}

object CalibrationGeometry {
    val IDS = listOf("center", "20", "6", "3", "11")

    fun boardReferencePoints(): List<Vec2> {
        val r = BoardDimensions.DOUBLE_OUTER_RADIUS
        return listOf(
            Vec2(0.0, 0.0),
            BoardModel.pointAt(r, 0.0),
            BoardModel.pointAt(r, 90.0),
            BoardModel.pointAt(r, 180.0),
            BoardModel.pointAt(r, 270.0)
        )
    }

    /** Weights: the centre and the four doubles are all important, centre slightly higher. */
    val WEIGHTS = listOf(1.25, 1.0, 1.0, 1.0, 1.0)
}

/** Result of checking the geometric quality of a calibration point set. */
data class CalibrationReport(
    val score: Double,
    val residualPx: Double,
    val centerOffsetRatio: Double,
    val convex: Boolean,
    val centerInside: Boolean,
    val balanceRatio: Double,
    val notes: List<String>
) {
    val status: String
        get() = when {
            score >= 0.75 -> "excellent"
            score >= 0.55 -> "good"
            score >= 0.35 -> "fair"
            else -> "poor"
        }

    fun describe(): String = when {
        !convex || !centerInside -> "Markers are out of order. Place 20 top, 6 right, 3 bottom, 11 left."
        score >= 0.75 -> "Calibration geometry is consistent."
        score >= 0.55 -> "Calibration is usable. Check the markers for small placement errors."
        score >= 0.35 -> "Calibration is imprecise. Adjust the markers or re-run auto-detection."
        else -> "Calibration is poor. Place the five markers again."
    }
}

object CalibrationQuality {
    fun evaluate(points: CalibrationPoints, frameWidth: Int, frameHeight: Int): CalibrationReport {
        val p = points.scaled(frameWidth.toDouble(), frameHeight.toDouble())
        val notes = ArrayList<String>()
        val src = CalibrationGeometry.boardReferencePoints()
        val dst = listOf(p.center, p.top20, p.right6, p.bottom3, p.left11)

        val h = Homography.fromPoints(src, dst, CalibrationGeometry.WEIGHTS)
        val residual = if (h != null) Homography.reprojectionRms(h, src, dst) else 999.0

        val meanRadius = (dst.drop(1).sumOf { it.distanceTo(p.center) }) / 4.0
        val radiusPx = if (meanRadius.isFinite() && meanRadius > 1e-6) meanRadius else 1.0

        // Convexity and ordering of the outer quad (20 -> 6 -> 3 -> 11 is clockwise in image coordinates).
        val quad = listOf(p.top20, p.right6, p.bottom3, p.left11)
        var convex = true
        var minCross = Double.MAX_VALUE
        for (i in 0 until 4) {
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val c = quad[(i + 2) % 4]
            val cross = (b - a).cross(c - b)
            minCross = min(minCross, cross)
            if (cross <= 0.0) convex = false
        }
        val centerInside = convex && (0 until 4).all { i ->
            (quad[(i + 1) % 4] - quad[i]).cross(p.center - quad[i]) > 0.0
        }
        if (!convex) notes.add("Outer markers are crossed or in the wrong order")
        if (convex && !centerInside) notes.add("Centre marker lies outside the outer quad")

        // Where do the two diagonals intersect, relative to the marked centre?
        val inter = lineIntersection(p.top20, p.bottom3, p.right6, p.left11)
        val centerOffset = if (inter != null) p.center.distanceTo(inter) / radiusPx else 1.0
        if (centerOffset > 0.15) notes.add("Centre marker is off the diagonal intersection")

        // Balance of opposite radii.
        val r = quad.map { it.distanceTo(p.center) }
        val pairA = min(r[0], r[2]) / maxOf(r[0], r[2], 1e-6)
        val pairB = min(r[1], r[3]) / maxOf(r[1], r[3], 1e-6)
        val balance = min(pairA, pairB)
        if (balance < 0.75) notes.add("Opposite markers are unequally spaced around the centre")

        // Size sanity: the double ring radius must be a noticeable part of the image.
        val frameMin = min(frameWidth, frameHeight).toDouble()
        val sizeRatio = radiusPx / frameMin
        val sizeScore = ((sizeRatio - 0.03) / 0.08).coerceIn(0.0, 1.0)
        if (sizeScore < 1.0) notes.add("Markers are very small or the board is far away")

        val residualScore = exp(-residual / 4.0).coerceIn(0.0, 1.0)
        val centerScore = (1.0 - centerOffset / 0.35).coerceIn(0.0, 1.0)
        val balanceScore = ((balance - 0.40) / 0.55).coerceIn(0.0, 1.0)
        var score = residualScore * (0.55 + 0.45 * centerScore) * (0.55 + 0.45 * balanceScore) * sizeScore
        if (!convex || !centerInside) score *= 0.05
        if (h == null) score = 0.0

        return CalibrationReport(
            score = score.coerceIn(0.0, 1.0),
            residualPx = residual,
            centerOffsetRatio = centerOffset,
            convex = convex,
            centerInside = centerInside,
            balanceRatio = balance,
            notes = notes
        )
    }

    fun lineIntersection(a: Vec2, b: Vec2, c: Vec2, d: Vec2): Vec2? {
        val r = b - a
        val s = d - c
        val denom = r.cross(s)
        if (abs(denom) < 1e-9) return null
        val t = (c - a).cross(s) / denom
        return a + r * t
    }
}

/**
 * Radial lens distortion model (Brown, two terms). Coordinates are normalised around the image
 * centre and scaled by half the image diagonal so the coefficients do not depend on the resolution.
 *
 *   distorted = undistorted * (1 + k1 * r^2 + k2 * r^4)
 *
 * Positive k1 is barrel distortion (the usual phone camera look), negative k1 is pincushion.
 */
object LensDistortion {
    private const val MAX_ITERATIONS = 12

    fun isIdentity(k1: Double, k2: Double): Boolean = abs(k1) < 1e-12 && abs(k2) < 1e-12

    private fun norm(x: Double, y: Double, width: Int, height: Int): DoubleArray {
        val cx = width / 2.0
        val cy = height / 2.0
        val halfDiag = hypot(cx, cy)
        return doubleArrayOf((x - cx) / halfDiag, (y - cy) / halfDiag)
    }

    /** Radial polynomial g(r) = r * (1 + k1 r^2 + k2 r^4) mapping ideal radius to distorted radius. */
    private fun radial(r: Double, k1: Double, k2: Double): Double = r * (1.0 + k1 * r * r + k2 * r * r * r * r)

    /** Image pixel -> ideal (undistorted) pixel. Identity result when k1 and k2 are zero. */
    fun undistort(x: Double, y: Double, width: Int, height: Int, k1: Double, k2: Double): Vec2 {
        if (isIdentity(k1, k2)) return Vec2(x, y)
        val n = norm(x, y, width, height)
        val xd = n[0]; val yd = n[1]
        val rd = hypot(xd, yd)
        if (rd < 1e-12) return Vec2(x, y)
        // Solve radial(ru) = rd. Newton steps with a bisection fallback keep the inverse exact
        // even for strong distortion where the simple fixed-point iteration diverges.
        var lo = 0.0
        var hi = rd.coerceAtLeast(1e-6)
        // Find an upper bound where radial(hi) >= rd and radial is increasing.
        var guard = 0
        while (radial(hi, k1, k2) < rd && guard < 40) { hi *= 1.25; guard++ }
        var ru = rd.coerceAtMost(hi)
        var converged = false
        for (i in 0 until MAX_ITERATIONS) {
            val f = 1.0 + k1 * ru * ru + k2 * ru * ru * ru * ru
            val g = ru * f - rd
            if (abs(g) < 1e-14) { converged = true; break }
            if (g > 0) hi = ru else lo = ru
            val deriv = 1.0 + 3.0 * k1 * ru * ru + 5.0 * k2 * ru * ru * ru * ru
            var next = if (deriv > 1e-9) ru - g / deriv else Double.NaN
            if (next.isNaN() || next <= lo || next >= hi) next = 0.5 * (lo + hi)
            if (abs(next - ru) < 1e-15) { ru = next; converged = true; break }
            ru = next
        }
        if (!converged) {
            for (i in 0 until 40) {
                val g = radial(ru, k1, k2) - rd
                if (abs(g) < 1e-13) break
                if (g > 0) hi = ru else lo = ru
                ru = 0.5 * (lo + hi)
            }
        }
        val scaleR = ru / rd
        val halfDiag = hypot(width / 2.0, height / 2.0)
        return Vec2(width / 2.0 + xd * scaleR * halfDiag, height / 2.0 + yd * scaleR * halfDiag)
    }

    /** Ideal (undistorted) pixel -> image pixel as seen by a lens with k1/k2. */
    fun distort(x: Double, y: Double, width: Int, height: Int, k1: Double, k2: Double): Vec2 {
        if (isIdentity(k1, k2)) return Vec2(x, y)
        val n = norm(x, y, width, height)
        val r2 = n[0] * n[0] + n[1] * n[1]
        val f = (1.0 + k1 * r2 + k2 * r2 * r2).coerceAtLeast(0.15)
        val halfDiag = hypot(width / 2.0, height / 2.0)
        return Vec2(width / 2.0 + n[0] * f * halfDiag, height / 2.0 + n[1] * f * halfDiag)
    }

    /** Local radial magnification of [distort] at an ideal pixel (used to scale drawn shapes). */
    fun localScale(x: Double, y: Double, width: Int, height: Int, k1: Double, k2: Double): Double {
        if (isIdentity(k1, k2)) return 1.0
        val n = norm(x, y, width, height)
        val r2 = n[0] * n[0] + n[1] * n[1]
        return (1.0 + k1 * r2 + k2 * r2 * r2).coerceAtLeast(0.15)
    }
}

/**
 * A stored calibration. Points are normalised to the calibration frame; the homography is rebuilt
 * for any target frame size (preview, analysis, snapshot) so the calibration is resolution independent.
 */
data class CameraCalibration(
    val id: Long = 0,
    val name: String = "Calibration",
    val cameraId: String = "default",
    val calibWidth: Int,
    val calibHeight: Int,
    val points: CalibrationPoints,
    val quality: Double,
    val createdAtMs: Long = 0,
    val autoDetected: Boolean = false,
    /** Downsampled greyscale calibration frame used to detect camera movement. */
    val fingerprint: ByteArray? = null,
    val fingerprintWidth: Int = 0,
    val fingerprintHeight: Int = 0,
    val notes: String = "",
    /** Radial lens distortion (see [LensDistortion]); 0 means a rectilinear lens. */
    val distortionK1: Double = 0.0,
    val distortionK2: Double = 0.0
) {
    val hasDistortion: Boolean get() = !LensDistortion.isIdentity(distortionK1, distortionK2)

    /** Calibration marker points as seen in the camera image (includes lens distortion). */
    fun pointsPx(width: Int, height: Int): List<Pair<String, Vec2>> =
        points.scaled(width.toDouble(), height.toDouble()).labeled()

    /** Marker points after removing lens distortion, in pixels of a frame of the given size. */
    private fun undistortedPointsPx(width: Int, height: Int): List<Vec2> {
        val p = points.scaled(width.toDouble(), height.toDouble())
        val raw = listOf(p.center, p.top20, p.right6, p.bottom3, p.left11)
        if (!hasDistortion) return raw
        return raw.map { LensDistortion.undistort(it.x, it.y, width, height, distortionK1, distortionK2) }
    }

    /**
     * Board millimetres -> ideal (undistorted) image pixels for a frame of the given size.
     * Use [toImagePx] to get the pixel position in the real, possibly distorted camera image.
     */
    fun homographyFor(width: Int, height: Int): Homography {
        val dst = undistortedPointsPx(width, height)
        return Homography.fromPoints(CalibrationGeometry.boardReferencePoints(), dst, CalibrationGeometry.WEIGHTS)
            ?: Homography.identity()
    }

    /** Ideal (undistorted) image pixels -> board millimetres, or null if the homography is degenerate. */
    fun imageToBoard(width: Int, height: Int): Homography? = homographyFor(width, height).inverse()

    /** Raw camera pixel -> board millimetres (removes lens distortion first). */
    fun toBoardMm(x: Double, y: Double, width: Int, height: Int): Vec2? {
        val inv = imageToBoard(width, height) ?: return null
        val u = if (hasDistortion) LensDistortion.undistort(x, y, width, height, distortionK1, distortionK2) else Vec2(x, y)
        val p = inv.map(u.x, u.y)
        return if (p.x.isFinite() && p.y.isFinite()) p else null
    }

    /** Board millimetres -> pixel in the real camera image (applies lens distortion). */
    fun toImagePx(xMm: Double, yMm: Double, width: Int, height: Int): Vec2 {
        val ideal = homographyFor(width, height).map(xMm, yMm)
        return if (hasDistortion) LensDistortion.distort(ideal.x, ideal.y, width, height, distortionK1, distortionK2) else ideal
    }

    fun withDistortion(k1: Double, k2: Double = distortionK2): CameraCalibration = copy(
        distortionK1 = k1, distortionK2 = k2, quality = geometryReport().score, autoDetected = false
    )

    /** Re-evaluate the geometric quality against the calibration frame size. */
    fun geometryReport(): CalibrationReport {
        if (!hasDistortion) return CalibrationQuality.evaluate(points, calibWidth, calibHeight)
        val w = calibWidth; val h = calibHeight
        val p = points.scaled(w.toDouble(), h.toDouble())
        fun un(v: Vec2): Vec2 = LensDistortion.undistort(v.x, v.y, w, h, distortionK1, distortionK2)
        val norm = CalibrationPoints(
            Vec2(un(p.center).x / w, un(p.center).y / h),
            Vec2(un(p.top20).x / w, un(p.top20).y / h),
            Vec2(un(p.right6).x / w, un(p.right6).y / h),
            Vec2(un(p.bottom3).x / w, un(p.bottom3).y / h),
            Vec2(un(p.left11).x / w, un(p.left11).y / h)
        )
        return CalibrationQuality.evaluate(norm, w, h)
    }

    /** Rotate the number assignment by [sectors] sectors clockwise (e.g. +1 if the auto-detected 20 is really 11). */
    fun rotatedBySectors(sectors: Int): CameraCalibration {
        if (sectors % 20 == 0) return this
        val h = homographyFor(calibWidth, calibHeight)
        val r = BoardDimensions.DOUBLE_OUTER_RADIUS
        val delta = sectors * BoardDimensions.SECTOR_ANGLE_DEG
        fun at(baseDeg: Double) = h.map(BoardModel.pointAt(r, baseDeg + delta))
        val p = points.scaled(calibWidth.toDouble(), calibHeight.toDouble())
        fun img(v: Vec2): Vec2 = if (hasDistortion) LensDistortion.distort(v.x, v.y, calibWidth, calibHeight, distortionK1, distortionK2) else v
        fun n(v: Vec2): Vec2 { val d = img(v); return Vec2(d.x / calibWidth, d.y / calibHeight) }
        val np = CalibrationPoints(
            n(p.center), n(at(0.0)), n(at(90.0)), n(at(180.0)), n(at(270.0))
        )
        val report = copy(points = np).geometryReport()
        return copy(points = np, quality = min(quality, report.score), autoDetected = false)
    }

    fun withPoints(newPoints: CalibrationPoints): CameraCalibration {
        val report = copy(points = newPoints).geometryReport()
        return copy(points = newPoints, quality = report.score, autoDetected = false)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CameraCalibration) return false
        return id == other.id && name == other.name && cameraId == other.cameraId &&
            calibWidth == other.calibWidth && calibHeight == other.calibHeight && points == other.points &&
            quality == other.quality && createdAtMs == other.createdAtMs && autoDetected == other.autoDetected &&
            fingerprint.contentEquals(other.fingerprint) && fingerprintWidth == other.fingerprintWidth &&
            fingerprintHeight == other.fingerprintHeight && notes == other.notes &&
            distortionK1 == other.distortionK1 && distortionK2 == other.distortionK2
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + cameraId.hashCode()
        result = 31 * result + points.hashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + (fingerprint?.contentHashCode() ?: 0)
        result = 31 * result + distortionK1.hashCode()
        result = 31 * result + distortionK2.hashCode()
        return result
    }
}
