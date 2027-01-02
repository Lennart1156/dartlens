package dev.dartlens.core.scanner

import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.geometry.BoardHit
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Homography
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.RgbImage
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Background-subtraction dart detector with geometric tip localisation.
 *
 * Overview of one frame:
 *  1. Global illumination is normalised with a gain/offset fitted on grey-level percentiles, so
 *     exposure and room-light changes do not create false foreground.
 *  2. Foreground = pixels that differ from the clean-board background model after edge-aware
 *     thresholding (board wires get a higher threshold) and optional shadow rejection using
 *     colour ratios.
 *  3. Connected components are described by area, bounding box and PCA line fit. A dart is an
 *     elongated component; the tip is the end of the PCA axis that is thin and closer to the
 *     camera principal point (the flight is wide and displaced away from the optical axis by
 *     parallax). The extreme apex on that end is the dart tip.
 *  4. The tip is mapped to board millimetres with the calibrated homography and scored by
 *     [BoardModel]. Boundary distance, contrast, shape, tip cues and calibration quality give
 *     the detection confidence.
 *  5. Tracks keep their foreground pixels from frame to frame, which gives duplicate-free
 *     multi-dart tracking, occlusion handling and dart removal. Darts that become visible when
 *     another dart is pulled out are reported as "recovered" and are never auto-accepted.
 */
class DartDetector(config: ScanConfig = ScanConfig()) {

    var config: ScanConfig = config
        set(value) {
            field = value
            if (width > 0) recomputeScaledParams()
        }

    private var calibration: CameraCalibration? = null
    private var invHomography: Homography? = null
    private var shiftDetector: CameraShiftDetector? = null
    private var cameraMoved = false
    private var lastCorrelation = 1.0

    private var width = 0
    private var height = 0
    private var bg: FloatArray? = null
    private var bgR: ByteArray? = null
    private var bgG: ByteArray? = null
    private var bgB: ByteArray? = null
    private var bgGrad: FloatArray? = null
    private var frameIndex = 0L
    private var warmupLeft = 0
    private var nextDartId = 1L
    private var sceneStale = false

    private val tracks = ArrayList<Track>()
    private val candidates = ArrayList<Candidate>()
    private val splitCands = ArrayList<SplitCand>()
    private val recentRemovals = ArrayList<RemovalInfo>()

    // Scratch buffers reused by analyzeComp to avoid per-component allocations on the hot path.
    private var scratchT = FloatArray(0)
    private var scratchS = FloatArray(0)
    private var scratchX = IntArray(0)
    private var scratchY = IntArray(0)
    private var scratchA = FloatArray(0)
    private var scratchB = FloatArray(0)

    private var scale = 1.0
    private var vanishX = 0.0
    private var vanishY = 0.0
    private var vanishValid = false
    private var minArea = 70
    private var minLength = 22.0
    private var maxArea = 10_000

    private fun recomputeScaledParams() {
        scale = width / 640.0
        minArea = max(12, (config.minAreaAt640 * scale * scale).toInt())
        minLength = config.minLengthAt640 * scale
        maxArea = (config.maxAreaFraction * width * height).toInt()
    }

    private inner class Track(
        val id: Long,
        var tipX: Double,
        var tipY: Double,
        var flightX: Double,
        var flightY: Double,
        var bboxL: Int,
        var bboxT: Int,
        var bboxR: Int,
        var bboxB: Int,
        var pixels: IntArray,
        var area: Int,
        var lengthPx: Double,
        var aspect: Double,
        var firstSeenMs: Long,
        var lastSeenMs: Long,
        val recovered: Boolean,
        val createdAtFrame: Long,
        var missingFrames: Int = 0,
        var occluded: Boolean = false,
        /** Area of the silhouette when the dart was alone; used to spot a dart lying over it. */
        var baseArea: Int = 0,
        /** True after the silhouette grew well past [baseArea] (another dart lies over it). */
        var overlaid: Boolean = false,
        /** True for a dart that is tracked inside a merged silhouette (see split tracking). */
        var splitMember: Boolean = false,
        var visible: Boolean = true,
        /** Smoothed tip velocity in pixels per frame, used to predict the next position. */
        var vx: Double = 0.0,
        var vy: Double = 0.0,
        /** Number of frames this track has been matched to a visible silhouette. */
        var updates: Int = 0,
        var observation: DartObservation
    )

    private class RemovalInfo(val dartId: Long, val frame: Long, val bboxL: Int, val bboxT: Int, val bboxR: Int, val bboxB: Int, val hidden: Boolean = false)

    private class Comp(val label: Int) {
        var area: Int = 0
        var minX: Int = Int.MAX_VALUE
        var maxX: Int = -1
        var minY: Int = Int.MAX_VALUE
        var maxY: Int = -1
        var sx: Double = 0.0
        var sy: Double = 0.0
        var sxx: Double = 0.0
        var syy: Double = 0.0
        var sxy: Double = 0.0
        var sumDiff: Double = 0.0
        var cx: Double = 0.0
        var cy: Double = 0.0
        var ax: Double = 1.0
        var ay: Double = 0.0
        var length: Double = 0.0
        var widthPx: Double = 0.0
        var aspect: Double = 0.0
        var meanDiff: Double = 0.0
        /** Number of pixels that are darker than the background. */
        var darkerPx: Int = 0
        /** True when the tip direction is known from the position of a merged flight fragment. */
        var hintTipDir: Boolean = false
        var tipDirX: Double = 0.0
        var tipDirY: Double = 0.0
    }

    private class TipEstimate(
        val comp: Comp,
        val tipX: Double,
        val tipY: Double,
        val flightX: Double,
        val flightY: Double,
        val tipCue: Double,
        val margin: Double,
        val hit: BoardHit,
        val boardX: Double,
        val boardY: Double,
        val shapeScore: Double,
        val contrastScore: Double,
        val tipScore: Double,
        val scoreMarginScore: Double
    )

    private class Candidate(
        val comp: Comp,
        val estimate: TipEstimate,
        val recovered: Boolean,
        var hits: Int,
        var firstFrame: Long,
        var lastFrame: Long
    )

    /** One tip of a merged silhouette that is being followed until it confirms as a new dart. */
    private class SplitCand(
        var tipX: Double, var tipY: Double, var flightX: Double, var flightY: Double,
        var hits: Int, var firstFrame: Long, var lastFrame: Long
    )

    private class SplitTip(val tipX: Double, val tipY: Double)

    /** Register the active calibration. A different calibration resets the background and tracks. */
    fun setCalibration(cal: CameraCalibration?) {
        val changed = calibration?.id != cal?.id || calibration?.points != cal?.points || calibration?.createdAtMs != cal?.createdAtMs ||
            calibration?.distortionK1 != cal?.distortionK1 || calibration?.distortionK2 != cal?.distortionK2
        calibration = cal
        shiftDetector = if (cal?.fingerprint != null && cal.fingerprintWidth > 0 && cal.fingerprintHeight > 0) {
            CameraShiftDetector.fromFingerprint(cal.fingerprint, cal.fingerprintWidth, cal.fingerprintHeight)
        } else null
        cameraMoved = false
        lastCorrelation = 1.0
        if (changed) resetState()
    }

    /** Forget the background model and all tracks. Call when the scan starts on a clear board. */
    fun resetState() {
        bg = null
        bgR = null
        bgG = null
        bgB = null
        bgGrad = null
        tracks.clear()
        candidates.clear()
        splitCands.clear()
        recentRemovals.clear()
        frameIndex = 0
        warmupLeft = 0
        sceneStale = false
        nextDartId = 1L
    }

    val isCameraMoved: Boolean get() = cameraMoved
    val backgroundReady: Boolean get() = bg != null

    /** Foreground mask of the last processed frame (for diagnostics and tests only). */
    var lastMask: BooleanArray? = null
        private set
    /** Weak (hysteresis) foreground mask of the last processed frame (diagnostics only). */
    var lastWeak: BooleanArray? = null
        private set
    val calibrationQuality: Double get() = calibration?.quality ?: 0.0

    fun activeDarts(): List<DartObservation> = tracks.map { it.observation }

