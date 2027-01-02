package dev.dartlens.core.synthetic

import dev.dartlens.core.calibration.CalibrationPoints
import dev.dartlens.core.calibration.CalibrationQuality
import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.calibration.LensDistortion
import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Homography
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.ImageOps
import dev.dartlens.core.image.RgbImage
import dev.dartlens.core.image.ScanFrame
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Deterministic software renderer for a standard dartboard, a pinhole camera, lighting,
 * cast shadows and 3D darts. Used by the automated tests and by the benchmark runner to
 * produce labelled test images with known ground truth.
 *
 * The renderer is a test tool, not part of the live detection path. It does not draw the
 * number digits in the number ring. Radial lens distortion (Brown k1/k2) can be enabled per
 * camera; the default camera is rectilinear.
 */
object SyntheticBoard {

    data class CameraSpec(
        val width: Int = 960,
        val height: Int = 540,
        val focal: Double = 640.0,
        val camX: Double = 0.0,
        val camY: Double = 320.0,
        val camZ: Double = 500.0,
        val targetX: Double = 0.0,
        val targetY: Double = 0.0,
        val rollDeg: Double = 0.0,
        /** Radial lens distortion (same model as [LensDistortion]). Zero = rectilinear lens. */
        val distortionK1: Double = 0.0,
        val distortionK2: Double = 0.0
    )

    data class Lighting(
        val brightness: Double = 1.0,
        val gain: Double = 1.0,
        val ambient: Double = 10.0,
        val gradient: Double = 0.20,
        val vignette: Double = 0.20,
        val shadowStrength: Double = 0.42,
        /** Direction from the board towards the light source (x right, y up, z towards camera). */
        val lightX: Double = -0.55,
        val lightY: Double = 0.60,
        val lightZ: Double = 1.0
    )

    enum class FlightColor(val r: Int, val g: Int, val b: Int) {
        RED(200, 40, 45), BLUE(40, 80, 190), BLACK(35, 35, 40), GREEN(35, 150, 80),
        WHITE(230, 230, 230), YELLOW(230, 200, 40)
    }

    enum class BarrelColor(val r: Int, val g: Int, val b: Int) {
        DARK(65, 65, 70), BRASS(170, 140, 70), SILVER(165, 165, 170)
    }

    data class DartSpec(
        val tipXmm: Double,
        val tipYmm: Double,
        val flight: FlightColor = FlightColor.BLUE,
        val barrel: BarrelColor = BarrelColor.SILVER,
        val throwOrder: Int = 0,
        /** Rotation of the flight around the dart axis in degrees. */
        val flightAngleDeg: Double = 0.0
    )

    data class TruthDart(
        val tipXmm: Double,
        val tipYmm: Double,
        val segment: Segment,
        val score: Int,
        val tipImageX: Double,
        val tipImageY: Double,
        val boundaryDistanceMm: Double
    )

    data class Rendered(
        val frame: ScanFrame,
        val truth: List<TruthDart>,
        val homography: Homography,
        val camera: CameraSpec
    )

    data class RenderOptions(
        val camera: CameraSpec = CameraSpec(),
        val lighting: Lighting = Lighting(),
        val seed: Long = 1L,
        val noiseSigma: Double = 3.0,
        val blurRadius: Int = 0,
        val wallR: Int = 196,
        val wallG: Int = 182,
        val wallB: Int = 158
    )

    // Standard sector colours (cosmetic; the detector only relies on red/green being present).
    // Standard board: sectors 20, 18, 13, 6, 10, 2, 3, 7, 8, 14 (even list positions) are
    // black/cream-single with red doubles and triples; the others are green with cream singles.
    private val RED_DT = booleanArrayOf(true, false, true, false, true, false, true, false, true, false, true, false, true, false, true, false, true, false, true, false)
    private val BLACK_SINGLE = booleanArrayOf(true, false, true, false, true, false, true, false, true, false, true, false, true, false, true, false, true, false, true, false)

    class Vec3(val x: Double, val y: Double, val z: Double) {
        operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
        operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
        fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
        fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
        fun length() = sqrt(x * x + y * y + z * z)
        fun normalized(): Vec3 { val l = length(); return if (l < 1e-12) Vec3(0.0, 0.0, 0.0) else Vec3(x / l, y / l, z / l) }
    }

    class Pose(val camera: CameraSpec) {
        val f = camera.focal
        val cx = camera.width / 2.0
        val cy = camera.height / 2.0
        val pos = Vec3(camera.camX, camera.camY, camera.camZ)
        val forward: Vec3
        val right: Vec3
        val down: Vec3

