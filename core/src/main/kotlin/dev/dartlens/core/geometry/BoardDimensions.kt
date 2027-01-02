package dev.dartlens.core.geometry

/**
 * Standard tournament dartboard geometry (Winmau / BDO / PDC specification, millimetres).
 * All radii are measured from the exact board centre.
 */
object BoardDimensions {
    const val INNER_BULL_RADIUS = 6.35
    const val OUTER_BULL_RADIUS = 15.9
    const val TRIPLE_INNER_RADIUS = 99.0
    const val TRIPLE_OUTER_RADIUS = 107.0
    const val DOUBLE_INNER_RADIUS = 162.0
    const val DOUBLE_OUTER_RADIUS = 170.0
    /** Board playing surface incl. number ring (diameter 451 mm). */
    const val BOARD_RADIUS = 225.5
    const val SECTOR_ANGLE_DEG = 18.0
    const val HALF_SECTOR_DEG = 9.0

    /** Sector numbers clockwise, starting with 20 at the top (12 o'clock). */
    val NUMBERS = intArrayOf(20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5)

    /** Radii of all scoring boundaries, ascending. */
    val RING_BOUNDARIES = doubleArrayOf(
        INNER_BULL_RADIUS, OUTER_BULL_RADIUS, TRIPLE_INNER_RADIUS,
        TRIPLE_OUTER_RADIUS, DOUBLE_INNER_RADIUS, DOUBLE_OUTER_RADIUS
    )

    val CRICKET_TARGETS = intArrayOf(20, 19, 18, 17, 16, 15, 25)

    fun numberForSectorIndex(index: Int): Int = NUMBERS[((index % 20) + 20) % 20]

    fun sectorIndexForNumber(number: Int): Int = NUMBERS.indexOf(number)
}