    fun process(frame: GrayImage, rgb: RgbImage? = null, timestampMs: Long = 0L): ScanFrameResult {
        val startNs = System.nanoTime()
        val events = ArrayList<ScanEvent>()
        val warnings = ArrayList<String>()
        val cal = calibration
        if (cal == null) {
            return ScanFrameResult(
                timestampMs, events, emptyList(), emptyList(), listOf("No calibration. Calibrate the board before scanning."),
                false, 1.0, 0.0, false, false, frame.width, frame.height
            )
        }
        if (frame.width != width || frame.height != height) {
            width = frame.width
            height = frame.height
            recomputeScaledParams()
            resetState()
        }
        invHomography = cal.imageToBoard(width, height)
        val n = width * height
        val gray = frame

        // ---- first frame: capture the clean background ----
        if (bg == null) {
            initBackground(gray, rgb)
            warmupLeft = config.warmupFrames
            frameIndex = 0
            return ScanFrameResult(
                timestampMs, events, emptyList(), emptyList(), listOf("Clean board captured as background"),
                false, lastCorrelation, elapsedMs(startNs), false, true, width, height
            )
        }
        frameIndex++

        // ---- camera movement gate ----
        val sd = shiftDetector
        if (sd != null) {
            val corr = sd.update(gray)
            lastCorrelation = corr
            val hysteresis = if (cameraMoved) config.cameraShiftThreshold + 0.05 else config.cameraShiftThreshold
            val nowMoved = corr < hysteresis
            if (nowMoved && !cameraMoved) {
                cameraMoved = true
                events.add(ScanEvent.CameraMoved(corr, timestampMs))
                warnings.add("Camera moved. Recalibrate before trusting detections.")
            } else if (!nowMoved && cameraMoved) {
                cameraMoved = false
                events.add(ScanEvent.CameraRestored(corr, timestampMs))
            }
        }
        val moved = cameraMoved

        // ---- illumination normalisation (percentile gain/offset) ----
        val cur = FloatArray(n)
        val histCur = IntArray(256)
        val histBg = IntArray(256)
        val bgArr = bg!!
        for (i in 0 until n) {
            histCur[gray.data[i].toInt() and 0xFF]++
            histBg[bgArr[i].toInt().coerceIn(0, 255)]++
        }
        val p10c = percentile(histCur, 0.10)
        val p90c = percentile(histCur, 0.90)
        val p10b = percentile(histBg, 0.10).toDouble()
        val p90b = percentile(histBg, 0.90).toDouble()
        val spanC = max(1.0, (p90c - p10c).toDouble())
        val spanB = (p90b - p10b).coerceAtLeast(1.0)
        val gain = (spanB / spanC).coerceIn(0.65, 1.5)
        val offset = p10b - p10c * gain
        for (i in 0 until n) {
            cur[i] = ((gray.data[i].toInt() and 0xFF) * gain + offset).toFloat().coerceIn(0f, 255f)
        }

        // ---- warm-up: keep learning the clean background ----
        if (warmupLeft > 0) {
            warmupLeft--
            blendBackground(cur, rgb, null, 0.35, emptyList())
            return ScanFrameResult(
                timestampMs, events, activeDarts(), emptyList(), warnings,
                moved, lastCorrelation, elapsedMs(startNs), true, true, width, height
            )
        }

        // ---- foreground mask with hysteresis ----
        // Strong pixels start a dart blob. Weaker pixels (steel tip, thin stem, shadowed barrel) link
        // parts of the same dart together without merging unrelated noise.
        val mask = BooleanArray(n)   // strong pixels
        val weak = BooleanArray(n)   // strong or weak pixels after shadow rejection
        val diffArr = FloatArray(n)
        val darker = BooleanArray(n)
        val bgGradient = bgGrad!!
        val thr = config.diffThreshold
        val weakThr = thr * config.weakThresholdFactor
        val edgeSup = config.edgeSuppression
        val useShadow = config.shadowFilter && rgb != null && bgR != null
        val shadowMax = config.shadowChromaMax
        var sumAbs = 0.0
        for (i in 0 until n) {
            val d = cur[i] - bgArr[i]
            val ad = if (d < 0) -d else d
            diffArr[i] = ad.toFloat()
            if (d < 0f) darker[i] = true
            sumAbs += ad
            val edge = bgGradient[i] * 0.45f
            val edgeAdd = if (edge > edgeSup) edgeSup else edge.toDouble()
            val t = thr + edgeAdd
            val tw = weakThr + edgeAdd * 0.35
            var strongPx = ad > t
            var weakPx = ad > tw
            if (!strongPx && !weakPx && !useShadow) continue
            if (useShadow) {
                val r = rgb!!.data[i * 3].toInt() and 0xFF
                val g = rgb.data[i * 3 + 1].toInt() and 0xFF
                val b = rgb.data[i * 3 + 2].toInt() and 0xFF
                val bgr = bgR!![i].toInt() and 0xFF
                val bgg = bgG!![i].toInt() and 0xFF
                val bgb = bgB!![i].toInt() and 0xFF
                val s = r + g + b
                val bs = bgr + bgg + bgb
                // Cast shadow: a darker pixel with the same normalised colour (hue and saturation).
                // Normalised chroma is brightness independent, so it also works on dark red beds
                // where channel ratios are dominated by sensor noise.
                // A shadow only darkens: a pixel that is brighter than its background (for example a
                // silver barrel over a black bed) is never a shadow, even when both are neutral grey.
                if (d < 0f && g > 16 && bgg > 26 && ad < 170.0 && bs > 80) {
                    val cd = abs(r.toDouble() / s - bgr.toDouble() / bs) + abs(g.toDouble() / s - bgg.toDouble() / bs) + abs(b.toDouble() / s - bgb.toDouble() / bs)
                    if (cd < shadowMax) continue
                }
                // Colour anomaly: a colour that differs strongly from the background colour at this
                // pixel is an object even when the grey-level difference is small. Example: a brass
                // barrel over the anti-aliased edge between a dark ring and a white number mark has
                // nearly the same grey value as the averaged background there, but not the same hue.
                if (!strongPx && s > 120 && bs > 120) {
                    val cd = abs(r.toDouble() / s - bgr.toDouble() / bs) + abs(g.toDouble() / s - bgg.toDouble() / bs) + abs(b.toDouble() / s - bgb.toDouble() / bs)
                    if (cd > config.chromaForegroundThreshold) { strongPx = true; weakPx = true }
                }
            }
            if (!weakPx) continue
            weak[i] = true
            if (strongPx) mask[i] = true
        }
        val meanAbs = sumAbs / n
        // Weak pixels only link to a dart when they are close to strong pixels. This keeps faint
        // shadows and noise that touch a dart from being absorbed into its silhouette.
        val support = BooleanArray(n)
        val linkRadius = 2
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (!mask[row + x]) continue
                val y0 = maxOf(0, y - linkRadius); val y1 = minOf(height - 1, y + linkRadius)
                val x0 = maxOf(0, x - linkRadius); val x1 = minOf(width - 1, x + linkRadius)
                for (yy in y0..y1) {
                    val r2 = yy * width
                    for (xx in x0..x1) {
                        val q = r2 + xx
                        if (weak[q]) support[q] = true
                    }
                }
            }
        }
        lastMask = mask
        lastWeak = support

        // ---- scene change handling ----
        if (meanAbs > config.illuminationTolerance) {
            if (tracks.isEmpty() && !moved) {
                initBackground(gray, rgb)
                candidates.clear()
                sceneStale = false
                val msg = "Lighting or scene changed: background re-captured"
                events.add(ScanEvent.BackgroundReset(msg, timestampMs))
                warnings.add(msg)
                warmupLeft = 1
                return ScanFrameResult(
                    timestampMs, events, emptyList(), emptyList(), warnings, moved, lastCorrelation,
                    elapsedMs(startNs), false, true, width, height
                )
            } else {
                sceneStale = true
                warnings.add("Large scene change while darts are on the board")
            }
        } else if (sceneStale && tracks.isEmpty()) {
            initBackground(gray, rgb)
            candidates.clear()
            sceneStale = false
            val msg = "Board clear: background re-captured"
            events.add(ScanEvent.BackgroundReset(msg, timestampMs))
            warnings.add(msg)
            return ScanFrameResult(
                timestampMs, events, emptyList(), emptyList(), warnings, moved, lastCorrelation,
                elapsedMs(startNs), false, true, width, height
            )
        }

        // ---- connected components ----
        val labels = IntArray(n)
        val rawComps = findComponents(mask, support, labels, diffArr, darker)
        for (c in rawComps) finalizeComp(c)
        updateVanishingPoint(cal, width, height)
        val comps = mergeFragments(rawComps, labels, diffArr, darker)
        val compByLabel = HashMap<Int, Comp>(comps.size * 2)
        for (c in comps) compByLabel[c.label] = c

        // ---- match tracks against foreground ----
        val owners = HashMap<Int, ArrayList<Track>>()
        val labelCounts = HashMap<Int, Int>()
        val removedThisFrame = ArrayList<RemovalInfo>()
        val trackIt = tracks.iterator()
        while (trackIt.hasNext()) {
            val tr = trackIt.next()
            labelCounts.clear()
            var fgCount = 0
            val pix = tr.pixels
            for (p in pix) {
                val l = labels[p]
                if (l > 0) {
                    fgCount++
                    labelCounts[l] = (labelCounts[l] ?: 0) + 1
                }
            }
            val fgFrac = if (pix.isEmpty()) 0.0 else fgCount.toDouble() / pix.size
            var dominant = 0
            var dominantCount = 0
            for ((l, c) in labelCounts) if (c > dominantCount) { dominantCount = c; dominant = l }
            val dominantComp = compByLabel[dominant]
            val matched = fgFrac >= 0.25 && dominantComp != null && dominantComp.area <= maxArea * 3
            if (matched) {
                // missingFrames is reset only where the track is actually updated below, so a
                // dart that stays inside a merged silhouette without its own tip still counts up.
                owners.getOrPut(dominant) { ArrayList() }.add(tr)
            } else {
                val alt = findAlternateOwner(tr, comps, owners, labels, cur, bgArr, invHomography)
                if (alt != null) {
                    // The silhouette changed (blur, flicker, shadow) but a compatible dart is still
                    // at the predicted position: keep the same track instead of dropping it.
                    owners.getOrPut(alt.label) { ArrayList() }.add(tr)
                } else {
                // Hidden behind another dart or a large moving object? Do not count it as removed then.
                val covering = comps.any { c ->
                    c.area >= minArea && bboxOverlapFraction(tr.bboxL, tr.bboxT, tr.bboxR, tr.bboxB, c.minX, c.minY, c.maxX, c.maxY) > 0.45
                }
                // A component that overlaps this track's old box only means the dart is hidden if
                // foreground actually covers the tip. If the spot around the tip is background the
                // dart was pulled out and the overlapping pixels belong to other darts.
                var tipCovered = false
                if (covering) tipCovered = foregroundFractionAt(labels, tr.tipX, tr.tipY) >= 0.25
                if (covering && tipCovered) {
                    tr.occluded = true
                    tr.visible = false
                    tr.missingFrames = 0
                    tr.observation = withOcclusion(tr.observation, 0.85).copy(visible = false, lastSeenMs = timestampMs)
                } else {
                    tr.occluded = false
                    tr.missingFrames++
                    if (tr.missingFrames >= config.removeFrames) {
                        // Only a dart that was covered by another dart can be recovered later.
                        // A dart that was simply pulled out leaves an empty spot: a new dart there
                        // is a new throw, not a recovered one.
                        val info = RemovalInfo(tr.id, frameIndex, tr.bboxL, tr.bboxT, tr.bboxR, tr.bboxB, hidden = tr.overlaid)
                        removedThisFrame.add(info)
                        recentRemovals.add(info)
                        events.add(ScanEvent.DartRemoved(tr.id, timestampMs))
                        trackIt.remove()
                    } else {
                        tr.visible = false
                        tr.observation = tr.observation.copy(visible = false)
                    }
                }
                }
            }
        }
        recentRemovals.removeAll { frameIndex - it.frame > 10 }
        @Suppress("UNUSED_VARIABLE") val unusedRemoved = removedThisFrame

        // ---- update matched tracks ----
        val revealed = ArrayList<Pair<Comp, TipEstimate>>()
        for ((label, ownerList) in owners) {
            val comp = compByLabel[label] ?: continue
            val merged = ownerList.size > 1 || comp.area > maxArea
            // Several darts can share one silhouette (a new dart lands on top of a dart that is
            // already on the board). When the silhouette is merged, or a single dart's silhouette
            // grew clearly larger than the dart itself, split it into its individual tips.
            val grown = ownerList.size == 1 && comp.area > ownerList[0].baseArea * 1.20 + 25
            if (!moved && !sceneStale && (merged || grown) && comp.area >= minArea * 2 && comp.area <= maxArea * 3) {
                val tips = findRadialTips(comp, labels, cur, bgArr)
                if (debugLog) println("DBG_TRACK_SPLIT f=$frameIndex comp=${comp.label} owners=${ownerList.map { it.id }} tips=${tips.size}::${tips.map { "%.1f,%.1f".format(it.tipX, it.tipY) }}")
                if (tips.size >= 2) {
                    val used = BooleanArray(tips.size)
                    val removedFromSplit = ArrayList<Track>()
                    for (tr in ownerList) {
                        tr.lastSeenMs = timestampMs
                        var best = -1
                        var bestD = Double.MAX_VALUE
                        val predX = tr.tipX + tr.vx.coerceIn(-3.0 * scale, 3.0 * scale)
                        val predY = tr.tipY + tr.vy.coerceIn(-3.0 * scale, 3.0 * scale)
                        for (i in tips.indices) {
                            if (used[i]) continue
                            val d = hypot(tips[i].tipX - predX, tips[i].tipY - predY)
                            if (d < bestD) { bestD = d; best = i }
                        }
                        if (debugLog) println("DBG_TRACK_SPLIT f=$frameIndex id=${tr.id} best=$best bestD=${"%.1f".format(bestD)} fg=${"%.2f".format(foregroundFractionAt(labels, tr.tipX, tr.tipY))} tip=(${"%.1f".format(tr.tipX)},${"%.1f".format(tr.tipY)})")
                        if (best >= 0 && bestD <= 14.0 * scale) {
                            used[best] = true
                            tr.missingFrames = 0
                            updateTrackFromSplit(tr, tips[best], comp, labels, invHomography, timestampMs, smooth = true)
                        } else if (foregroundFractionAt(labels, tr.tipX, tr.tipY) < 0.08) {
                            // The merged silhouette has no tip for this dart any more and the board
                            // at its old tip is empty: the dart was pulled out of the cluster. A
                            // dart that is only hidden inside the cluster still has foreground on
                            // its tip (around 0.15 of the tip disc in synthetic tests).
                            tr.occluded = false
                            tr.missingFrames++
                            if (tr.missingFrames >= config.removeFrames) {
                                val info = RemovalInfo(tr.id, frameIndex, tr.bboxL, tr.bboxT, tr.bboxR, tr.bboxB, hidden = false)
                                removedThisFrame.add(info)
                                recentRemovals.add(info)
                                events.add(ScanEvent.DartRemoved(tr.id, timestampMs))
                                removedFromSplit.add(tr)
                            } else {
                                tr.visible = false
                                tr.observation = tr.observation.copy(visible = false, lastSeenMs = timestampMs)
                            }
                        } else {
                            tr.missingFrames = 0
                            tr.occluded = true
                            tr.visible = true
                            tr.observation = withOcclusion(tr.observation.copy(lastSeenMs = timestampMs), 0.80)
                        }
                    }
                    if (removedFromSplit.isNotEmpty()) tracks.removeAll(removedFromSplit.toSet())
                    for (i in tips.indices) {
                        if (used[i]) continue
                        val t = tips[i]
                        // Notches in the barrel corridor of a dart already on the board are part of
                        // that dart and must not become darts.
                        if (tracks.any { insideCorridor(it.tipX, it.tipY, t.tipX, t.tipY) }) continue
                        val est = makeSplitEstimate(comp, t.tipX, t.tipY, comp.length * 0.85, invHomography) ?: continue
                        val existing = splitCands.firstOrNull {
                            frameIndex - it.lastFrame <= 1 && hypot(it.tipX - est.tipX, it.tipY - est.tipY) <= config.maxTipDriftPxAt640 * scale
                        }
                        if (existing != null) {
                            existing.hits++
                            existing.lastFrame = frameIndex
                            existing.tipX = 0.6 * est.tipX + 0.4 * existing.tipX
                            existing.tipY = 0.6 * est.tipY + 0.4 * existing.tipY
                            existing.flightX = est.flightX; existing.flightY = est.flightY
                        } else {
                            splitCands.add(SplitCand(est.tipX, est.tipY, est.flightX, est.flightY, 1, frameIndex, frameIndex))
                        }
                    }
                    continue
                }
            }
            for (tr in ownerList) {
                tr.lastSeenMs = timestampMs
                tr.missingFrames = 0
                if (merged) {
                    tr.occluded = true
                    tr.visible = true
                    tr.observation = withOcclusion(tr.observation.copy(lastSeenMs = timestampMs), 0.80)
                    continue
                }
                val tip = analyzeComp(comp, labels, cur, bgArr, invHomography)
                if (tip == null) {
                    tr.occluded = true
                    tr.visible = true
                    continue
                }
                if (tr.baseArea <= 0) tr.baseArea = comp.area
                if (comp.area > tr.baseArea * 1.10 + 20) tr.overlaid = true
                if (!tr.splitMember && (tr.overlaid || tr.occluded) && !moved &&
                    (comp.area < 0.72 * tr.baseArea || (tr.overlaid && comp.area <= tr.baseArea * 1.04 + 10))) {
                    // The silhouette grew after another dart landed over this one and has now
                    // shrunk back: the covering dart has been pulled out and the remaining pixels
                    // are a dart that was hidden before. The old dart is reported as removed, the
                    // revealed dart as a new recovered dart (never auto-accepted).
                    val info = RemovalInfo(tr.id, frameIndex, tr.bboxL, tr.bboxT, tr.bboxR, tr.bboxB, hidden = true)
                    recentRemovals.add(info)
                    events.add(ScanEvent.DartRemoved(tr.id, timestampMs))
                    trackIt.remove()
                    revealed.add(comp to tip)
                    continue
                }
                val prevTipX = tr.tipX
                val prevTipY = tr.tipY
                // Adaptive smoothing: a new dart settles quickly on its tip, then the weight of a
                // single frame drops so sensor noise and mask flicker do not move a resting dart.
                val w = if (tr.updates < 2) 0.60 else 0.18 + 0.10 * ramp(tip.margin, 0.0, 0.45)
                var newTipX = w * tip.tipX + (1.0 - w) * prevTipX
                var newTipY = w * tip.tipY + (1.0 - w) * prevTipY
                val jumpX = newTipX - prevTipX
                val jumpY = newTipY - prevTipY
                val jump = hypot(jumpX, jumpY)
                val maxJump = 5.0 * scale
                if (jump > maxJump) {
                    val f = maxJump / jump
                    newTipX = prevTipX + jumpX * f
                    newTipY = prevTipY + jumpY * f
                }
                val maxV = 2.5 * scale
                tr.vx = 0.5 * tr.vx + 0.5 * ((newTipX - prevTipX).coerceIn(-maxV, maxV))
                tr.vy = 0.5 * tr.vy + 0.5 * ((newTipY - prevTipY).coerceIn(-maxV, maxV))
                tr.updates++
                tr.tipX = newTipX
                tr.tipY = newTipY
                tr.flightX = tip.flightX
                tr.flightY = tip.flightY
                tr.bboxL = comp.minX; tr.bboxT = comp.minY; tr.bboxR = comp.maxX; tr.bboxB = comp.maxY
                tr.area = comp.area
                if (tr.splitMember) tr.baseArea = comp.area
                tr.lengthPx = comp.length
                tr.aspect = comp.aspect
                tr.pixels = extractPixels(comp, labels, mask)
                var occl = 1.0
                var occludedByOther = false
                for (other in tracks) {
                    if (other.id == tr.id || !other.visible) continue
                    if (pointNearBox(tr.tipX, tr.tipY, other.bboxL, other.bboxT, other.bboxR, other.bboxB, 4)) {
                        occl = 0.62
                        occludedByOther = true
                        break
                    }
                }
                // A sudden large growth means another dart overlaps this component.
                if (comp.area > tr.observation.areaPx * 1.6 + 40) occl = minOf(occl, 0.85)
                tr.occluded = occludedByOther
                tr.visible = true
                tr.observation = buildObservation(
                    tr, newTipX, newTipY, tip.flightX, tip.flightY, comp, tip, occl,
                    createdAtMs = tr.observation.createdAtMs, persistence = 1.0, timestampMs = timestampMs
                )
            }
        }

        // ---- confirm split candidates (tips found inside a merged silhouette) ----
        splitCands.removeAll { frameIndex - it.lastFrame >= 2 }
        if (!moved && !sceneStale) {
            val confirmedSplits = splitCands.filter { it.hits >= config.confirmFrames && it.lastFrame == frameIndex }
            for (sc in confirmedSplits) {
                splitCands.remove(sc)
                if (tracks.any { insideCorridor(it.tipX, it.tipY, sc.tipX, sc.tipY) }) continue
                val comp = owners.entries.firstOrNull { e -> compByLabel[e.key]?.let { c -> pointNearBox(sc.tipX, sc.tipY, c.minX, c.minY, c.maxX, c.maxY, 4) } == true }?.let { compByLabel[it.key] } ?: continue
                val est = makeSplitEstimate(comp, sc.tipX, sc.tipY, comp.length * 0.85, invHomography) ?: continue
                val id = nextDartId++
                val pixels = corridorPixels(comp, labels, est.tipX, est.tipY)
                val tempTrack = Track(
                    id = id, tipX = est.tipX, tipY = est.tipY, flightX = est.flightX, flightY = est.flightY,
                    bboxL = comp.minX, bboxT = comp.minY, bboxR = comp.maxX, bboxB = comp.maxY,
                    pixels = pixels, area = comp.area, lengthPx = comp.length, aspect = comp.aspect,
                    firstSeenMs = timestampMs, lastSeenMs = timestampMs, recovered = false,
                    createdAtFrame = frameIndex, observation = dummyObservation(id, width, height)
                )
                tempTrack.splitMember = true
                val obs = buildObservation(
                    tempTrack, est.tipX, est.tipY, est.flightX, est.flightY, comp, est, 0.82,
                    createdAtMs = timestampMs, persistence = 1.0, timestampMs = timestampMs
                ).copy(occluded = true, visible = true)
                tempTrack.observation = obs
                tempTrack.occluded = true
                tempTrack.baseArea = comp.area
                tracks.add(tempTrack)
                events.add(ScanEvent.DartLanded(obs, timestampMs))
            }
        }

        // ---- revealed darts: were hidden behind a dart that has just been pulled out ----
        for ((comp, est) in revealed) {
            val id = nextDartId++
            val pixels = extractPixels(comp, labels, mask)
            val tempTrack = Track(
                id = id, tipX = est.tipX, tipY = est.tipY, flightX = est.flightX, flightY = est.flightY,
                bboxL = comp.minX, bboxT = comp.minY, bboxR = comp.maxX, bboxB = comp.maxY,
                pixels = pixels, area = comp.area, lengthPx = comp.length, aspect = comp.aspect,
                firstSeenMs = timestampMs, lastSeenMs = timestampMs, recovered = true,
                createdAtFrame = frameIndex, observation = dummyObservation(id, width, height)
            )
            val obs = buildObservation(
                tempTrack, est.tipX, est.tipY, est.flightX, est.flightY, comp, est, 0.9,
                createdAtMs = timestampMs, persistence = 1.0, timestampMs = timestampMs
            ).copy(occluded = false, visible = true)
            tempTrack.observation = obs
            tempTrack.baseArea = comp.area
            tracks.add(tempTrack)
            events.add(ScanEvent.DartLanded(obs, timestampMs))
        }

        // ---- unmatched components -> candidates ----
        val unmatched = comps.filter { c ->
            c.area in minArea..maxArea && c.aspect >= config.minAspect && c.length >= minLength &&
                c.meanDiff >= config.diffThreshold * 0.9 && !owners.containsKey(c.label) &&
                // A soft cast shadow that slipped through the per-pixel filter is uniformly darker
                // than the background and has low contrast; a real dart has bright parts too.
                !(c.darkerPx >= 0.93 * c.area && c.meanDiff < 65.0 && c.area < 0.25 * maxArea)
        }
        val replacements = ArrayList<Pair<Candidate, Candidate>>()
        for (cand in candidates) {
            var bestComp: Comp? = null
            var bestEst: TipEstimate? = null
            var bestDist = Double.MAX_VALUE
            for (c in unmatched) {
                if (c.label == cand.comp.label) {
                    // Same raster label is not an identity, but a very close match is cheap to accept below.
                }
                val dist = hypot(c.cx - cand.comp.cx, c.cy - cand.comp.cy)
                val tol = max(14.0 * scale, 0.35 * max(1.0, cand.comp.length))
                if (dist > tol) continue
                val dot = abs(c.ax * cand.comp.ax + c.ay * cand.comp.ay)
                if (dot < 0.45) continue
                val est = analyzeComp(c, labels, cur, bgArr, invHomography) ?: continue
                if (dist < bestDist) {
                    bestDist = dist
                    bestComp = c
                    bestEst = est
                }
            }
            if (bestComp != null && bestEst != null && !moved) {
                // Temporal stability: a real dart stays where it is. If the estimated tip moved more
                // than the tolerance the match is rejected so a moving hand, sleeve or shadow has to
                // hold still for the full confirmation window before it can become a dart.
                val drift = hypot(bestEst.tipX - cand.estimate.tipX, bestEst.tipY - cand.estimate.tipY)
                val maxDrift = config.maxTipDriftPxAt640 * scale
                if (maxDrift <= 0.0 || drift <= maxDrift) {
                    replacements.add(cand to Candidate(bestComp, bestEst, cand.recovered, cand.hits + 1, cand.firstFrame, frameIndex))
                }
            }
        }
        for ((old, new) in replacements) {
            val idx = candidates.indexOf(old)
            if (idx >= 0) candidates[idx] = new
        }
        candidates.removeAll { frameIndex - it.lastFrame >= 2 }

        val claimed = HashSet<Int>()
        val toConfirm = candidates.filter { it.hits >= config.confirmFrames && it.lastFrame == frameIndex }
        for (cand in toConfirm) {
            val comp = cand.comp
            if (claimed.contains(comp.label)) continue
            claimed.add(comp.label)
            candidates.remove(cand)
            val est = cand.estimate
            // A second candidate next to a dart that is already on the board is a fragment of that
            // dart (the silhouette changed shape when a shaft or flight became visible), not a new
            // dart. A soft shadow notch is caught by the corridor test; a real dart in a nearby bed
            // has its own tip beside that corridor and its silhouette is not mostly inside the old box.
            if (!cand.recovered && tracks.any {
                    insideCorridor(it.tipX, it.tipY, est.tipX, est.tipY) ||
                        bboxOverlapFraction(comp.minX, comp.minY, comp.maxX, comp.maxY, it.bboxL, it.bboxT, it.bboxR, it.bboxB) > 0.55
                }) continue
            val id = nextDartId++
            val pixels = extractPixels(comp, labels, mask)
            val tempTrack = Track(
                id = id, tipX = est.tipX, tipY = est.tipY, flightX = est.flightX, flightY = est.flightY,
                bboxL = comp.minX, bboxT = comp.minY, bboxR = comp.maxX, bboxB = comp.maxY,
                pixels = pixels, area = comp.area, lengthPx = comp.length, aspect = comp.aspect,
                firstSeenMs = timestampMs, lastSeenMs = timestampMs, recovered = cand.recovered,
                createdAtFrame = frameIndex, observation = dummyObservation(id, width, height)
            )
            var occl = 1.0
            var occludedByOther = false
            for (other in tracks) {
                if (pointNearBox(est.tipX, est.tipY, other.bboxL, other.bboxT, other.bboxR, other.bboxB, 4)) {
                    occl = 0.62
                    occludedByOther = true
                    break
                }
            }
            val obs = buildObservation(
                tempTrack, est.tipX, est.tipY, est.flightX, est.flightY, comp, est, occl,
                createdAtMs = timestampMs, persistence = 1.0, timestampMs = timestampMs
            ).copy(occluded = occludedByOther, visible = true)
            tempTrack.observation = obs
            tempTrack.occluded = occludedByOther
            tempTrack.baseArea = comp.area
            tracks.add(tempTrack)
            events.add(ScanEvent.DartLanded(obs, timestampMs))
        }
        if (!moved && !sceneStale) {
            for (c in unmatched) {
                if (claimed.contains(c.label)) continue
                val dup = candidates.any {
                    it.lastFrame == frameIndex && (hypot(it.comp.cx - c.cx, it.comp.cy - c.cy) <= max(14.0 * scale, 0.35 * max(1.0, it.comp.length)))
                }
                if (dup) continue
                val est = analyzeComp(c, labels, cur, bgArr, invHomography) ?: continue
                val recovered = isRecovered(est, c)
                candidates.add(Candidate(c, est, recovered, hits = 1, firstFrame = frameIndex, lastFrame = frameIndex))
            }
        }

        // ---- adaptive background update (never inside active dart boxes) ----
        if (config.adaptiveBackground && !moved) {
            // Keep a wide margin around every dart: its soft cast shadow lies outside the
            // silhouette, is not part of the foreground mask, and would otherwise be learned into
            // the background. When the dart is pulled out, the learned shadow would then show up
            // as a false dart.
            val boxes = tracks.map {
                val m = (0.8 * maxOf(it.bboxR - it.bboxL, it.bboxB - it.bboxT)).toInt() + 10
                intArrayOf(it.bboxL - m, it.bboxT - m, it.bboxR + m, it.bboxB + m)
            }
            blendBackground(cur, rgb, weak, config.backgroundAlpha, boxes)
        }

        val pendingOut = candidates.map { cand ->
            val e = cand.estimate
            PendingCandidate(
                tipImageX = e.tipX, tipImageY = e.tipY, tipNormX = e.tipX / width, tipNormY = e.tipY / height,
                boardXmm = e.boardX, boardYmm = e.boardY, segment = e.hit.segment,
                confidence = estimateConfidence(e, cand.hits, 1.0).final,
                hits = cand.hits, recovered = cand.recovered
            )
        }
        return ScanFrameResult(
            timestampMs = timestampMs,
            events = events,
            activeDarts = activeDarts(),
            pending = pendingOut,
            warnings = warnings,
            cameraMoved = moved,
            cameraCorrelation = lastCorrelation,
            processingMs = elapsedMs(startNs),
            backgroundReady = true,
            calibrationAvailable = true,
            frameWidth = width,
            frameHeight = height
        )
    }

    private fun initBackground(gray: GrayImage, rgb: RgbImage?) {
        val n = width * height
        val b = FloatArray(n)
        for (i in 0 until n) b[i] = (gray.data[i].toInt() and 0xFF).toFloat()
        bg = b
        if (rgb != null) {
            bgR = ByteArray(n)
            bgG = ByteArray(n)
            bgB = ByteArray(n)
            for (i in 0 until n) {
                bgR!![i] = rgb.data[i * 3]
                bgG!![i] = rgb.data[i * 3 + 1]
                bgB!![i] = rgb.data[i * 3 + 2]
            }
        } else {
            bgR = null; bgG = null; bgB = null
        }
        val g = FloatArray(n)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val xm = if (x > 0) x - 1 else 0
                val xp = if (x < width - 1) x + 1 else width - 1
                val ym = if (y > 0) y - 1 else 0
                val yp = if (y < height - 1) y + 1 else height - 1
                val gx = b[y * width + xp] - b[y * width + xm]
                val gy = b[yp * width + x] - b[ym * width + x]
                g[y * width + x] = sqrt((gx * gx + gy * gy).toDouble()).toFloat()
            }
        }
        bgGrad = g
        sceneStale = false
    }

    private fun blendBackground(cur: FloatArray, rgb: RgbImage?, mask: BooleanArray?, alpha: Double, boxes: List<IntArray>) {
        val b = bg ?: return
        val n = width * height
        val a = alpha.toFloat()
        for (i in 0 until n) {
            if (mask != null && mask[i]) continue
            val x = i % width
            val y = i / width
            var skip = false
            for (box in boxes) {
                if (x >= box[0] && x <= box[2] && y >= box[1] && y <= box[3]) { skip = true; break }
            }
            if (skip) continue
            b[i] += a * (cur[i] - b[i])
            if (rgb != null && bgR != null) {
                val r = rgb.data[i * 3].toInt() and 0xFF
                val g = rgb.data[i * 3 + 1].toInt() and 0xFF
                val bl = rgb.data[i * 3 + 2].toInt() and 0xFF
                bgR!![i] = ((bgR!![i].toInt() and 0xFF) + a * (r - (bgR!![i].toInt() and 0xFF))).toInt().coerceIn(0, 255).toByte()
                bgG!![i] = ((bgG!![i].toInt() and 0xFF) + a * (g - (bgG!![i].toInt() and 0xFF))).toInt().coerceIn(0, 255).toByte()
                bgB!![i] = ((bgB!![i].toInt() and 0xFF) + a * (bl - (bgB!![i].toInt() and 0xFF))).toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    private fun percentile(hist: IntArray, frac: Double): Int {
        var total = 0
        for (v in hist) total += v
        if (total == 0) return 0
        val target = frac * total
        var acc = 0.0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return 255
    }

    /**
     * Connected components over [weak] pixels, keeping only blobs that contain enough [strong] pixels.
     * Labels are written into [labels]: > 0 component id, -1 discarded weak blob, 0 background.
     */
    private fun findComponents(strong: BooleanArray, weak: BooleanArray, labels: IntArray, diff: FloatArray, darker: BooleanArray): List<Comp> {
        val n = width * height
        val w = width
        val h = height
        val comps = ArrayList<Comp>()
        val stack = IntArray(n)
        val pixels = IntArray(n)
        val minStrong = max(4, minArea / 8)
        var nextLabel = 0
        for (start in 0 until n) {
            if (!weak[start] || labels[start] != 0) continue
            var sp = 0
            var pc = 0
            var strongCount = 0
            stack[sp++] = start
            labels[start] = -2
            while (sp > 0) {
                val p = stack[--sp]
                pixels[pc++] = p
                if (strong[p]) strongCount++
                val x = p % w
                val y = p / w
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val q = ny * w + nx
                        if (weak[q] && labels[q] == 0) {
                            labels[q] = -2
                            stack[sp++] = q
                        }
                    }
                }
            }
            if (strongCount < minStrong) {
                for (k in 0 until pc) labels[pixels[k]] = -1
                continue
            }
            nextLabel++
            val c = Comp(nextLabel)
            for (k in 0 until pc) {
                val p = pixels[k]
                labels[p] = nextLabel
                val x = p % w
                val y = p / w
                c.area++
                if (x < c.minX) c.minX = x
                if (x > c.maxX) c.maxX = x
                if (y < c.minY) c.minY = y
                if (y > c.maxY) c.maxY = y
                c.sx += x; c.sy += y
                c.sxx += x.toDouble() * x; c.syy += y.toDouble() * y; c.sxy += x.toDouble() * y
                c.sumDiff += diff[p].toDouble()
                if (darker[p]) c.darkerPx++
            }
            comps.add(c)
        }
        return comps
    }

    /**
     * Joins collinear fragments that belong to the same dart. A thin dark shaft can vanish against
     * a dark bed or a wire, so the barrel, the shaft and the flight often arrive as separate blobs.
     * Fragments are merged when their axes agree, their centres lie on one line and the gap between
     * their ends is small compared with their length. The merged component is rebuilt from pixels.
     */
    private fun mergeFragments(raw: List<Comp>, labels: IntArray, diff: FloatArray, darker: BooleanArray): List<Comp> {
        if (raw.size < 2) return raw
        val minFragArea = max(6, minArea / 5)
        fun isRod(c: Comp): Boolean = c.aspect >= 2.8 && c.widthPx <= 9.0 * scale
        // A flight seen at an angle can be almost as wide as it is long, so fragments are not
        // filtered by aspect; sameDart() rejects pairs that do not line up.
        val frags = raw.filter { it.area >= minFragArea && it.length >= 6.0 * scale }
        if (debugLog) {
            for (c in raw) println("DBG_COMP label=${c.label} area=${c.area} bbox=${c.minX},${c.minY}-${c.maxX},${c.maxY} c=${c.cx},${c.cy} ax=${c.ax},${c.ay} len=${c.length} w=${c.widthPx} asp=${c.aspect} md=${c.meanDiff}")
            println("DBG_FRAGS ${frags.map { it.label }}")
        }
        if (frags.size < 2) return raw
        val parent = IntArray(frags.size) { it }
        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }
            return r
        }
        fun union(a: Int, b: Int) {
            val ra = find(a); val rb = find(b)
            if (ra != rb) parent[maxOf(ra, rb)] = minOf(ra, rb)
        }
        fun sameDart(a0: Comp, b0: Comp): Boolean {
            // Use the more elongated blob as the reference axis: a flight trapezoid alone has a
            // skewed principal axis (it runs along the wide wing), a barrel or shaft does not.
            val ra = isRod(a0); val rb = isRod(b0)
            val a: Comp; val b: Comp
            when {
                ra && !rb -> { a = a0; b = b0 }
                rb && !ra -> { a = b0; b = a0 }
                a0.aspect >= b0.aspect -> { a = a0; b = b0 }
                else -> { a = b0; b = a0 }
            }
            val dot = abs(a.ax * b.ax + a.ay * b.ay)
            val bRod = isRod(b)
            // A rod-like partner (barrel or shaft fragment) must run in the same direction. A flight
            // has no reliable axis, so only its position relative to the rod matters.
            if (bRod && dot < 0.80) return false
            val dx = b.cx - a.cx
            val dy = b.cy - a.cy
            val along = dx * a.ax + dy * a.ay
            val side = abs(dx * (-a.ay) + dy * a.ax)
            // A flight seen edge-on looks like a rod, but its principal axis runs along the wing
            // and can be offset from the shaft. Give a rod-like partner part of its width as side
            // tolerance so a barrel fragment and an edge-on flight fragment still merge.
            val sideTol = 0.20 * a.widthPx + 2.2 * scale + 0.05 * (a.length + b.length) +
                (if (!bRod) 0.5 * b.widthPx else 0.35 * b.widthPx)
            if (side > sideTol) return false
            val halfA = 0.5 * a.length
            val cosB = if (!bRod) 0.85 else dot
            val halfB = 0.5 * b.length * cosB
            val gap = abs(along) - halfA - halfB
            val minLen = minOf(a.length, b.length)
            // A flight is wide, so the distance from the end of the rod to the visible flight pixels
            // is larger than the rod's own length; allow a generous gap for non-rod partners.
            val maxGap = if (!bRod) 0.75 * a.length + 0.60 * b.length + 6.0 * scale else 0.55 * minLen + 6.0 * scale
            if (gap > maxGap) return false
            if (gap < -0.70 * minLen) return false
            return true
        }
        for (i in frags.indices) for (j in i + 1 until frags.size) {
            val ok = sameDart(frags[i], frags[j])
            if (debugLog) println("DBG_PAIR ${frags[i].label}-${frags[j].label} -> $ok")
            if (ok) union(i, j)
        }
        if (debugLog) println("DBG_GROUPS ${groups_of(frags, parent)}")
        val groups = HashMap<Int, ArrayList<Comp>>()
        for (i in frags.indices) groups.getOrPut(find(i)) { ArrayList() }.add(frags[i])
        val mergedMembers = HashSet<Int>()
        val merged = ArrayList<Comp>()
        var nextLabel = (raw.maxOfOrNull { it.label } ?: 0) + 1
        for (group in groups.values) {
            if (group.size < 2) continue
            val memberLabels = HashSet<Int>()
            for (g in group) { memberLabels.add(g.label); mergedMembers.add(g.label) }
            val rod = group.filter { isRod(it) }.maxByOrNull { it.length } ?: group.maxByOrNull { it.aspect }
            val nw = Comp(nextLabel++)
            val minX = group.minOf { it.minX }; val maxX = group.maxOf { it.maxX }
            val minY = group.minOf { it.minY }; val maxY = group.maxOf { it.maxY }
            var flightSide = 0.0
            var flightPixels = 0
            val nonRodMembers = group.filter { it !== rod }
            for (y in minY..maxY) {
                val row = y * width
                for (x in minX..maxX) {
                    val p = row + x
                    val oldLabel = labels[p]
                    if (!memberLabels.contains(oldLabel)) continue
                    if (rod != null && oldLabel != rod.label) {
                        val dx = x - rod.cx
                        val dy = y - rod.cy
                        flightSide += dx * rod.ax + dy * rod.ay
                        flightPixels++
                    }
                    labels[p] = nw.label
                    nw.area++
                    if (x < nw.minX) nw.minX = x
                    if (x > nw.maxX) nw.maxX = x
                    if (y < nw.minY) nw.minY = y
                    if (y > nw.maxY) nw.maxY = y
                    nw.sx += x; nw.sy += y
                    nw.sxx += x.toDouble() * x; nw.syy += y.toDouble() * y; nw.sxy += x.toDouble() * y
                    nw.sumDiff += diff[p].toDouble()
                    if (darker[p]) nw.darkerPx++
                }
            }
            // The tip direction is judged along the rod (barrel / shaft) axis: the flight part of a
            // merged silhouette is wide and off-centre and would skew a joint principal axis.
            finalizeComp(nw)
            if (rod != null) {
                nw.ax = rod.ax; nw.ay = rod.ay; nw.cx = rod.cx; nw.cy = rod.cy
                // The flight fragment lies beyond the flight end of the rod, so the tip is at the
                // opposite end of the rod. This settles the direction without any width or
                // perspective cue, which fail for flights seen edge-on.
                // The hint is only trusted when every other member is a wide (non-rod) flight
                // fragment; an edge-on flight looks like a rod and its position says nothing.
                if (rod != null && isRod(rod) && nonRodMembers.isNotEmpty() && nonRodMembers.none { isRod(it) } &&
                    rod.length >= 1.3 * nonRodMembers.maxOf { it.length } && flightPixels >= 10 && abs(flightSide) > 1.0) {
                    val s = if (flightSide > 0) -1.0 else 1.0
                    nw.hintTipDir = true
                    nw.tipDirX = rod.ax * s
                    nw.tipDirY = rod.ay * s
                }
            }
            merged.add(nw)
        }
        if (merged.isEmpty()) return raw
        val out = ArrayList<Comp>(raw.size - mergedMembers.size + merged.size)
        for (c in raw) if (!mergedMembers.contains(c.label)) out.add(c)
        out.addAll(merged)
        return out
    }

    private fun groups_of(frags: List<Comp>, parent: IntArray): String {
        return frags.indices.joinToString(" ") { i -> var r = i; while (parent[r] != r) r = parent[r]; "${frags[i].label}:$r" }
    }

    /** Enable debug prints of component matching (tests only). */
    var debugLog: Boolean = false

    private fun percentile80(arr: FloatArray, n: Int): Double {
        if (n <= 0) return 0.0
        val c = arr.copyOf(n)
        c.sort()
        return c[((0.8 * (n - 1)).toInt()).coerceIn(0, n - 1)].toDouble()
    }

    /**
     * Vanishing point of lines along the board normal in the current processing frame. Derived
     * from the calibration homography H = K [r1 r2 t] by assuming square pixels, zero skew and
     * the principal point at the frame centre, and using r1, r2 orthogonal. Falls back to the
     * image centre (vanishValid = false) when the focal length cannot be recovered.
     */
    private fun updateVanishingPoint(cal: CameraCalibration, w: Int, h: Int) {
        val m = cal.homographyFor(w, h).normalized().m
        val u0 = w / 2.0
        val v0 = h / 2.0
        val a = m[0] - u0 * m[6]
        val b = m[3] - v0 * m[6]
        val c = m[1] - u0 * m[7]
        val d = m[4] - v0 * m[7]
        val p = m[6]
        val q = m[7]
        vanishValid = false
        // f^2 from r1 orthogonal to r2. When the board's horizontal axis is parallel to the image
        // plane (p = 0, the usual straight-on mounting) that equation is empty and the equal-length
        // condition |r1| = |r2| gives f^2 instead.
        // All tests use the scale of the first two homography columns, because H is only defined
        // up to a scale factor.
        val colScale2 = a * a + b * b + c * c + d * d
        if (!(colScale2 > 1e-30)) return
        val f2Min = 0.0625 * w * w
        val f2Max = 16.0 * w * w
        var f2 = -1.0
        val ortho = if (abs(p * q) > 1e-6 * colScale2) -(a * c + b * d) / (p * q) else -1.0
        if (ortho > f2Min && ortho.isFinite() && ortho < f2Max) f2 = ortho
        else if (abs(q * q - p * p) > 1e-9 * colScale2) {
            val eq = ((a * a + b * b) - (c * c + d * d)) / (q * q - p * p)
            if (eq > f2Min && eq.isFinite() && eq < f2Max) f2 = eq
        }
        if (f2 < f2Min) return
        val f = sqrt(f2)
        var r1x = a / f; var r1y = b / f; var r1z = p
        var r2x = c / f; var r2y = d / f; var r2z = q
        val n1 = sqrt(r1x * r1x + r1y * r1y + r1z * r1z)
        val n2 = sqrt(r2x * r2x + r2y * r2y + r2z * r2z)
        if (n1 < 1e-12 || n2 < 1e-12) return
        r1x /= n1; r1y /= n1; r1z /= n1
        r2x /= n2; r2y /= n2; r2z /= n2
        var r3x = r1y * r2z - r1z * r2y
        var r3y = r1z * r2x - r1x * r2z
        var r3z = r1x * r2y - r1y * r2x
        if (abs(r3z) < 1e-9) return
        if (r3z > 0) { r3x = -r3x; r3y = -r3y; r3z = -r3z } // board normal points towards the camera
        val vx = u0 + f * r3x / r3z
        val vy = v0 + f * r3y / r3z
        if (!vx.isFinite() || !vy.isFinite()) return
        if (abs(vx) > 40.0 * w || abs(vy) > 40.0 * h) return
        vanishX = vx
        vanishY = vy
        vanishValid = true
    }

    private fun finalizeComp(c: Comp) {
        val a = c.area.toDouble()
        val cx = c.sx / a
        val cy = c.sy / a
        val ex = max(0.0, c.sxx / a - cx * cx)
        val ey = max(0.0, c.syy / a - cy * cy)
        val exy = c.sxy / a - cx * cy
        val theta = 0.5 * atan2(2 * exy, ex - ey)
        val tr = ex + ey
        val disc = sqrt(max(0.0, (ex - ey) * (ex - ey) + 4 * exy * exy))
        val l1 = (tr + disc) / 2
        val l2 = max(0.0, (tr - disc) / 2)
        c.cx = cx; c.cy = cy
        c.ax = cos(theta); c.ay = sin(theta)
        c.length = sqrt(12 * l1)
        c.widthPx = sqrt(12 * l2)
        c.aspect = c.length / max(c.widthPx, 0.5)
        c.meanDiff = c.sumDiff / a
    }

    /**
     * True when [tipX],[tipY] lies in the barrel/shaft corridor of a dart whose tip is at
     * [trackTipX],[trackTipY]: behind or slightly in front along its radial line, close to it
     * sideways. A second dart's tip is beside that line, a notch or shadow is on it.
     */
    private fun insideCorridor(trackTipX: Double, trackTipY: Double, tipX: Double, tipY: Double): Boolean {
        if (!vanishValid) return hypot(tipX - trackTipX, tipY - trackTipY) <= 8.0 * scale
        val ux0 = trackTipX - vanishX
        val uy0 = trackTipY - vanishY
        val r0 = hypot(ux0, uy0)
        if (r0 < 1e-3) return hypot(tipX - trackTipX, tipY - trackTipY) <= 8.0 * scale
        val ux = ux0 / r0
        val uy = uy0 / r0
        val dx = tipX - trackTipX
        val dy = tipY - trackTipY
        val dr = dx * ux + dy * uy
        val lat = -dx * uy + dy * ux
        return abs(lat) <= 6.5 * scale && dr >= -4.0 * scale && dr <= 14.0 * scale
    }

    /** Pixels of [c] close to the radial line through [tipX],[tipY]: the tip, barrel and first part of the shaft. */
    private fun corridorPixels(c: Comp, labels: IntArray, tipX: Double, tipY: Double): IntArray {
        if (!vanishValid) return extractPixels(c, labels, BooleanArray(width * height))
        val ux0 = tipX - vanishX
        val uy0 = tipY - vanishY
        val r0 = hypot(ux0, uy0)
        if (r0 < 1e-3) return extractPixels(c, labels, BooleanArray(width * height))
        val ux = ux0 / r0
        val uy = uy0 / r0
        val near = 2.5 * scale
        val far = 20.0 * scale
        val half = 7.5 * scale
        val out = IntArray(c.area.coerceAtLeast(1))
        var n = 0
        val w = width
        for (y in c.minY..c.maxY) {
            val row = y * w
            for (x in c.minX..c.maxX) {
                val p = row + x
                if (labels[p] != c.label) continue
                val dx = x + 0.5 - tipX
                val dy = y + 0.5 - tipY
                val dr = dx * ux + dy * uy
                if (dr < -near || dr > far) continue
                val lat = -dx * uy + dy * ux
                if (abs(lat) > half) continue
                if (n < out.size) out[n++] = p
            }
        }
        if (n < 12) return extractPixels(c, labels, BooleanArray(width * height))
        return out.copyOf(n)
    }

    private fun extractPixels(c: Comp, labels: IntArray, mask: BooleanArray): IntArray {
        val out = IntArray(c.area)
        var k = 0
        val w = width
        for (y in c.minY..c.maxY) {
            val row = y * w
            for (x in c.minX..c.maxX) {
                val p = row + x
                if (labels[p] == c.label) out[k++] = p
            }
        }
        return if (k == out.size) out else out.copyOf(k)
    }

    /** Locate the tip of a dart component and score it. Returns null for non-dart or off-board components. */
    private fun analyzeComp(c: Comp, labels: IntArray, cur: FloatArray, bgArr: FloatArray, inv: Homography?): TipEstimate? {
        if (c.length < 4.0 || c.area <= 0) return null
        // Blobs made of weak pixels only are shadows or noise, not dart bodies.
        if (c.meanDiff < config.diffThreshold * 0.85) return null
        val w = width
        val ax = c.ax
        val ay = c.ay
        val px = -ay
        val py = ax
        val cx = c.cx
        val cy = c.cy

        val n = c.area
        if (scratchT.size < n) {
            scratchT = FloatArray(n); scratchS = FloatArray(n); scratchX = IntArray(n); scratchY = IntArray(n)
            scratchA = FloatArray(n); scratchB = FloatArray(n)
        }
        val ts = scratchT
        val ss = scratchS
        val xs = scratchX
        val ys = scratchY
        var count = 0
        var tMin = Double.MAX_VALUE
        var tMax = -Double.MAX_VALUE
        for (y in c.minY..c.maxY) {
            val row = y * w
            for (x in c.minX..c.maxX) {
                val p = row + x
                if (labels[p] != c.label) continue
                val dx = x - cx
                val dy = y - cy
                val t = (dx * ax + dy * ay).toFloat()
                ts[count] = t
                ss[count] = (dx * px + dy * py).toFloat()
                xs[count] = x
                ys[count] = y
                if (t < tMin) tMin = t.toDouble()
                if (t > tMax) tMax = t.toDouble()
                count++
            }
        }
        if (count < 4) return null
        val len = tMax - tMin
        if (len < 3.0) return null

        // Width of each end: 80th percentile of the lateral offset in the outer 30 %. The flight end
        // is much wider than the tip end. A small difference (shaft vs barrel of a fragment, or a
        // trapezoid) gives no usable cue, so the cue is zero until the difference is clear.
        val slice = 0.30 * len
        var nA = 0
        var nB = 0
        val arrA = scratchA
        val arrB = scratchB
        for (i in 0 until count) {
            val t = ts[i]
            if (t <= tMin + slice) arrA[nA++] = abs(ss[i])
            if (t >= tMax - slice) arrB[nB++] = abs(ss[i])
        }
        val wA = percentile80(arrA, nA)
        val wB = percentile80(arrB, nB)
        val rel = (wB - wA) / (wA + wB + 1e-6)
        val widthCue = (if (rel >= 0) 1.0 else -1.0) * ((abs(rel) - 0.15) / 0.30).coerceIn(0.0, 1.0)

        val endAx = cx + tMin * ax
        val endAy = cy + tMin * ay
        val endBx = cx + tMax * ax
        val endBy = cy + tMax * ay
        // Shaft direction cue: a dart sticks out of the board along the board normal. In the image
        // all lines along the normal meet at the normal's vanishing point V (computed from the
        // calibration homography), so the flight end always lies farther from V than the tip.
        val refX = if (vanishValid) vanishX else w / 2.0
        val refY = if (vanishValid) vanishY else height / 2.0
        val rA = hypot(endAx - refX, endAy - refY)
        val rB = hypot(endBx - refX, endBy - refY)
        val radialCue = (((rB - rA) / (rA + rB + 1e-6)) * 5.0).coerceIn(-1.0, 1.0)

        // When the silhouette has a clear wide end (flight) both cues are combined; when it is a
        // thin fragment (or the flight is seen edge-on) the shaft direction decides.
        // A flight that is seen edge-on is no wider than the barrel, while parallax still says
        // which end sticks out of the board. When the two cues disagree, parallax wins and the
        // margin is reduced so the result is flagged as less certain.
        val conflict = widthCue * radialCue < -0.05 && abs(widthCue) >= 0.35 && abs(radialCue) >= 0.35
        val tipCue = when {
            // With a valid vanishing point the shaft direction is geometrically exact for a dart
            // that sits square in the board; the width cue only breaks near-ties because an
            // edge-on flight can be narrower than the barrel.
            vanishValid && conflict -> 0.10 * widthCue + 0.90 * radialCue
            vanishValid -> 0.20 * widthCue + 0.80 * radialCue
            conflict -> 0.35 * widthCue + 0.65 * radialCue
            abs(widthCue) >= 0.35 -> 0.72 * widthCue + 0.28 * radialCue
            else -> 0.30 * widthCue + 0.70 * radialCue
        }
        if (debugLog) println("DBG_EST label=${c.label} len=$len wA=$wA wB=$wB rel=$rel widthCue=$widthCue radialCue=$radialCue tipCue=$tipCue conflict=$conflict hint=${c.hintTipDir} vanish=(${vanishX.toInt()},${vanishY.toInt()}) rA=$rA rB=$rB A=($endAx,$endAy) B=($endBx,$endBy)")
        var tipIsA = tipCue >= 0.0
        var margin = if (conflict) abs(tipCue) * 0.55 else abs(tipCue)
        if (c.hintTipDir && !vanishValid) {
            // Fallback only: without a vanishing point the shaft direction cannot be used. With a
            // valid vanishing point the radial cue is exact and the fragment hint can be misled
            // when a flight seen at an angle is narrower than the barrel.
            tipIsA = (-ax) * c.tipDirX + (-ay) * c.tipDirY > 0.0
            margin = maxOf(margin, 0.9)
        }

        // Apex = average of the pixels in a thin band at the extreme tip end.
        val apexBand = max(1.0, 0.018 * len)
        var sumX = 0.0; var sumY = 0.0; var apexN = 0
        var sumFX = 0.0; var sumFY = 0.0; var flightN = 0
        val flightBand = 0.10 * len
        for (i in 0 until count) {
            val t = ts[i]
            if (tipIsA) {
                if (t <= tMin + apexBand) { sumX += xs[i]; sumY += ys[i]; apexN++ }
                if (t >= tMax - flightBand) { sumFX += xs[i]; sumFY += ys[i]; flightN++ }
            } else {
                if (t >= tMax - apexBand) { sumX += xs[i]; sumY += ys[i]; apexN++ }
                if (t <= tMin + flightBand) { sumFX += xs[i]; sumFY += ys[i]; flightN++ }
            }
        }
        var tipX = if (apexN > 0) sumX / apexN else if (tipIsA) endAx else endBx
        var tipY = if (apexN > 0) sumY / apexN else if (tipIsA) endAy else endBy
        val flightX = if (flightN > 0) sumFX / flightN else if (tipIsA) endBx else endAx
        val flightY = if (flightN > 0) sumFY / flightN else if (tipIsA) endBy else endAy

        // Steel-tip extension: the tip itself is only about 1 px wide and can be disconnected from the
        // barrel by thresholding. Walk along the outward shaft direction and follow the faint tip until
        // the image no longer differs from the background model. A steel tip can be brighter (red or
        // black bed) or darker (cream bed) than the board, so both signs count. The shaft runs along
        // the board normal and its image line passes through the vanishing point V, so when V is
        // known the search follows the direction toward V instead of the component axis, which can
        // be skewed by a rotated flight.
        var outX = if (tipIsA) -ax else ax
        var outY = if (tipIsA) -ay else ay
        if (vanishValid) {
            val vx = vanishX - tipX
            val vy = vanishY - tipY
            val vl = hypot(vx, vy)
            if (vl > 1.0 && (vx * outX + vy * outY) / vl > 0.5) {
                outX = vx / vl
                outY = vy / vl
            }
        }
        val maxExt = minOf(0.45 * len, 30.0 * scale + 4.0)
        val tipThr = config.diffThreshold * 0.5 + 2.0
        var lastGood = 0.0
        var extX = tipX
        var extY = tipY
        var s = 0.5
        while (s <= maxExt) {
            val px = tipX + outX * s
            val py = tipY + outY * s
            if (px < 1.0 || py < 1.0 || px >= width - 1.001 || py >= height - 1.001) break
            var bestEvidence = 0.0
            for (o in doubleArrayOf(-0.75, 0.0, 0.75)) {
                val sx = px - outY * o
                val sy = py + outX * o
                val d = abs(bilinear(bgArr, sx, sy) - bilinear(cur, sx, sy))
                if (d > bestEvidence) bestEvidence = d
            }
            if (bestEvidence > tipThr) {
                lastGood = s
                extX = px
                extY = py
            } else if (s - lastGood > 2.0) {
                break
            }
            s += 0.5
        }
        if (lastGood > 0.0) {
            tipX = extX
            tipY = extY
        }

        // Board coordinates from the calibrated homography (lens distortion removed first).
        if (inv == null) return null
        val bp = calibration?.toBoardMm(tipX, tipY, width, height) ?: return null
        if (!bp.x.isFinite() || !bp.y.isFinite()) return null
        if (hypot(bp.x, bp.y) > 430.0) return null
        val hit = BoardModel.scoreAt(bp.x, bp.y)

        val aspectScore = ramp(c.aspect, 1.0, 2.2)
        val areaScore = ramp(c.area.toDouble(), minArea.toDouble(), minArea * 3.0)
        val lenScore = ramp(len, minLength, minLength * 2.5)
        val shapeScore = (0.32 * aspectScore + 0.38 * areaScore + 0.30 * lenScore).coerceIn(0.0, 1.0)
        val contrastScore = ramp(c.meanDiff, config.diffThreshold, config.diffThreshold + 45.0)
        val tipScore = (0.30 + 0.70 * ramp(margin, 0.0, 0.26)).coerceIn(0.0, 1.0)
        val boundary = hit.boundaryDistanceMm
        val scoreMarginScore = if (hit.onBoard) ramp(boundary, 0.0, 6.0) else ramp(boundary, 0.0, 10.0)
        return TipEstimate(c, tipX, tipY, flightX, flightY, tipCue, margin, hit, bp.x, bp.y, shapeScore, contrastScore, tipScore, scoreMarginScore)
    }

    /**
     * Find the tips of several darts that share one connected silhouette. The darts stick out of
     * the board along its normal, so in the image each dart is a radial finger that starts at its
     * tip (the end nearest to the normal vanishing point) and widens toward the flight. The tips
     * of the merged silhouette are the locally nearest background-facing boundary pixels around
     * the vanishing point; a thin-finger check rejects corners of flights and shadows.
     */
    private fun findRadialTips(c: Comp, labels: IntArray, cur: FloatArray, bgArr: FloatArray): List<SplitTip> {
        if (!vanishValid) return emptyList()
        val vx = vanishX
        val vy = vanishY
        val w = width
        val step = max(1.5, 2.0 * scale)
        val local = max(2.0, 3.4 * scale)
        val merge = max(4.0, 5.5 * scale)
        val bx = ArrayList<Double>()
        val by = ArrayList<Double>()
        val br = ArrayList<Double>()
        var rMinAll = Double.MAX_VALUE
        var rMaxAll = -Double.MAX_VALUE
        for (y in c.minY..c.maxY) {
            val row = y * w
            for (x in c.minX..c.maxX) {
                val p = row + x
                if (labels[p] != c.label) continue
                val dx = x + 0.5 - vx
                val dy = y + 0.5 - vy
                val r = hypot(dx, dy)
                if (r < rMinAll) rMinAll = r
                if (r > rMaxAll) rMaxAll = r
                if (r < 1e-6) continue
                // Inner boundary: the point [step] pixels toward the vanishing point (in front of
                // the dart tip) is background.
                val qx = (x + 0.5 - dx / r * step).toInt()
                val qy = (y + 0.5 - dy / r * step).toInt()
                if (qx < 0 || qy < 0 || qx >= w || qy >= height || labels[qy * w + qx] != c.label) {
                    bx.add(x + 0.5); by.add(y + 0.5); br.add(r)
                }
            }
        }
        if (bx.size < 8) return emptyList()
        // Any inner-boundary point that is a local radius minimum can be a tip. A tip of a dart
        // that shares a silhouette with a dart farther out can lie well past the flight of that
        // dart, so no global radius cut is used here; the shape checks below reject corners.
        val isMin = BooleanArray(bx.size)
        for (i in bx.indices) {
            var ok = true
            for (j in bx.indices) {
                if (j == i) continue
                val ddx = bx[i] - bx[j]
                val ddy = by[i] - by[j]
                if (ddx * ddx + ddy * ddy > local * local) continue
                if (br[j] < br[i] - 0.3) { ok = false; break }
            }
            isMin[i] = ok
        }
        if (debugLog) println("DBG_SPLIT f=$frameIndex comp=${c.label} boundary=${bx.size} mins=${isMin.count { it }} rMin=${"%.1f".format(rMinAll)} rMax=${"%.1f".format(rMaxAll)}")
        val taken = BooleanArray(bx.size)
        val tips = ArrayList<SplitTip>()
        val order = bx.indices.filter { isMin[it] }.sortedBy { br[it] }
        for (i in order) {
            if (taken[i]) continue
            var minR = Double.MAX_VALUE
            for (j in bx.indices) {
                if (!isMin[j] || taken[j]) continue
                val ddx = bx[i] - bx[j]
                val ddy = by[i] - by[j]
                if (ddx * ddx + ddy * ddy <= merge * merge && br[j] < minR) minR = br[j]
            }
            var sx = 0.0
            var sy = 0.0
            var sn = 0
            for (j in bx.indices) {
                if (!isMin[j] || taken[j]) continue
                val ddx = bx[i] - bx[j]
                val ddy = by[i] - by[j]
                if (ddx * ddx + ddy * ddy <= merge * merge && br[j] <= minR + 1.0) {
                    taken[j] = true
                    sx += bx[j]; sy += by[j]; sn++
                }
            }
            if (sn == 0) continue
            var tx = sx / sn
            var ty = sy / sn
            val rTip = hypot(tx - vx, ty - vy)
            if (rTip < 1e-6) continue
            val outX = (tx - vx) / rTip
            val outY = (ty - vy) / rTip
            val perpX = -outY
            val perpY = outX
            // Thin-finger check: behind the tip (toward the flight) the dart is a narrow, centred
            // barrel/stem. A corner of a flight widens to one side and fails the centring check.
            var latMin = Double.MAX_VALUE
            var latMax = -Double.MAX_VALUE
            var nearPx = 0
            var sumLat = 0.0
            val latWin = 4.5 * scale
            val drMin = 1.5 * scale
            val drMax = 24.0 * scale
            val midWin = 9.0 * scale
            var midMin = Double.MAX_VALUE
            var midMax = -Double.MAX_VALUE
            var midPx = 0
            var sumMid = 0.0
            val reach = drMax + midWin
            val x0 = max(0, (tx - reach).toInt())
            val x1 = minOf(w - 1, (tx + reach).toInt())
            val y0 = max(0, (ty - reach).toInt())
            val y1 = minOf(height - 1, (ty + reach).toInt())
            for (y in y0..y1) {
                val row = y * w
                for (x in x0..x1) {
                    val p = row + x
                    if (labels[p] != c.label) continue
                    val ddx = x + 0.5 - tx
                    val ddy = y + 0.5 - ty
                    val dr = ddx * outX + ddy * outY
                    if (dr < drMin || dr > drMax) continue
                    val lat = ddx * perpX + ddy * perpY
                    if (dr <= 8.0 * scale) {
                        if (abs(lat) > latWin) continue
                        nearPx++
                        sumLat += lat
                        if (lat < latMin) latMin = lat
                        if (lat > latMax) latMax = lat
                    } else if (dr >= 12.0 * scale) {
                        if (abs(lat) > midWin) continue
                        midPx++
                        sumMid += lat
                        if (lat < midMin) midMin = lat
                        if (lat > midMax) midMax = lat
                    }
                }
            }
            val midSpan = if (midPx > 0) midMax - midMin else 99.0
            // Finger check: just behind the tip the silhouette must be a narrow finger. Sample the
            // connected foreground run through the axis at two radial distances. A corner of a
            // flight or the junction between two overlapping darts is wide on one or both sides.
            var runL = 0.0
            var runR = 0.0
            var runGood = 0
            // The needle in front of the barrel can have tiny gaps in the mask, so three sample
            // distances are tried and two good ones are enough.
            for (drr in doubleArrayOf(3.0 * scale, 6.5 * scale, 10.5 * scale)) {
                val cx = tx + outX * drr
                val cy = ty + outY * drr
                if (cx < 0 || cy < 0 || cx >= w || cy >= height) continue
                // Small sub-pixel tolerance: try the axis and half a pixel to each side.
                var lftBest = 0.0
                var rgtBest = 0.0
                var found = false
                for (off in doubleArrayOf(0.0, -0.6, 0.6)) {
                    val ox = cx + perpX * off
                    val oy = cy + perpY * off
                    val ci = oy.toInt() * w + ox.toInt()
                    if (ox < 0 || oy < 0 || ox >= w || oy >= height || labels[ci] != c.label) continue
                    var lft = 0.0
                    var rgt = 0.0
                    var lat = 0.0
                    while (lat < 16.0 * scale) {
                        lat += 0.5
                        val qx = (ox + perpX * lat).toInt()
                        val qy = (oy + perpY * lat).toInt()
                        if (qx < 0 || qy < 0 || qx >= w || qy >= height || labels[qy * w + qx] != c.label) break
                        rgt = lat
                    }
                    lat = 0.0
                    while (lat > -16.0 * scale) {
                        lat -= 0.5
                        val qx = (ox + perpX * lat).toInt()
                        val qy = (oy + perpY * lat).toInt()
                        if (qx < 0 || qy < 0 || qx >= w || qy >= height || labels[qy * w + qx] != c.label) break
                        lft = -lat
                    }
                    if (lft + rgt > lftBest + rgtBest) { lftBest = lft; rgtBest = rgt; found = true }
                }
                if (!found) continue
                runL = maxOf(runL, lftBest)
                runR = maxOf(runR, rgtBest)
                // The finger itself is narrow on at least one side; the other side may touch a
                // neighbouring dart, but must not be part of a wide flight surface.
                val narrow = minOf(lftBest, rgtBest)
                val wide = maxOf(lftBest, rgtBest)
                if (narrow <= 6.0 * scale && wide <= 12.5 * scale && lftBest + rgtBest >= 1.5 * scale) runGood++
            }
            val runOk = runGood >= 2
            if (debugLog) println("DBG_SPLIT f=$frameIndex comp=${c.label} tip=(${"%.1f".format(tx)},${"%.1f".format(ty)}) r=${"%.1f".format(rTip)} apexN=$sn nearPx=$nearPx span=${"%.1f".format(latMax - latMin)} meanLat=${"%.2f".format(if (nearPx > 0) sumLat / nearPx else 0.0)} midSpan=${"%.1f".format(midSpan)} midPx=$midPx meanMid=${"%.2f".format(if (midPx > 0) sumMid / midPx else 0.0)} runL=${"%.1f".format(runL)} runR=${"%.1f".format(runR)} runOk=$runOk")
            if (nearPx < max(6, (8 * scale * scale).toInt())) continue
            if (latMax - latMin > 9.5 * scale) continue
            if (abs(sumLat / nearPx) > 1.6 * scale) continue
            if (midPx < max(12, (45 * scale * scale).toInt())) continue
            if (abs(sumMid / midPx) > 5.0 * scale) continue
            if (!runOk) continue
            // Steel-tip extension toward the vanishing point: the tip itself is only about 1 px
            // wide and is often separated from the barrel by the threshold.
            var extX = tx
            var extY = ty
            val maxExt = minOf(0.35 * c.length, 22.0 * scale + 3.0)
            val tipThr = config.diffThreshold * 0.5 + 2.0
            var lastGood = 0.0
            var s = 0.5
            while (s <= maxExt) {
                val px2 = tx - outX * s
                val py2 = ty - outY * s
                if (px2 < 1.0 || py2 < 1.0 || px2 >= w - 1.001 || py2 >= height - 1.001) break
                var bestEvidence = 0.0
                for (o in doubleArrayOf(-0.75, 0.0, 0.75)) {
                    val qx = px2 + perpX * o
                    val qy = py2 + perpY * o
                    val d = abs(bilinear(bgArr, qx, qy) - bilinear(cur, qx, qy))
                    if (d > bestEvidence) bestEvidence = d
                }
                if (bestEvidence > tipThr) {
                    lastGood = s
                    extX = px2
                    extY = py2
                } else if (s - lastGood > 2.0) break
                s += 0.5
            }
            if (lastGood > 0.0) { tx = extX; ty = extY }
            if (tips.any { hypot(it.tipX - tx, it.tipY - ty) < 5.0 * scale }) continue
            tips.add(SplitTip(tx, ty))
            if (tips.size >= 4) break
        }
        // A thin stem or shaft piece can start behind a real tip on the same radial line and
        // look like a tip itself. Anything lying in the barrel corridor behind another tip is
        // part of that dart, not a dart of its own.
        if (tips.size > 1) {
            val keep = ArrayList<SplitTip>(tips.size)
            for (t in tips) {
                val hidden = tips.any { o ->
                    if (o === t) false else {
                        val rr = hypot(o.tipX - vx, o.tipY - vy)
                        if (rr < 1e-6) false else {
                            val ux = (o.tipX - vx) / rr
                            val uy = (o.tipY - vy) / rr
                            val ddx = t.tipX - o.tipX
                            val ddy = t.tipY - o.tipY
                            val dr = ddx * ux + ddy * uy
                            val lat = -ddx * uy + ddy * ux
                            dr > 4.0 * scale && abs(lat) <= 4.2 * scale
                        }
                    }
                }
                if (!hidden) keep.add(t)
            }
            return keep
        }
        return tips
    }

    private fun makeSplitEstimate(c: Comp, tipX: Double, tipY: Double, flightLen: Double, inv: Homography?): TipEstimate? {
        if (inv == null) return null
        val bp = calibration?.toBoardMm(tipX, tipY, width, height) ?: return null
        if (!bp.x.isFinite() || !bp.y.isFinite()) return null
        if (hypot(bp.x, bp.y) > 430.0) return null
        var ux = c.cx - tipX
        var uy = c.cy - tipY
        if (vanishValid) {
            val dx = tipX - vanishX
            val dy = tipY - vanishY
            if (hypot(dx, dy) > 1.0) { ux = dx; uy = dy }
        }
        val ul = hypot(ux, uy).coerceAtLeast(1e-6)
        ux /= ul; uy /= ul
        val fx = tipX + ux * flightLen.coerceAtLeast(8.0 * scale)
        val fy = tipY + uy * flightLen.coerceAtLeast(8.0 * scale)
        val hit = BoardModel.scoreAt(bp.x, bp.y)
        val aspectScore = ramp(c.aspect, 1.0, 2.2)
        val areaScore = ramp(c.area.toDouble(), minArea.toDouble(), minArea * 3.0)
        val lenScore = ramp(c.length, minLength, minLength * 2.5)
        val shapeScore = (0.32 * aspectScore + 0.38 * areaScore + 0.30 * lenScore).coerceIn(0.0, 1.0)
        val contrastScore = ramp(c.meanDiff, config.diffThreshold, config.diffThreshold + 45.0)
        val boundary = hit.boundaryDistanceMm
        val scoreMarginScore = if (hit.onBoard) ramp(boundary, 0.0, 6.0) else ramp(boundary, 0.0, 10.0)
        return TipEstimate(c, tipX, tipY, fx, fy, 0.8, 0.5, hit, bp.x, bp.y, shapeScore, contrastScore, 0.72, scoreMarginScore)
    }

    /** Update an existing track that is one of the darts inside a merged silhouette. */
    private fun updateTrackFromSplit(tr: Track, tip: SplitTip, comp: Comp, labels: IntArray, inv: Homography?, timestampMs: Long, smooth: Boolean) {
        val tx = if (smooth) 0.45 * tip.tipX + 0.55 * tr.tipX else tip.tipX
        val ty = if (smooth) 0.45 * tip.tipY + 0.55 * tr.tipY else tip.tipY
        val est = makeSplitEstimate(comp, tx, ty, comp.length * 0.85, inv) ?: return
        tr.vx = 0.5 * tr.vx + 0.5 * (tx - tr.tipX).coerceIn(-2.5 * scale, 2.5 * scale)
        tr.vy = 0.5 * tr.vy + 0.5 * (ty - tr.tipY).coerceIn(-2.5 * scale, 2.5 * scale)
        tr.updates++
        tr.tipX = tx
        tr.tipY = ty
        tr.flightX = est.flightX
        tr.flightY = est.flightY
        tr.bboxL = comp.minX; tr.bboxT = comp.minY; tr.bboxR = comp.maxX; tr.bboxB = comp.maxY
        tr.area = comp.area
        tr.lengthPx = comp.length
        tr.aspect = comp.aspect
        // Remember only the pixels around this dart's own tip and barrel. When a dart of the
        // cluster is pulled out, the others keep their corridor pixels and the pulled one loses
        // its own, so removal is detected per dart instead of for the whole silhouette.
        tr.pixels = corridorPixels(comp, labels, tx, ty)
        tr.splitMember = true
        tr.overlaid = false
        tr.occluded = false
        tr.visible = true
        tr.observation = buildObservation(
            tr, tx, ty, est.flightX, est.flightY, comp, est, 0.82,
            createdAtMs = tr.observation.createdAtMs, persistence = 1.0, timestampMs = timestampMs
        ).copy(occluded = true, visible = true)
    }

    private fun estimateConfidence(est: TipEstimate, hits: Int, occl: Double): ConfidenceBreakdown {
        val persist = ramp(hits.toDouble(), 1.0, config.confirmFrames.toDouble().coerceAtLeast(2.0))
        val cal = calibration?.quality ?: 0.0
        val calFactor = (0.55 + 0.45 * cal).coerceIn(0.0, 1.0)
        val base = 0.26 * est.shapeScore + 0.26 * est.contrastScore + 0.26 * est.tipScore + 0.22 * persist
        val final = (base * (0.72 + 0.28 * est.scoreMarginScore) * calFactor * occl).coerceIn(0.0, 1.0)
        return ConfidenceBreakdown(est.shapeScore, est.contrastScore, est.tipScore, persist, est.scoreMarginScore, calFactor, occl, final)
    }

    private fun buildObservation(
        tr: Track, tipX: Double, tipY: Double, flightX: Double, flightY: Double,
        comp: Comp, est: TipEstimate, occlusion: Double, createdAtMs: Long, persistence: Double, timestampMs: Long
    ): DartObservation {
        val bp = calibration?.toBoardMm(tipX, tipY, width, height)
        val hit: BoardHit
        var bx = est.boardX
        var by = est.boardY
        if (bp != null && bp.x.isFinite() && bp.y.isFinite()) {
            hit = BoardModel.scoreAt(bp.x, bp.y)
            bx = bp.x; by = bp.y
        } else {
            hit = est.hit
        }
        val boundary = hit.boundaryDistanceMm
        val scoreMarginScore = if (hit.onBoard) ramp(boundary, 0.0, 6.0) else ramp(boundary, 0.0, 10.0)
        val cal = calibration
        val calQuality = cal?.quality ?: 0.0
        val calFactor = (0.55 + 0.45 * calQuality).coerceIn(0.0, 1.0)
        val persist = persistence.coerceIn(0.0, 1.0)
        val base = 0.26 * est.shapeScore + 0.26 * est.contrastScore + 0.26 * est.tipScore + 0.22 * persist
        val final = (base * (0.72 + 0.28 * scoreMarginScore) * calFactor * occlusion).coerceIn(0.0, 1.0)
        val breakdown = ConfidenceBreakdown(est.shapeScore, est.contrastScore, est.tipScore, persist, scoreMarginScore, calFactor, occlusion, final)
        val calStatus = when {
            cal == null -> "none"
            cameraMoved -> "moved"
            cal.quality >= 0.55 -> "ok"
            else -> "low"
        }
        val autoAccepted = final >= config.acceptConfidence && !tr.recovered &&
            calStatus == "ok" && !cameraMoved && (scoreMarginScore >= 1.0 || boundary >= config.boundaryGuardMm)
        return DartObservation(
            id = tr.id,
            tipImageX = tipX, tipImageY = tipY, flightImageX = flightX, flightImageY = flightY,
            boardXmm = bx, boardYmm = by, radiusMm = hit.radiusMm,
            segment = hit.segment, score = hit.segment.score,
            boundaryDistanceMm = boundary, nearestBoundary = hit.nearestBoundary,
            confidence = final, confidenceBreakdown = breakdown,
            createdAtMs = createdAtMs, lastSeenMs = timestampMs,
            visible = true, occluded = occlusion < 0.99 && tr.occluded, recovered = tr.recovered,
            autoAccepted = autoAccepted, calibrationId = cal?.id ?: 0, calibrationStatus = calStatus,
            bboxLeft = comp.minX, bboxTop = comp.minY, bboxRight = comp.maxX, bboxBottom = comp.maxY,
            areaPx = comp.area, lengthPx = comp.length, aspect = comp.aspect, frameWidth = width, frameHeight = height
        )
    }

    /**
     * Second chance for a track whose stored pixels no longer overlap the foreground: if a single
     * free component near its predicted tip has a compatible size and yields a tip close to the
     * old one, the dart is still the same. Returns null when nothing fits.
     */
    private fun findAlternateOwner(
        tr: Track, comps: List<Comp>, owners: HashMap<Int, ArrayList<Track>>, labels: IntArray,
        cur: FloatArray, bgArr: FloatArray, inv: Homography?
    ): Comp? {
        val maxV = 3.0 * scale
        val px = tr.tipX + tr.vx.coerceIn(-maxV, maxV)
        val py = tr.tipY + tr.vy.coerceIn(-maxV, maxV)
        var best: Comp? = null
        var bestDist = Double.MAX_VALUE
        for (c in comps) {
            if (owners.containsKey(c.label)) continue
            if (c.area < minArea || c.area > maxArea * 1.5) continue
            if (tr.baseArea > 0 && (c.area < tr.baseArea * 0.35 - 10 || c.area > tr.baseArea * 2.2 + 40)) continue
            if (c.aspect < config.minAspect * 0.8) continue
            val bboxOverlap = bboxOverlapFraction(tr.bboxL, tr.bboxT, tr.bboxR, tr.bboxB, c.minX, c.minY, c.maxX, c.maxY)
            val nearPredicted = pointNearBox(px, py, c.minX, c.minY, c.maxX, c.maxY, (4.0 * scale).toInt() + 2)
            if (bboxOverlap < 0.30 && !nearPredicted) continue
            val est = analyzeComp(c, labels, cur, bgArr, inv) ?: continue
            val dTip = hypot(est.tipX - px, est.tipY - py)
            if (dTip > maxOf(7.0 * scale, 0.35 * c.length)) continue
            if (dTip < bestDist) { bestDist = dTip; best = c }
        }
        return best
    }

    /** Fraction of foreground pixels in a small disc around ([x], [y]). */
    private fun foregroundFractionAt(labels: IntArray, x: Double, y: Double): Double {
        val rad = maxOf(2, (3.0 * scale).toInt())
        val cx0 = x.toInt(); val cy0 = y.toInt()
        var fg = 0; var tot = 0
        for (yy in cy0 - rad..cy0 + rad) for (xx in cx0 - rad..cx0 + rad) {
            if (xx < 0 || yy < 0 || xx >= width || yy >= height) continue
            val ddx = xx + 0.5 - x; val ddy = yy + 0.5 - y
            if (ddx * ddx + ddy * ddy > rad * rad) continue
            tot++
            if (labels[yy * width + xx] > 0) fg++
        }
        return if (tot > 0) fg.toDouble() / tot else 0.0
    }

    private fun withOcclusion(obs: DartObservation, factor: Double): DartObservation {
        val b = obs.confidenceBreakdown
        val nb = b.copy(occlusion = factor, final = ((0.26 * b.shape + 0.26 * b.contrast + 0.26 * b.tipCue + 0.22 * b.persistence) * (0.72 + 0.28 * b.scoreMargin) * b.calibration * factor).coerceIn(0.0, 1.0))
        return obs.copy(confidence = nb.final, confidenceBreakdown = nb, occluded = true, autoAccepted = false)
    }

    private fun isRecovered(est: TipEstimate, c: Comp): Boolean {
        if (recentRemovals.isEmpty()) return false
        for (r in recentRemovals) {
            if (!r.hidden) continue
            if (frameIndex - r.frame > 10) continue
            val inBox = est.tipX >= r.bboxL - 12 && est.tipX <= r.bboxR + 12 && est.tipY >= r.bboxT - 12 && est.tipY <= r.bboxB + 12
            val overlaps = bboxOverlapFraction(r.bboxL, r.bboxT, r.bboxR, r.bboxB, c.minX, c.minY, c.maxX, c.maxY) > 0.10
            if (inBox || overlaps) return true
        }
        return false
    }

    private fun bboxOverlapFraction(aL: Int, aT: Int, aR: Int, aB: Int, bL: Int, bT: Int, bR: Int, bB: Int): Double {
        val ix = minOf(aR, bR) - maxOf(aL, bL) + 1
        val iy = minOf(aB, bB) - maxOf(aT, bT) + 1
        if (ix <= 0 || iy <= 0) return 0.0
        val areaA = max(1, (aR - aL + 1) * (aB - aT + 1))
        return (ix.toDouble() * iy) / areaA
    }

    private fun pointNearBox(x: Double, y: Double, l: Int, t: Int, r: Int, b: Int, margin: Int): Boolean =
        x >= l - margin && x <= r + margin && y >= t - margin && y <= b + margin

    private fun dummyObservation(id: Long, w: Int, h: Int) = DartObservation(
        id, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, Segment.MISS, 0, 0.0, "", 0.0,
        ConfidenceBreakdown(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0), 0L, 0L, true, false, false, false, 0, "none",
        0, 0, 0, 0, 0, 0.0, 0.0, w, h
    )

    private fun ramp(v: Double, low: Double, high: Double): Double =
        if (high <= low) (if (v >= high) 1.0 else 0.0) else ((v - low) / (high - low)).coerceIn(0.0, 1.0)

    private fun bilinear(arr: FloatArray, x: Double, y: Double): Double {
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val fx = x - x0
        val fy = y - y0
        val v00 = arr[y0 * width + x0]
        val v10 = arr[y0 * width + x1]
        val v01 = arr[y1 * width + x0]
        val v11 = arr[y1 * width + x1]
        return ((v00 * (1 - fx) + v10 * fx) * (1 - fy) + (v01 * (1 - fx) + v11 * fx) * fy).toDouble()
    }

    private fun elapsedMs(startNs: Long): Double = (System.nanoTime() - startNs) / 1_000_000.0
}
