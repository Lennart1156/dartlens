package dev.dartlens.core.calibration

import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.image.ImageOps
import dev.dartlens.core.image.ScanFrame
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Checks whether the camera is in a good position for the dartboard. This drives the
 * green/red ring around the camera preview ("traffic light").
 *
 * There is no model and no training: the guide uses the standard red/green colours of the
 * double ring for a quick framing check before calibration, and the stored board geometry
 * (calibration homography) plus the camera shift detector after calibration.
 *
 *  - [scan] is cheap and runs a few times per second while the camera is on and no calibration
 *    is active. It checks that a board-like red/green ring is fully in view, centred, large
 *    enough and not seen at a very steep angle.
 *  - [forCalibration] checks an active calibration against the live frame: the calibrated
 *    board must still fit in the frame and the camera must not have moved.
 */
object BoardFraming {

    /** Calibration confidence below this value is not accepted; the user must correct it. */
    const val MIN_QUALITY = 0.55

    data class Guide(
        val ok: Boolean,
        val code: String,
        val message: String,
        val centerX: Double = 0.5,
        val centerY: Double = 0.5
    )

    fun cameraOff(): Guide = Guide(false, "camera_off", "Camera is off")

    fun starting(): Guide = Guide(false, "starting", "Waiting for the camera image")

