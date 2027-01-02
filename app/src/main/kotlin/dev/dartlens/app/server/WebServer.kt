package dev.dartlens.app.server

import dev.dartlens.app.DartLensApp
import dev.dartlens.app.data.Backup
import dev.dartlens.app.data.DeviceEntity
import dev.dartlens.app.data.GameEntity
import dev.dartlens.app.data.StatsRepository
import dev.dartlens.app.scan.DartView
import dev.dartlens.app.scan.GameView
import dev.dartlens.app.scan.ScanUiState
import dev.dartlens.core.game.CareerStats
import dev.dartlens.core.game.CheckoutCalculator
import dev.dartlens.core.game.GameConfig
import dev.dartlens.core.game.GameMode
import dev.dartlens.core.game.PracticeDrill
import dev.dartlens.core.game.StatsEngine
import dev.dartlens.core.game.StatsFilter
import dev.dartlens.core.scanner.ScannerSelfTest
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
import kotlinx.serialization.json.putJsonObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** LAN address discovery. */
object LanAddress {
    fun candidates(): List<String> {
        val out = ArrayList<String>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (host.startsWith("169.254.")) continue
                        out.add(host)
                    }
                }
            }
        } catch (_: Exception) { }
        return out.distinct()
    }
}

/** Renders a QR code as PNG bytes with ZXing (bundled in the APK, no network). */
private fun qrPng(text: String, size: Int): ByteArray? = try {
    val hints = mapOf(com.google.zxing.EncodeHintType.MARGIN to 1, com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size, hints)
    val w = matrix.width; val h = matrix.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) pixels[y * w + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    val out = java.io.ByteArrayOutputStream()
    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
    out.toByteArray()
} catch (e: Exception) { null }

private data class ClientInfo(
    val id: String, val address: String, val userAgent: String,
    var name: String, var admin: Boolean, var permission: String = "inherit"
)

/**
 * Embedded LAN server: serves the offline web dashboard from the APK assets, a REST API for
 * dashboard, games, statistics, calibration, diagnostics, backup and lobby management, and a
 * WebSocket that pushes live state and answers ping frames for connection quality.
 */
