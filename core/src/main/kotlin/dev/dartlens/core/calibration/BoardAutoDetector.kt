package dev.dartlens.core.calibration

import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Homography
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.ImageOps
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.scanner.CameraShiftDetector
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds a standard dartboard in a camera frame.
 *
 * Pipeline (original implementation, no model weights):
 *  1. Colour segmentation of the red and green double/triple/bull areas in HSV space.
 *  2. Largest ring-like connected component = double ring; image moments give an initial
 *     ellipse because concentric board circles project to ellipses with the same centre.
 *  3. Radial search from outside in finds the outer double edge on 72 rays; an ellipse is
 *     re-fitted from those boundary points (two iterations).
 *  4. The red inner bull gives a precise centre estimate when it is visible.
 *  5. Number orientation: the 20 radial spider wires are located by sampling darkness on
 *     board-plane circles for each candidate phase (mod 18 degrees); the best phase gives
 *     the sector boundaries, and the sector closest to image-up is assigned number 20.
 *  6. The five calibration points are normalised and returned with quality indicators.
 */
object BoardAutoDetector {

    data class Result(
        val points: CalibrationPoints,
        val calibration: CameraCalibration,
        val centerPx: Vec2,
        val doubleRadiusPx: Double,
        val axisRatio: Double,
        val ellipseAngleDeg: Double,
        val orientationDeg: Double,
        val colorCoverage: Double,
        val orientationContrast: Double,
        val orientationConfidence: Double,
        val notes: List<String>,
        val distortionK1: Double = 0.0
    )