        init {
            val target = Vec3(camera.targetX, camera.targetY, 0.0)
            forward = (target - pos).normalized()
            val r0 = forward.cross(Vec3(0.0, 1.0, 0.0)).normalized()
            val d0 = forward.cross(r0).normalized()
            val roll = Math.toRadians(camera.rollDeg)
            right = r0 * cos(roll) + d0 * sin(roll)
            down = d0 * cos(roll) - r0 * sin(roll)
        }

        /** Project a world point through an ideal pinhole lens (no distortion). Returns [u, v, depth]. */
        fun projectIdeal(x: Double, y: Double, z: Double): DoubleArray {
            val rel = Vec3(x, y, z) - pos
            val depth = rel.dot(forward)
            val u = cx + f * rel.dot(right) / depth
            val v = cy + f * rel.dot(down) / depth
            return doubleArrayOf(u, v, depth)
        }

        /** Project a world point as the camera sees it (includes the lens distortion of the camera). */
        fun project(x: Double, y: Double, z: Double): DoubleArray {
            val ideal = projectIdeal(x, y, z)
            if (LensDistortion.isIdentity(camera.distortionK1, camera.distortionK2)) return ideal
            val d = LensDistortion.distort(ideal[0], ideal[1], camera.width, camera.height, camera.distortionK1, camera.distortionK2)
            return doubleArrayOf(d.x, d.y, ideal[2])
        }

        /** Ideal homography from the board plane to undistorted image pixels. */
        fun homography(): Homography {
            val src = listOf(Vec2(-100.0, -100.0), Vec2(100.0, -100.0), Vec2(100.0, 100.0), Vec2(-100.0, 100.0))
            val dst = src.map { p -> val pr = projectIdeal(p.x, p.y, 0.0); Vec2(pr[0], pr[1]) }
            return Homography.fromPoints(src, dst) ?: Homography.identity()
        }
    }

    fun homography(camera: CameraSpec): Homography = Pose(camera).homography()

    /** Exact calibration from the camera geometry (ground truth calibration for tests). */
    fun exactCalibration(camera: CameraSpec, fingerprint: ByteArray? = null, fpW: Int = 0, fpH: Int = 0): CameraCalibration {
        val pose = Pose(camera)
        val r = BoardDimensions.DOUBLE_OUTER_RADIUS
        fun n(p: Vec2) = Vec2(p.x / camera.width, p.y / camera.height)
        // Markers are stored as the camera sees them (distorted); the calibration removes distortion.
        fun seen(x: Double, y: Double): Vec2 { val pr = pose.project(x, y, 0.0); return Vec2(pr[0], pr[1]) }
        val points = CalibrationPoints(
            center = n(seen(0.0, 0.0)),
            top20 = n(seen(0.0, r)),
            right6 = n(seen(r, 0.0)),
            bottom3 = n(seen(0.0, -r)),
            left11 = n(seen(-r, 0.0))
        )
        val cal = CameraCalibration(
            id = 1, name = "Ground truth", cameraId = "synthetic", calibWidth = camera.width, calibHeight = camera.height,
            points = points, quality = 1.0, createdAtMs = 1L, autoDetected = false,
            fingerprint = fingerprint, fingerprintWidth = fpW, fingerprintHeight = fpH,
            distortionK1 = camera.distortionK1, distortionK2 = camera.distortionK2
        )
        val report = cal.geometryReport()
        return cal.copy(quality = report.score)
    }

    fun truthFor(camera: CameraSpec, darts: List<DartSpec>): List<TruthDart> {
        val pose = Pose(camera)
        return darts.map { d ->
            val p = pose.project(d.tipXmm, d.tipYmm, 0.0)
            val hit = BoardModel.scoreAt(d.tipXmm, d.tipYmm)
            TruthDart(d.tipXmm, d.tipYmm, hit.segment, hit.segment.score, p[0], p[1], hit.boundaryDistanceMm)
        }
    }