class WebServer(private val app: DartLensApp) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var server: ApplicationEngine? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clients = ConcurrentHashMap<String, WebSocketSession>()
    private val clientInfo = ConcurrentHashMap<String, ClientInfo>()
    private val tokens = ConcurrentHashMap<String, Boolean>()
    private var lastWsState = ""

    val isRunning: Boolean get() = server != null

    fun start(port: Int): String {
        if (server != null) return "Server is already running"
        return try {
            val s = embeddedServer(CIO, port = port, host = "0.0.0.0") { module() }
            s.start(wait = false)
            server = s
            app.serverRunning.value = true
            app.serverPort.value = port
            app.settings.serverPort = port
            app.coordinator.log("LAN server started on port $port")
            scope.launch { broadcastLoop() }
            val hosts = LanAddress.candidates()
            "LAN server started: " + (if (hosts.isEmpty()) "http://127.0.0.1:$port" else hosts.joinToString("  ") { "http://$it:$port" })
        } catch (e: Exception) {
            server = null
            app.serverRunning.value = false
            "Server failed to start on port $port: ${e.message}"
        }
    }

    fun stop(): String {
        try { server?.stop(200, 500) } catch (_: Exception) { }
        server = null
        app.serverRunning.value = false
        clients.clear()
        clientInfo.clear()
        app.coordinator.log("LAN server stopped")
        return "LAN server stopped"
    }

    fun activeClients(): List<Map<String, Any?>> = clientInfo.values.map {
        mapOf("id" to it.id, "name" to it.name, "address" to it.address, "permission" to effectivePermission(it), "admin" to it.admin)
    }

    fun connectedDeviceCount(): Int = clients.size

    /** Host-side device management used by the Android Network screen. */
    fun hostKick(id: String): String = kickDevice(id)
    fun hostSetPermission(id: String, permission: String): String = setDevicePermission(id, permission)

    private fun effectivePermission(c: ClientInfo): String = if (c.permission == "inherit") app.settings.guestPermission else c.permission

    private fun Application.module() {
        install(WebSockets)
        install(ContentNegotiation) { json(json) }
        routing {
            get("/") { call.serveAsset("index.html") }
            get("/api/status") { call.respondJson(stateJson()) }
            get("/api/snapshot.jpg") { call.serveSnapshot() }
            get("/api/benchmark") { call.serveAsset("data/benchmark.json") }
            get("/api/qr.png") {
                val text = call.request.queryParameters["text"] ?: ""
                val png = if (text.isBlank()) null else qrPng(text.take(300), 480)
                if (png == null) call.respondText("Bad QR request", status = HttpStatusCode.BadRequest) else call.respondBytes(png, ContentType.Image.PNG)
            }
            post("/api/auth") {
                val body = parseBody(call.receiveText())
                val pin = str(body, "pin")
                val adminPin = app.settings.adminPin
                if (adminPin == null) {
                    val t = UUID.randomUUID().toString(); tokens[t] = true
                    call.respondJson(buildJsonObject { put("ok", true); put("token", t); put("role", "host") })
                } else if (pin == adminPin) {
                    val t = UUID.randomUUID().toString(); tokens[t] = true
                    call.respondJson(buildJsonObject { put("ok", true); put("token", t); put("role", "admin") })
                } else {
                    call.respondJson(buildJsonObject { put("ok", false); put("error", "Wrong PIN") })
                }
            }
            route("/api") {
                get("/checkout") {
                    val score = call.request.queryParameters["score"]?.toIntOrNull()
                    val doubleOut = call.request.queryParameters["doubleOut"] != "false"
                    val route = score?.let { CheckoutCalculator.suggest(it, 3, doubleOut) }
                    call.respondJson(buildJsonObject {
                        put("score", score ?: 0); put("doubleOut", doubleOut)
                        if (route == null) put("route", JsonPrimitive(null as String?)) else putJsonArray("route") { route.darts.forEach { add(JsonPrimitive(it.label)) } }
                    })
                }
                // ---- game ----
                post("/game/new") { withControl(call) { body -> call.respondJson(simple(newGameFromBody(body))) } }
                post("/game/throw") { withControl(call) { body -> call.respondJson(simple(app.coordinator.manualThrow(str(body, "label") ?: ""))) } }
                post("/game/undo") { withControl(call) { _ -> call.respondJson(simple(app.coordinator.undoLastThrow())) } }
                post("/game/redo") { withControl(call) { _ -> call.respondJson(simple(app.coordinator.redoLastThrow())) } }
                post("/game/correct") { withControl(call) { body -> call.respondJson(simple(app.coordinator.correctLastThrow(str(body, "label") ?: ""))) } }
                post("/game/end") { withControl(call) { _ -> call.respondJson(simple(app.coordinator.endGame())) } }
                post("/game/resume") { withControl(call) { _ -> call.respondJson(simple(app.coordinator.resumeGame())) } }
                post("/game/rematch") { withControl(call) { _ -> call.respondJson(simple(app.coordinator.rematch())) } }
                get("/games") { call.respondJson(gamesJson()) }
                get("/games/{id}") { call.respondJson(gameDetailJson(call.parameters["id"]?.toLongOrNull())) }
                get("/stats") {
                    val q = call.request.queryParameters
                    call.respondJson(statsJson(q["from"]?.toLongOrNull(), q["to"]?.toLongOrNull(), q["mode"], q["player"], q["matchId"]?.toLongOrNull()))
                }
                // ---- scan and calibration ----
                post("/scan/reset") { withAdmin(call) { _ -> app.coordinator.resetBackground(); call.respondJson(simple("Background reset")) } }
                post("/pending/{id}/accept") { withControl(call) { body, id -> call.respondJson(simple(app.coordinator.acceptPending(id, str(body, "label")))) } }
                post("/pending/{id}/reject") { withControl(call) { _, id -> call.respondJson(simple(app.coordinator.rejectPending(id))) } }
                post("/calibrate/auto") { withAdmin(call) { _ -> call.respondJson(simple(app.coordinator.autoCalibrate())) } }
                post("/calibrate/confirm") { withAdmin(call) { _ -> call.respondJson(simple(app.coordinator.confirmAutoCalibration())) } }
                post("/calibrate/discard") { withAdmin(call) { _ -> call.respondJson(simple(app.coordinator.discardAutoCalibration())) } }
                post("/calibrate/manual") { withAdmin(call) { body ->
                    val pts = body["points"]?.let { runCatching { it.jsonArray }.getOrNull() }?.mapNotNull { el ->
                        val a = runCatching { el.jsonArray }.getOrNull() ?: return@mapNotNull null
                        if (a.size < 2) null else a[0].jsonPrimitive.doubleOrNull to a[1].jsonPrimitive.doubleOrNull
                    }?.takeIf { p -> p.all { it.first != null && it.second != null } }?.map { it.first!! to it.second!! }
                    val w = int(body, "width") ?: app.coordinator.state.value.frameWidth.takeIf { it > 0 } ?: 960
                    val h = int(body, "height") ?: app.coordinator.state.value.frameHeight.takeIf { it > 0 } ?: 540
                    if (pts == null || pts.size != 5) call.respondJson(simple("Five points are needed")) else call.respondJson(simple(app.coordinator.manualCalibrate(pts, w, h, str(body, "name") ?: "Manual", dbl(body, "distortionK1") ?: 0.0, dbl(body, "distortionK2") ?: 0.0)))
                } }
                post("/calibrate/distortion") { withAdmin(call) { body ->
                    val k1 = dbl(body, "k1") ?: 0.0
                    val k2 = dbl(body, "k2") ?: 0.0
                    call.respondJson(simple(app.coordinator.setCalibrationDistortion(k1, k2)))
                } }
                get("/calibrations") { call.respondJson(calibrationsJson()) }
                post("/calibrations/{id}/activate") { val id = call.parameters["id"]?.toLongOrNull() ?: 0; call.respondJson(simple(app.coordinator.activateCalibration(id) ?: "Activated")) }
                delete("/calibrations/{id}") { withAdmin(call) { _ -> app.coordinator.deleteCalibration(call.parameters["id"]?.toLongOrNull() ?: 0); call.respondJson(simple("Deleted")) } }
                // ---- network / lobby ----
                get("/devices") { call.respondJson(devicesJson()) }
                get("/lobby") { call.respondJson(lobbyJson()) }
                post("/devices/{id}/kick") { withAdmin(call) { _, id -> call.respondJson(simple(kickDevice(id.toString()))) } }
                post("/devices/{id}/permission") { withAdmin(call) { body, id -> call.respondJson(simple(setDevicePermission(id.toString(), str(body, "permission") ?: "inherit"))) } }
                // ---- diagnostics ----
                get("/diagnostics") { call.respondJson(diagnosticsJson(app.coordinator.state.value)) }
                get("/diagnostics/logs") {
                    val text = app.coordinator.diagnosticLog().ifBlank { "No diagnostic entries yet." }
                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"dartlens-diagnostics.log\"")
                    call.respondText(text, ContentType.Text.Plain)
                }
                post("/diagnostics/selftest") {
                    if (!adminCall(call)) { call.respondJson(simpleError("Admin PIN required")); return@post }
                    call.respondJson(selfTestJson())
                }
                // ---- backup / restore ----
                get("/backup") {
                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"dartlens-backup.json\"")
                    call.respondText(Backup.export(app), ContentType.Application.Json)
                }
                post("/restore") {
                    if (!adminCall(call)) { call.respondJson(simpleError("Admin PIN required")); return@post }
                    val text = call.receiveText()
                    val msg = Backup.restore(app, text)
                    val ok = msg.startsWith("Restored")
                    app.coordinator.log("restore: $msg")
                    call.respondJson(buildJsonObject { put("ok", ok); put("message", msg); if (!ok) put("error", msg) })
                }
                // ---- misc ----
                get("/eval") { call.respondJson(evalJson()) }
                get("/settings") { call.respondJson(settingsJson()) }
                post("/settings") { withAdmin(call) { body ->
                    applySettings(body)
                    call.respondJson(simple("Settings saved."))
                } }
            }
            webSocket("/ws") {
                val id = UUID.randomUUID().toString()
                val addr = call.request.local.remoteAddress
                clients[id] = this
                clientInfo[id] = ClientInfo(id, addr, call.request.headers["User-Agent"] ?: "browser", "Device", app.settings.adminPin == null)
                try {
                    send(Frame.Text(stateJson().toString()))
                    for (frame in incoming) {
                        if (frame is Frame.Text) handleWsMessage(this, id, frame.readText())
                    }
                } catch (_: Exception) {
                } finally {
                    clients.remove(id)
                    val info = clientInfo.remove(id)
                    try { close(CloseReason(CloseReason.Codes.NORMAL, "bye")) } catch (_: Exception) { }
                    if (info != null) recordDevice(info)
                }
            }
            get("/{path...}") { val p = call.parameters.getAll("path")?.joinToString("/") ?: "index.html"; call.serveAsset(p) }
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun parseBody(text: String): JsonObject = try { json.parseToJsonElement(text).jsonObject } catch (e: Exception) { JsonObject(emptyMap()) }

    private fun simple(message: String) = buildJsonObject { put("ok", true); put("message", message) }
    private fun simpleError(error: String) = buildJsonObject { put("ok", false); put("error", error); put("message", error) }

    private fun str(o: JsonObject, key: String): String? = o[key]?.jsonPrimitive?.contentOrNull
    private fun int(o: JsonObject, key: String): Int? = o[key]?.jsonPrimitive?.intOrNull ?: o[key]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
    private fun dbl(o: JsonObject, key: String): Double? = o[key]?.jsonPrimitive?.doubleOrNull ?: o[key]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
    private fun bool(o: JsonObject, key: String, def: Boolean): Boolean {
        val p = o[key]?.jsonPrimitive ?: return def
        p.booleanOrNull?.let { return it }
        return when (p.contentOrNull?.lowercase()) { "false" -> false; "true" -> true; else -> def }
    }

    private fun parseMode(name: String?): GameMode = when (name?.uppercase()) {
        "X01_501", "501" -> GameMode.X01_501
        "X01_301", "301" -> GameMode.X01_301
        "X01_701", "701" -> GameMode.X01_701
        "X01_1001", "1001" -> GameMode.X01_1001
        "X01_CUSTOM", "CUSTOM" -> GameMode.X01_CUSTOM
        "CRICKET" -> GameMode.CRICKET
        "COUNT_UP", "COUNTUP" -> GameMode.COUNT_UP
        "AROUND_THE_CLOCK", "ATC" -> GameMode.AROUND_THE_CLOCK
        "PRACTICE" -> GameMode.PRACTICE
        "CHECKOUT_PRACTICE", "CHECKOUT" -> GameMode.CHECKOUT_PRACTICE
        "BOBS_27", "BOBS27" -> GameMode.BOBS_27
        "SHANGHAI" -> GameMode.SHANGHAI
        else -> GameMode.X01_501
    }

    private fun playerList(body: JsonObject): List<String> {
        val arr = runCatching { body["players"]?.jsonArray }.getOrNull() ?: return listOf("Player 1")
        return arr.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { n -> n.isNotEmpty() } }.ifEmpty { listOf("Player 1") }.take(4)
    }

    private fun configFromBody(body: JsonObject): Pair<GameConfig?, String?> {
        val mode = parseMode(str(body, "mode"))
        val baseNames = playerList(body)
        val botAvg = dbl(body, "botAverage") ?: 0.0
        val withBot = mode.isX01 && botAvg >= 20.0 && baseNames.size < 4
        val names = if (withBot) baseNames + "DartBot ${Math.round(botAvg)}" else baseNames
        return try {
            val cfg = GameConfig(
                mode = mode, playerNames = names,
                doubleOut = bool(body, "doubleOut", true),
                countUpRounds = (int(body, "countUpRounds") ?: 8).coerceIn(1, 50),
                atcIncludeBull = bool(body, "atcIncludeBull", true),
                startScore = int(body, "startScore") ?: 0,
                doubleIn = bool(body, "doubleIn", false),
                masterOut = bool(body, "masterOut", false),
                legsToWin = (int(body, "legsToWin") ?: 1).coerceIn(1, 9),
                setsToWin = (int(body, "setsToWin") ?: 1).coerceIn(1, 9),
                practiceDrill = PracticeDrill.parse(str(body, "practiceDrill")),
                practiceTarget = str(body, "practiceTarget") ?: "",
                practiceRounds = (int(body, "practiceRounds") ?: 5).coerceIn(1, 50),
                practiceSeed = int(body, "practiceSeed") ?: 1,
                bobIncludesBull = bool(body, "bobIncludesBull", true),
                botPlayer = if (withBot) names.lastIndex else -1,
                botAverage = if (withBot) botAvg.coerceIn(20.0, 130.0) else 0.0
            )
            cfg to null
        } catch (e: Exception) {
            null to (e.message ?: "Invalid game options")
        }
    }

    private fun newGameFromBody(body: JsonObject): String {
        val (cfg, err) = configFromBody(body)
        if (cfg == null) return "Cannot start the game: $err"
        return app.coordinator.newGame(cfg)
    }

    private fun tokenOf(call: ApplicationCall): String? =
        call.request.headers["X-DartLens-Token"] ?: call.request.queryParameters["token"]

    private suspend fun adminCall(call: ApplicationCall): Boolean {
        val t = tokenOf(call)
        if (app.settings.adminPin == null) return true
        return t != null && tokens[t] == true
    }

    private suspend fun canControl(call: ApplicationCall): Boolean {
        if (adminCall(call)) return true
        val t = tokenOf(call)
        // A device with an explicit per-device permission uses it; otherwise the host default applies.
        if (t != null) {
            val c = clientInfo.values.firstOrNull { it.admin } ?: return app.settings.guestPermission == "control"
            return effectivePermission(c) == "control"
        }
        return app.settings.guestPermission == "control"
    }

    private suspend inline fun withControl(call: ApplicationCall, block: (JsonObject) -> Unit) {
        val body = parseBody(call.receiveText())
        if (!canControl(call)) { call.respondJson(simpleError("View only: the host has not given control permission, or an admin PIN is required")); return }
        block(body)
    }

    private suspend inline fun withControl(call: ApplicationCall, block: (JsonObject, Long) -> Unit) {
        val body = parseBody(call.receiveText())
        if (!canControl(call)) { call.respondJson(simpleError("View only")); return }
        block(body, call.parameters["id"]?.toLongOrNull() ?: 0)
    }

    private suspend inline fun withAdmin(call: ApplicationCall, block: (JsonObject) -> Unit) {
        val body = parseBody(call.receiveText())
        if (!adminCall(call)) { call.respondJson(simpleError("Admin PIN required")); return }
        block(body)
    }

    private suspend inline fun withAdmin(call: ApplicationCall, block: (JsonObject, Long) -> Unit) {
        val body = parseBody(call.receiveText())
        if (!adminCall(call)) { call.respondJson(simpleError("Admin PIN required")); return }
        block(body, call.parameters["id"]?.toLongOrNull() ?: 0)
    }

    private suspend fun ApplicationCall.respondJson(obj: JsonObject) { respondText(obj.toString(), ContentType.Application.Json, HttpStatusCode.OK) }
    private suspend fun ApplicationCall.respondJson(arr: JsonArray) { respondText(arr.toString(), ContentType.Application.Json, HttpStatusCode.OK) }

    private suspend fun ApplicationCall.serveAsset(path: String) {
        val clean = path.removePrefix("/").substringBefore("?").ifEmpty { "index.html" }
        if (clean.contains("..")) { respondText("Not found", status = HttpStatusCode.NotFound); return }
        val assetPath = "web/$clean"
        try {
            val bytes = app.assets.open(assetPath).use { it.readBytes() }
            respondBytes(bytes, contentTypeFor(clean))
        } catch (e: Exception) {
            if (!clean.startsWith("api/") && !clean.contains('.')) {
                try {
                    val bytes = app.assets.open("web/index.html").use { it.readBytes() }
                    respondBytes(bytes, ContentType.Text.Html)
                } catch (_: Exception) { respondText("Not found", status = HttpStatusCode.NotFound) }
            } else {
                respondText("Not found", status = HttpStatusCode.NotFound)
            }
        }
    }

    private fun contentTypeFor(path: String): ContentType = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> ContentType.Text.Html
        "js" -> ContentType.Text.JavaScript
        "css" -> ContentType.Text.CSS
        "json" -> ContentType.Application.Json
        "svg" -> ContentType.Image.SVG
        "png" -> ContentType.Image.PNG
        "jpg", "jpeg" -> ContentType.Image.JPEG
        "ico" -> ContentType.Image.XIcon
        "webmanifest" -> ContentType.Application.Json
        else -> ContentType.Application.OctetStream
    }

    private suspend fun ApplicationCall.serveSnapshot() {
        val jpg = app.coordinator.snapshotJpeg()
        if (jpg == null) respondText("No frame yet", status = HttpStatusCode.NotFound) else {
            response.header(HttpHeaders.CacheControl, "no-store")
            respondBytes(jpg, ContentType.Image.JPEG)
        }
    }

    // ------------------------------------------------------------------ JSON state

    private fun round2(v: Double) = Math.round(v * 100.0) / 100.0
    private fun round3(v: Double) = Math.round(v * 1000.0) / 1000.0

    private fun hostJson(): JsonObject = buildJsonObject {
        val s = app.settings
        put("name", s.hostName); put("port", app.serverPort.value); put("adminPinSet", s.adminPin != null)
        put("guestPermission", s.guestPermission); put("accent", s.accent); put("showGuide", s.showGuide); put("autoDetect", s.autoDetect)
        put("theme", s.theme); put("density", s.density); put("scannerSensitivity", s.scannerSensitivity.toDouble())
        put("cameraLens", s.cameraLens); put("soundEnabled", s.soundEnabled); put("animationsEnabled", s.animationsEnabled)
        put("voiceCaller", s.voiceCaller); put("favouriteDouble", s.favouriteDouble)
        put("storeEvaluations", s.storeEvaluations); put("dashboardWidgets", s.dashboardWidgets); put("dashboardHidden", s.dashboardHidden)
        put("serverRunning", app.serverRunning.value); put("version", "3.2.0")
    }

    private fun dartJson(d: DartView): JsonObject = buildJsonObject {
        put("id", d.id); put("label", d.label); put("score", d.score)
        put("boardXmm", d.boardXmm); put("boardYmm", d.boardYmm)
        put("tipNormX", d.tipNormX); put("tipNormY", d.tipNormY)
        put("flightNormX", d.flightNormX); put("flightNormY", d.flightNormY)
        put("confidence", d.confidence); put("detectionConfidence", d.detectionConfidence)
        put("tipConfidence", d.tipConfidence); put("calibrationConfidence", d.calibrationConfidence)
        put("scoreConfidence", d.scoreConfidence)
        put("autoAccepted", d.autoAccepted); put("recovered", d.recovered)
        put("occluded", d.occluded); put("visible", d.visible); put("inGame", d.inGame)
        put("boundaryDistanceMm", d.boundaryDistanceMm); put("calibrationStatus", d.calibrationStatus)
        put("createdAtMs", d.createdAtMs)
    }

    private fun gameJson(g: GameView): JsonObject = buildJsonObject {
        put("id", g.id); put("mode", g.mode); put("finished", g.finished)
        put("config", buildJsonObject {
            val c = g.config
            put("mode", c.mode.name); put("doubleOut", c.doubleOut); put("doubleIn", c.doubleIn); put("masterOut", c.masterOut)
            put("startScore", c.startScore); put("legsToWin", c.legsToWin); put("setsToWin", c.setsToWin)
            put("countUpRounds", c.countUpRounds); put("atcIncludeBull", c.atcIncludeBull)
            put("practiceDrill", c.practiceDrill.name); put("practiceTarget", c.practiceTarget)
            put("practiceRounds", c.practiceRounds); put("bobIncludesBull", c.bobIncludesBull)
            put("botPlayer", c.botPlayer); put("botAverage", c.botAverage)
            putJsonArray("players") { c.playerNames.forEach { add(JsonPrimitive(it)) } }
        })
        putJsonArray("players") {
            g.state.players.forEachIndexed { i, p ->
                add(buildJsonObject {
                    put("name", p.name); put("score", p.score); put("points", p.points); put("dartsThrown", p.dartsThrown)
                    put("atcProgress", p.atcProgress); put("active", i == g.state.currentPlayer)
                    put("legs", p.legs); put("sets", p.sets); put("opened", p.opened); put("eliminated", p.eliminated)
                    put("practiceHits", p.practiceHits); put("practiceAttempts", p.practiceAttempts)
                    putJsonArray("marks") { p.marks.forEach { add(JsonPrimitive(it)) } }
                })
            }
        }
        put("currentPlayer", g.state.currentPlayer); put("turnDart", g.state.turnDart); put("turnNumber", g.state.turnNumber)
        put("legNumber", g.state.legNumber); put("setNumber", g.state.setNumber)
        put("practiceTarget", g.state.practiceTarget?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
        put("practiceGoal", g.state.practiceGoal)
        put("winner", g.state.winner?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
        put("lastEvent", g.state.lastEvent?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
        put("canUndo", g.canUndo || g.throws.isNotEmpty())
        put("canRedo", g.canRedo || app.coordinator.canRedo)
        putJsonArray("throws") {
            g.throws.forEach { t ->
                add(buildJsonObject {
                    put("id", t.id); put("label", t.segmentLabel); put("score", t.score); put("source", t.source)
                    put("confidence", t.confidence); put("autoAccepted", t.autoAccepted); put("recovered", t.recovered)
                    put("boardXmm", t.boardXmm); put("boardYmm", t.boardYmm); put("createdAtMs", t.createdAtMs)
                    put("originalLabel", t.originalLabel?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
                })
            }
        }
        val fav = app.settings.favouriteDouble
        val routes = if (!g.finished && g.config.mode.isX01) CheckoutCalculator.suggestRoutes(g.state.current.score, 3 - g.state.turnDart, g.config.outRule, fav, 3) else emptyList()
        val hint = routes.firstOrNull()
        put("checkout", hint?.let { r -> buildJsonArray { r.darts.forEach { add(JsonPrimitive(it.label)) } } } ?: JsonPrimitive(null as String?))
        putJsonArray("checkoutRoutes") { routes.forEach { r -> add(buildJsonArray { r.darts.forEach { add(JsonPrimitive(it.label)) } }) } }
        if (g.config.mode.isX01) {
            val table = CheckoutCalculator.table(g.config.outRule, fav)
            putJsonArray("checkoutTable") { table.forEach { (score, route) -> add(buildJsonObject { put("score", score); put("route", route.label) }) } }
        }
        val lastTurn = g.state.turns.lastOrNull()
        put("lastTurn", lastTurn?.let { t ->
            buildJsonObject {
                put("index", g.state.turns.size); put("playerIndex", t.playerIndex)
                put("playerName", g.state.players.getOrNull(t.playerIndex)?.name ?: "")
                put("scored", t.scored); put("bust", t.bust); put("checkout", t.checkout); put("darts", t.darts.size)
                put("legWon", g.state.lastEvent == "LEG"); put("setWon", g.state.lastEvent == "SET")
                put("matchWon", g.state.finished && g.state.winner == t.playerIndex)
            }
        } ?: JsonPrimitive(null as String?))
        if (g.finished && g.config.mode.isX01) {
            val summary = dev.dartlens.core.game.MatchStats.compute(g.state)
            val bestLeg = dev.dartlens.core.game.MatchStats.bestLegDarts(g.state)
            putJsonArray("matchSummary") {
                summary.forEachIndexed { i, s ->
                    add(buildJsonObject {
                        put("playerIndex", i); put("name", s.name); put("won", s.won); put("bot", i == g.config.botPlayer)
                        put("dartsThrown", s.dartsThrown); put("scored", s.scored); put("average", round2(s.average))
                        put("checkouts", s.checkouts); put("checkoutAttempts", s.checkoutAttempts); put("checkoutPercent", round2(s.checkoutPercent))
                        put("highestCheckout", s.highestCheckout); put("count180s", s.count180s); put("count140Plus", s.count140Plus); put("count100Plus", s.count100Plus)
                        put("doubleHits", s.doubleHits); put("doubleAttempts", s.doubleAttempts); put("doubleAccuracy", round2(s.doubleAccuracy))
                        put("legsWon", s.legsWon); put("setsWon", s.setsWon); put("bestLegDarts", bestLeg.getOrElse(i) { 0 })
                    })
                }
            }
        }
    }

    private fun scanJson(s: ScanUiState): JsonObject = buildJsonObject {
        put("calibrated", s.calibrated); put("calibrationName", s.calibrationName); put("calibrationQuality", s.calibrationQuality)
        put("calibrationAuto", s.calibrationAuto); put("scanning", s.scanning); put("cameraMoved", s.cameraMoved)
        put("cameraCorrelation", s.cameraCorrelation); put("warnings", buildJsonArray { s.warnings.forEach { add(JsonPrimitive(it)) } })
        put("fps", round2(s.fps)); put("processingFps", round2(s.processingFps)); put("cameraFps", round2(s.cameraFps))
        put("lastProcessMs", round2(s.lastProcessMs)); put("frameWidth", s.frameWidth); put("frameHeight", s.frameHeight)
        put("calibrationReport", s.calibrationReport); put("lastEvent", s.lastEvent); put("snapshotVersion", s.snapshotVersion)
        put("guideOk", s.guideOk); put("guideCode", s.guideCode); put("guideMessage", s.guideMessage)
        put("guideCenterX", s.guideCenterX); put("guideCenterY", s.guideCenterY)
        put("guideRadiusX", s.guideRadiusX); put("guideRadiusY", s.guideRadiusY); put("guideFitted", s.guideFitted)
        put("autoDetect", s.autoDetect); put("autoDetecting", s.autoDetecting)
        put("distortionK1", s.distortionK1); put("distortionK2", s.distortionK2)
        put("skippedFrames", s.skippedFrames)
        put("diagnostics", diagnosticsJson(s))
        put("calCandidate", s.calCandidate?.let { c ->
            buildJsonObject {
                put("quality", c.quality); put("acceptable", c.acceptable); put("reason", c.reason)
                putJsonArray("notes") { c.notes.forEach { add(JsonPrimitive(it)) } }
                put("center", pairJson(c.center)); put("top20", pairJson(c.top20))
                putJsonArray("outline") { c.outline.forEach { add(pairJson(it)) } }
                putJsonArray("boardOutline") { c.boardOutline.forEach { add(pairJson(it)) } }
            }
        } ?: JsonPrimitive(null as String?))
        putJsonArray("activeDarts") { s.activeDarts.forEach { add(dartJson(it)) } }
        putJsonArray("pending") { s.pending.forEach { add(dartJson(it)) } }
    }

    private fun pairJson(p: Pair<Double, Double>) = buildJsonArray { add(JsonPrimitive(p.first)); add(JsonPrimitive(p.second)) }

    private fun diagnosticsJson(s: ScanUiState): JsonObject = buildJsonObject {
        put("cameraFps", round2(s.cameraFps)); put("processingFps", round2(s.processingFps)); put("latencyMs", round2(s.lastProcessMs))
        put("cpuPercent", round2(s.cpuPercent)); put("memoryMb", round2(s.memoryMb)); put("thermal", s.thermal)
        put("skippedFrames", s.skippedFrames); put("droppedFrames", s.skippedFrames)
        put("frameWidth", s.frameWidth); put("frameHeight", s.frameHeight); put("resolution", "${s.frameWidth}x${s.frameHeight}")
        put("confidence", buildJsonObject {
            put("detection", round2(s.activeDarts.maxOfOrNull { it.detectionConfidence } ?: 0.0))
            put("tip", round2(s.activeDarts.maxOfOrNull { it.tipConfidence } ?: 0.0))
            put("calibration", round2(s.activeDarts.maxOfOrNull { it.calibrationConfidence } ?: 0.0))
            put("score", round2(s.lastConfidence))
        })
        put("calibration", buildJsonObject {
            put("calibrated", s.calibrated); put("name", s.calibrationName); put("quality", round2(s.calibrationQuality))
            put("cameraMoved", s.cameraMoved); put("correlation", round3(s.cameraCorrelation))
            put("distortionK1", s.distortionK1); put("distortionK2", s.distortionK2)
        })
        putJsonArray("history") {
            val n = maxOf(s.fpsHistory.size, s.latencyHistory.size)
            for (i in 0 until n) add(buildJsonObject {
                put("t", i)
                put("fps", round2(s.fpsHistory.getOrElse(i) { 0.0 }))
                put("latency", round2(s.latencyHistory.getOrElse(i) { 0.0 }))
                put("cpu", round2(s.cpuHistory.getOrElse(i) { 0.0 }))
                put("memory", round2(s.memoryHistory.getOrElse(i) { 0.0 }))
            })
        }
    }

    private fun selfTestJson(): JsonObject {
        val report: dev.dartlens.core.scanner.SelfTestReport = app.coordinator.selfTestReport()
        return buildJsonObject {
            put("ok", true); put("passed", report.passed); put("passedCount", report.passedCount)
            put("total", report.items.size); put("totalMs", round2(report.totalMs))
            putJsonArray("items") {
                report.items.forEach { it -> add(buildJsonObject {
                    put("id", it.id); put("name", it.name); put("passed", it.passed); put("detail", it.detail); put("durationMs", round2(it.durationMs))
                }) }
            }
        }
    }

    private fun stateJson(): JsonObject = buildJsonObject {
        put("type", "state")
        put("host", hostJson())
        putJsonArray("urls") { LanAddress.candidates().forEach { add(JsonPrimitive("http://$it:${app.serverPort.value}")) } }
        put("scan", scanJson(app.coordinator.state.value))
        put("game", app.coordinator.game.value?.let { gameJson(it) } ?: JsonPrimitive(null as String?))
        put("devices", devicesJson())
    }

    private fun devicesJson(): JsonArray = buildJsonArray {
        for (c in clientInfo.values) {
            add(buildJsonObject {
                put("id", c.id); put("address", c.address); put("name", c.name); put("admin", c.admin)
                put("permission", effectivePermission(c)); put("permissionSetting", c.permission)
                put("userAgent", c.userAgent.take(80)); put("connected", clients.containsKey(c.id))
            })
        }
    }

    private fun lobbyJson(): JsonObject {
        val urls = LanAddress.candidates().map { "http://$it:${app.serverPort.value}" }
        val joinUrl = urls.firstOrNull()?.let { "$it/?join=1" } ?: ""
        return buildJsonObject {
            putJsonArray("urls") { urls.forEach { add(JsonPrimitive(it)) } }
            put("joinUrl", joinUrl)
            put("qrUrl", if (joinUrl.isEmpty()) "" else "/api/qr.png?text=" + URLEncoder.encode(joinUrl, "UTF-8"))
            put("hostName", app.settings.hostName); put("serverRunning", app.serverRunning.value)
            put("guestPermission", app.settings.guestPermission); put("adminPinSet", app.settings.adminPin != null)
            put("devices", devicesJson())
        }
    }

    private fun kickDevice(id: String): String {
        val session = clients[id] ?: return "Device not found"
        clientInfo.remove(id)
        clients.remove(id)
        scope.launch { try { session.close(CloseReason(CloseReason.Codes.NORMAL, "Removed by host")) } catch (_: Exception) { } }
        app.coordinator.log("device removed by host: $id")
        return "Device removed"
    }

    private fun setDevicePermission(id: String, permission: String): String {
        val c = clientInfo[id] ?: return "Device not found"
        val p = when (permission) { "control", "view" -> permission; else -> "inherit" }
        c.permission = p
        app.coordinator.log("device ${c.name} permission: $p")
        return "Permission for ${c.name}: ${if (p == "inherit") "host default (${app.settings.guestPermission})" else p}"
    }

    private fun calibrationsJson(): JsonArray = buildJsonArray {
        for (e in app.coordinator.calibrationList()) {
            add(buildJsonObject {
                put("id", e.id); put("name", e.name); put("quality", e.quality); put("autoDetected", e.autoDetected)
                put("createdAtMs", e.createdAtMs); put("active", e.active || (app.coordinator.state.value.calibrationName == e.name && app.coordinator.state.value.calibrated))
                put("width", e.calibWidth); put("height", e.calibHeight); put("notes", e.notes)
                put("distortionK1", e.distortionK1); put("distortionK2", e.distortionK2)
            })
        }
    }

    private fun gamesJson(): JsonArray {
        val list = runBlocking { app.db.games().listNow() }
        val counts = runBlocking { app.db.games().allThrowsNow() }.groupingBy { it.gameId }.eachCount()
        return buildJsonArray {
            for (g in list) {
                add(buildJsonObject {
                    put("id", g.id); put("mode", g.mode); put("finished", g.finished); put("createdAtMs", g.createdAtMs)
                    put("throws", counts[g.id] ?: 0)
                    putJsonArray("players") { g.playerNames.split("\u001F").filter { it.isNotEmpty() }.forEach { add(JsonPrimitive(it)) } }
                })
            }
        }
    }

    private fun viewOf(ge: GameEntity): GameView {
        val throws = runBlocking { app.db.games().throwsOfNow(ge.id) }
        val config = dev.dartlens.app.data.GameConfigs.fromEntity(ge)
        val state = StatsEngine.matchState(StatsRepository.recordedMatches(listOf(ge), throws).first())
        return GameView(ge.id, ge.mode, throws, config, state, null, ge.finished || state.finished, canUndo = throws.isNotEmpty(), canRedo = false)
    }

    private suspend fun gameDetailJson(id: Long?): JsonObject {
        if (id == null) return buildJsonObject { put("error", "Missing game id") }
        val ge = app.db.games().get(id) ?: return buildJsonObject { put("error", "Game not found") }
        return gameJson(viewOf(ge))
    }

    // ------------------------------------------------------------------ stats

    private fun careerJson(c: CareerStats): JsonObject = buildJsonObject {
        put("name", c.name); put("matchesPlayed", c.matchesPlayed); put("matchesFinished", c.matchesFinished)
        put("wins", c.wins); put("winRate", round2(c.winRate)); put("legsWon", c.legsWon); put("setsWon", c.setsWon)
        put("dartsThrown", c.dartsThrown); put("scored", c.scored)
        put("threeDartAverage", round2(c.threeDartAverage)); put("firstNineAverage", round2(c.firstNineAverage))
        put("checkouts", c.checkouts); put("checkoutAttempts", c.checkoutAttempts); put("checkoutPercent", round2(c.checkoutPercent))
        put("highestCheckout", c.highestCheckout); put("count180s", c.count180s); put("count140Plus", c.count140Plus); put("count100Plus", c.count100Plus)
        put("doubleHits", c.doubleHits); put("doubleAttempts", c.doubleAttempts); put("doubleAccuracy", round2(c.doubleAccuracy))
        put("practiceHits", c.practiceHits); put("practiceAttempts", c.practiceAttempts); put("practiceAccuracy", round2(c.practiceAccuracy))
        put("bulls", c.bulls)
        putJsonArray("doubleTargets") { c.doubleTargets.forEach { d -> add(buildJsonObject { put("target", d.target); put("label", d.label); put("attempts", d.attempts); put("hits", d.hits); put("percent", round2(d.percent)) }) } }
        put("bestLegDarts", c.bestLegDarts)
        putJsonArray("segments") { c.segments.forEach { s -> add(buildJsonObject { put("label", s.label); put("hits", s.hits) }) } }
        putJsonArray("distribution") { c.distribution.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("byMode") {
            c.byMode.forEach { m -> add(buildJsonObject {
                put("mode", m.mode.name); put("matches", m.matches); put("wins", m.wins); put("dartsThrown", m.dartsThrown); put("scored", m.scored)
                put("threeDartAverage", round2(m.average)); put("average", round2(m.average))
                put("checkouts", m.checkouts); put("checkoutAttempts", m.checkoutAttempts)
                put("checkoutPercent", round2(if (m.checkoutAttempts > 0) m.checkouts * 100.0 / m.checkoutAttempts else 0.0))
            }) }
        }
        putJsonArray("history") {
            c.history.forEach { p -> add(buildJsonObject {
                put("matchId", p.matchId); put("at", p.createdAtMs); put("createdAtMs", p.createdAtMs); put("mode", p.mode.name)
                put("threeDartAverage", round2(p.average)); put("average", round2(p.average))
                put("checkoutPercent", round2(p.checkoutPercent)); put("won", p.won)
                put("dartsThrown", p.dartsThrown); put("scored", p.scored)
            }) }
        }
    }

    private fun statsJson(fromMs: Long?, toMs: Long?, mode: String?, player: String?, matchId: Long?): JsonObject {
        val games = runBlocking { app.db.games().listNow() }
        val throws = runBlocking { app.db.games().allThrowsNow() }
        val evals = runBlocking { app.db.evaluations().recentNow() }
        val matches = StatsRepository.recordedMatches(games, throws)
        val modeEnum = mode?.takeIf { it.isNotBlank() }?.let { m -> runCatching { GameMode.valueOf(m.uppercase()) }.getOrNull() }
        val filter = StatsFilter(fromMs = fromMs, toMs = toMs, mode = modeEnum, player = player?.takeIf { it.isNotBlank() }, matchId = matchId)
        val filtered = StatsEngine.filterMatches(matches, filter)
        val career = StatsEngine.career(matches, filter)
        val summaries = StatsEngine.summaries(filtered)
        val currentGame = app.coordinator.game.value
        return buildJsonObject {
            put("gamesRecorded", games.size)
            put("finishedGames", games.count { it.finished })
            put("throwsRecorded", throws.size)
            put("scannerThrows", throws.count { it.source == "SCANNER" })
            put("manualThrows", throws.count { it.source == "MANUAL" })
            put("correctedThrows", throws.count { it.source == "CORRECTED" })
            put("currentGame", currentGame?.let { g -> buildJsonObject { put("id", g.id); put("mode", g.mode); put("throws", g.throws.size) } } ?: JsonPrimitive(null as String?))
            put("corrections", evals.count { it.kind == "corrected" || it.kind == "accepted_corrected" })
            put("acceptedLowConfidence", evals.count { it.kind == "accepted" || it.kind == "accepted_corrected" })
            put("rejected", evals.count { it.kind == "rejected" })
            putJsonArray("recentEvaluations") { evals.take(30).forEach { e -> add(buildJsonObject { put("detected", e.detectedLabel); put("corrected", e.correctedLabel ?: ""); put("kind", e.kind); put("confidence", e.confidence); put("at", e.createdAtMs) }) } }
            putJsonArray("players") { career.forEach { add(careerJson(it)) } }
            putJsonArray("summaries") {
                summaries.forEach { s -> add(buildJsonObject {
                    put("id", s.matchId); put("matchId", s.matchId); put("mode", s.mode.name); put("modeName", s.modeName)
                    put("createdAtMs", s.createdAtMs); put("finished", s.finished); put("winnerName", s.winnerName?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
                    putJsonArray("playerNames") { s.playerNames.forEach { add(JsonPrimitive(it)) } }
                    put("throws", s.throwCount); put("legsToWin", s.legsToWin); put("setsToWin", s.setsToWin)
                }) }
            }
            put("filters", buildJsonObject {
                put("from", fromMs?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?)); put("to", toMs?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
                put("mode", mode ?: ""); put("player", player ?: ""); put("matchId", matchId?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
            })
            putJsonArray("playersAvailable") { StatsEngine.playerNames(matches).forEach { add(JsonPrimitive(it)) } }
            putJsonArray("modesAvailable") { matches.map { it.config.mode.name }.distinct().forEach { add(JsonPrimitive(it)) } }
        }
    }

    private fun evalJson(): JsonObject = buildJsonObject {
        val evals = runBlocking { app.db.evaluations().recentNow() }
        put("count", evals.size)
        put("corrections", evals.count { it.kind == "corrected" || it.kind == "accepted_corrected" })
        putJsonArray("items") { evals.take(100).forEach { e -> add(buildJsonObject { put("detected", e.detectedLabel); put("corrected", e.correctedLabel ?: ""); put("kind", e.kind); put("confidence", e.confidence); put("boardXmm", e.boardXmm); put("boardYmm", e.boardYmm); put("at", e.createdAtMs) }) } }
    }

    private fun settingsJson(): JsonObject {
        val s = app.settings
        return buildJsonObject {
            put("hostName", s.hostName); put("adminPinSet", s.adminPin != null)
            put("guestPermission", s.guestPermission); put("port", app.serverPort.value)
            put("processingWidth", s.processingWidth)
            put("acceptConfidence", s.acceptConfidence.toDouble()); put("boundaryGuardMm", s.boundaryGuardMm.toDouble())
            put("cameraShiftThreshold", s.cameraShiftThreshold.toDouble())
            put("showGuide", s.showGuide); put("autoDetect", s.autoDetect); put("keepScreenOn", s.keepScreenOn); put("accent", s.accent)
            put("theme", s.theme); put("density", s.density); put("scannerSensitivity", s.scannerSensitivity.toDouble())
            put("cameraLens", s.cameraLens); put("soundEnabled", s.soundEnabled); put("animationsEnabled", s.animationsEnabled)
            put("voiceCaller", s.voiceCaller); put("favouriteDouble", s.favouriteDouble)
            put("storeEvaluations", s.storeEvaluations); put("dashboardWidgets", s.dashboardWidgets); put("dashboardHidden", s.dashboardHidden)
            put("version", "3.2.0")
            put("benchmark", "GET /api/benchmark")
        }
    }

    private fun applySettings(body: JsonObject) {
        val s = app.settings
        if (body.containsKey("guestPermission")) s.guestPermission = if (str(body, "guestPermission") == "view") "view" else "control"
        if (body.containsKey("adminPin")) {
            val pin = str(body, "adminPin")
            s.adminPin = if (pin.isNullOrEmpty()) null else pin
        }
        if (body.containsKey("hostName")) s.hostName = str(body, "hostName")?.take(40)?.ifBlank { "Android" } ?: "Android"
        val oldWidth = s.processingWidth
        var scannerChanged = false
        if (body.containsKey("processingWidth")) { int(body, "processingWidth")?.let { s.processingWidth = it.coerceIn(480, 960); scannerChanged = true } }
        if (body.containsKey("acceptConfidence")) { dbl(body, "acceptConfidence")?.let { s.acceptConfidence = it.toFloat(); scannerChanged = true } }
        if (body.containsKey("boundaryGuardMm")) { dbl(body, "boundaryGuardMm")?.let { s.boundaryGuardMm = it.toFloat(); scannerChanged = true } }
        if (body.containsKey("cameraShiftThreshold")) { dbl(body, "cameraShiftThreshold")?.let { s.cameraShiftThreshold = it.toFloat(); scannerChanged = true } }
        if (body.containsKey("scannerSensitivity")) { dbl(body, "scannerSensitivity")?.let { s.scannerSensitivity = it.toFloat(); scannerChanged = true } }
        if (body.containsKey("showGuide")) s.showGuide = bool(body, "showGuide", s.showGuide)
        if (body.containsKey("autoDetect")) { s.autoDetect = bool(body, "autoDetect", s.autoDetect); app.coordinator.applyScannerSettings() }
        if (body.containsKey("keepScreenOn")) s.keepScreenOn = bool(body, "keepScreenOn", s.keepScreenOn)
        if (body.containsKey("accent")) str(body, "accent")?.let { if (it in setOf("red", "amber", "blue", "teal", "violet", "green")) { s.accent = it; app.accentFlow.value = it } }
        if (body.containsKey("theme")) str(body, "theme")?.let { s.theme = it; app.themeFlow.value = s.theme }
        if (body.containsKey("density")) str(body, "density")?.let { s.density = it; app.densityFlow.value = s.density }
        if (body.containsKey("cameraLens")) s.cameraLens = if (str(body, "cameraLens") == "front") "front" else "back"
        if (body.containsKey("soundEnabled")) s.soundEnabled = bool(body, "soundEnabled", s.soundEnabled)
        if (body.containsKey("voiceCaller")) s.voiceCaller = bool(body, "voiceCaller", s.voiceCaller)
        if (body.containsKey("favouriteDouble")) int(body, "favouriteDouble")?.let { s.favouriteDouble = it }
        if (body.containsKey("animationsEnabled")) s.animationsEnabled = bool(body, "animationsEnabled", s.animationsEnabled)
        if (body.containsKey("storeEvaluations")) s.storeEvaluations = bool(body, "storeEvaluations", s.storeEvaluations)
        if (body.containsKey("dashboardWidgets")) s.dashboardWidgets = str(body, "dashboardWidgets") ?: ""
        if (body.containsKey("dashboardHidden")) s.dashboardHidden = str(body, "dashboardHidden") ?: ""
        if (scannerChanged) app.coordinator.applyScannerSettings()
        if (s.processingWidth != oldWidth) app.coordinator.log("processing width changed to ${s.processingWidth}: background model reset")
    }

    // ------------------------------------------------------------------ websocket

    private suspend fun handleWsMessage(session: WebSocketSession, id: String, text: String) {
        val msg = parseBody(text)
        val cmd = str(msg, "cmd") ?: return
        val info = clientInfo[id] ?: return
        val token = str(msg, "token")
        info.admin = app.settings.adminPin == null || (token != null && tokens[token] == true)
        when (cmd) {
            "ping" -> {
                val t = msg["t"]
                session.send(Frame.Text(buildJsonObject { put("type", "pong"); put("t", t ?: JsonPrimitive(0)) }.toString()))
            }
            "hello", "join" -> {
                info.name = str(msg, "name")?.trim()?.take(40)?.ifEmpty { null } ?: "Device"
                recordDevice(info)
                if (cmd == "join") app.coordinator.log("device joined: ${info.name} (${info.address})")
                session.send(Frame.Text(stateJson().toString()))
            }
            "accept", "reject", "throw", "newGame", "undo", "redo", "correct", "endGame", "resume", "autoCalibrate", "confirmCalibration", "discardCalibration", "reset" -> {
                val admin = info.admin
                val control = admin || effectivePermission(info) == "control"
                val adminCmds = setOf("autoCalibrate", "confirmCalibration", "discardCalibration", "reset")
                val controlCmds = setOf("accept", "reject", "throw", "newGame", "undo", "redo", "correct", "endGame", "resume")
                val result: String = when {
                    cmd in adminCmds && !admin -> "Admin PIN required"
                    cmd in controlCmds && !control -> "View only"
                    cmd == "accept" -> app.coordinator.acceptPending(str(msg, "id")?.toLongOrNull() ?: 0, str(msg, "label"))
                    cmd == "reject" -> app.coordinator.rejectPending(str(msg, "id")?.toLongOrNull() ?: 0)
                    cmd == "throw" -> app.coordinator.manualThrow(str(msg, "label") ?: "")
                    cmd == "newGame" -> newGameFromBody(msg)
                    cmd == "undo" -> app.coordinator.undoLastThrow()
                    cmd == "redo" -> app.coordinator.redoLastThrow()
                    cmd == "correct" -> app.coordinator.correctLastThrow(str(msg, "label") ?: "")
                    cmd == "endGame" -> app.coordinator.endGame()
                    cmd == "resume" -> app.coordinator.resumeGame()
                    cmd == "rematch" -> app.coordinator.rematch()
                    cmd == "autoCalibrate" -> app.coordinator.autoCalibrate()
                    cmd == "confirmCalibration" -> app.coordinator.confirmAutoCalibration()
                    cmd == "discardCalibration" -> app.coordinator.discardAutoCalibration()
                    cmd == "reset" -> { app.coordinator.resetBackground(); "Background reset" }
                    else -> "Unknown command"
                }
                session.send(Frame.Text(buildJsonObject { put("type", "result"); put("cmd", cmd); put("message", result) }.toString()))
                for (c in clients.values) { try { c.send(Frame.Text(stateJson().toString())) } catch (_: Exception) { } }
            }
            else -> session.send(Frame.Text(buildJsonObject { put("type", "result"); put("message", "Unknown command") }.toString()))
        }
    }

    private fun recordDevice(c: ClientInfo) {
        scope.launch {
            try {
                val now = System.currentTimeMillis()
                app.db.devices().upsert(DeviceEntity(address = c.address + ":" + c.id.take(8), name = c.name, role = if (c.admin) "admin" else effectivePermission(c), firstSeenMs = now, lastSeenMs = now))
                app.db.devices().prune(now - 7L * 24 * 3600 * 1000)
            } catch (_: Exception) { }
        }
    }

    /** Pushes the full state when it changed: scanner state every ~250 ms tick, plus snapshots. */
    private suspend fun broadcastLoop() {
        while (scope.isActive) {
            try {
                if (clients.isNotEmpty()) {
                    val st = stateJson()
                    val txt = st.toString()
                    if (txt != lastWsState) {
                        lastWsState = txt
                        for (c in clients.values) {
                            try { c.send(Frame.Text(txt)) } catch (_: Exception) { }
                        }
                    }
                }
            } catch (_: Exception) { }
            delay(250)
        }
    }
}
