package dev.dartlens.core.geometry

/**
 * A scoring segment: number (0 = miss, 1..20, 25 = bull) and multiplier
 * (0 = miss, 1 = single, 2 = double, 3 = triple). Outer bull = Segment(25, 1), inner bull = Segment(25, 2).
 */
data class Segment(val number: Int, val multiplier: Int) {
    val score: Int
        get() = when {
            number == 0 || multiplier == 0 -> 0
            number == 25 -> if (multiplier >= 2) 50 else 25
            else -> number * multiplier
        }

    val isMiss: Boolean get() = score == 0
    val isDouble: Boolean get() = number != 0 && multiplier == 2
    val isBull: Boolean get() = number == 25

    /** Short display label, e.g. T20, D16, S5, 25, BULL, MISS. */
    val label: String
        get() = when {
            isMiss -> "MISS"
            number == 25 -> if (multiplier >= 2) "BULL" else "25"
            multiplier == 1 -> "S$number"
            multiplier == 2 -> "D$number"
            else -> "T$number"
        }

    /** Cricket marks this dart applies to its target number (1, 2 or 3), before capping. */
    val cricketMarks: Int
        get() = when {
            number == 25 -> if (multiplier >= 2) 2 else if (multiplier == 1) 1 else 0
            else -> multiplier.coerceIn(0, 3)
        }

    companion object {
        val MISS = Segment(0, 0)
        fun single(n: Int) = Segment(n, 1)
        fun double(n: Int) = Segment(n, 2)
        fun triple(n: Int) = Segment(n, 3)
        val OUTER_BULL = Segment(25, 1)
        val INNER_BULL = Segment(25, 2)

        /**
         * Parse a user supplied label. Accepts labels produced by [label] plus common variants:
         * "T20", "D16", "S5", "20", "25", "50", "BULL", "SB", "DB", "MISS", "0".
         */
        fun fromLabel(raw: String): Segment? {
            val s = raw.trim().uppercase()
            if (s.isEmpty()) return null
            return when (s) {
                "MISS", "0", "-" -> MISS
                "BULL", "DB", "D25", "50", "B50", "INNERBULL", "IB" -> INNER_BULL
                "25", "SB", "S25", "OUTERBULL", "OB" -> OUTER_BULL
                else -> {
                    val prefix = s[0]
                    val mult = when (prefix) {
                        'S' -> 1
                        'D' -> 2
                        'T' -> 3
                        else -> null
                    }
                    val numPart = if (mult == null) s else s.substring(1)
                    val n = numPart.toIntOrNull() ?: return null
                    when {
                        n in 1..20 && mult != null && mult <= 3 -> Segment(n, mult)
                        n in 1..20 && mult == null -> Segment(n, 1)
                        else -> null
                    }
                }
            }
        }
    }
}

/** Result of mapping a point on the board plane (millimetres) to a score. */
data class BoardHit(
    val segment: Segment,
    val xMm: Double,
    val yMm: Double,
    val radiusMm: Double,
    /** Angle clockwise from the top (sector 20 centre = 0 degrees), in [0, 360). */
    val angleDeg: Double,
    /** Distance to the closest wire, ring boundary or board edge. Zero means the point is on a boundary. */
    val boundaryDistanceMm: Double,
    val nearestBoundary: String,
    val onBoard: Boolean
)

object BoardModel {
    /** Angle clockwise from the top in degrees, in [0, 360). x right, y up. */
    fun angleClockwiseFromTop(x: Double, y: Double): Double {
        val deg = Math.toDegrees(kotlin.math.atan2(x, y))
        return ((deg % 360.0) + 360.0) % 360.0
    }

    /** Sector index 0..19 (0 = number 20) for an angle clockwise from the top. */
    fun sectorIndexForAngle(angleDeg: Double): Int {
        val shifted = (((angleDeg + BoardDimensions.HALF_SECTOR_DEG) % 360.0) + 360.0) % 360.0
        return (shifted / BoardDimensions.SECTOR_ANGLE_DEG).toInt() % 20
    }

