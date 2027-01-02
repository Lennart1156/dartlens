package dev.dartlens.app

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import dev.dartlens.app.data.AppDatabase
import dev.dartlens.app.scan.ScanCoordinator
import dev.dartlens.app.server.WebServer
import dev.dartlens.core.calibration.CameraCalibration
import dev.dartlens.core.calibration.CalibrationPoints
import dev.dartlens.core.geometry.Vec2
import dev.dartlens.core.scanner.ScanConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Convert between the core calibration type and its database row. */
object CalibrationMapper {
    fun toEntity(cal: CameraCalibration, name: String, active: Boolean): dev.dartlens.app.data.CalibrationEntity {
        val p = cal.points
        val txt = listOf(p.center, p.top20, p.right6, p.bottom3, p.left11).joinToString(",") { "${it.x},${it.y}" }
        return dev.dartlens.app.data.CalibrationEntity(
            id = cal.id, name = name, cameraId = cal.cameraId, calibWidth = cal.calibWidth, calibHeight = cal.calibHeight,
            points = txt, quality = cal.quality, createdAtMs = cal.createdAtMs, autoDetected = cal.autoDetected,
            fingerprint = cal.fingerprint, fingerprintWidth = cal.fingerprintWidth, fingerprintHeight = cal.fingerprintHeight,
            notes = cal.notes, active = active, distortionK1 = cal.distortionK1, distortionK2 = cal.distortionK2
        )
    }

    fun toCalibration(e: dev.dartlens.app.data.CalibrationEntity): CameraCalibration? {
        val v = e.points.split(",").mapNotNull { it.trim().toDoubleOrNull() }
        if (v.size != 10) return null
        val pts = CalibrationPoints(
            center = Vec2(v[0], v[1]), top20 = Vec2(v[2], v[3]), right6 = Vec2(v[4], v[5]),
            bottom3 = Vec2(v[6], v[7]), left11 = Vec2(v[8], v[9])
        )
        return CameraCalibration(
            id = e.id, name = e.name, cameraId = e.cameraId, calibWidth = e.calibWidth, calibHeight = e.calibHeight,
            points = pts, quality = e.quality, createdAtMs = e.createdAtMs, autoDetected = e.autoDetected,
            fingerprint = e.fingerprint, fingerprintWidth = e.fingerprintWidth, fingerprintHeight = e.fingerprintHeight,
            notes = e.notes, distortionK1 = e.distortionK1, distortionK2 = e.distortionK2
        )
    }
}