    fun render(darts: List<DartSpec>, opt: RenderOptions): Rendered {
        val cam = opt.camera
        val w = cam.width
        val h = cam.height
        val pose = Pose(cam)
        val hom = pose.homography()
        val inv = hom.inverse() ?: error("Synthetic camera homography is singular")
        val rng = Random(opt.seed)
        val light = opt.lighting
        val lv = Vec3(light.lightX, light.lightY, light.lightZ).normalized()

        // 3D darts: the shaft sticks out perpendicular to the board (world +z), a small tilt simulates
        // darts that do not sit perfectly square. Flights are displaced from the tip by parallax:
        // the camera sits off the board axis, so the projected shaft has a visible length.
        class Dart3D(val spec: DartSpec, val tip: Vec3, val axis: Vec3, val shadowDx: Double, val shadowDy: Double)
        val darts3d = darts.sortedBy { it.throwOrder }.map { d ->
            val tip = Vec3(d.tipXmm, d.tipYmm, 0.0)
            val axis = Vec3(0.0, 0.0, 1.0)
            val sdx = axis.x - axis.z * lv.x / lv.z
            val sdy = axis.y - axis.z * lv.y / lv.z
            Dart3D(d, tip, axis, sdx, sdy)
        }

        val buf = FloatArray(w * h * 3)
        val camCenterPx = Vec2(w / 2.0, h / 2.0)

        for (y in 0 until h) {
            val vv = (y + 0.5 - h / 2.0) / h
            for (x in 0 until w) {
                val bp = if (LensDistortion.isIdentity(cam.distortionK1, cam.distortionK2)) {
                    inv.map(x + 0.5, y + 0.5)
                } else {
                    val up = LensDistortion.undistort(x + 0.5, y + 0.5, w, h, cam.distortionK1, cam.distortionK2)
                    inv.map(up.x, up.y)
                }
                var r: Double
                var g: Double
                var b: Double
                if (!bp.x.isFinite() || !bp.y.isFinite()) {
                    r = opt.wallR.toDouble(); g = opt.wallG.toDouble(); b = opt.wallB.toDouble()
                } else {
                    val bc = boardColor(bp.x, bp.y, opt.wallR.toDouble(), opt.wallG.toDouble(), opt.wallB.toDouble())
                    r = bc[0]; g = bc[1]; b = bc[2]
                }
                // Cast shadows on the board plane (multiplicative, like light blocked from the sensor).
                var shadow = 1.0
                for (d in darts3d) {
                    val relX = bp.x - d.spec.tipXmm
                    val relY = bp.y - d.spec.tipYmm
                    val segLen2 = (d.shadowDx * d.shadowDx + d.shadowDy * d.shadowDy) * 155.0 * 155.0
                    if (segLen2 < 1.0) continue
                    var t = (relX * d.shadowDx + relY * d.shadowDy) * 155.0 / segLen2
                    t = t.coerceIn(0.0, 1.0)
                    val sx = d.shadowDx * 155.0 * t
                    val sy = d.shadowDy * 155.0 * t
                    val dist = hypot(relX - sx, relY - sy)
                    val halfW = 1.5 + 23.0 * t * t
                    val cover = ((halfW + 1.5 - dist) / 3.0).coerceIn(0.0, 1.0)
                    if (cover > 0.0) shadow *= 1.0 - light.shadowStrength * cover
                }
                // Lighting: horizontal gradient, vignette, gain/brightness/ambient.
                val uu = (x + 0.5 - w / 2.0) / w
                val vig = 1.0 - light.vignette * ((uu * uu * 4.0) + (vv * vv * 4.0)) / 2.0
                val lf = light.brightness * light.gain * vig * (1.0 + light.gradient * (-uu))
                r = (r * lf + light.ambient) * shadow
                g = (g * lf + light.ambient) * shadow
                b = (b * lf + light.ambient) * shadow
                val i = (y * w + x) * 3
                buf[i] = r.toFloat()
                buf[i + 1] = g.toFloat()
                buf[i + 2] = b.toFloat()
            }
        }

        // Dart silhouettes, drawn back to front.
        for (d in darts3d) {
            val axis = d.axis
            val tip = d.tip
            val tipPx = pose.project(tip.x, tip.y, 0.0)
            val shaftLen = 115.0
            val totalLen = 155.0
            // Steel tip.
            drawCone(buf, w, h, pose, tip, axis, 0.0, 15.0, 0.75, 1.35, 140, 140, 146)
            // Barrel.
            drawCone(buf, w, h, pose, tip, axis, 15.0, 62.0, 3.9, 3.9, d.spec.barrel.r, d.spec.barrel.g, d.spec.barrel.b)
            // Stem.
            drawCone(buf, w, h, pose, tip, axis, 62.0, shaftLen, 2.3, 2.2, 52, 52, 58)
            // Flight: trapezoid from z = shaftLen to totalLen, widened perpendicular to the dart axis.
            val fl = d.spec.flight
            val nearHalf = 6.0
            val farHalf = 26.0
            val zN = shaftLen
            val zF = totalLen
            val rot = Math.toRadians(d.spec.flightAngleDeg)
            val wing = Vec3(cos(rot), sin(rot), 0.0)
            val baseN = tip + axis * zN
            val baseF = tip + axis * zF
            val nL = pose.project(baseN.x + wing.x * nearHalf, baseN.y + wing.y * nearHalf, baseN.z + wing.z * nearHalf)
            val nR = pose.project(baseN.x - wing.x * nearHalf, baseN.y - wing.y * nearHalf, baseN.z - wing.z * nearHalf)
            val fR = pose.project(baseF.x - wing.x * farHalf, baseF.y - wing.y * farHalf, baseF.z - wing.z * farHalf)
            val fL = pose.project(baseF.x + wing.x * farHalf, baseF.y + wing.y * farHalf, baseF.z + wing.z * farHalf)
            fillQuad(buf, w, h, nL, nR, fR, fL, fl.r, fl.g, fl.b)
            @Suppress("UNUSED_VARIABLE") val unusedTipPx = tipPx
        }

        // Optional optical blur.
        if (opt.blurRadius > 0) boxBlurRgb(buf, w, h, opt.blurRadius)

        // Sensor noise and quantisation.
        val data = ByteArray(w * h * 3)
        val sigma = opt.noiseSigma
        for (i in data.indices) {
            var v = buf[i].toDouble()
            if (sigma > 0) v += (rng.nextDouble() + rng.nextDouble() + rng.nextDouble() - 1.5) * (sigma * 1.1547)
            data[i] = v.roundToInt().coerceIn(0, 255).toByte()
        }
        val rgb = RgbImage(w, h, data)
        val gray = ImageOps.rgbToGray(rgb)
        val truth = truthFor(cam, darts)
        return Rendered(ScanFrame(gray, rgb, 0L, "synthetic"), truth, hom, cam)
    }

