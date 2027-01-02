package dev.dartlens.app.scan

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.graphics.Rect
import dev.dartlens.app.CalibrationMapper
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.data.CalibrationEntity
import dev.dartlens.app.data.EvaluationEntity
import dev.dartlens.app.data.GameEntity
import dev.dartlens.app.data.ThrowEntity
import dev.dartlens.app.data.GameConfigs
import dev.dartlens.app.SoundCue
import dev.dartlens.app.SoundEffects
import dev.dartlens.core.calibration.AutoBoardAcquisition
import dev.dartlens.core.calibration.BoardAutoDetector
import dev.dartlens.core.calibration.BoardFraming
import dev.dartlens.core.calibration.CalibrationQuality
import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.game.DartCaller
import dev.dartlens.core.game.DartThrow
import dev.dartlens.core.game.GameConfig
import dev.dartlens.core.game.GameEngine
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.GameState
import dev.dartlens.core.game.ThrowSource
import dev.dartlens.core.geometry.BoardDimensions
import dev.dartlens.core.geometry.BoardModel
import dev.dartlens.core.geometry.Segment
import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.ImageOps
import dev.dartlens.core.image.RgbImage
import dev.dartlens.core.image.ScanFrame
import dev.dartlens.core.scanner.CameraShiftDetector
import dev.dartlens.core.scanner.ScanConfig
import dev.dartlens.core.scanner.ScanEvent
import dev.dartlens.core.scanner.ScanFrameResult
import dev.dartlens.core.scanner.ScannerSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** View of one dart for the UI and the API. */
data class DartView(
    val id: Long,
    val label: String,
    val score: Int,
    val boardXmm: Double,
    val boardYmm: Double,
    val tipNormX: Double,
    val tipNormY: Double,
    val flightNormX: Double,
    val flightNormY: Double,
    val confidence: Double,
    val autoAccepted: Boolean,
    val recovered: Boolean,
    val occluded: Boolean,
    val visible: Boolean,
    val boundaryDistanceMm: Double,
    val calibrationStatus: String,
    val createdAtMs: Long,
    val inGame: Boolean,
    /** Confidence that the object is a dart (shape, contrast, persistence). */
    val detectionConfidence: Double = 0.0,
    /** Confidence that the localized point is the steel tip. */
    val tipConfidence: Double = 0.0,
    /** Confidence factor of the board calibration in use. */
    val calibrationConfidence: Double = 0.0,
    /** Final confidence of the reported score. */
    val scoreConfidence: Double = 0.0
)

/** A detected board that waits for the user to confirm it before it becomes the calibration. */
data class CalibrationCandidate(
    val quality: Double,
    val acceptable: Boolean,
    val notes: List<String>,
    val reason: String,
    val center: Pair<Double, Double>,
    val top20: Pair<Double, Double>,
    val outline: List<Pair<Double, Double>>,
    val boardOutline: List<Pair<Double, Double>>
)

data class ScanUiState(
    val calibrated: Boolean = false,
    val calibrationName: String = "",
    val calibrationQuality: Double = 0.0,
    val calibrationAuto: Boolean = false,
    val scanning: Boolean = false,
    val cameraGranted: Boolean = false,
    val cameraMoved: Boolean = false,
    val cameraCorrelation: Double = 1.0,
    val guideOk: Boolean = false,
    val guideCode: String = "camera_off",
    val guideMessage: String = "Camera is off",
    val guideCenterX: Double = 0.5,
    val guideCenterY: Double = 0.5,
    /** Auto-fitted guide ring around the detected board (fractions of frame width / height). */
    val guideRadiusX: Double = 0.0,
    val guideRadiusY: Double = 0.0,
    val guideFitted: Boolean = false,
    /** True when the board is found and calibrated automatically without a button press. */
    val autoDetect: Boolean = true,
    val autoDetecting: Boolean = false,
    val calCandidate: CalibrationCandidate? = null,
    val activeDarts: List<DartView> = emptyList(),
    val pending: List<DartView> = emptyList(),
    val warnings: List<String> = emptyList(),
    val frameCount: Long = 0,
    val fps: Double = 0.0,
    val lastProcessMs: Double = 0.0,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val calibrationReport: String = "",
    val lastEvent: String = "",
    val snapshotVersion: Long = 0,
    // ---- diagnostics ----
    val cameraFps: Double = 0.0,
    val processingFps: Double = 0.0,
    val cpuPercent: Double = 0.0,
    val memoryMb: Double = 0.0,
    val thermal: String = "unknown",
    val skippedFrames: Long = 0,
    val lastConfidence: Double = 0.0,
    val fpsHistory: List<Double> = emptyList(),
    val latencyHistory: List<Double> = emptyList(),
    val cpuHistory: List<Double> = emptyList(),
    val memoryHistory: List<Double> = emptyList(),
    val distortionK1: Double = 0.0,
    val distortionK2: Double = 0.0
)

/**
 * Central bridge between the camera service, the core scanner pipeline, the database, the game
 * engine and the web server. All public methods are safe to call from any thread.
 */
