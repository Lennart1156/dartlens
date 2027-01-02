package dev.dartlens.app.data

import android.util.Base64
import dev.dartlens.app.DartLensApp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * JSON backup and restore of settings, calibration profiles and recorded matches.
 * The admin PIN is never exported. Fingerprints are stored as Base64 so camera-move detection
 * keeps working after a restore. Restore validates the schema before it replaces anything.
 */
object Backup {
    const val SCHEMA = 1
    const val VERSION = "3.1.0"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun str(o: JsonObject, key: String): String? = o[key]?.jsonPrimitive?.contentOrNull
    private fun int(o: JsonObject, key: String): Int? = o[key]?.jsonPrimitive?.intOrNull
    private fun long(o: JsonObject, key: String): Long? = o[key]?.jsonPrimitive?.longOrNull
    private fun dbl(o: JsonObject, key: String): Double? = o[key]?.jsonPrimitive?.doubleOrNull
    private fun bool(o: JsonObject, key: String): Boolean? = o[key]?.jsonPrimitive?.booleanOrNull

    fun export(app: DartLensApp): String {
        val s = app.settings
        val cals = runBlocking { app.db.calibrations().list() }
        val games = runBlocking { app.db.games().listNow() }
        val throws = runBlocking { app.db.games().allThrowsNow() }
        val root = buildJsonObject {
            put("app", "DartLens")
            put("version", VERSION)
            put("schema", SCHEMA)
            put("exportedAt", System.currentTimeMillis())
            put("settings", buildJsonObject {
                put("theme", s.theme); put("accent", s.accent); put("density", s.density)
                put("processingWidth", s.processingWidth); put("acceptConfidence", s.acceptConfidence.toDouble())
                put("boundaryGuardMm", s.boundaryGuardMm.toDouble()); put("cameraShiftThreshold", s.cameraShiftThreshold.toDouble())
                put("scannerSensitivity", s.scannerSensitivity.toDouble()); put("cameraLens", s.cameraLens)
                put("showGuide", s.showGuide); put("autoDetect", s.autoDetect); put("keepScreenOn", s.keepScreenOn)
                put("soundEnabled", s.soundEnabled); put("animationsEnabled", s.animationsEnabled)
                put("voiceCaller", s.voiceCaller); put("favouriteDouble", s.favouriteDouble)
                put("storeEvaluations", s.storeEvaluations)
                put("dashboardWidgets", s.dashboardWidgets); put("dashboardHidden", s.dashboardHidden)
                put("hostName", s.hostName); put("guestPermission", s.guestPermission); put("serverPort", s.serverPort)
            })
            putJsonArray("calibrations") {
                for (c in cals) add(buildJsonObject {
                    put("id", c.id); put("name", c.name); put("cameraId", c.cameraId)
                    put("calibWidth", c.calibWidth); put("calibHeight", c.calibHeight); put("points", c.points)
                    put("quality", c.quality); put("createdAtMs", c.createdAtMs); put("autoDetected", c.autoDetected)
                    put("fingerprint", c.fingerprint?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: "")
                    put("fingerprintWidth", c.fingerprintWidth); put("fingerprintHeight", c.fingerprintHeight)
                    put("notes", c.notes); put("active", c.active)
                    put("distortionK1", c.distortionK1); put("distortionK2", c.distortionK2)
                })
            }
            putJsonArray("games") {
                for (g in games) add(buildJsonObject {
                    put("id", g.id); put("mode", g.mode); put("playerNames", g.playerNames)
                    put("doubleOut", g.doubleOut); put("countUpRounds", g.countUpRounds); put("atcIncludeBull", g.atcIncludeBull)
                    put("createdAtMs", g.createdAtMs); put("finished", g.finished)
                    put("startScore", g.startScore); put("doubleIn", g.doubleIn); put("masterOut", g.masterOut)
                    put("legsToWin", g.legsToWin); put("setsToWin", g.setsToWin)
                    put("practiceDrill", g.practiceDrill); put("practiceTarget", g.practiceTarget)
                    put("practiceRounds", g.practiceRounds); put("practiceSeed", g.practiceSeed)
                    put("bobIncludesBull", g.bobIncludesBull); put("botPlayer", g.botPlayer); put("botAverage", g.botAverage)
                    put("updatedAtMs", g.updatedAtMs)
                })
            }
            putJsonArray("throws") {
                for (t in throws) add(buildJsonObject {
                    put("id", t.id); put("gameId", t.gameId); put("segmentLabel", t.segmentLabel); put("score", t.score)
                    put("source", t.source); put("confidence", t.confidence); put("autoAccepted", t.autoAccepted)
                    put("recovered", t.recovered); put("boardXmm", t.boardXmm); put("boardYmm", t.boardYmm)
                    put("dartId", t.dartId); put("createdAtMs", t.createdAtMs); put("originalLabel", t.originalLabel)
                })
            }
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    /** Validate and restore a backup. Returns a user-facing message. */
    fun restore(app: DartLensApp, text: String): String {
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            return "Restore failed: the file is not valid JSON."
        }
        if (str(root, "app") != "DartLens" || int(root, "schema") != SCHEMA) {
            return "Restore failed: this is not a DartLens 3.0 backup file (schema ${SCHEMA})."
        }
        val settings = root["settings"]?.let { runCatching { it.jsonObject }.getOrNull() }
        val calsJson = root["calibrations"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: JsonArray(emptyList())
        val gamesJson = root["games"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: JsonArray(emptyList())
        val throwsJson = root["throws"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: JsonArray(emptyList())

        // Parse everything first: nothing is deleted when any row is malformed.
        val cals = ArrayList<CalibrationEntity>()
        val games = ArrayList<GameEntity>()
        val throws = ArrayList<ThrowEntity>()
        try {
            for (el in calsJson) {
                val o = el.jsonObject
                val id = long(o, "id") ?: 0
                val w = int(o, "calibWidth") ?: 0
                val h = int(o, "calibHeight") ?: 0
                val points = str(o, "points") ?: continue
                if (w <= 0 || h <= 0 || points.split(",").size != 10) continue
                val fpText = str(o, "fingerprint") ?: ""
                val fp = if (fpText.isBlank()) null else runCatching { Base64.decode(fpText, Base64.NO_WRAP) }.getOrNull()
                cals.add(CalibrationEntity(
                    id = id, name = str(o, "name") ?: "Restored", cameraId = str(o, "cameraId") ?: "default",
                    calibWidth = w, calibHeight = h, points = points, quality = dbl(o, "quality") ?: 0.0,
                    createdAtMs = long(o, "createdAtMs") ?: System.currentTimeMillis(), autoDetected = bool(o, "autoDetected") ?: false,
                    fingerprint = fp, fingerprintWidth = int(o, "fingerprintWidth") ?: 0, fingerprintHeight = int(o, "fingerprintHeight") ?: 0,
                    notes = str(o, "notes") ?: "", active = bool(o, "active") ?: false,
                    distortionK1 = dbl(o, "distortionK1") ?: 0.0, distortionK2 = dbl(o, "distortionK2") ?: 0.0
                ))
            }
            for (el in gamesJson) {
                val o = el.jsonObject
                games.add(GameEntity(
                    id = long(o, "id") ?: 0, mode = str(o, "mode") ?: "X01_501", playerNames = str(o, "playerNames") ?: "Player 1",
                    doubleOut = bool(o, "doubleOut") ?: true, countUpRounds = int(o, "countUpRounds") ?: 8,
                    atcIncludeBull = bool(o, "atcIncludeBull") ?: true, createdAtMs = long(o, "createdAtMs") ?: System.currentTimeMillis(),
                    finished = bool(o, "finished") ?: false, startScore = int(o, "startScore") ?: 0,
                    doubleIn = bool(o, "doubleIn") ?: false, masterOut = bool(o, "masterOut") ?: false,
                    legsToWin = int(o, "legsToWin") ?: 1, setsToWin = int(o, "setsToWin") ?: 1,
                    practiceDrill = str(o, "practiceDrill") ?: "AROUND_THE_CLOCK", practiceTarget = str(o, "practiceTarget") ?: "",
                    practiceRounds = int(o, "practiceRounds") ?: 5, practiceSeed = int(o, "practiceSeed") ?: 1,
                    bobIncludesBull = bool(o, "bobIncludesBull") ?: true,
                    botPlayer = int(o, "botPlayer") ?: -1,
                    botAverage = dbl(o, "botAverage") ?: 0.0, updatedAtMs = long(o, "updatedAtMs") ?: 0
                ))
            }
            for (el in throwsJson) {
                val o = el.jsonObject
                throws.add(ThrowEntity(
                    id = long(o, "id") ?: 0, gameId = long(o, "gameId") ?: continue, segmentLabel = str(o, "segmentLabel") ?: continue,
                    score = int(o, "score") ?: 0, source = str(o, "source") ?: "MANUAL", confidence = dbl(o, "confidence") ?: 1.0,
                    autoAccepted = bool(o, "autoAccepted") ?: false, recovered = bool(o, "recovered") ?: false,
                    boardXmm = dbl(o, "boardXmm") ?: 0.0, boardYmm = dbl(o, "boardYmm") ?: 0.0,
                    dartId = long(o, "dartId") ?: 0, createdAtMs = long(o, "createdAtMs") ?: 0,
                    originalLabel = str(o, "originalLabel")
                ))
            }
        } catch (e: Exception) {
            return "Restore failed: a record in the backup is damaged (${e.message ?: "parse error"}). Nothing was changed."
        }

        runBlocking {
            app.db.calibrations().clearAll()
            for (c in cals) app.db.calibrations().insert(c)
            app.db.games().clearAllThrows()
            app.db.games().clearAllGames()
            for (g in games) app.db.games().insert(g)
            if (throws.isNotEmpty()) app.db.games().insertThrows(throws)
        }
        if (settings != null) applySettings(app, settings)
        app.coordinator.applyScannerSettings()
        runBlocking { app.coordinator.reloadCalibrationFromDb() }
        return "Restored ${cals.size} calibration profiles, ${games.size} matches and ${throws.size} throws."
    }

    private fun applySettings(app: DartLensApp, o: JsonObject) {
        val s = app.settings
        str(o, "theme")?.let { s.theme = it }
        str(o, "accent")?.let { s.accent = it }
        str(o, "density")?.let { s.density = it }
        int(o, "processingWidth")?.let { s.processingWidth = it.coerceIn(480, 960) }
        dbl(o, "acceptConfidence")?.let { s.acceptConfidence = it.toFloat() }
        dbl(o, "boundaryGuardMm")?.let { s.boundaryGuardMm = it.toFloat() }
        dbl(o, "cameraShiftThreshold")?.let { s.cameraShiftThreshold = it.toFloat() }
        dbl(o, "scannerSensitivity")?.let { s.scannerSensitivity = it.toFloat() }
        str(o, "cameraLens")?.let { s.cameraLens = it }
        bool(o, "showGuide")?.let { s.showGuide = it }
        bool(o, "autoDetect")?.let { s.autoDetect = it }
        bool(o, "keepScreenOn")?.let { s.keepScreenOn = it }
        bool(o, "soundEnabled")?.let { s.soundEnabled = it }
        bool(o, "voiceCaller")?.let { s.voiceCaller = it }
        int(o, "favouriteDouble")?.let { s.favouriteDouble = it }
        bool(o, "animationsEnabled")?.let { s.animationsEnabled = it }
        bool(o, "storeEvaluations")?.let { s.storeEvaluations = it }
        str(o, "dashboardWidgets")?.let { s.dashboardWidgets = it }
        str(o, "dashboardHidden")?.let { s.dashboardHidden = it }
        str(o, "hostName")?.let { s.hostName = it }
        str(o, "guestPermission")?.let { s.guestPermission = if (it == "view") "view" else "control" }
        int(o, "serverPort")?.let { s.serverPort = it.coerceIn(1024, 65535); app.serverPort.value = s.serverPort }
        app.themeFlow.value = s.theme
        app.accentFlow.value = s.accent
        app.densityFlow.value = s.density
    }
}