    /** Colour of the board plane at (x, y) mm. Also applies outside the board (number ring, wall). */
    fun boardColor(x: Double, y: Double, wallR: Double = 196.0, wallG: Double = 182.0, wallB: Double = 158.0): DoubleArray {
        val r = hypot(x, y)
        if (r > 235.0) return doubleArrayOf(wallR, wallG, wallB)
        if (r > BoardDimensions.DOUBLE_OUTER_RADIUS) {
            // Black number ring with simple white number marks.
            val angle = BoardModel.angleClockwiseFromTop(x, y)
            val sectorIdx = BoardModel.sectorIndexForAngle(angle)
            val center = sectorIdx * BoardDimensions.SECTOR_ANGLE_DEG
            var delta = abs(angle - center)
            if (delta > 180.0) delta = 360.0 - delta
            val arc = Math.toRadians(delta) * r
            if (abs(r - 197.0) < 8.0 && arc < 7.5) return doubleArrayOf(232.0, 230.0, 222.0)
            return doubleArrayOf(24.0, 24.0, 27.0)
        }
        val hit = BoardModel.scoreAt(x, y)
        if (hit.boundaryDistanceMm < 0.78) return doubleArrayOf(60.0, 60.0, 64.0) // spider wire
        val seg = hit.segment
        if (seg.number == 25) {
            return if (seg.multiplier >= 2) doubleArrayOf(182.0, 34.0, 38.0) else doubleArrayOf(22.0, 112.0, 54.0)
        }
        val idx = BoardDimensions.sectorIndexForNumber(seg.number).coerceIn(0, 19)
        return when (seg.multiplier) {
            3, 2 -> if (RED_DT[idx]) doubleArrayOf(182.0, 34.0, 38.0) else doubleArrayOf(22.0, 112.0, 54.0)
            else -> if (BLACK_SINGLE[idx]) doubleArrayOf(27.0, 27.0, 29.0) else doubleArrayOf(234.0, 224.0, 202.0)
        }
    }

    private fun drawCone(
        buf: FloatArray, w: Int, h: Int, pose: Pose, tip: Vec3, axis: Vec3,
        z0: Double, z1: Double, r0: Double, r1: Double, cr: Int, cg: Int, cb: Int
    ) {
        val steps = max(2, ((z1 - z0) * 0.75).toInt())
        for (s in 0..steps) {
            val z = z0 + (z1 - z0) * s / steps
            val radius = r0 + (r1 - r0) * s / steps
            val p = pose.project(tip.x + axis.x * z, tip.y + axis.y * z, tip.z + axis.z * z)
            val depth = p[2]
            val rp = radius * pose.f / depth
            drawDisc(buf, w, h, p[0], p[1], max(rp, 0.35), cr, cg, cb)
        }
    }

