package dev.dartlens.core.geometry

import kotlin.math.hypot

/** Immutable 2D vector. Board coordinates use millimetres with x to the right and y up. */
data class Vec2(val x: Double, val y: Double) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(s: Double) = Vec2(x * s, y * s)
    operator fun div(s: Double) = Vec2(x / s, y / s)

    fun dot(o: Vec2): Double = x * o.x + y * o.y
    fun cross(o: Vec2): Double = x * o.y - y * o.x
    fun length(): Double = hypot(x, y)
    fun lengthSquared(): Double = x * x + y * y
    fun distanceTo(o: Vec2): Double = hypot(x - o.x, y - o.y)
    fun normalized(): Vec2 {
        val l = length()
        return if (l < 1e-12) Vec2(0.0, 0.0) else Vec2(x / l, y / l)
    }
    fun perp(): Vec2 = Vec2(-y, x)
    fun angleDeg(): Double = Math.toDegrees(kotlin.math.atan2(y, x))
}

fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
    val n = b.size
    val m = Array(n) { i -> a[i].copyOf(n + 1).also { it[n] = b[i] } }
    for (col in 0 until n) {
        var pivot = col
        var best = kotlin.math.abs(m[col][col])
        for (row in col + 1 until n) {
            val v = kotlin.math.abs(m[row][col])
            if (v > best) {
                best = v
                pivot = row
            }
        }
        if (best < 1e-12) return null
        if (pivot != col) {
            val tmp = m[pivot]; m[pivot] = m[col]; m[col] = tmp
        }
        val diag = m[col][col]
        for (j in col..n) m[col][j] /= diag
        for (row in 0 until n) {
            if (row == col) continue
            val f = m[row][col]
            if (f == 0.0) continue
            for (j in col..n) m[row][j] -= f * m[col][j]
        }
    }
    return DoubleArray(n) { m[it][n] }
}
