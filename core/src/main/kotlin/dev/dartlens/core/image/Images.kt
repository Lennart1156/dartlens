package dev.dartlens.core.image

import kotlin.math.roundToInt

/** 8-bit greyscale image, row-major, origin top-left. */
class GrayImage(val width: Int, val height: Int, val data: ByteArray) {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive" }
        require(data.size == width * height) { "GrayImage data size mismatch: ${data.size} != ${width * height}" }
    }

    operator fun get(x: Int, y: Int): Int {
        val xx = if (x < 0) 0 else if (x >= width) width - 1 else x
        val yy = if (y < 0) 0 else if (y >= height) height - 1 else y
        return data[yy * width + xx].toInt() and 0xFF
    }

    fun getF(x: Int, y: Int): Float = this[x, y].toFloat()

    fun copy(): GrayImage = GrayImage(width, height, data.copyOf())

    /** Bilinear sample; returns [outside] for points outside the image. */
    fun sampleBilinear(x: Double, y: Double, outside: Double = Double.NaN): Double {
        if (x < 0 || y < 0 || x > width - 1 || y > height - 1) return outside
        val x0 = kotlin.math.floor(x).toInt()
        val y0 = kotlin.math.floor(y).toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val fx = x - x0
        val fy = y - y0
        val v00 = this[x0, y0].toDouble()
        val v10 = this[x1, y0].toDouble()
        val v01 = this[x0, y1].toDouble()
        val v11 = this[x1, y1].toDouble()
        return (v00 * (1 - fx) + v10 * fx) * (1 - fy) + (v01 * (1 - fx) + v11 * fx) * fy
    }
}

/** 8-bit RGB image, 3 bytes per pixel, row-major. */
class RgbImage(val width: Int, val height: Int, val data: ByteArray) {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive" }
        require(data.size == width * height * 3) { "RgbImage data size mismatch" }
    }

    @PublishedApi internal fun idx(x: Int, y: Int): Int {
        val xx = if (x < 0) 0 else if (x >= width) width - 1 else x
        val yy = if (y < 0) 0 else if (y >= height) height - 1 else y
        return (yy * width + xx) * 3
    }

    fun r(x: Int, y: Int): Int = data[idx(x, y)].toInt() and 0xFF
    fun g(x: Int, y: Int): Int = data[idx(x, y) + 1].toInt() and 0xFF
    fun b(x: Int, y: Int): Int = data[idx(x, y) + 2].toInt() and 0xFF

    fun copy(): RgbImage = RgbImage(width, height, data.copyOf())
}

/** One camera frame handed to the scanner pipeline. */
class ScanFrame(
    val gray: GrayImage,
    val rgb: RgbImage? = null,
    val timestampMs: Long = 0L,
    val cameraId: String = "default"
) {
    val width: Int get() = gray.width
    val height: Int get() = gray.height
}

object ImageOps {
    fun rgbToGray(rgb: RgbImage): GrayImage {
        val out = ByteArray(rgb.width * rgb.height)
        val d = rgb.data
        var i = 0
        var o = 0
        val n = out.size
        while (o < n) {
            val r = d[i].toInt() and 0xFF
            val g = d[i + 1].toInt() and 0xFF
            val b = d[i + 2].toInt() and 0xFF
            out[o] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
            i += 3
            o++
        }
        return GrayImage(rgb.width, rgb.height, out)
    }