class ScanCoordinator(private val app: DartLensApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val session = ScannerSession(app.settings.scannerConfig())

    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state

    private val _game = MutableStateFlow<GameView?>(null)
    val game: StateFlow<GameView?> = _game

    /** Listeners for newly landed/removed darts (web server broadcasts them). */
    val dartListeners = java.util.concurrent.CopyOnWriteArrayList<(String, DartView) -> Unit>()

    private val sound = SoundEffects(app.settings)
    private val redoStack = ArrayDeque<ThrowEntity>()
    private val diagLog = ArrayDeque<String>()
    private val diagFps = ArrayDeque<Double>()
    private val diagLatency = ArrayDeque<Double>()
    private val diagCpu = ArrayDeque<Double>()
    private val diagMem = ArrayDeque<Double>()
    @Volatile private var skippedFrameCount = 0L
    @Volatile private var processedFrameCount = 0L
    @Volatile private var cameraFpsValue = 0.0
    private var cameraWindowStartNs = 0L
    private var cameraWindowFrames = 0
    private var lastCpuTicks = 0L
    private var lastCpuTimeNs = 0L
    private var cpuPercentValue = 0.0
    private var processEmaMs = 0.0
    private var frameStride = 1
    private var frameCallCounter = 0L
    @Volatile private var lastLandingConfidence = 0.0

    private var calibration: CameraCalibration? = null
    @Volatile private var pendingCalibration: CameraCalibration? = null
    /** Automatic board acquisition: finds and fits the board anywhere in the frame. */
    private val autoAcquisition = AutoBoardAcquisition()
    @Volatile private var autoDetectBusy = false
    @Volatile private var autoDetectPending: AutoDetectResult? = null
    private var autoDetectNextMs = 0L
    private var lastAutoProfileId = 0L
    private var autoCandidateActive = false
    private var movedSinceMs = 0L
    private var guideFrameCounter = 0L

    private class AutoDetectResult(val result: BoardAutoDetector.Result?, val atMs: Long)

    companion object {
        /** Time between two automatic board detection attempts. */
        private const val AUTO_DETECT_INTERVAL_MS = 900L
        /** How long the camera must stay moved before the board is searched again automatically. */
        private const val AUTO_REACQUIRE_DELAY_MS = 1200L
    }
    private val inGameDartIds = HashSet<Long>()
    private val decidedPending = HashSet<Long>()
    @Volatile private var lastGray: GrayImage? = null
    @Volatile private var lastRgb: RgbImage? = null
    private val frameTimes = ArrayDeque<Long>()
    @Volatile private var snapshotJpeg: ByteArray? = null
    @Volatile private var frameCounter = 0L
    @Volatile private var encodeCounter = 0L

    init {
        scope.launch { loadActiveCalibration() }
    }

    /** Append a line to the in-memory diagnostic log (also shown in the diagnostics export). */
    fun log(line: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        synchronized(diagLog) {
            diagLog.addLast("$ts $line")
            while (diagLog.size > 300) diagLog.removeFirst()
        }
    }

    fun diagnosticLog(): String = synchronized(diagLog) { diagLog.joinToString("\n") }

    /** Current scanner configuration and calibration (used by the self-test). */
    fun scannerConfig(): ScanConfig = session.config
    fun currentCalibration(): CameraCalibration? = calibration
    fun selfTestReport(): dev.dartlens.core.scanner.SelfTestReport = dev.dartlens.core.scanner.ScannerSelfTest.run(session.config, calibration)

    /** Push saved scanner options into the running session. A new width resets the background model. */
    fun applyScannerSettings() {
        val cur = session.config
        session.config = app.settings.scannerConfig(cur.confirmFrames)
        _state.value = _state.value.copy(autoDetect = app.settings.autoDetect)
        log("scanner config updated: width=${session.config.processingWidth} accept=${session.config.acceptConfidence} guard=${session.config.boundaryGuardMm}mm sensitivity=${app.settings.scannerSensitivity} autoDetect=${app.settings.autoDetect}")
    }

    // ------------------------------------------------------------------ calibration

    private suspend fun loadActiveCalibration() {
        val e = app.db.calibrations().active() ?: return
        val cal = CalibrationMapper.toCalibration(e) ?: return
        applyCalibration(cal, e.name)
    }

    /** Reload the active calibration profile from the database (after a restore). */
    suspend fun reloadCalibrationFromDb() {
        val e = app.db.calibrations().active()
        if (e == null) {
            calibration = null
            pendingCalibration = null
            session.setCalibration(null)
            _state.value = _state.value.copy(calibrated = false, calibrationName = "", calibrationQuality = 0.0, distortionK1 = 0.0, distortionK2 = 0.0, activeDarts = emptyList(), pending = emptyList(), calCandidate = null)
            return
        }
        val cal = CalibrationMapper.toCalibration(e) ?: return
        applyCalibration(cal, e.name)
    }

    @Synchronized
    private fun applyCalibration(cal: CameraCalibration, name: String) {
        calibration = cal
        session.setCalibration(cal)
        pendingCalibration = null
        val report = cal.geometryReport()
        val cur = _state.value
        val guide = if (!cur.scanning) BoardFraming.cameraOff()
            else if (cur.frameWidth > 0 && cur.frameHeight > 0) BoardFraming.forCalibration(cal, cur.frameWidth, cur.frameHeight, cameraMoved = false)
            else BoardFraming.starting()
        autoAcquisition.reset()
        autoCandidateActive = false
        movedSinceMs = 0L
        autoDetectPending = null
        _state.value = cur.copy(
            calibrated = true, calibrationName = name, calibrationQuality = cal.quality,
            calibrationAuto = cal.autoDetected, calibrationReport = report.describe(),
            distortionK1 = cal.distortionK1, distortionK2 = cal.distortionK2,
            cameraMoved = false, cameraCorrelation = 1.0, calCandidate = null, autoDetecting = false,
            guideOk = guide.ok, guideCode = guide.code, guideMessage = guide.message,
            guideCenterX = guide.centerX, guideCenterY = guide.centerY,
            guideRadiusX = guide.radiusX, guideRadiusY = guide.radiusY, guideFitted = guide.fitted
        )
    }

    private fun ScanUiState.withGuide(g: BoardFraming.Guide): ScanUiState = copy(
        guideOk = g.ok, guideCode = g.code, guideMessage = g.message,
        guideCenterX = g.centerX, guideCenterY = g.centerY,
        guideRadiusX = g.radiusX, guideRadiusY = g.radiusY, guideFitted = g.fitted
    )

    /**
     * Detect the board on the latest camera frame. The result is NOT applied yet: it becomes a
     * [CalibrationCandidate] so the user can confirm the board (step 4 of the setup wizard).
     * A low-confidence detection is never applied; the user is asked to correct it.
     */
    fun autoCalibrate(): String {
        val gray = lastGray ?: return "No camera frame yet. Start the camera first."
        val rgb = lastRgb
        val frame = ScanFrame(gray, rgb, System.currentTimeMillis(), "camera")
        val result = BoardAutoDetector.detect(frame)
        autoAcquisition.reset()
        autoCandidateActive = false
        autoDetectNextMs = System.currentTimeMillis() + AUTO_DETECT_INTERVAL_MS
        if (result == null) {
            pendingCalibration = null
            _state.value = _state.value.copy(calCandidate = null, autoDetecting = false)
            return "Board not found. Point the camera at the whole board and try again, or calibrate manually."
        }
        val cal = result.calibration
        val q = (cal.quality * 100).roundToInt()
        val acceptable = cal.quality >= BoardFraming.MIN_QUALITY
        val name = "Auto " + java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.US).format(java.util.Date())
        val prepared = cal.copy(name = name, createdAtMs = System.currentTimeMillis(), autoDetected = true)
        pendingCalibration = prepared
        val candidate = CalibrationCandidate(
            quality = cal.quality,
            acceptable = acceptable,
            notes = cal.notes.split("; ").filter { it.isNotBlank() },
            reason = if (acceptable) "" else "Detection confidence is too low ($q %). Adjust the camera and try again, or place the five points manually.",
            center = cal.points.center.let { it.x to it.y },
            top20 = cal.points.top20.let { it.x to it.y },
            outline = ringPolygon(prepared, BoardDimensions.DOUBLE_OUTER_RADIUS),
            boardOutline = ringPolygon(prepared, BoardDimensions.BOARD_RADIUS)
        )
        _state.value = _state.value.copy(calCandidate = candidate, distortionK1 = cal.distortionK1, distortionK2 = cal.distortionK2, autoDetecting = false)
        log("auto calibration detected: quality=$q acceptable=$acceptable")
        return if (acceptable) "Board detected: quality $q %. Check the outline and confirm the board."
        else "Board found, but confidence is too low ($q %). Adjust the camera and try again, or calibrate manually."
    }

    /** Confirm the detected board and make it the active calibration profile. */
    fun confirmAutoCalibration(): String {
        val cal = pendingCalibration ?: return "No detected board to confirm. Tap Auto-calibrate first."
        val candidate = _state.value.calCandidate
        if (candidate == null || !candidate.acceptable) return "Confidence is too low to confirm. Adjust the camera or calibrate manually."
        val gray = lastGray
        val fp = cal.fingerprint
        if (gray != null && fp != null && cal.fingerprintWidth > 0 && cal.fingerprintHeight > 0 && fp.size == cal.fingerprintWidth * cal.fingerprintHeight) {
            val corr = CameraShiftDetector.fromFingerprint(fp, cal.fingerprintWidth, cal.fingerprintHeight).update(gray)
            if (corr < session.config.cameraShiftThreshold) {
                pendingCalibration = null
                _state.value = _state.value.copy(calCandidate = null)
                return "The camera view changed since detection (match ${(corr * 100).roundToInt()} %). Tap Auto-calibrate again."
            }
        }
        val saved = saveCalibration(cal, cal.name, auto = true)
        applyCalibration(saved, cal.name)
        return "Calibration confirmed: ${cal.name}, quality ${(saved.quality * 100).roundToInt()} %. Camera position is good."
    }

    /** Discard the detected board without changing the active calibration. */
    fun discardAutoCalibration(): String {
        pendingCalibration = null
        autoCandidateActive = false
        autoAcquisition.reset()
        autoDetectNextMs = System.currentTimeMillis() + 400L
        _state.value = _state.value.copy(calCandidate = null, autoDetecting = app.settings.autoDetect && !_state.value.calibrated)
        return "Detected board discarded. Adjust the camera and scan again."
    }

    private fun ringPolygon(cal: CameraCalibration, radiusMm: Double, steps: Int = 48): List<Pair<Double, Double>> {
        val h = cal.homographyFor(cal.calibWidth, cal.calibHeight)
        val w = cal.calibWidth.toDouble()
        val hh = cal.calibHeight.toDouble()
        return (0 until steps).map { k ->
            val p = h.map(BoardModel.pointAt(radiusMm, k * 360.0 / steps))
            (p.x / w) to (p.y / hh)
        }
    }

    /** Calibrate manually from five image points in normalised coordinates (centre, 20, 6, 3, 11). */
    fun manualCalibrate(points: List<Pair<Double, Double>>, w: Int, h: Int, name: String, distortionK1: Double = 0.0, distortionK2: Double = 0.0): String {
        if (points.size != 5) return "Five points are needed."
        if (w <= 0 || h <= 0) return "Bad frame size"
        val pts = dev.dartlens.core.calibration.CalibrationPoints(
            center = dev.dartlens.core.geometry.Vec2(points[0].first, points[0].second),
            top20 = dev.dartlens.core.geometry.Vec2(points[1].first, points[1].second),
            right6 = dev.dartlens.core.geometry.Vec2(points[2].first, points[2].second),
            bottom3 = dev.dartlens.core.geometry.Vec2(points[3].first, points[3].second),
            left11 = dev.dartlens.core.geometry.Vec2(points[4].first, points[4].second)
        )
        val ref = lastGray
        val fw = CameraShiftDetector.DEFAULT_WIDTH
        val fh = (h * fw.toDouble() / w).roundToInt()
        val fp = ref?.let { SyntheticFingerprint.of(it, fw, fh) }
        val camId = app.settings.cameraLens
        val base = CameraCalibration(
            name = name, cameraId = camId, calibWidth = w, calibHeight = h, points = pts, quality = 0.0,
            createdAtMs = System.currentTimeMillis(), autoDetected = false,
            fingerprint = fp, fingerprintWidth = if (fp != null) fw else 0, fingerprintHeight = if (fp != null) fh else 0,
            notes = "", distortionK1 = distortionK1.coerceIn(-0.6, 0.6), distortionK2 = distortionK2.coerceIn(-0.4, 0.4)
        )
        val report = base.geometryReport()
        if (!report.convex || !report.centerInside) return "Calibration not saved: the markers are in the wrong order. Tap bull, D20 top, D6 right, D3 bottom, D11 left."
        if (report.score < 0.25) return "Calibration not saved: the markers are too imprecise (quality ${(report.score * 100).roundToInt()} %). Tap them again, or run Auto-calibrate."
        val cal = base.copy(quality = report.score, notes = report.notes.joinToString("; "))
        val saved = saveCalibration(cal, name, auto = false)
        applyCalibration(saved, name)
        log("manual calibration saved: quality=${(report.score * 100).roundToInt()}% k1=${cal.distortionK1}")
        return "Calibration saved: quality ${(report.score * 100).roundToInt()} %"
    }

    /**
     * Set the radial lens distortion (k1, k2) on the detected board (before confirming) or on the
     * active calibration. The wizard shows the live overlay so the user can check the fit.
     */
    fun setCalibrationDistortion(k1: Double, k2: Double = 0.0): String {
        val ck1 = k1.coerceIn(-0.6, 0.6)
        val ck2 = k2.coerceIn(-0.4, 0.4)
        val pending = pendingCalibration
        if (pending != null) {
            // The user is adjusting this candidate by hand: do not let an automatic detection replace it.
            autoCandidateActive = false
            val updated = pending.copy(distortionK1 = ck1, distortionK2 = ck2)
            val report = updated.geometryReport()
            val quality = report.score
            val acceptable = quality >= BoardFraming.MIN_QUALITY
            pendingCalibration = updated.copy(quality = quality)
            val cur = _state.value
            _state.value = cur.copy(
                distortionK1 = ck1, distortionK2 = ck2,
                calCandidate = cur.calCandidate?.copy(quality = quality, acceptable = acceptable, reason = if (acceptable) "" else "Detection confidence is too low (${(quality * 100).roundToInt()} %). Adjust the camera and try again, or place the five points manually.")
            )
            return "Lens distortion set on the detected board (k1=${"%.2f".format(java.util.Locale.US, ck1)}, k2=${"%.2f".format(java.util.Locale.US, ck2)}). Confirm the board to save it."
        }
        val cal = calibration ?: return "No calibration to adjust. Run Auto-calibrate or manual calibration first."
        val updated = cal.copy(distortionK1 = ck1, distortionK2 = ck2)
        val report = updated.geometryReport()
        val withQuality = updated.copy(quality = report.score)
        val name = _state.value.calibrationName.ifEmpty { cal.name }
        val saved = saveCalibration(withQuality, name, auto = cal.autoDetected)
        applyCalibration(saved, name)
        log("lens distortion saved: k1=$ck1 k2=$ck2 quality=${(report.score * 100).roundToInt()}%")
        return "Lens distortion saved (k1=${"%.2f".format(java.util.Locale.US, ck1)}, k2=${"%.2f".format(java.util.Locale.US, ck2)}), quality ${(report.score * 100).roundToInt()} %"
    }

    private fun saveCalibration(cal: CameraCalibration, name: String, auto: Boolean): CameraCalibration {
        val entity = CalibrationMapper.toEntity(cal.copy(autoDetected = auto), name, active = true)
        // Updating the active profile keeps its row (same id); a new profile gets a new row.
        val sameId = if (cal.id > 0 && calibration?.id == cal.id) cal.id else 0L
        val id = runBlocking {
            app.db.calibrations().clearActive()
            val newId = app.db.calibrations().insert(entity.copy(id = sameId))
            app.db.calibrations().markActive(newId)
            newId
        }
        val saved = cal.copy(id = id, name = name, autoDetected = auto)
        _state.value = _state.value.copy(
            calibrationName = name, calibrationQuality = saved.quality, calibrationAuto = auto,
            distortionK1 = saved.distortionK1, distortionK2 = saved.distortionK2
        )
        return saved
    }

    /** Activate a stored profile. Returns an error text or null. */
    fun activateCalibration(id: Long): String? {
        val e = runBlocking { app.db.calibrations().list().firstOrNull { it.id == id } } ?: return "Profile not found"
        val cal = CalibrationMapper.toCalibration(e) ?: return "Profile is damaged"
        runBlocking { app.db.calibrations().clearActive(); app.db.calibrations().markActive(id) }
        applyCalibration(cal, e.name)
        return null
    }

    fun deleteCalibration(id: Long) {
        scope.launch {
            app.db.calibrations().delete(id)
            if (calibration?.id == id) {
                calibration = null
                pendingCalibration = null
                session.setCalibration(null)
                autoAcquisition.reset()
                autoDetectPending = null
                autoDetectNextMs = 0L
                autoCandidateActive = false
                if (lastAutoProfileId == id) lastAutoProfileId = 0L
                _state.value = _state.value.copy(calibrated = false, calibrationName = "", calibrationQuality = 0.0, distortionK1 = 0.0, distortionK2 = 0.0, activeDarts = emptyList(), pending = emptyList(), calCandidate = null, autoDetecting = app.settings.autoDetect && _state.value.scanning)
                    .withGuide(if (_state.value.scanning) BoardFraming.Guide(false, "uncalibrated", "Not calibrated. Searching for the board.") else BoardFraming.cameraOff())
            }
        }
    }

    fun renameCalibration(id: Long, name: String) {
        scope.launch {
            val list = app.db.calibrations().list()
            val e = list.firstOrNull { it.id == id } ?: return@launch
            app.db.calibrations().insert(e.copy(name = name))
            if (calibration?.id == id) _state.value = _state.value.copy(calibrationName = name)
        }
    }

    fun calibrationList(): List<CalibrationEntity> = runBlocking { app.db.calibrations().list() }

    // ------------------------------------------------------------------ scanning

    fun setScanning(on: Boolean) {
        if (on) {
            guideFrameCounter = 0
            autoDetectPending = null
            autoDetectNextMs = 0L
            autoAcquisition.reset()
            autoCandidateActive = false
            _state.value = _state.value.copy(
                scanning = true, autoDetect = app.settings.autoDetect,
                autoDetecting = app.settings.autoDetect && calibration == null
            )
        } else {
            pendingCalibration = null
            autoDetectPending = null
            autoDetectBusy = false
            autoAcquisition.reset()
            autoCandidateActive = false
            movedSinceMs = 0L
            _state.value = _state.value.copy(scanning = false, calCandidate = null, autoDetecting = false).withGuide(BoardFraming.cameraOff())
        }
    }

    /**
     * Start one board detection on a background thread when the board is not calibrated yet, or
     * when the camera has stayed in a new position long enough to find the board again. The
     * board may be anywhere in the frame; centring is not required.
     */
    private fun maybeStartAutoDetect(g: GrayImage, c: RgbImage?, nowMs: Long, cameraMovedNow: Boolean) {
        if (!app.settings.autoDetect) return
        val st = _state.value
        if (!st.scanning) return
        if (!(calibration == null || cameraMovedNow)) return
        // A board found with the manual Auto-calibrate button waits for the user; never override it.
        if (pendingCalibration != null && !autoCandidateActive) return
        if (autoDetectBusy || nowMs < autoDetectNextMs) return
        startAutoDetect(g, c, nowMs)
    }

    private fun startAutoDetect(g: GrayImage, c: RgbImage?, nowMs: Long) {
        autoDetectBusy = true
        autoDetectNextMs = nowMs + AUTO_DETECT_INTERVAL_MS
        if (!_state.value.autoDetecting) _state.value = _state.value.copy(autoDetecting = true)
        val gray = g
        val rgb = c
        scope.launch {
            val res = try {
                BoardAutoDetector.detect(ScanFrame(gray, rgb, nowMs, "camera"))
            } catch (e: Exception) {
                log("auto board detect failed: ${e.message}")
                null
            }
            autoDetectPending = AutoDetectResult(res, System.currentTimeMillis())
            autoDetectBusy = false
        }
    }

    /**
     * Apply a finished automatic detection on the camera thread. Two consistent good detections
     * are needed before the board becomes the active calibration; in between, the detected board
     * is shown as a candidate so the user can confirm it at once.
     */
    private fun handleAutoDetection(p: AutoDetectResult) {
        val st = _state.value
        if (!st.scanning) return
        val reacquire = calibration != null
        if (reacquire && !st.cameraMoved) { autoAcquisition.reset(); return }
        val res = p.result ?: return
        val outcome = autoAcquisition.offer(res, p.atMs)
        val q = (outcome.quality * 100).roundToInt()
        if (outcome.apply) {
            val name = "Auto board"
            val prepared = res.calibration.copy(id = lastAutoProfileId, name = name, createdAtMs = p.atMs, autoDetected = true)
            val saved = saveCalibration(prepared, name, auto = true)
            lastAutoProfileId = saved.id
            applyCalibration(saved, name)
            _state.value = _state.value.copy(
                lastEvent = if (reacquire) "Board found again after the camera moved and fitted automatically (quality $q %). Tracking resumes."
                else "Board found automatically and fitted (quality $q %). Tracking starts."
            )
            log("auto board acquired: quality=$q reacquire=$reacquire profileId=${saved.id} center=${"%.2f".format(java.util.Locale.US, res.points.center.x)},${"%.2f".format(java.util.Locale.US, res.points.center.y)}")
            return
        }
        if (!outcome.usable) return
        // Usable but not yet confirmed by a second detection: show the board as a candidate.
        val prepared = res.calibration.copy(name = "Auto board", createdAtMs = p.atMs, autoDetected = true)
        pendingCalibration = prepared
        autoCandidateActive = true
        val candidate = CalibrationCandidate(
            quality = outcome.quality,
            acceptable = true,
            notes = res.notes.filter { it.isNotBlank() },
            reason = "",
            center = res.points.center.let { it.x to it.y },
            top20 = res.points.top20.let { it.x to it.y },
            outline = ringPolygon(prepared, BoardDimensions.DOUBLE_OUTER_RADIUS),
            boardOutline = ringPolygon(prepared, BoardDimensions.BOARD_RADIUS)
        )
        val confirming = outcome.quality >= AutoBoardAcquisition.DEFAULT_MIN_QUALITY
        _state.value = st.copy(
            calCandidate = candidate, distortionK1 = res.calibration.distortionK1, distortionK2 = res.calibration.distortionK2,
            lastEvent = if (confirming) "Board found (quality $q %). Auto-fit ring locked. Confirming..." else "Board found (quality $q %). Auto-fit ring locked."
        )
        log("auto board candidate: quality=$q streak=${outcome.streak}")
    }

    fun setCameraGranted(granted: Boolean) {
        _state.value = _state.value.copy(cameraGranted = granted)
    }

    fun resetBackground() {
        session.resetBackground()
        _state.value = _state.value.copy(activeDarts = emptyList(), pending = emptyList(), warnings = emptyList(), calibrationReport = "Background reset: keep the board clear for a moment.")
    }

    /** Process one camera frame (already upright). Called from the camera analyzer thread. */
    fun processFrame(gray: GrayImage, rgb: RgbImage?, rotationDeg: Int = 0) {
        val g = if (rotationDeg == 0) gray else rotateGray(gray, rotationDeg)
        val c = if (rotationDeg == 0) rgb else rgb?.let { rotateRgb(it, rotationDeg) }
        lastGray = g
        lastRgb = c
        // Camera FPS: count every frame the service delivers (before any adaptive skipping).
        val callNs = System.nanoTime()
        if (cameraWindowStartNs == 0L) cameraWindowStartNs = callNs
        cameraWindowFrames++
        val windowNs = callNs - cameraWindowStartNs
        if (windowNs >= 1_000_000_000L) {
            cameraFpsValue = cameraWindowFrames * 1e9 / windowNs
            cameraWindowStartNs = callNs
            cameraWindowFrames = 0
        }
        // The snapshot is also needed before calibration (manual calibration uses the live preview),
        // so encode it before the calibration check and only every third frame to save CPU.
        if (c != null && (encodeCounter++ % 3 == 0L)) snapshotJpeg = encodeJpeg(c)
        if (calibration == null) {
            val v = _state.value
            val pendingAuto = autoDetectPending
            if (pendingAuto != null) {
                autoDetectPending = null
                handleAutoDetection(pendingAuto)
                // The board was just applied automatically: continue in the calibrated path.
                if (calibration != null) return
            }
            guideFrameCounter++
            val doGuide = guideFrameCounter % 5 == 1L
            // Publish a few times per second (not every frame): the preview and the red/green
            // guide stay fresh without flooding the UI and the LAN websocket.
            val doPublish = doGuide || guideFrameCounter % 15 == 0L || v.snapshotVersion == 0L || v.frameWidth != g.width || v.frameHeight != g.height
            if (c != null) maybeStartAutoDetect(g, c, System.currentTimeMillis(), cameraMovedNow = false)
            if (!doPublish) return
            val cur = _state.value
            var next = cur.copy(
                frameWidth = g.width, frameHeight = g.height, cameraGranted = true,
                warnings = if (calibration == null) listOf("No calibration. The board is found automatically.") else emptyList(),
                lastProcessMs = 0.0, snapshotVersion = cur.snapshotVersion + 1,
                cameraFps = cameraFpsValue, skippedFrames = skippedFrameCount,
                autoDetect = app.settings.autoDetect,
                autoDetecting = app.settings.autoDetect && calibration == null
            )
            // Quick framing guide a few times per second: red ring until the board is in view.
            if (doGuide) {
                next = next.withGuide(BoardFraming.scan(ScanFrame(g, c, System.currentTimeMillis(), "camera")))
            }
            _state.value = next
            return
        }
        // Adaptive processing: when a frame takes too long, analyse every second frame instead of
        // dropping frames at the camera. The processing resolution and all confidence rules stay
        // the same; confirmation simply needs more camera frames. Never silently lowers quality.
        frameCallCounter++
        if (frameStride > 1 && frameCallCounter % frameStride != 0L) {
            skippedFrameCount++
            return
        }
        val now = System.currentTimeMillis()
        val t0 = System.nanoTime()
        val result: ScanFrameResult = session.process(ScanFrame(g, c, now, "camera"))
        val ms = (System.nanoTime() - t0) / 1e6
        processedFrameCount++
        // Automatic board re-acquisition after the camera moved: the view is now stable in a new
        // position, so search for the board again and fit the calibration to it.
        if (result.cameraMoved) {
            if (movedSinceMs == 0L) movedSinceMs = now
            if (now - movedSinceMs >= AUTO_REACQUIRE_DELAY_MS && c != null) {
                val pendingAuto = autoDetectPending
                if (pendingAuto != null) {
                    autoDetectPending = null
                    val calBefore = calibration
                    handleAutoDetection(pendingAuto)
                    // A new calibration was applied for the moved view: start the next frame fresh.
                    if (calibration !== calBefore) return
                } else {
                    maybeStartAutoDetect(g, c, now, cameraMovedNow = true)
                }
            }
        } else {
            if (movedSinceMs != 0L) {
                movedSinceMs = 0L
                autoDetectPending = null
                autoAcquisition.reset()
            }
        }
        processEmaMs = if (processEmaMs <= 0.0) ms else processEmaMs * 0.9 + ms * 0.1
        val newStride = when {
            processEmaMs > 45.0 -> 2
            processEmaMs < 28.0 -> 1
            else -> frameStride
        }
        if (newStride != frameStride) {
            frameStride = newStride
            val modeText = if (newStride == 1) "full frame rate" else "every 2nd frame"
            val meanText = String.format(java.util.Locale.US, "%.1f", processEmaMs)
            log("adaptive processing: $modeText (mean $meanText ms per frame)")
        }
        updateCpuUsage(callNs)
        synchronized(frameTimes) {
            frameTimes.addLast(System.nanoTime())
            while (frameTimes.size > 20) frameTimes.removeFirst()
        }
        val fps = synchronized(frameTimes) {
            if (frameTimes.size < 2) 0.0 else {
                val dt = (frameTimes.last() - frameTimes.first()) / 1e9
                if (dt > 0) (frameTimes.size - 1) / dt else 0.0
            }
        }
        var changed = false
        val v = _state.value
        var lastEvent = v.lastEvent
        for (ev in result.events) {
            when (ev) {
                is ScanEvent.DartLanded -> {
                    changed = true
                    lastLandingConfidence = ev.dart.confidence
                    sound.play(SoundCue.DART)
                    log("dart landed: ${ev.dart.segment.label} conf=${fmt2(ev.dart.confidence)} auto=${ev.dart.autoAccepted} det=${fmt2(ev.dart.detectionConfidence)} tip=${fmt2(ev.dart.tipConfidence)} cal=${fmt2(ev.dart.calibrationConfidence)}")
                    lastEvent = "Dart landed: ${ev.dart.segment.label} (${(ev.dart.confidence * 100).roundToInt()} %)${if (ev.dart.autoAccepted) " accepted" else " needs review"}"
                }
                is ScanEvent.DartRemoved -> { changed = true; lastEvent = "Dart removed"; log("dart removed id=${ev.dartId}") }
                is ScanEvent.CameraMoved -> { changed = true; lastEvent = "Camera moved: detections paused"; log("camera moved (correlation ${fmt3(ev.correlation)})") }
                is ScanEvent.CameraRestored -> { changed = true; lastEvent = "Camera back: scanning continues"; log("camera restored") }
                is ScanEvent.BackgroundReset -> { changed = true; lastEvent = ev.reason; log("background reset: ${ev.reason}") }
            }
        }
        val frameNo = ++frameCounter
        val needViews = changed || result.activeDarts.isNotEmpty() || v.activeDarts.isNotEmpty() || result.pending.isNotEmpty() || v.pending.isNotEmpty() || result.cameraMoved != v.cameraMoved || (frameNo % 15 == 0L)
        if (!needViews) {
            // Fast path: nothing to publish.
            return
        }
        val views = result.activeDarts.map { it.toView() }
        // Auto-accept darts that were accepted by the scanner and not yet part of a pending decision.
        if (changed) handleLanded(result, views)
        val rawPendingIds = result.pending.map { pendingId(it) }.toSet()
        decidedPending.retainAll(rawPendingIds)
        val pendingViews = result.pending.mapNotNull { p -> val pid = pendingId(p); if (decidedPending.contains(pid)) null else p.toView(pid) }
        val calNow = calibration
        val guide = if (calNow != null) BoardFraming.forCalibration(calNow, result.frameWidth, result.frameHeight, result.cameraMoved, result.cameraCorrelation) else BoardFraming.starting()
        val rt = Runtime.getRuntime()
        val memMb = (rt.totalMemory() - rt.freeMemory()) / 1048576.0
        val historyNow = if (frameNo % 5 == 0L) {
            synchronized(diagFps) {
                diagFps.addLast(fps); while (diagFps.size > 40) diagFps.removeFirst()
                diagLatency.addLast(ms); while (diagLatency.size > 40) diagLatency.removeFirst()
                diagCpu.addLast(cpuPercentValue); while (diagCpu.size > 40) diagCpu.removeFirst()
                diagMem.addLast(memMb); while (diagMem.size > 40) diagMem.removeFirst()
            }
            true
        } else false
        _state.value = v.copy(
            scanning = true, cameraGranted = true, cameraMoved = result.cameraMoved,
            autoDetect = app.settings.autoDetect, autoDetecting = false,
            cameraCorrelation = result.cameraCorrelation, activeDarts = views, pending = pendingViews,
            warnings = result.warnings, frameCount = frameNo, fps = fps, processingFps = fps, lastProcessMs = ms,
            frameWidth = result.frameWidth, frameHeight = result.frameHeight, lastEvent = lastEvent,
            snapshotVersion = v.snapshotVersion + 1,
            cameraFps = cameraFpsValue, cpuPercent = cpuPercentValue, memoryMb = memMb, thermal = thermalStatus(),
            skippedFrames = skippedFrameCount, lastConfidence = lastLandingConfidence,
            fpsHistory = if (historyNow) synchronized(diagFps) { diagFps.toList() } else v.fpsHistory,
            latencyHistory = if (historyNow) synchronized(diagLatency) { diagLatency.toList() } else v.latencyHistory,
            cpuHistory = if (historyNow) synchronized(diagCpu) { diagCpu.toList() } else v.cpuHistory,
            memoryHistory = if (historyNow) synchronized(diagMem) { diagMem.toList() } else v.memoryHistory
        ).withGuide(guide)
    }

    private fun readCpuTicks(): Long = try {
        val s = java.io.File("/proc/self/stat").readText()
        val parts = s.substringAfterLast(") ").split(" ")
        parts[11].toLong() + parts[12].toLong()
    } catch (e: Exception) {
        -1L
    }

    private fun updateCpuUsage(nowNs: Long) {
        if (lastCpuTimeNs == 0L) {
            lastCpuTicks = readCpuTicks(); lastCpuTimeNs = nowNs; return
        }
        val elapsed = nowNs - lastCpuTimeNs
        if (elapsed < 1_000_000_000L) return
        val ticks = readCpuTicks()
        if (ticks >= 0 && lastCpuTicks >= 0 && ticks >= lastCpuTicks) {
            val cpuSec = (ticks - lastCpuTicks) / 100.0
            val wall = elapsed / 1e9
            cpuPercentValue = (cpuSec / wall * 100.0).coerceIn(0.0, 800.0)
        }
        lastCpuTicks = ticks; lastCpuTimeNs = nowNs
    }

    @Suppress("NewApi")
    private fun thermalStatus(): String {
        if (Build.VERSION.SDK_INT < 29) return "unknown"
        return try {
            val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "unknown"
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                else -> "unknown"
            }
        } catch (e: Exception) {
            "unknown"
        }
    }

    private fun handleLanded(result: ScanFrameResult, views: List<DartView>) {
        val landedNow = result.events.filterIsInstance<ScanEvent.DartLanded>().map { it.dart }
        for (d in result.activeDarts) {
            if (d.autoAccepted) {
                if (inGameDartIds.add(d.id)) {
                    val view = d.toView()
                    submitThrowToGame(view, source = ThrowSource.SCANNER, original = null)
                    dartListeners.forEach { it("accepted", view) }
                }
            }
        }
    }

    /** Stable negative id for a low-confidence pending candidate (dart ids are positive). */
    private fun pendingId(p: dev.dartlens.core.scanner.PendingCandidate): Long {
        val x = (p.tipImageX * 10).roundToInt().toLong().coerceIn(0, 20000)
        val y = (p.tipImageY * 10).roundToInt().toLong().coerceIn(0, 20000)
        return -(((x * 20001L + y) * 32L + (p.segment.label.hashCode() and 31)) + 1L)
    }

    private fun dev.dartlens.core.scanner.PendingCandidate.toView(id: Long): DartView = DartView(
        id = id, label = segment.label, score = segment.score, boardXmm = boardXmm, boardYmm = boardYmm,
        tipNormX = tipNormX, tipNormY = tipNormY, flightNormX = tipNormX, flightNormY = tipNormY,
        confidence = confidence, autoAccepted = false, recovered = recovered, occluded = false,
        visible = true, boundaryDistanceMm = 0.0, calibrationStatus = "low confidence - needs review",
        createdAtMs = System.currentTimeMillis(), inGame = false,
        detectionConfidence = confidence, tipConfidence = confidence, calibrationConfidence = 0.0, scoreConfidence = confidence
    )

    private fun dev.dartlens.core.scanner.DartObservation.toView(): DartView = DartView(
        id = id, label = segment.label, score = score, boardXmm = boardXmm, boardYmm = boardYmm,
        tipNormX = tipNormX, tipNormY = tipNormY, flightNormX = flightNormX, flightNormY = flightNormY,
        confidence = confidence, autoAccepted = autoAccepted, recovered = recovered, occluded = occluded,
        visible = visible, boundaryDistanceMm = boundaryDistanceMm, calibrationStatus = calibrationStatus,
        createdAtMs = createdAtMs, inGame = inGameDartIds.contains(id),
        detectionConfidence = detectionConfidence, tipConfidence = tipConfidence,
        calibrationConfidence = calibrationConfidence, scoreConfidence = scoreConfidence
    )

    /** Accept a pending dart (low confidence) into the game and evaluation log. */
    fun acceptPending(id: Long, labelOverride: String? = null): String {
        val d = _state.value.pending.firstOrNull { it.id == id } ?: return "Pending dart not found"
        decidedPending.add(id)
        val label = labelOverride ?: d.label
        val seg = Segment.fromLabel(label) ?: return "Unknown segment label: $label"
        val base = d.copy(label = seg.label, score = seg.score)
        if (inGameDartIds.add(id)) submitThrowToGame(base, ThrowSource.CORRECTED, original = d.label)
        if (labelOverride != null) recordEvaluation(d, label, "accepted_corrected")
        else recordEvaluation(d, null, "accepted")
        _state.value = _state.value.copy(pending = _state.value.pending.filter { it.id != id })
        dartListeners.forEach { it("accepted", base) }
        return "Accepted ${seg.label}"
    }

    fun rejectPending(id: Long): String {
        decidedPending.add(id)
        val d = _state.value.pending.firstOrNull { it.id == id }
        if (d != null) recordEvaluation(d, null, "rejected")
        _state.value = _state.value.copy(pending = _state.value.pending.filter { it.id != id })
        return "Rejected"
    }

    /** Manual scoring: add a throw by segment label (used by the app, web UI and the HTTP API). */
    fun manualThrow(label: String): String {
        val seg = Segment.fromLabel(label) ?: return "Unknown segment label: $label"
        val created = System.currentTimeMillis()
        val dart = DartView(
            id = -created, label = seg.label, score = seg.score, boardXmm = 0.0, boardYmm = 0.0,
            tipNormX = 0.0, tipNormY = 0.0, flightNormX = 0.0, flightNormY = 0.0, confidence = 1.0,
            autoAccepted = true, recovered = false, occluded = false, visible = true, boundaryDistanceMm = 0.0,
            calibrationStatus = "manual", createdAtMs = created, inGame = false,
            detectionConfidence = 1.0, tipConfidence = 1.0, calibrationConfidence = 1.0, scoreConfidence = 1.0
        )
        return submitThrowToGame(dart, ThrowSource.MANUAL, original = null)
    }

    fun correctLastThrow(label: String): String {
        val seg = Segment.fromLabel(label) ?: return "Unknown segment label: $label"
        val g = _game.value ?: return "No active game"
        val last = runBlocking { app.db.games().throwsOfNow(g.id).lastOrNull() } ?: return "No throw to correct"
        runBlocking {
            app.db.games().correctThrow(last.id, seg.label)
            if (app.settings.storeEvaluations) {
                app.db.evaluations().insert(EvaluationEntity(detectedLabel = last.segmentLabel, correctedLabel = seg.label, boardXmm = last.boardXmm, boardYmm = last.boardYmm, confidence = last.confidence, createdAtMs = System.currentTimeMillis(), kind = "corrected"))
            }
        }
        refreshGame(g.id)
        log("throw corrected: ${last.segmentLabel} -> ${seg.label}")
        return "Corrected to ${seg.label}"
    }

    // ------------------------------------------------------------------ game

    fun newGame(mode: GameMode, players: List<String>, doubleOut: Boolean = true, countUpRounds: Int = 8, atcIncludeBull: Boolean = true): String {
        val names = players.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("Player 1") }.take(4)
        return try {
            val config = GameConfig(mode = mode, playerNames = names, doubleOut = doubleOut, countUpRounds = countUpRounds.coerceIn(1, 50), atcIncludeBull = atcIncludeBull)
            startGame(config)
        } catch (e: Exception) {
            "Cannot start the game: ${e.message}"
        }
    }

    /** Start a game with the full configuration (all modes, rules, legs/sets, practice drills). */
    fun newGame(config: GameConfig): String {
        return try {
            if (config.playerNames.isEmpty() || config.playerNames.size > 4) "Use 1 to 4 players" else startGame(config)
        } catch (e: Exception) {
            "Cannot start the game: ${e.message}"
        }
    }

    private fun startGame(config: GameConfig): String {
        val id = runBlocking {
            app.db.games().insert(GameConfigs.entity(config, System.currentTimeMillis(), finished = false))
        }
        redoStack.clear()
        inGameDartIds.clear()
        refreshGame(id)
        log("game started: id=$id mode=${config.mode.name} players=${config.playerNames.joinToString(" vs ")}")
        return "Game started: ${config.mode.displayName}"
    }

    fun endGame(): String {
        val g = _game.value ?: return "No active game"
        runBlocking { app.db.games().setFinished(g.id, true) }
        _game.value = null
        redoStack.clear()
        log("game ended: id=${g.id}")
        return "Game ended"
    }

    /** Start a new match with the same players, mode, rules, legs, sets and bot as the current match. */
    fun rematch(): String {
        val g = _game.value ?: return "No match to rematch"
        if (!g.finished) runBlocking { app.db.games().setFinished(g.id, true) }
        return newGame(g.config)
    }

    /** Load the most recent unfinished match from the database. */
    fun resumeGame(): String {
        val ge = runBlocking { app.db.games().unfinished().firstOrNull() } ?: return "No unfinished match to resume"
        redoStack.clear()
        inGameDartIds.clear()
        refreshGame(ge.id)
        log("match resumed: id=${ge.id} mode=${ge.mode}")
        return "Resumed ${ge.mode} (${GameConfigs.names(ge).joinToString(" vs ")})"
    }

    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** True when there is an unfinished match stored in the database. */
    fun hasResumableMatch(): Boolean = _game.value?.let { !it.finished } ?: runBlocking { app.db.games().unfinished().isNotEmpty() }

    private fun submitThrowToGame(dart: DartView, source: ThrowSource, original: String?): String {
        val gid = _game.value?.id ?: return "No active game. Start a game or score manually after starting one."
        val seg = Segment.fromLabel(dart.label) ?: return "Unknown segment"
        val state = _game.value!!
        if (state.state.finished) return "The game is already finished"
        redoStack.clear()
        runBlocking {
            app.db.games().insertThrow(
                ThrowEntity(gameId = gid, segmentLabel = seg.label, score = seg.score, source = source.name, confidence = dart.confidence, autoAccepted = dart.autoAccepted, recovered = dart.recovered, boardXmm = dart.boardXmm, boardYmm = dart.boardYmm, dartId = dart.id, createdAtMs = dart.createdAtMs, originalLabel = original)
            )
            app.db.games().touch(gid, System.currentTimeMillis())
        }
        refreshGame(gid)
        val after = _game.value
        if (after != null && after.state.finished) {
            runBlocking { app.db.games().setFinished(gid, true) }
        }
        val outcome = after?.lastOutcome
        // Sound feedback: bust, checkout, leg/set, match win or a normal confirmed score.
        if (outcome != null) {
            when {
                outcome.gameFinished -> sound.play(SoundCue.MATCH)
                outcome.checkout && after?.state?.lastEvent in setOf("LEG", "SET") -> sound.play(SoundCue.LEG)
                outcome.checkout -> sound.play(SoundCue.CHECKOUT)
                outcome.bust -> sound.play(SoundCue.BUST)
                outcome.turnEnded -> sound.play(SoundCue.CONFIRMED)
            }
        }
        // Voice caller: say every turn that just finished (human and bot) when the setting is on.
        if (app.settings.voiceCaller && after != null) {
            val st = after.state
            val newTurns = st.turns.drop(state.state.turns.size)
            newTurns.forEachIndexed { idx, turn ->
                val last = idx == newTurns.lastIndex
                val text = DartCaller.forTurn(
                    scored = turn.scored, darts = turn.darts.size, bust = turn.bust, checkout = turn.checkout,
                    legWon = last && st.lastEvent == "LEG",
                    setWon = last && st.lastEvent == "SET",
                    matchWon = last && st.finished && st.winner == turn.playerIndex
                )
                if (text != null) app.voice.speak(text)
            }
        }
        return buildString {
            append("${seg.label} (${seg.score})")
            if (outcome != null && outcome.message != null) append(" - ${outcome.message}")
            if (after != null) {
                append(" | ")
                append(after.state.players.joinToString("  ") { p -> "${p.name}: ${scoreText(after.state.config, p.score, p.points)}" })
            }
        }
    }

    private fun scoreText(config: GameConfig, score: Int, points: Int): String = when (config.mode) {
        GameMode.X01_CUSTOM -> score.toString()
        GameMode.CRICKET -> "$points pts"
        GameMode.COUNT_UP -> score.toString()
        GameMode.AROUND_THE_CLOCK -> "$score/21"
        GameMode.PRACTICE, GameMode.CHECKOUT_PRACTICE, GameMode.BOBS_27 -> score.toString()
        else -> score.toString()
    }

    fun undoLastThrow(): String {
        val g = _game.value ?: return "No active game"
        val last = runBlocking { app.db.games().throwsOfNow(g.id).lastOrNull() }
        runBlocking {
            app.db.games().deleteLastThrow(g.id)
            app.db.games().setFinished(g.id, false)
        }
        var restored = false
        if (last != null) {
            redoStack.addLast(last)
            while (redoStack.size > 50) redoStack.removeFirst()
            // If the undone throw auto-accepted a scanner dart, allow that dart to be scored again.
            inGameDartIds.remove(last.dartId)
            restored = true
        }
        refreshGame(g.id)
        log("undo: removed ${last?.segmentLabel ?: "none"}")
        return if (restored) "Undo done (${last!!.segmentLabel})" else "Undo done"
    }

    /** Re-apply the last undone throw. */
    fun redoLastThrow(): String {
        val g = _game.value ?: return "No active game"
        val t = redoStack.removeLastOrNull() ?: return "Nothing to redo"
        if (g.state.finished) return "The game is already finished"
        runBlocking {
            app.db.games().insertThrow(t.copy(id = 0))
            app.db.games().touch(g.id, System.currentTimeMillis())
        }
        refreshGame(g.id)
        val after = _game.value
        if (after != null && after.state.finished) runBlocking { app.db.games().setFinished(g.id, true) }
        log("redo: ${t.segmentLabel}")
        return "Redo: ${t.segmentLabel} (${t.score})"
    }

    fun refreshGame(id: Long? = null) {
        val gid = id ?: _game.value?.id ?: runBlocking { app.db.games().current()?.id } ?: run { _game.value = null; return }
        val ge = runBlocking { app.db.games().get(gid) } ?: run { _game.value = null; return }
        val throws = runBlocking { app.db.games().throwsOfNow(gid) }
        val config = GameConfigs.fromEntity(ge)
        val throwsCore = throws.map { DartThrow(segment = Segment.fromLabel(it.segmentLabel) ?: Segment.MISS, source = runCatching { ThrowSource.valueOf(it.source) }.getOrDefault(ThrowSource.MANUAL), confidence = it.confidence, boardXmm = it.boardXmm, boardYmm = it.boardYmm, timestampMs = it.createdAtMs) }
        var state: GameState = GameEngine.newGame(config)
        var lastOutcome: dev.dartlens.core.game.ThrowOutcome? = null
        for (t in throwsCore) {
            if (state.finished) break
            val (ns, out) = GameEngine.applyThrow(state, t)
            state = ns; lastOutcome = out
        }
        _game.value = GameView(gid, ge.mode, throws, config, state, lastOutcome, ge.finished || state.finished, canUndo = throws.isNotEmpty(), canRedo = redoStack.isNotEmpty())
    }

    // ------------------------------------------------------------------ evaluation & stats

    private fun recordEvaluation(d: DartView, corrected: String?, kind: String) {
        if (!app.settings.storeEvaluations) return
        scope.launch {
            app.db.evaluations().insert(EvaluationEntity(detectedLabel = d.label, correctedLabel = corrected, boardXmm = d.boardXmm, boardYmm = d.boardYmm, confidence = d.confidence, createdAtMs = System.currentTimeMillis(), kind = kind))
        }
    }

    private fun fmt2(v: Double): String = "%.2f".format(java.util.Locale.US, v)
    private fun fmt3(v: Double): String = "%.3f".format(java.util.Locale.US, v)

    // ------------------------------------------------------------------ snapshot

    fun snapshotJpeg(): ByteArray? = snapshotJpeg

    private fun encodeJpeg(rgb: RgbImage): ByteArray {
        val bmp = Bitmap.createBitmap(rgb.width, rgb.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(rgb.width * rgb.height)
        var i = 0
        for (p in px.indices) {
            px[p] = (0xFF shl 24) or ((rgb.data[i].toInt() and 0xFF) shl 16) or ((rgb.data[i + 1].toInt() and 0xFF) shl 8) or (rgb.data[i + 2].toInt() and 0xFF)
            i += 3
        }
        bmp.setPixels(px, 0, rgb.width, 0, 0, rgb.width, rgb.height)
        val small = Bitmap.createScaledBitmap(bmp, 480, (480.0 * rgb.height / rgb.width).roundToInt(), true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return out.toByteArray()
    }

    /** Rotate a greyscale frame clockwise by 90 or 270 degrees; the dimensions swap. */
    private fun rotateGray(src: GrayImage, deg: Int): GrayImage {
        val w = src.width; val h = src.height
        if (deg % 180 == 0) return src
        val out = ByteArray(h * w)
        for (y in 0 until h) for (x in 0 until w) {
            val v = src.data[y * w + x]
            if (deg == 90) out[x * h + (h - 1 - y)] = v else if (deg == 270) out[(w - 1 - x) * h + y] = v
        }
        return GrayImage(h, w, out)
    }

    /** Rotate an RGB frame clockwise by 90 or 270 degrees; the dimensions swap. */
    private fun rotateRgb(src: RgbImage, deg: Int): RgbImage {
        val w = src.width; val h = src.height
        if (deg % 180 == 0) return src
        val out = ByteArray(h * w * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val di = if (deg == 90) (x * h + (h - 1 - y)) * 3 else ((w - 1 - x) * h + y) * 3
            val si = (y * w + x) * 3
            out[di] = src.data[si]; out[di + 1] = src.data[si + 1]; out[di + 2] = src.data[si + 2]
        }
        return RgbImage(h, w, out)
    }
}

data class GameView(
    val id: Long,
    val mode: String,
    val throws: List<ThrowEntity>,
    val config: GameConfig,
    val state: GameState,
    val lastOutcome: dev.dartlens.core.game.ThrowOutcome?,
    val finished: Boolean,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false
)

/** Small helper to build the camera-movement fingerprint from a live frame. */
object SyntheticFingerprint {
    fun of(gray: GrayImage, fpW: Int, fpH: Int): ByteArray {
        val small = ImageOps.scaledToWidth(gray, fpW)
        require(small.width == fpW)
        if (small.height == fpH) return small.data.copyOf()
        // Resample the height if the aspect ratio does not match the stored geometry.
        val out = ByteArray(fpW * fpH)
        for (y in 0 until fpH) {
            val sy = (y.toDouble() * (small.height - 1) / (fpH - 1).coerceAtLeast(1)).roundToInt().coerceIn(0, small.height - 1)
            System.arraycopy(small.data, sy * fpW, out, y * fpW, fpW)
        }
        return out
    }
}
