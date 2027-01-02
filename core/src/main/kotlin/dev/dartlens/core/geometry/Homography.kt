package dev.dartlens.core.geometry

import kotlin.math.sqrt

/**
 * 2D projective transform (3x3 matrix, row-major) mapping source plane points to target plane points.
 */
class Homography(val m: DoubleArray) {
    init {
        require(m.size == 9) { "Homography needs 9 coefficients" }
    }

    /** Map a point. Returns (NaN, NaN) if the point maps to infinity. */
    fun map(x: Double, y: Double): Vec2 {
        val w = m[6] * x + m[7] * y + m[8]
        if (kotlin.math.abs(w) < 1e-12) return Vec2(Double.NaN, Double.NaN)
        return Vec2((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
    }

    fun map(p: Vec2): Vec2 = map(p.x, p.y)

    fun isFinite(): Boolean = m.all { it.isFinite() }

    fun determinant(): Double =
        m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])

    fun inverse(): Homography? {
        val det = determinant()
        if (kotlin.math.abs(det) < 1e-18) return null
        val inv = 1.0 / det
        val r = DoubleArray(9)
        r[0] = (m[4] * m[8] - m[5] * m[7]) * inv
        r[1] = (m[2] * m[7] - m[1] * m[8]) * inv
        r[2] = (m[1] * m[5] - m[2] * m[4]) * inv
        r[3] = (m[5] * m[6] - m[3] * m[8]) * inv
        r[4] = (m[0] * m[8] - m[2] * m[6]) * inv
        r[5] = (m[2] * m[3] - m[0] * m[5]) * inv
        r[6] = (m[3] * m[7] - m[4] * m[6]) * inv
        r[7] = (m[1] * m[6] - m[0] * m[7]) * inv
        r[8] = (m[0] * m[4] - m[1] * m[3]) * inv
        return Homography(r).takeIf { it.isFinite() }
    }

    /** Multiply two homographies (apply this, then [other]). */
    fun then(other: Homography): Homography {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += other.m[i * 3 + k] * m[k * 3 + j]
            r[i * 3 + j] = s
        }
        return Homography(r)
    }

    fun normalized(): Homography {
        val scale = m.maxOf { kotlin.math.abs(it) }
        if (scale < 1e-18) return this
        return Homography(DoubleArray(9) { m[it] / scale })
    }

    companion object {
        fun identity() = Homography(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        private class Norm(val t: Homography, val tInv: Homography)

        private fun normalize(points: List<Vec2>): Norm {
            val cx = points.sumOf { it.x } / points.size
            val cy = points.sumOf { it.y } / points.size
            val meanDist = points.sumOf { kotlin.math.hypot(it.x - cx, it.y - cy) } / points.size
            val s = if (meanDist < 1e-12) 1.0 else sqrt(2.0) / meanDist
            // T maps point -> normalized point; TInv maps back.
            val t = Homography(doubleArrayOf(s, 0.0, -s * cx, 0.0, s, -s * cy, 0.0, 0.0, 1.0))
            val tinv = Homography(doubleArrayOf(1.0 / s, 0.0, cx, 0.0, 1.0 / s, cy, 0.0, 0.0, 1.0))
            return Norm(t, tinv)
        }

        /**
         * Least-squares DLT homography from N >= 4 point correspondences (src -> dst).
         * Uses Hartley normalisation for numerical stability. Optional per-point weights.
         */
        fun fromPoints(src: List<Vec2>, dst: List<Vec2>, weights: List<Double>? = null): Homography? {
            require(src.size == dst.size) { "Point lists must have equal size" }
            if (src.size < 4) return null
            val nsNorm = normalize(src)
            val ndNorm = normalize(dst)
            val ns = src.map { nsNorm.t.map(it) }
            val nd = dst.map { ndNorm.t.map(it) }

            val a = Array(8) { DoubleArray(8) }
            val b = DoubleArray(8)
            for (i in src.indices) {
                val (x, y) = ns[i].let { it.x to it.y }
                val u = nd[i].x
                val v = nd[i].y
                val w = weights?.getOrNull(i) ?: 1.0
                val r1 = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
                val r2 = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
                for (p in 0..7) {
                    for (q in 0..7) {
                        a[p][q] += w * (r1[p] * r1[q] + r2[p] * r2[q])
                    }
                    b[p] += w * (r1[p] * u + r2[p] * v)
                }
            }
            val h = solveLinearSystem(a, b) ?: return null
            val hn = Homography(doubleArrayOf(h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7], 1.0))
            // nd = Hn * ns  =>  Td * dst = Hn * Ts * src  =>  dst = Td^-1 * Hn * Ts * src
            val result = nsNorm.t.then(hn).then(ndNorm.tInv).normalized()
            return result.takeIf { it.isFinite() }
        }

        /** RMS reprojection error of [src] -> [dst] under this homography, in dst units. */
        fun reprojectionRms(h: Homography, src: List<Vec2>, dst: List<Vec2>): Double {
            if (src.isEmpty()) return 0.0
            var sum = 0.0
            for (i in src.indices) {
                val p = h.map(src[i])
                sum += (p.x - dst[i].x) * (p.x - dst[i].x) + (p.y - dst[i].y) * (p.y - dst[i].y)
            }
            return sqrt(sum / src.size)
        }
    }
}