    /** Map a point in board millimetres (origin = board centre, y up) to a score. */
    fun scoreAt(xMm: Double, yMm: Double): BoardHit {
        val r = kotlin.math.hypot(xMm, yMm)
        val angle = angleClockwiseFromTop(xMm, yMm)

        // Nearest ring boundary.
        var ringDist = Double.MAX_VALUE
        var ringName = ""
        for (edge in BoardDimensions.RING_BOUNDARIES) {
            val d = kotlin.math.abs(r - edge)
            if (d < ringDist) {
                ringDist = d
                ringName = "ring@$edge"
            }
        }
        if (r > BoardDimensions.DOUBLE_OUTER_RADIUS) {
            val d = r - BoardDimensions.DOUBLE_OUTER_RADIUS
            if (d < ringDist || ringDist == Double.MAX_VALUE) {
                ringDist = d
                ringName = "board-edge"
            }
        }

        // Nearest radial wire (only outside the outer bull).
        var wireDist = Double.MAX_VALUE
        if (r > BoardDimensions.OUTER_BULL_RADIUS) {
            val sectorIdx = sectorIndexForAngle(angle)
            val center = sectorIdx * BoardDimensions.SECTOR_ANGLE_DEG
            var delta = kotlin.math.abs(angle - center)
            if (delta > 180.0) delta = 360.0 - delta
            val toBoundary = (BoardDimensions.HALF_SECTOR_DEG - delta).coerceAtLeast(0.0)
            wireDist = Math.toRadians(toBoundary) * r
        }

        val boundaryDist: Double
        val boundaryName: String
        if (r > BoardDimensions.OUTER_BULL_RADIUS && wireDist < ringDist) {
            boundaryDist = wireDist
            boundaryName = "wire"
        } else {
            boundaryDist = ringDist
            boundaryName = ringName
        }

        if (r > BoardDimensions.DOUBLE_OUTER_RADIUS) {
            return BoardHit(
                segment = Segment.MISS, xMm = xMm, yMm = yMm, radiusMm = r, angleDeg = angle,
                boundaryDistanceMm = r - BoardDimensions.DOUBLE_OUTER_RADIUS, nearestBoundary = boundaryName, onBoard = false
            )
        }

        val segment: Segment = when {
            r <= BoardDimensions.INNER_BULL_RADIUS -> Segment.INNER_BULL
            r <= BoardDimensions.OUTER_BULL_RADIUS -> Segment.OUTER_BULL
            else -> {
                val index = sectorIndexForAngle(angle)
                val number = BoardDimensions.NUMBERS[index]
                when {
                    r <= BoardDimensions.TRIPLE_INNER_RADIUS -> Segment.single(number)
                    r <= BoardDimensions.TRIPLE_OUTER_RADIUS -> Segment.triple(number)
                    r <= BoardDimensions.DOUBLE_INNER_RADIUS -> Segment.single(number)
                    r <= BoardDimensions.DOUBLE_OUTER_RADIUS -> Segment.double(number)
                    else -> Segment.MISS
                }
            }
        }
        return BoardHit(segment, xMm, yMm, r, angle, boundaryDist, boundaryName, true)
    }

    /** Board-plane point (mm) at a polar position: angle clockwise from the top, radius in mm. */
    fun pointAt(radiusMm: Double, angleClockwiseFromTopDeg: Double): Vec2 {
        val a = Math.toRadians(angleClockwiseFromTopDeg)
        return Vec2(kotlin.math.sin(a) * radiusMm, kotlin.math.cos(a) * radiusMm)
    }

    /** Centre point (mm) of a scoring segment, useful for tests and practice targets. */
    fun segmentCenter(segment: Segment): Vec2? {
        if (segment.isMiss) return null
        if (segment.number == 25) {
            return Vec2(0.0, if (segment.multiplier >= 2) 0.0 else (BoardDimensions.INNER_BULL_RADIUS + BoardDimensions.OUTER_BULL_RADIUS) / 2)
        }
        val idx = BoardDimensions.sectorIndexForNumber(segment.number)
        if (idx < 0) return null
        val angle = idx * BoardDimensions.SECTOR_ANGLE_DEG
        val r = when (segment.multiplier) {
            1 -> (BoardDimensions.OUTER_BULL_RADIUS + BoardDimensions.TRIPLE_INNER_RADIUS) / 2
            2 -> (BoardDimensions.DOUBLE_INNER_RADIUS + BoardDimensions.DOUBLE_OUTER_RADIUS) / 2
            3 -> (BoardDimensions.TRIPLE_INNER_RADIUS + BoardDimensions.TRIPLE_OUTER_RADIUS) / 2
            else -> return null
        }
        return pointAt(r, angle)
    }
}