/** Admin PIN and host settings, kept in SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("dartlens_settings", Context.MODE_PRIVATE)

    var adminPin: String?
        get() = prefs.getString("admin_pin", null)
        set(value) { prefs.edit().putString("admin_pin", value).apply() }

    /** Permission granted to guests that do not sign in as admin: "control" or "view". */
    var guestPermission: String
        get() = prefs.getString("guest_permission", "control") ?: "control"
        set(value) { prefs.edit().putString("guest_permission", value).apply() }

    var hostName: String
        get() = prefs.getString("host_name", android.os.Build.MODEL ?: "Android") ?: "Android"
        set(value) { prefs.edit().putString("host_name", value).apply() }

    var serverPort: Int
        get() = prefs.getInt("server_port", 8080)
        set(value) { prefs.edit().putInt("server_port", value).apply() }

    var processingWidth: Int
        get() = prefs.getInt("processing_width", 640)
        set(value) { prefs.edit().putInt("processing_width", value).apply() }

    /** Minimum confidence (0.55..0.95) for accepting a dart without review. */
    var acceptConfidence: Float
        get() = prefs.getFloat("accept_confidence", 0.70f).coerceIn(0.55f, 0.95f)
        set(value) { prefs.edit().putFloat("accept_confidence", value.coerceIn(0.55f, 0.95f)).apply() }

    /** Darts closer than this to a scoring line wait for review, in mm (1.0..6.0). */
    var boundaryGuardMm: Float
        get() = prefs.getFloat("boundary_guard_mm", 2.5f).coerceIn(1.0f, 6.0f)
        set(value) { prefs.edit().putFloat("boundary_guard_mm", value.coerceIn(1.0f, 6.0f)).apply() }

    /** Camera-shift match threshold (0.85..0.98). Lower catches smaller moves sooner. */
    var cameraShiftThreshold: Float
        get() = prefs.getFloat("camera_shift_threshold", 0.92f).coerceIn(0.85f, 0.98f)
        set(value) { prefs.edit().putFloat("camera_shift_threshold", value.coerceIn(0.85f, 0.98f)).apply() }

    /** Show the red/green camera position ring and guidance. */
    var showGuide: Boolean
        get() = prefs.getBoolean("show_guide", true)
        set(value) { prefs.edit().putBoolean("show_guide", value).apply() }

    /** Find, fit and calibrate the board automatically while the camera runs. */
    var autoDetect: Boolean
        get() = prefs.getBoolean("auto_detect", true)
        set(value) { prefs.edit().putBoolean("auto_detect", value).apply() }

    /** Keep the screen on while the app is open. */
    var keepScreenOn: Boolean
        get() = prefs.getBoolean("keep_screen_on", true)
        set(value) { prefs.edit().putBoolean("keep_screen_on", value).apply() }

    /** Accent colour name: "red", "amber", "blue", "teal", "violet" or "green". */
    var accent: String
        get() = prefs.getString("accent", "red") ?: "red"
        set(value) { prefs.edit().putString("accent", ACCENTS.getOrDefault(value, "red")).apply() }

    /** Theme: "dark" (default), "light" or "system". */
    var theme: String
        get() = prefs.getString("theme", "dark") ?: "dark"
        set(value) { prefs.edit().putString("theme", if (value in setOf("dark", "light", "system")) value else "dark").apply() }

    /** Interface density: "comfortable" (default) or "compact". */
    var density: String
        get() = prefs.getString("density", "comfortable") ?: "comfortable"
        set(value) { prefs.edit().putString("density", if (value == "compact") "compact" else "comfortable").apply() }

    /** Scanner sensitivity 0.6..1.4: higher lowers the pixel difference threshold (fainter darts, more noise risk). */
    var scannerSensitivity: Float
        get() = prefs.getFloat("scanner_sensitivity", 1.0f).coerceIn(0.6f, 1.4f)
        set(value) { prefs.edit().putFloat("scanner_sensitivity", value.coerceIn(0.6f, 1.4f)).apply() }

    /** Camera lens: "back" (default) or "front". */
    var cameraLens: String
        get() = prefs.getString("camera_lens", "back") ?: "back"
        set(value) { prefs.edit().putString("camera_lens", if (value == "front") "front" else "back").apply() }

    var soundEnabled: Boolean
        get() = prefs.getBoolean("sound_enabled", true)
        set(value) { prefs.edit().putBoolean("sound_enabled", value).apply() }

    /** Speak scores, busts, checkouts and game shots with the phone text-to-speech engine. */
    var voiceCaller: Boolean
        get() = prefs.getBoolean("voice_caller", false)
        set(value) { prefs.edit().putBoolean("voice_caller", value).apply() }

    /** Favourite checkout double: 0 = none, 1..20 = Dn, 25 = bull. */
    var favouriteDouble: Int
        get() = prefs.getInt("favourite_double", 0)
        set(value) { prefs.edit().putInt("favourite_double", if (value in 1..20 || value == 25) value else 0).apply() }

    var animationsEnabled: Boolean
        get() = prefs.getBoolean("animations_enabled", true)
        set(value) { prefs.edit().putBoolean("animations_enabled", value).apply() }

    /** Store scanner corrections and accepted low-confidence darts in the local evaluation log. */
    var storeEvaluations: Boolean
        get() = prefs.getBoolean("store_evaluations", true)
        set(value) { prefs.edit().putBoolean("store_evaluations", value).apply() }

    /** Dashboard widget order and hidden widgets for the web dashboard (CSV of widget ids). */
    var dashboardWidgets: String
        get() = prefs.getString("dashboard_widgets", "") ?: ""
        set(value) { prefs.edit().putString("dashboard_widgets", value.take(400)).apply() }

    var dashboardHidden: String
        get() = prefs.getString("dashboard_hidden", "") ?: ""
        set(value) { prefs.edit().putString("dashboard_hidden", value.take(400)).apply() }

    /** Scanner configuration built from the saved options. */
    fun scannerConfig(confirmFrames: Int = 3): ScanConfig {
        val base = ScanConfig()
        val sens = scannerSensitivity.toDouble()
        return base.copy(
            processingWidth = processingWidth.coerceIn(480, 960),
            diffThreshold = base.diffThreshold / sens,
            edgeSuppression = base.edgeSuppression / sens,
            acceptConfidence = acceptConfidence.toDouble(),
            boundaryGuardMm = boundaryGuardMm.toDouble(),
            cameraShiftThreshold = cameraShiftThreshold.toDouble(),
            confirmFrames = confirmFrames
        )
    }

    fun snapshot(): Map<String, Any> = mapOf(
        "adminPinSet" to (adminPin != null), "guestPermission" to guestPermission, "hostName" to hostName,
        "serverPort" to serverPort, "processingWidth" to processingWidth, "acceptConfidence" to acceptConfidence.toDouble(),
        "boundaryGuardMm" to boundaryGuardMm.toDouble(), "cameraShiftThreshold" to cameraShiftThreshold.toDouble(),
        "showGuide" to showGuide, "autoDetect" to autoDetect, "keepScreenOn" to keepScreenOn, "accent" to accent, "theme" to theme,
        "density" to density, "scannerSensitivity" to scannerSensitivity.toDouble(), "cameraLens" to cameraLens,
        "soundEnabled" to soundEnabled, "animationsEnabled" to animationsEnabled, "storeEvaluations" to storeEvaluations,
        "voiceCaller" to voiceCaller, "favouriteDouble" to favouriteDouble,
        "dashboardWidgets" to dashboardWidgets, "dashboardHidden" to dashboardHidden
    )

    companion object {
        val ACCENTS = mapOf("red" to "red", "amber" to "amber", "blue" to "blue", "teal" to "teal", "violet" to "violet", "green" to "green")
    }
}

class DartLensApp : Application() {
    lateinit var db: AppDatabase
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var coordinator: ScanCoordinator
        private set
    lateinit var server: WebServer
        private set
    lateinit var voice: VoiceCaller
        private set

    /** Whether the user wants the scanner (camera) to run. */
    val scannerEnabled = MutableStateFlow(false)
    val serverRunning = MutableStateFlow(false)
    val serverPort = MutableStateFlow(8080)
    val errorMessage = MutableStateFlow<String?>(null)
    val themeFlow = MutableStateFlow("dark")
    val accentFlow = MutableStateFlow("red")
    val densityFlow = MutableStateFlow("comfortable")

    override fun onCreate() {
        super.onCreate()
        db = AppDatabase.open(this)
        settings = AppSettings(this)
        coordinator = ScanCoordinator(this)
        server = WebServer(this)
        voice = VoiceCaller(this)
        serverPort.value = settings.serverPort
    }

    val stateFlow: StateFlow<*> get() = coordinator.state
}