    private fun drawDisc(buf: FloatArray, w: Int, h: Int, cx: Double, cy: Double, radius: Double, cr: Int, cg: Int, cb: Int) {
        val x0 = max(0, floor(cx - radius - 1).toInt())
        val x1 = min(w - 1, (cx + radius + 1).toInt() + 1)
        val y0 = max(0, floor(cy - radius - 1).toInt())
        val y1 = min(h - 1, (cy + radius + 1).toInt() + 1)
        for (y in y0..y1) for (x in x0..x1) {
            val d = hypot(x + 0.5 - cx, y + 0.5 - cy)
            val a = (radius + 0.5 - d).coerceIn(0.0, 1.0).toFloat()
            if (a <= 0f) continue
            val i = (y * w + x) * 3
            buf[i] = buf[i] * (1 - a) + cr * a
            buf[i + 1] = buf[i + 1] * (1 - a) + cg * a
            buf[i + 2] = buf[i + 2] * (1 - a) + cb * a
        }
    }

    private fun fillQuad(buf: FloatArray, w: Int, h: Int, a: DoubleArray, b: DoubleArray, c: DoubleArray, d: DoubleArray, cr: Int, cg: Int, cb: Int) {
        val xs = doubleArrayOf(a[0], b[0], c[0], d[0])
        val ys = doubleArrayOf(a[1], b[1], c[1], d[1])
        val x0 = max(0, floor(xs.min() - 1).toInt())
        val x1 = min(w - 1, (xs.max() + 1).toInt() + 1)
        val y0 = max(0, floor(ys.min() - 1).toInt())
        val y1 = min(h - 1, (ys.max() + 1).toInt() + 1)
        // Supersample 3x3 for edge anti-aliasing.
        for (y in y0..y1) for (x in x0..x1) {
            var hits = 0
            for (sy in 0 until 3) for (sx in 0 until 3) {
                val px = x + (sx + 0.5) / 3.0
                val py = y + (sy + 0.5) / 3.0
                if (pointInQuad(px, py, xs, ys)) hits++
            }
            if (hits == 0) continue
            val alpha = hits / 9f
            val i = (y * w + x) * 3
            buf[i] = buf[i] * (1 - alpha) + cr * alpha
            buf[i + 1] = buf[i + 1] * (1 - alpha) + cg * alpha
            buf[i + 2] = buf[i + 2] * (1 - alpha) + cb * alpha
        }
    }

    private fun pointInQuad(px: Double, py: Double, xs: DoubleArray, ys: DoubleArray): Boolean {
        var inside = false
        var j = 3
        for (i in 0 until 4) {
            val yi = ys[i]; val yj = ys[j]
            if (((yi > py) != (yj > py)) && (px < (xs[j] - xs[i]) * (py - yi) / (yj - yi) + xs[i])) inside = !inside
            j = i
        }
        return inside
    }

    private fun boxBlurRgb(buf: FloatArray, w: Int, h: Int, radius: Int) {
        val tmp = FloatArray(buf.size)
        val win = radius * 2 + 1
        for (y in 0 until h) for (c in 0..2) {
            var acc = 0f
            for (k in -radius..radius) acc += buf[(y * w + k.coerceIn(0, w - 1)) * 3 + c]
            for (x in 0 until w) {
                tmp[(y * w + x) * 3 + c] = acc / win
                acc += buf[(y * w + (x + radius + 1).coerceIn(0, w - 1)) * 3 + c] - buf[(y * w + (x - radius).coerceIn(0, w - 1)) * 3 + c]
            }
        }
        for (x in 0 until w) for (c in 0..2) {
            var acc = 0f
            for (k in -radius..radius) acc += tmp[(k.coerceIn(0, h - 1) * w + x) * 3 + c]
            for (y in 0 until h) {
                buf[(y * w + x) * 3 + c] = acc / win
                acc += tmp[((y + radius + 1).coerceIn(0, h - 1) * w + x) * 3 + c] - tmp[((y - radius).coerceIn(0, h - 1) * w + x) * 3 + c]
            }
        }
    }

    /** Downsampled blurred fingerprint of a reference frame, matching [dev.dartlens.core.scanner.CameraShiftDetector]. */
    fun fingerprint(gray: GrayImage, width: Int = 240): ByteArray =
        dev.dartlens.core.scanner.CameraShiftDetector.downscale(gray, width).data.copyOf()
}