    fun detect(frame: ScanFrame, workWidth: Int = 480): Result? {
        val rgb = frame.rgb ?: return null
        val work = ImageOps.scaledRgbToWidth(rgb, workWidth)
        val w = work.width
        val h = work.height
        val gray = ImageOps.resizeGray(frame.gray, w, h)
        val n = w * h

        // ---- 1. Colour masks -------------------------------------------------------------
        val colored = BooleanArray(n)
        val redMask = BooleanArray(n)
        for (i in 0 until n) {
            val r = work.data[i * 3].toInt() and 0xFF
            val g = work.data[i * 3 + 1].toInt() and 0xFF
            val b = work.data[i * 3 + 2].toInt() and 0xFF
            val mx = maxOf(r, g, b)
            val mn = minOf(r, g, b)
            val d = mx - mn
            if (d < 28) continue
            if (d * 100 < mx * 36) continue
            var hue: Float = when (mx) {
                r -> 60f * (((g - b).toFloat() / d) % 6f)
                g -> 60f * (((b - r).toFloat() / d) + 2f)
                else -> 60f * (((r - g).toFloat() / d) + 4f)
            }
            if (hue < 0f) hue += 360f
            val isRed = (hue >= 344f || hue <= 14f) && mx >= 62
            val isGreen = hue in 80f..170f && mx >= 42 && g >= r
            if (isRed) redMask[i] = true
            if (isRed || isGreen) colored[i] = true
        }

        // ---- 2. Double ring component ----------------------------------------------------
        val dilated = dilate(dilate(colored, w, h, 1), w, h, 2)
        val labels = IntArray(n)
        data class Comp(val label: Int, val count: Int, val minX: Int, val maxX: Int, val minY: Int, val maxY: Int)
        val comps = ArrayList<Comp>()
        val stack = IntArray(n)
        var nextLabel = 0
        for (start in 0 until n) {
            if (!dilated[start] || labels[start] != 0) continue
            nextLabel++
            var sp = 0
            stack[sp++] = start
            labels[start] = nextLabel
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
                    if (dilated[q] && labels[q] == 0) {
                        labels[q] = nextLabel
                        stack[sp++] = q
                    }
                }
            }
            comps.add(Comp(nextLabel, count, minX, maxX, minY, maxY))
        }

        val minDim = minOf(w, h).toDouble()
        var ring: Comp? = null
        var bestRingScore = 0.0
        for (c in comps) {
            val bw = (c.maxX - c.minX + 1).toDouble()
            val bh = (c.maxY - c.minY + 1).toDouble()
            val bboxArea = bw * bh
            val aspect = minOf(bw, bh) / maxOf(bw, bh)
            val fill = c.count / bboxArea
            val maxDim = maxOf(bw, bh)
            if (aspect < 0.45 || fill > 0.62 || maxDim < 0.22 * minDim || bboxArea > 0.85 * n) continue
            if (aspect >= 0.72 && fill < 0.45 && bboxArea > bestRingScore) {
                bestRingScore = bboxArea
                ring = c
            }
        }
        // Relaxed second pass if the strict ring test found nothing.
        if (ring == null) {
            for (c in comps) {
                val bw = (c.maxX - c.minX + 1).toDouble()
                val bh = (c.maxY - c.minY + 1).toDouble()
                val bboxArea = bw * bh
                val aspect = minOf(bw, bh) / maxOf(bw, bh)
                val fill = c.count / bboxArea
                if (aspect < 0.5 || fill > 0.72 || bboxArea < 0.04 * n) continue
                if (bboxArea > bestRingScore) {
                    bestRingScore = bboxArea
                    ring = c
                }
            }
        }
        val ringComp = ring ?: return null

        // Moments of the ring component (ring: variance = R^2 / 2 per axis).
        var sx = 0.0; var sy = 0.0
        for (y in ringComp.minY..ringComp.maxY) for (x in ringComp.minX..ringComp.maxX) {
            if (labels[y * w + x] == ringComp.label) {
                sx += x; sy += y
            }
        }
        val m = ringComp.count.toDouble()
        var cx = sx / m
        var cy = sy / m
        var mu20 = 0.0; var mu02 = 0.0; var mu11 = 0.0
        for (y in ringComp.minY..ringComp.maxY) for (x in ringComp.minX..ringComp.maxX) {
            if (labels[y * w + x] == ringComp.label) {
                val dx = x - cx
                val dy = y - cy
                mu20 += dx * dx; mu02 += dy * dy; mu11 += dx * dy
            }
        }
        mu20 /= m; mu02 /= m; mu11 /= m
        val tr = mu20 + mu02
        val diff = mu20 - mu02
        val disc = sqrt(maxOf(0.0, diff * diff + 4 * mu11 * mu11))
        val lambda1 = (tr + disc) / 2
        val lambda2 = maxOf((tr - disc) / 2, 1e-6)
        var a = sqrt(2 * lambda1)     // semi-axis of the double ring (px)
        var b = sqrt(2 * lambda2)
        var phi = 0.5 * atan2(2 * mu11, diff)
        if (b > a) {
            val t = a; a = b; b = t
            phi += Math.PI / 2
        }
        val notes = ArrayList<String>()
        if (a < 0.06 * maxOf(w, h) || a > 0.75 * maxOf(w, h)) return null
        if (b / a < 0.38) {
            notes.add("Board is seen at a very shallow angle")
        }

        // ---- 3. Refine ellipse from outer double edge ------------------------------------
        var coverage = 0.0
        var boundaryPts: List<DoubleArray> = emptyList()
        for (iter in 0 until 3) {
            val pts = ArrayList<DoubleArray>(72)
            val cph = cos(phi); val sph = sin(phi)
            for (k in 0 until 72) {
                val t = Math.toRadians(k * 5.0)
                val ex = a * cos(t)
                val ey = b * sin(t)
                val dirX = cph * ex - sph * ey
                val dirY = sph * ex + cph * ey
                var found = -1.0
                var s = 1.18
                while (s >= 0.80) {
                    val px = cx + s * dirX
                    val py = cy + s * dirY
                    if (px >= 0 && py >= 0 && px < w - 1 && py < h - 1) {
                        val ix = px.toInt(); val iy = py.toInt()
                        if (colored[iy * w + ix] || colored[iy * w + ix + 1] || colored[(iy + 1) * w + ix] || colored[(iy + 1) * w + ix + 1]) {
                            found = s
                            break
                        }
                    }
                    s -= 0.01
                }
                if (found in 0.86..1.14) {
                    pts.add(doubleArrayOf(cx + found * dirX, cy + found * dirY))
                }
            }
            coverage = pts.size / 72.0
            boundaryPts = pts
            if (pts.size < 24) break
            // Fit ellipse by moments of the boundary points.
            var mx = 0.0; var my = 0.0
            for (p in pts) { mx += p[0]; my += p[1] }
            mx /= pts.size; my /= pts.size
            var s20 = 0.0; var s02 = 0.0; var s11 = 0.0
            for (p in pts) {
                val dx = p[0] - mx; val dy = p[1] - my
                s20 += dx * dx; s02 += dy * dy; s11 += dx * dy
            }
            s20 /= pts.size; s02 /= pts.size; s11 /= pts.size
            val t2 = s20 + s02
            val d2 = s20 - s02
            val disc2 = sqrt(maxOf(0.0, d2 * d2 + 4 * s11 * s11))
            val l1 = (t2 + disc2) / 2
            val l2 = (t2 - disc2) / 2
            if (l2 <= 1e-6) break
            var na = sqrt(2 * l1)
            var nb = sqrt(2 * l2)
            var np = 0.5 * atan2(2 * s11, d2)
            if (nb > na) {
                val t3 = na; na = nb; nb = t3
                np += Math.PI / 2
            }
            // Keep the centre from the outer-boundary points but guard against drift.
            if (hypot(mx - cx, my - cy) < 0.12 * a) {
                cx = 0.5 * cx + 0.5 * mx
                cy = 0.5 * cy + 0.5 * my
            } else {
                cx = mx; cy = my
            }
            a = na; b = nb; phi = np
        }

        // ---- 3b. Lens distortion ----------------------------------------------------------
        // The outer double edge is sampled at fixed discrete radii and is interrupted by the
        // spider wires, so fitting k1 from that boundary was not reliable in tests (it degraded
        // auto-calibration on rectilinear lenses). The auto detector therefore assumes a
        // rectilinear lens; a non-zero k1 is set in the calibration wizard where the user can
        // check the overlay against the real board.
        val k1Estimated = 0.0
        @Suppress("UNUSED_VARIABLE") val unusedBoundary = boundaryPts

        // ---- 4. Inner bull centre (red compact blob near the centre) ---------------------
        // The bullseye is the board centre in the image. It is NOT the centre of the projected
        // double-ring ellipse (perspective shifts that ellipse toward the far side).
        var bullCx = Double.NaN; var bullCy = Double.NaN
        run {
            val rl = IntArray(n)
            var next = 0
            var bestDist = Double.MAX_VALUE
            var bullX = Double.NaN; var bullY = Double.NaN
            for (start in 0 until n) {
                if (!redMask[start] || rl[start] != 0) continue
                next++
                var sp = 0
                stack[sp++] = start
                rl[start] = next
                var px = 0.0; var py = 0.0; var cnt = 0
                var minx = w; var maxx = -1; var miny = h; var maxy = -1
                while (sp > 0) {
                    val p = stack[--sp]
                    val x = p % w; val y = p / w
                    px += x; py += y; cnt++
                    if (x < minx) minx = x; if (x > maxx) maxx = x
                    if (y < miny) miny = y; if (y > maxy) maxy = y
                    if (x > 0) { val q = p - 1; if (redMask[q] && rl[q] == 0) { rl[q] = next; stack[sp++] = q } }
                    if (x < w - 1) { val q = p + 1; if (redMask[q] && rl[q] == 0) { rl[q] = next; stack[sp++] = q } }
                    if (y > 0) { val q = p - w; if (redMask[q] && rl[q] == 0) { rl[q] = next; stack[sp++] = q } }
                    if (y < h - 1) { val q = p + w; if (redMask[q] && rl[q] == 0) { rl[q] = next; stack[sp++] = q } }
                }
                val gx = px / cnt
                val gy = py / cnt
                val bw = (maxx - minx + 1).toDouble()
                val bh = (maxy - miny + 1).toDouble()
                val compact = minOf(bw, bh) / maxOf(bw, bh) >= 0.5
                val areaFrac = cnt / (Math.PI * a * a)
                val dist = hypot(gx - cx, gy - cy)
                if (compact && areaFrac in 0.0001..0.02 && dist < 0.26 * a && dist < bestDist) {
                    bestDist = dist
                    bullX = gx; bullY = gy
                }
            }
            if (bestDist < 0.26 * a) {
                bullCx = bullX; bullCy = bullY
                notes.add("Centre locked to inner bull")
            }
        }

        // ---- 5. Homography from the red/green sector boundaries on the double ring ---------
        // Concentric circles alone cannot pin down perspective, so the calibration is built from
        // the colour boundaries between the double-ring cells. Those boundaries lie on the spider
        // wires at board angles 9 + 18k degrees and radius 165 mm. Each boundary pair gives a full
        // planar homography; the cyclic numbering is fixed by "number 20 is at the top". Some
        // boundaries can be hidden by shadow or blur, so the ones that are found are assigned to
        // the nearest wire with the approximate affine ellipse model and all of them are used.
        run firstCalibration@ {
            val nPix = w * h
            val clsMap = IntArray(nPix)
            for (i in 0 until nPix) {
                clsMap[i] = classifyColor(work.data[i * 3].toInt() and 0xFF, work.data[i * 3 + 1].toInt() and 0xFF, work.data[i * 3 + 2].toInt() and 0xFF)
            }
            fun classAt(x: Double, y: Double): Int {
                if (x < 1.0 || y < 1.0 || x >= w - 2.0 || y >= h - 2.0) return 0
                val ix = x.toInt(); val iy = y.toInt()
                var c1 = 0; var c2 = 0
                for (yy in iy..iy + 1) for (xx in ix..ix + 1) {
                    when (clsMap[yy * w + xx]) { 1 -> c1++; 2 -> c2++ }
                }
                return if (c1 > c2) 1 else if (c2 > c1) 2 else 0
            }
            val cphE = cos(phi); val sphE = sin(phi)
            fun ellipsePoint(tRad: Double, rel: Double): Vec2 {
                val ex = a * rel * cos(tRad); val ey = b * rel * sin(tRad)
                return Vec2(cx + cphE * ex - sphE * ey, cy + sphE * ex + cphE * ey)
            }
            val nS = 1440
            val rawCls = IntArray(nS)
            val rawRel = DoubleArray(nS) { 0.972 }
            for (i in 0 until nS) {
                val t = 2.0 * Math.PI * i / nS
                // Follow the double-ring colour band radially. The outer-double ellipse is only an
                // affine estimate, so under perspective the band drifts inward at the far side and
                // outward at the near side. The longest run of one colour class along the ray is
                // the double-ring cell; its middle is the sample point for this angle.
                var bestLen = 0
                var bestClass = 0
                var bestMid = 0.972
                var runClass = 0
                var runLen = 0
                var runStartK = 0
                val steps = 32
                for (k in 0..steps) {
                    val rel = 0.84 + 0.32 * k / steps
                    val p = ellipsePoint(t, rel)
                    val c = classAt(p.x, p.y)
                    if (c != 0 && c == runClass) {
                        runLen++
                    } else {
                        if (runClass != 0 && runLen > bestLen) {
                            bestLen = runLen
                            bestClass = runClass
                            bestMid = 0.84 + 0.32 * (runStartK + (runLen - 1) * 0.5) / steps
                        }
                        runClass = c
                        runLen = if (c != 0) 1 else 0
                        runStartK = k
                    }
                }
                if (runClass != 0 && runLen > bestLen) {
                    bestLen = runLen
                    bestClass = runClass
                    bestMid = 0.84 + 0.32 * (runStartK + (runLen - 1) * 0.5) / steps
                }
                rawCls[i] = if (bestLen >= 3) bestClass else 0
                rawRel[i] = bestMid
            }
            val smCls = IntArray(nS)
            for (i in 0 until nS) {
                var c1 = 0; var c2 = 0
                for (k in -5..5) {
                    when (rawCls[(i + k + nS) % nS]) { 1 -> c1++; 2 -> c2++ }
                }
                smCls[i] = if (c1 > c2) 1 else if (c2 > c1) 2 else 0
            }
            val boundT = ArrayList<Double>()
            val boundRel = ArrayList<Double>()
            var firstNZ = -1
            for (i in 0 until nS) if (smCls[i] != 0) { firstNZ = i; break }
            if (firstNZ >= 0) {
                var lastClass = smCls[firstNZ]
                var lastIdx = firstNZ
                val firstClass = lastClass
                for (step in 1 until nS) {
                    val i = (firstNZ + step) % nS
                    val c = smCls[i]
                    if (c == 0) continue
                    if (c != lastClass) {
                        val gap = (i - lastIdx + nS) % nS
                        boundT.add(2.0 * Math.PI * ((lastIdx + gap * 0.5) % nS) / nS)
                        boundRel.add(0.5 * (rawRel[lastIdx] + rawRel[i]))
                        lastClass = c
                    }
                    lastIdx = i
                }
                if (lastClass != firstClass) {
                    val gap = (firstNZ - lastIdx + nS) % nS
                    boundT.add(2.0 * Math.PI * ((lastIdx + gap * 0.5) % nS) / nS)
                    boundRel.add(0.5 * (rawRel[lastIdx] + rawRel[firstNZ]))
                }
            }
            val nFound = boundT.size
            if (nFound < 8) {
                notes.add("Found only $nFound colour boundaries on the double ring (need at least 8)")
                return@firstCalibration
            }
            if (nFound < 20) notes.add("Used $nFound of 20 colour boundaries on the double ring")
            val bpts = boundT.indices.map { ellipsePoint(boundT[it], boundRel[it]) }
            val rMid = 165.0
            fun ptAt(angleDeg: Double) = BoardModel.pointAt(rMid, angleDeg)
            // Homography from the outer-double ellipse and the board centre (inner bull). A conic
            // plus the image of its centre fixes the homography up to a rotation of the board
            // around its centre. In ellipse-normalised coordinates the outer double ring is the
            // unit circle and the board centre is the point (bu, bv); a Lorentz boost maps the
            // unit circle to itself and the board origin to (bu, bv). That adds the perspective
            // shift a plain affine fit misses when the camera looks at the board from an angle.
            val ox = if (bullCx.isNaN()) cx else bullCx
            val oy = if (bullCy.isNaN()) cy else bullCy
            val cph0 = cos(phi); val sph0 = sin(phi)
            val dxb = ox - cx; val dyb = oy - cy
            val bu = (cph0 * dxb + sph0 * dyb) / a
            val bv = (-sph0 * dxb + cph0 * dyb) / b
            val b2 = bu * bu + bv * bv
            val boost = if (b2 < 1e-6) Homography.identity() else {
                val bb = sqrt(b2.coerceAtMost(0.85))
                val ub = bu / sqrt(b2); val vb = bv / sqrt(b2)
                val gg = 1.0 / sqrt(1.0 - bb * bb)
                Homography(doubleArrayOf(
                    1.0 + (gg - 1.0) * ub * ub, (gg - 1.0) * ub * vb, gg * bu,
                    (gg - 1.0) * ub * vb, 1.0 + (gg - 1.0) * vb * vb, gg * bv,
                    gg * bu, gg * bv, gg
                ))
            }
            val rOuter = BoardDimensions.DOUBLE_OUTER_RADIUS
            val boardToEllipse = Homography(doubleArrayOf(1.0 / rOuter, 0.0, 0.0, 0.0, -1.0 / rOuter, 0.0, 0.0, 0.0, 1.0))
            val ellipseToImage = Homography(doubleArrayOf(
                a * cph0, -b * sph0, cx,
                a * sph0, b * cph0, cy,
                0.0, 0.0, 1.0
            ))
            val h0 = boardToEllipse.then(boost).then(ellipseToImage)
            val h0Inv = h0.inverse()
            // The boost fixes the homography up to the rotation of the board around its centre
            // (the ellipse axes are not exactly the board axes under perspective). Try roll
            // offsets (modulo one 18 degree sector), assign each colour boundary to its nearest
            // wire (board angles 9 + 18k), fit the full homography and keep the fit with the most
            // inliers and the smallest residual.
            var firstHom: Homography? = null
            var bestInliers = 0
            var bestRms = Double.MAX_VALUE
            if (h0Inv != null) {
                for (rollStep in -6..6) {
                    val roll = rollStep * 1.5
                    val srcPts = ArrayList<Vec2>(); val dstPts = ArrayList<Vec2>()
                    for (bi in bpts.indices) {
                        val bp = h0Inv.map(bpts[bi])
                        if (!bp.x.isFinite() || !bp.y.isFinite()) continue
                        val ang = BoardModel.angleClockwiseFromTop(bp.x, bp.y)
                        val relAng = ang - roll
                        val k = ((Math.round((relAng - 9.0) / 18.0).toInt() % 20) + 20) % 20
                        val wire = 9.0 + 18.0 * k
                        if (abs(angDiffDeg(relAng, wire)) > 9.0) continue
                        srcPts.add(BoardModel.pointAt(166.0, wire)); dstPts.add(bpts[bi])
                    }
                    if (srcPts.size < 8) continue
                    var hom = Homography.fromPoints(srcPts, dstPts) ?: continue
                    var curS = srcPts; var curD = dstPts
                    for (round in 0 until 3) {
                        val keepS = ArrayList<Vec2>(); val keepD = ArrayList<Vec2>()
                        for (i in curS.indices) {
                            val q = hom.map(curS[i])
                            if (hypot(q.x - curD[i].x, q.y - curD[i].y) <= 4.0) { keepS.add(curS[i]); keepD.add(curD[i]) }
                        }
                        if (keepS.size < 8 || keepS.size == curS.size) break
                        hom = Homography.fromPoints(keepS, keepD) ?: break
                        curS = keepS; curD = keepD
                    }
                    // A real camera does not mirror the board: board x to the right and board y up
                    // give a negative Jacobian determinant in image coordinates (y down).
                    val p0 = hom.map(0.0, 0.0)
                    val jx = hom.map(1.0, 0.0) - p0
                    val jy = hom.map(0.0, 1.0) - p0
                    if (jx.x * jy.y - jx.y * jy.x >= 0.0) continue
                    var inliers = 0
                    var sumR2 = 0.0
                    for (i in srcPts.indices) {
                        val q = hom.map(srcPts[i])
                        val dxq = q.x - dstPts[i].x; val dyq = q.y - dstPts[i].y
                        val r2 = dxq * dxq + dyq * dyq
                        if (r2 <= 16.0) { inliers++; sumR2 += r2 }
                    }
                    if (inliers < 8) continue
                    val rms = sqrt(sumR2 / inliers)
                    if (inliers > bestInliers || (inliers == bestInliers && rms < bestRms)) {
                        bestInliers = inliers
                        bestRms = rms
                        firstHom = hom
                    }
                }
            }
            val fh: Homography = firstHom ?: run {
                notes.add("Colour boundary homography failed")
                return@firstCalibration
            }
            val assign = DoubleArray(20) { k -> normDeg(9.0 + 18.0 * k) }
            // The boundary grid fixes the wires but not which of the 20 sectors is number 20.
            // Rotate the numbering by whole sectors so that the 20 bed is closest to image-up.
            val delta = upAngleDeg(fh)
            val sectors = Math.round(delta / 18.0).toInt()
            var hom: Homography = if (sectors != 0) {
                val alpha = Math.toRadians(sectors * 18.0)
                val rot = Homography(doubleArrayOf(cos(alpha), sin(alpha), 0.0, -sin(alpha), cos(alpha), 0.0, 0.0, 0.0, 1.0))
                rot.then(fh)
            } else fh
            var matched = 0
            var errPx = 0.0
            // The colour boundaries only fix angles. Radii come from the inner and outer edges of
            // the double-ring colour band along each sector centre ray (board radii 162 and 170 mm).
            for (iter in 0 until 5) {
                val curHom = hom
                val srcPts = ArrayList<Vec2>(); val dstPts = ArrayList<Vec2>()
                for (k in 0 until 20) {
                    // (1) colour boundary between two double-ring cells: fixes the angle (the boost
                    // ambiguity of concentric circles).
                    val beta = assign[k]
                    var leftClass = 0; var lastLeft = Double.NaN
                    var rightClass = 0; var rightFirst = Double.NaN
                    var e = -2.5
                    while (e <= 2.5001) {
                        val p = curHom.map(ptAt(beta + e))
                        val c = classAt(p.x, p.y)
                        if (c != 0) {
                            if (leftClass == 0) { leftClass = c; lastLeft = e }
                            else if (rightClass == 0) {
                                if (c == leftClass) lastLeft = e
                                else { rightClass = c; rightFirst = e }
                            }
                        }
                        e += 0.05
                    }
                    if (leftClass != 0 && rightClass != 0 && rightClass != leftClass && rightFirst - lastLeft <= 1.6) {
                        srcPts.add(ptAt(beta)); dstPts.add(curHom.map(ptAt(beta + 0.5 * (lastLeft + rightFirst))))
                    }
                    // (2) inner and outer edge of the double-ring colour band at the sector centre:
                    // fixes the radii (162 mm and 170 mm).
                    val ang = 18.0 * k
                    var runStart = -1; var runEnd = -1; var bestStart = -1; var bestEnd = -1
                    var ri = 0
                    while (ri <= 180) {
                        val r = 145.0 + ri * 0.25
                        val p = curHom.map(BoardModel.pointAt(r, ang))
                        val c = classAt(p.x, p.y)
                        if (c != 0) {
                            if (runStart < 0) runStart = ri
                            runEnd = ri
                        } else if (runStart >= 0) {
                            if (bestStart < 0 || runEnd - runStart > bestEnd - bestStart) { bestStart = runStart; bestEnd = runEnd }
                            runStart = -1
                        }
                        ri++
                    }
                    if (runStart >= 0 && (bestStart < 0 || runEnd - runStart > bestEnd - bestStart)) { bestStart = runStart; bestEnd = runEnd }
                    if (bestStart < 0) continue
                    val rIn = 145.0 + bestStart * 0.25 - 0.125
                    val rOut = 145.0 + bestEnd * 0.25 + 0.125
                    val bw = rOut - rIn
                    if (bw < 4.5 || bw > 12.0 || rOut < 157.0 || rOut > 183.0) continue
                    srcPts.add(BoardModel.pointAt(BoardDimensions.DOUBLE_INNER_RADIUS, ang))
                    dstPts.add(curHom.map(BoardModel.pointAt(rIn, ang)))
                    srcPts.add(BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, ang))
                    dstPts.add(curHom.map(BoardModel.pointAt(rOut, ang)))
                }
                if (srcPts.size < 24) break
                val nh = Homography.fromPoints(srcPts, dstPts) ?: break
                hom = nh
                matched = srcPts.size
                errPx = Homography.reprojectionRms(nh, srcPts, dstPts)
            }
            if (matched < 24 || errPx > 4.0) {
                notes.add("Colour boundary fit weak (matched=$matched, rms=${(errPx * 10).toInt() / 10.0}px)")
                return@firstCalibration
            }
            val hh = hom
            fun calPt(angleDeg: Double): Vec2 {
                val p = hh.map(BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, angleDeg))
                return Vec2(p.x / w, p.y / h)
            }
            val bxc = if (bullCx.isNaN()) cx else bullCx
            val byc = if (bullCy.isNaN()) cy else bullCy
            val centrePts = CalibrationPoints(
                center = Vec2(bxc / w, byc / h), top20 = calPt(0.0), right6 = calPt(90.0),
                bottom3 = calPt(180.0), left11 = calPt(270.0)
            )
            val meanAxis = (a + b) / 2
            val errMm = errPx * BoardDimensions.DOUBLE_OUTER_RADIUS / meanAxis
            val coverageB = (matched / 20.0).coerceAtMost(1.0)
            // Wire darkness check with the fitted homography (the predicted wires should be dark).
            var wireSum = 0.0; var wireN = 0; var cellSum = 0.0; var cellN = 0
            for (k in 0 until 20) {
                for (r in doubleArrayOf(55.0, 75.0, 125.0, 145.0)) {
                    val pw = hh.map(BoardModel.pointAt(r, 9.0 + 18.0 * k))
                    val vw = gray.sampleBilinear(pw.x, pw.y, Double.NaN)
                    if (!vw.isNaN()) { wireSum += vw; wireN++ }
                    for (off in doubleArrayOf(-3.0, 0.0, 3.0)) {
                        val pc = hh.map(BoardModel.pointAt(r, 18.0 * k + off))
                        val vc = gray.sampleBilinear(pc.x, pc.y, Double.NaN)
                        if (!vc.isNaN()) { cellSum += vc; cellN++ }
                    }
                }
            }
            val contrastB = (if (cellN > 0) cellSum / cellN else 0.0) - (if (wireN > 0) wireSum / wireN else 0.0)
            val orientConfB = ramp(contrastB, 4.0, 24.0)
            val p20 = hh.map(BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, 0.0))
            val orientationDegB = normDeg(Math.toDegrees(atan2(p20.x - bxc, -(p20.y - byc))))
            val centrePred = hh.map(0.0, 0.0)
            if (hypot(centrePred.x - bxc, centrePred.y - byc) > 0.05 * a) notes.add("Fitted board centre differs from the bullseye (pred=${(centrePred.x * 10).toInt() / 10.0},${(centrePred.y * 10).toInt() / 10.0} bull=${(bxc * 10).toInt() / 10.0},${(byc * 10).toInt() / 10.0})")
            if (abs(angDiffDeg(upAngleDeg(hh), 0.0)) > 8.0) notes.add("Board may not be hung upright (20 at the top)")
            val reportB = CalibrationQuality.evaluate(centrePts, w, h)
            val qualityB = (reportB.score * (0.55 + 0.45 * ramp(coverageB, 0.45, 1.0)) * (1.0 - 0.4 * ramp(errMm, 2.0, 6.0))).coerceIn(0.0, 1.0)
            val smallRefB = CameraShiftDetector.downscale(frame.gray, CameraShiftDetector.DEFAULT_WIDTH)
            val calibrationB = CameraCalibration(
                name = "Auto calibration", cameraId = frame.cameraId, calibWidth = frame.width, calibHeight = frame.height,
                points = centrePts, quality = qualityB, createdAtMs = frame.timestampMs, autoDetected = true,
                fingerprint = smallRefB.data.copyOf(), fingerprintWidth = smallRefB.width, fingerprintHeight = smallRefB.height,
                notes = notes.joinToString("; "), distortionK1 = k1Estimated
            )
            return Result(
                points = centrePts, calibration = calibrationB, centerPx = Vec2(cx, cy), doubleRadiusPx = meanAxis,
                axisRatio = b / a, ellipseAngleDeg = Math.toDegrees(phi), orientationDeg = orientationDegB,
                colorCoverage = coverageB, orientationContrast = contrastB, orientationConfidence = orientConfB, notes = notes,
                distortionK1 = k1Estimated
            )
        }

        val axisRatio = b / a
        val meanAxis = (a + b) / 2

        // ---- 5b. Fallback: affine model with wire phase orientation ----------------------
        val cph = cos(phi); val sph = sin(phi)
        val scaleA = a / BoardDimensions.DOUBLE_OUTER_RADIUS
        val scaleB = b / BoardDimensions.DOUBLE_OUTER_RADIUS
        fun boardToImage(bx: Double, by: Double): Vec2 {
            val fx = bx
            val fy = -by // flip board y-up to image y-down
            val rx = cph * fx + sph * fy
            val ry = -sph * fx + cph * fy
            val sx = rx * scaleA
            val sy = ry * scaleB
            return Vec2(cx + cph * sx - sph * sy, cy + sph * sx + cph * sy)
        }
        val sampleRadii = doubleArrayOf(55.0, 75.0, 125.0, 145.0)
        fun darknessAt(radiusMm: Double, angleDeg: Double): Double {
            val p = BoardModel.pointAt(radiusMm, angleDeg)
            val img = boardToImage(p.x, p.y)
            val v = gray.sampleBilinear(img.x, img.y, Double.NaN)
            return if (v.isNaN()) Double.NaN else 255.0 - v
        }
        var bestDelta = 0.0
        var bestContrast = -1e9
        var secondContrast = -1e9
        var d = 0
        while (d < 36) {
            val delta = d * 0.5
            var wireSum = 0.0; var wireN = 0
            var centerSum = 0.0; var centerN = 0
            for (k in 0 until 20) {
                val aW = delta + BoardDimensions.HALF_SECTOR_DEG + k * BoardDimensions.SECTOR_ANGLE_DEG
                val aC = delta + k * BoardDimensions.SECTOR_ANGLE_DEG
                for (r in sampleRadii) {
                    var wBest = Double.NaN
                    for (off in doubleArrayOf(-0.5, 0.0, 0.5)) {
                        val v = darknessAt(r, aW + off)
                        if (!v.isNaN() && (wBest.isNaN() || v > wBest)) wBest = v
                    }
                    if (!wBest.isNaN()) { wireSum += wBest; wireN++ }
                    var cSum = 0.0; var cN = 0
                    for (off in doubleArrayOf(-2.0, 0.0, 2.0)) {
                        val v = darknessAt(r, aC + off)
                        if (!v.isNaN()) { cSum += v; cN++ }
                    }
                    if (cN > 0) { centerSum += cSum / cN; centerN++ }
                }
            }
            val contrast = (if (wireN > 0) wireSum / wireN else 0.0) - (if (centerN > 0) centerSum / centerN else 0.0)
            if (contrast > bestContrast) {
                secondContrast = bestContrast
                bestContrast = contrast
                bestDelta = delta
            } else if (contrast > secondContrast) {
                secondContrast = contrast
            }
            d++
        }
        // Periodicity check: the contrast curve should have one clear peak per 18 degrees.
        val orientationConfidence = ramp(bestContrast, 6.0, 28.0)

        // Which sector centre is closest to image-up? That one is number 20 (standard hanging).
        var kStar = 0
        var bestUp = -1e9
        for (k in 0 until 20) {
            val alpha = bestDelta + k * BoardDimensions.SECTOR_ANGLE_DEG
            val p = BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, alpha)
            val img = boardToImage(p.x, p.y)
            val dx = img.x - cx
            val dy = img.y - cy
            val len = hypot(dx, dy).coerceAtLeast(1e-6)
            val up = -dy / len // image y is down, so upward means negative dy
            if (up > bestUp) {
                bestUp = up
                kStar = k
            }
        }
        val alpha20 = bestDelta + kStar * BoardDimensions.SECTOR_ANGLE_DEG
        val p20 = boardToImage(BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, alpha20).x, BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, alpha20).y)
        val orientationDeg = ((Math.toDegrees(atan2(p20.x - cx, -(p20.y - cy))) % 360.0) + 360.0) % 360.0
        if (bestUp < 0.9) notes.add("Board appears rotated; check the number orientation")
        if (coverage < 0.6) notes.add("Only ${(coverage * 100).toInt()}% of the double ring was detected")

        fun pointAtBoard(angle: Double): Vec2 {
            val p = BoardModel.pointAt(BoardDimensions.DOUBLE_OUTER_RADIUS, angle)
            val img = boardToImage(p.x, p.y)
            return Vec2(img.x / w, img.y / h)
        }
        val points = CalibrationPoints(
            center = Vec2(cx / w, cy / h),
            top20 = pointAtBoard(alpha20),
            right6 = pointAtBoard(alpha20 + 90.0),
            bottom3 = pointAtBoard(alpha20 + 180.0),
            left11 = pointAtBoard(alpha20 + 270.0)
        )

        val report = CalibrationQuality.evaluate(points, w, h)
        val quality = (report.score * (0.5 + 0.5 * ramp(coverage, 0.35, 0.85)) * (0.35 + 0.65 * orientationConfidence)).coerceIn(0.0, 1.0)
        val smallRef = CameraShiftDetector.downscale(frame.gray, CameraShiftDetector.DEFAULT_WIDTH)
        val fingerprint = smallRef.data.copyOf()
        val calibration = CameraCalibration(
            name = "Auto calibration",
            cameraId = frame.cameraId,
            calibWidth = frame.width,
            calibHeight = frame.height,
            points = points,
            quality = quality,
            createdAtMs = frame.timestampMs,
            autoDetected = true,
            fingerprint = fingerprint,
            fingerprintWidth = smallRef.width,
            fingerprintHeight = smallRef.height,
            notes = notes.joinToString("; "),
            distortionK1 = k1Estimated
        )
        return Result(
            points = points,
            calibration = calibration,
            centerPx = Vec2(cx, cy),
            doubleRadiusPx = meanAxis,
            axisRatio = axisRatio,
            ellipseAngleDeg = Math.toDegrees(phi),
            orientationDeg = orientationDeg,
            colorCoverage = coverage,
            orientationContrast = bestContrast,
            orientationConfidence = orientationConfidence,
            notes = notes,
            distortionK1 = k1Estimated
        )
    }

    private fun ramp(v: Double, low: Double, high: Double): Double = ((v - low) / (high - low)).coerceIn(0.0, 1.0)

    /** 0 = not a saturated red/green colour, 1 = red, 2 = green. Tolerates moderate lighting changes. */
    private fun classifyColor(r: Int, g: Int, b: Int): Int {
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val d = mx - mn
        if (d < 24) return 0
        if (d * 100 < mx * 30) return 0
        var hue: Float = when (mx) {
            r -> 60f * (((g - b).toFloat() / d) % 6f)
            g -> 60f * (((b - r).toFloat() / d) + 2f)
            else -> 60f * (((r - g).toFloat() / d) + 4f)
        }
        if (hue < 0f) hue += 360f
        return when {
            (hue >= 344f || hue <= 14f) && mx >= 42 -> 1
            hue in 80f..170f && mx >= 30 && g >= r -> 2
            else -> 0
        }
    }

    private fun normDeg(d: Double): Double {
        val x = d % 360.0
        return if (x < 0) x + 360.0 else x
    }

    private fun angDiffDeg(a: Double, b: Double): Double {
        val d = normDeg(a - b)
        return if (d > 180.0) d - 360.0 else d
    }

    /** Board angle (degrees clockwise from top) whose image direction at the board centre points up in the image. */
    private fun upAngleDeg(h: Homography): Double {
        val p0 = h.map(0.0, 0.0)
        val px = h.map(1.0, 0.0) - p0
        val py = h.map(0.0, 1.0) - p0
        var a = Math.toDegrees(atan2(-py.x, px.x))
        val vy = sin(Math.toRadians(a)) * px.y + cos(Math.toRadians(a)) * py.y
        if (vy > 0) a += 180.0
        return normDeg(a)
    }

    private fun dilate(mask: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return mask
        val tmp = BooleanArray(mask.size)
        val out = BooleanArray(mask.size)
        for (y in 0 until h) {
            var last = -1_000_000
            // forward pass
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