    /** Rotate clockwise by a multiple of 90 degrees. */
    fun rotateGray(src: GrayImage, degreesCw: Int): GrayImage {
        val deg = ((degreesCw % 360) + 360) % 360
        if (deg == 0) return src
        val w = src.width
        val h = src.height
        if (deg == 180) {
            val out = ByteArray(w * h)
            val s = src.data
            for (i in 0 until w * h) out[i] = s[w * h - 1 - i]
            return GrayImage(w, h, out)
        }
        val nw = h
        val nh = w
        val out = ByteArray(nw * nh)
        val s = src.data
        if (deg == 90) {
            // (x, y) -> (h - 1 - y, x)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val nx = h - 1 - y
                    val ny = x
                    out[ny * nw + nx] = s[y * w + x]
                }
            }
        } else { // 270
            // (x, y) -> (y, w - 1 - x)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val nx = y
                    val ny = w - 1 - x
                    out[ny * nw + nx] = s[y * w + x]
                }
            }
        }
        return GrayImage(nw, nh, out)
    }

    fun rotateRgb(src: RgbImage, degreesCw: Int): RgbImage {
        val deg = ((degreesCw % 360) + 360) % 360
        if (deg == 0) return src
        val w = src.width
        val h = src.height
        if (deg == 180) {
            val out = ByteArray(w * h * 3)
            val s = src.data
            var di = 0
            for (i in w * h - 1 downTo 0) {
                out[di] = s[i * 3]
                out[di + 1] = s[i * 3 + 1]
                out[di + 2] = s[i * 3 + 2]
                di += 3
            }
            return RgbImage(w, h, out)
        }
        val nw = h
        val nh = w
        val out = ByteArray(nw * nh * 3)
        val s = src.data
        for (y in 0 until h) {
            for (x in 0 until w) {
                val nx: Int
                val ny: Int
                if (deg == 90) {
                    nx = h - 1 - y
                    ny = x
                } else {
                    nx = y
                    ny = w - 1 - x
                }
                val si = (y * w + x) * 3
                val di = (ny * nw + nx) * 3
                out[di] = s[si]
                out[di + 1] = s[si + 1]
                out[di + 2] = s[si + 2]
            }
        }
        return RgbImage(nw, nh, out)
    }

    /** Area-average downscale; bilinear upscale. */
    fun resizeGray(src: GrayImage, newW: Int, newH: Int): GrayImage {
        if (newW == src.width && newH == src.height) return src
        val out = ByteArray(newW * newH)
        val sx = src.width.toDouble() / newW
        val sy = src.height.toDouble() / newH
        if (sx >= 1.0 && sy >= 1.0) {
            for (y in 0 until newH) {
                val y0 = (y * sy).toInt()
                val y1 = maxOf(y0 + 1, ((y + 1) * sy).toInt())
                for (x in 0 until newW) {
                    val x0 = (x * sx).toInt()
                    val x1 = maxOf(x0 + 1, ((x + 1) * sx).toInt())
                    var sum = 0
                    var cnt = 0
                    for (yy in y0 until minOf(y1, src.height)) {
                        val row = yy * src.width
                        for (xx in x0 until minOf(x1, src.width)) {
                            sum += src.data[row + xx].toInt() and 0xFF
                            cnt++
                        }
                    }
                    out[y * newW + x] = (sum / maxOf(cnt, 1)).toByte()
                }
            }
        } else {
            for (y in 0 until newH) {
                val fy = (y + 0.5) * sy - 0.5
                for (x in 0 until newW) {
                    val fx = (x + 0.5) * sx - 0.5
                    out[y * newW + x] = src.sampleBilinear(fx.coerceIn(0.0, src.width - 1.0), fy.coerceIn(0.0, src.height - 1.0)).roundToInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return GrayImage(newW, newH, out)
    }

    fun resizeRgb(src: RgbImage, newW: Int, newH: Int): RgbImage {
        if (newW == src.width && newH == src.height) return src
        val out = ByteArray(newW * newH * 3)
        val sx = src.width.toDouble() / newW
        val sy = src.height.toDouble() / newH
        for (y in 0 until newH) {
            val y0 = (y * sy).toInt()
            val y1 = maxOf(y0 + 1, ((y + 1) * sy).toInt())
            for (x in 0 until newW) {
                val x0 = (x * sx).toInt()
                val x1 = maxOf(x0 + 1, ((x + 1) * sx).toInt())
                var sr = 0
                var sg = 0
                var sb = 0
                var cnt = 0
                for (yy in y0 until minOf(y1, src.height)) {
                    for (xx in x0 until minOf(x1, src.width)) {
                        val i = src.idx(xx, yy)
                        sr += src.data[i].toInt() and 0xFF
                        sg += src.data[i + 1].toInt() and 0xFF
                        sb += src.data[i + 2].toInt() and 0xFF
                        cnt++
                    }
                }
                val c = maxOf(cnt, 1)
                val di = (y * newW + x) * 3
                out[di] = (sr / c).toByte()
                out[di + 1] = (sg / c).toByte()
                out[di + 2] = (sb / c).toByte()
            }
        }
        return RgbImage(newW, newH, out)
    }

    /** Separable box blur with the given radius (window 2r+1), edge clamped. */
    fun boxBlurGray(src: GrayImage, radius: Int): GrayImage {
        if (radius <= 0) return src
        val w = src.width
        val h = src.height
        val win = radius * 2 + 1
        val tmp = IntArray(w * h)
        val out = ByteArray(w * h)
        val s = src.data
        for (y in 0 until h) {
            val row = y * w
            var acc = 0
            for (k in -radius..radius) acc += s[row + k.coerceIn(0, w - 1)].toInt() and 0xFF
            for (x in 0 until w) {
                tmp[row + x] = acc / win
                val add = s[row + (x + radius + 1).coerceIn(0, w - 1)].toInt() and 0xFF
                val sub = s[row + (x - radius).coerceIn(0, w - 1)].toInt() and 0xFF
                acc += add - sub
            }
        }
        for (x in 0 until w) {
            var acc = 0
            for (k in -radius..radius) acc += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = (acc / win).coerceIn(0, 255).toByte()
                val add = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                val sub = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                acc += add - sub
            }
        }
        return GrayImage(w, h, out)
    }

    /** Downscale to a target width keeping the aspect ratio. */
    fun scaledToWidth(src: GrayImage, maxWidth: Int): GrayImage {
        if (src.width <= maxWidth) return src
        val nh = maxOf(1, (src.height.toDouble() * maxWidth / src.width).roundToInt())
        return resizeGray(src, maxWidth, nh)
    }

    fun scaledRgbToWidth(src: RgbImage, maxWidth: Int): RgbImage {
        if (src.width <= maxWidth) return src
        val nh = maxOf(1, (src.height.toDouble() * maxWidth / src.width).roundToInt())
        return resizeRgb(src, maxWidth, nh)
    }
}