    /** Quick pre-calibration framing check. */
    fun scan(frame: ScanFrame, workWidth: Int = 480): Guide {
        val rgb = frame.rgb ?: return starting()
        val work = ImageOps.scaledRgbToWidth(rgb, workWidth)
        val w = work.width
        val h = work.height
        val n = w * h

        // Same colour rule as the auto detector: saturated red or green cells.
        val colored = BooleanArray(n)
        for (i in 0 until n) {
            val r = work.data[i * 3].toInt() and 0xFF
            val g = work.data[i * 3 + 1].toInt() and 0xFF
            val b = work.data[i * 3 + 2].toInt() and 0xFF
            val mx = maxOf(r, g, b)
            val mn = minOf(r, g, b)
            val d = mx - mn
            if (d < 24) continue
            if (d * 100 < mx * 30) continue
            var hue: Float = when (mx) {
                r -> 60f * (((g - b).toFloat() / d) % 6f)
                g -> 60f * (((b - r).toFloat() / d) + 2f)
                else -> 60f * (((r - g).toFloat() / d) + 4f)
            }
            if (hue < 0f) hue += 360f
            val isRed = (hue >= 344f || hue <= 14f) && mx >= 42
            val isGreen = hue in 80f..170f && mx >= 30 && g >= r
            if (isRed || isGreen) colored[i] = true
        }

        // Join the 20 double-ring cells into one component so its bounding box is the ring.
        val merged = dilate(colored, w, h, max(1, (w * 0.00625).roundToInt()))
        val labels = IntArray(n)
        val stack = IntArray(n)
        var label = 0
        var bestScore = 0.0
        var bestLeft = -1
        var bestRight = -1
        var bestTop = -1
        var bestBottom = -1
        for (start in 0 until n) {
            if (!merged[start] || labels[start] != 0) continue
            label++
            var sp = 0
            stack[sp++] = start
            labels[start] = label
            var count = 0
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                count++
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val q = ny * w + nx
                    if (merged[q] && labels[q] == 0) {
                        labels[q] = label
                        stack[sp++] = q
                    }
                }
            }
            val bw = (maxX - minX + 1).toDouble()
            val bh = (maxY - minY + 1).toDouble()
            val bboxArea = bw * bh
            val aspect = min(bw, bh) / max(bw, bh)
            val fill = count / bboxArea
            // A ring has a large, hollow, roughly square bounding box. Solid blobs (posters,
            // clothes, furniture) are rejected. A component that touches the frame edge is a
            // board ring cut off by the frame, so narrow arcs are accepted for that case. The
            // score is the longer box side: a cut outer ring beats a smaller complete inner ring.
            val touchesEdge = minX <= 0 || maxX >= w - 1 || minY <= 0 || maxY >= h - 1
            if (aspect < (if (touchesEdge) 0.10 else 0.25) || fill > 0.80) continue
            if (max(bw, bh) < 0.08 * w) continue
            if (count < 0.0015 * n) continue
            val score = max(bw, bh)
            if (score > bestScore) {
                bestScore = score
                bestLeft = minX; bestRight = maxX; bestTop = minY; bestBottom = maxY
            }
        }
        if (bestLeft < 0) return Guide(false, "no_board", "Point the camera at the dartboard.")

        val cx = (bestLeft + bestRight + 1) / 2.0 / w
        val cy = (bestTop + bestBottom + 1) / 2.0 / h
        val bwPx = (bestRight - bestLeft + 1).toDouble()
        val bhPx = (bestBottom - bestTop + 1).toDouble()
        val shortSide = min(w, h).toDouble()
        val sizeFrac = max(bwPx, bhPx) / shortSide
        val aspect = min(bwPx, bhPx) / max(bwPx, bhPx)

        val cutLeft = bestLeft <= 0
        val cutRight = bestRight >= w - 1
        val cutTop = bestTop <= 0
        val cutBottom = bestBottom >= h - 1
        val dxPx = (cx - 0.5) * w
        val dyPx = (cy - 0.5) * h
        val tolPx = 0.10 * shortSide
        val dir = when {
            abs(dxPx) <= tolPx && abs(dyPx) <= tolPx -> null
            abs(dxPx) >= abs(dyPx) -> if (dxPx < 0) "left" else "right"
            else -> if (dyPx < 0) "up" else "down"
        }

        if (cutLeft || cutRight || cutTop || cutBottom) {
            return Guide(false, "cut_off", "Move the camera back. The board is cut off.", cx, cy)
        }
        if (sizeFrac < 0.42) return Guide(false, "too_far", "Move the camera closer to the board.", cx, cy)
        if (dir != null) return Guide(false, "move_$dir", "Move the camera $dir to centre the board.", cx, cy)
        if (aspect < 0.45) return Guide(false, "angled", "Turn the camera to face the board.", cx, cy)
        return Guide(true, "board_ok", "Board in view. Ready to calibrate.", cx, cy)
    }

    /**
     * Post-calibration check: is the camera still in the position that was calibrated?
     * The board outline (doubles plus a small margin) must be inside the frame with a border
     * of free space, the camera must not have moved and the calibration must be good enough.
     */
    fun forCalibration(
        cal: CameraCalibration,
        width: Int,
        height: Int,
        cameraMoved: Boolean,
        correlation: Double = 1.0
    ): Guide {
        val h = cal.homographyFor(width, height)
        val c = h.map(0.0, 0.0)
        val cx = if (c.x.isFinite()) c.x / width else 0.5
        val cy = if (c.y.isFinite()) c.y / height else 0.5
        if (cal.quality < MIN_QUALITY) {
            return Guide(false, "weak_calibration", "Calibration confidence is low (${(cal.quality * 100).roundToInt()} %). Calibrate again or correct manually.", cx, cy)
        }
        if (cameraMoved) {
            return Guide(false, "camera_moved", "Camera moved. Move it back to the board.", cx, cy)
        }
        if (width <= 0 || height <= 0) return starting()
        var inside = true
        for (k in 0 until 36) {
            val p = h.map(BoardModel.pointAt(182.0, k * 10.0))
            if (!p.x.isFinite() || !p.y.isFinite()) { inside = false; break }
            val nx = p.x / width
            val ny = p.y / height
            if (nx < 0.015 || nx > 0.985 || ny < 0.02 || ny > 0.98) { inside = false; break }
        }
        if (inside) return Guide(true, "ok", "Camera position OK", cx, cy)
        val dx = cx - 0.5
        val dy = cy - 0.5
        val message = when {
            dx < -0.10 -> "Move the camera left. Part of the board is outside the view."
            dx > 0.10 -> "Move the camera right. Part of the board is outside the view."
            dy < -0.10 -> "Move the camera up. Part of the board is outside the view."
            dy > 0.10 -> "Move the camera down. Part of the board is outside the view."
            else -> "Move the camera back. Part of the board is outside the view."
        }
        return Guide(false, "out_of_frame", message, cx, cy)
    }

    private fun dilate(mask: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return mask
        val tmp = BooleanArray(mask.size)
        val out = BooleanArray(mask.size)
        for (y in 0 until h) {
            var last = -1_000_000
            for (x in 0 until w) {
                if (mask[y * w + x]) last = x
                if (x - last <= radius) tmp[y * w + x] = true
            }
            last = 1_000_000
            for (x in w - 1 downTo 0) {
                if (mask[y * w + x]) last = x
                if (last - x <= radius) tmp[y * w + x] = true
            }
        }
        for (x in 0 until w) {
            var last = -1_000_000
            for (y in 0 until h) {
                if (tmp[y * w + x]) last = y
                if (y - last <= radius) out[y * w + x] = true
            }
            last = 1_000_000
            for (y in h - 1 downTo 0) {
                if (tmp[y * w + x]) last = y
                if (last - y <= radius) out[y * w + x] = true
            }
        }
        return out
    }
}
