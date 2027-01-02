package dev.dartlens.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.dartlens.app.DartLensApp
import dev.dartlens.app.ui.MainActivity
import dev.dartlens.core.image.GrayImage
import dev.dartlens.core.image.RgbImage
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service that keeps the camera and the scanner pipeline alive while the app is in the
 * background. It owns a CameraX [ImageAnalysis] use case and forwards every frame to
 * [dev.dartlens.app.scan.ScanCoordinator].
 */
class ScannerService : Service(), LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private lateinit var executor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private val recovering = AtomicBoolean(false)
    @Volatile private var wantRunning = false

    private val app: DartLensApp get() = application as DartLensApp

    override fun onCreate() {
        super.onCreate()
        executor = Executors.newSingleThreadExecutor()
        registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.RESUMED
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopScanning()
            return START_NOT_STICKY
        }
        wantRunning = true
        startAsForeground()
        app.coordinator.setScanning(true)
        startCamera()
        return START_STICKY
    }

    override fun onDestroy() {
        stopCamera()
        registry.currentState = Lifecycle.State.DESTROYED
        executor.shutdown()
        app.coordinator.setScanning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
        val n = buildNotification("Scanning for darts", "Open DartLens to see the score")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startForeground(NOTIF_ID, n, type) else startForeground(NOTIF_ID, n)
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_ID, "Scanner", NotificationManager.IMPORTANCE_LOW)
        ch.description = "Keeps the DartLens camera scanner running"
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(Color.parseColor("#22D3A6"))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification("DartLens scanner", text))
    }

    private fun startCamera() {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            app.coordinator.setCameraGranted(false)
            app.coordinator.setScanning(false)
            updateNotification("Camera permission is missing. Open DartLens and allow the camera.")
            return
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                bindCamera(provider)
            } catch (e: Exception) {
                Log.e(TAG, "Camera provider failed", e)
                scheduleRecovery("Camera provider failed: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera(provider: ProcessCameraProvider) {
        val analysis = ImageAnalysis.Builder()
            .setTargetResolution(android.util.Size(960, 540))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
        analysis.setAnalyzer(executor) { proxy -> onFrame(proxy) }
        val selector = when {
            app.settings.cameraLens == "front" && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
            else -> CameraSelector.DEFAULT_FRONT_CAMERA
        }
        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, analysis)
            camera?.cameraInfo?.cameraState?.observe(this) { state ->
                if (state.type == CameraState.Type.CLOSED || state.type == CameraState.Type.PENDING_OPEN) {
                    val err = state.error
                    if (state.type == CameraState.Type.CLOSED && err != null) scheduleRecovery("Camera closed (${err.code}). Reconnecting...")
                }
            }
            app.coordinator.setCameraGranted(true)
            updateNotification("Scanning for darts")
        } catch (e: Exception) {
            Log.e(TAG, "Camera bind failed", e)
            scheduleRecovery("Camera bind failed: ${e.message}")
        }
    }

    /** Camera disconnected or failed: keep the service alive and try to bind again. */
    private fun scheduleRecovery(reason: String) {
        updateNotification(reason)
        if (!wantRunning) return
        if (!recovering.compareAndSet(false, true)) return
        Thread {
            try {
                Thread.sleep(1500)
                val provider = cameraProvider ?: ProcessCameraProvider.getInstance(this).get()
                cameraProvider = provider
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (wantRunning) {
                        try { bindCamera(provider) } catch (e: Exception) { Log.e(TAG, "recovery bind failed", e) }
                    }
                    recovering.set(false)
                }
            } catch (e: Exception) {
                Log.e(TAG, "recovery failed", e)
                recovering.set(false)
            }
        }.start()
    }

    private fun onFrame(proxy: ImageProxy) {
        try {
            val rotation = proxy.imageInfo.rotationDegrees
            val gray = yuvToGray(proxy)
            val rgb = yuvToRgb(proxy)
            if (gray != null && rgb != null) {
                app.coordinator.processFrame(gray, rgb, rotation)
            }
        } catch (e: Exception) {
            Log.w(TAG, "frame failed: ${e.message}")
        } finally {
            proxy.close()
        }
    }

    private fun yuvToGray(proxy: ImageProxy): GrayImage? {
        val w = proxy.width; val h = proxy.height
        val yPlane = proxy.planes[0]
        val buf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val base = y * rowStride
            if (base + w <= buf.limit()) {
                buf.position(base)
                buf.get(out, y * w, w)
            } else {
                for (x in 0 until w) { out[y * w + x] = if (base + x < buf.limit()) buf.get(base + x) else 0 }
            }
        }
        return GrayImage(w, h, out)
    }

    private fun yuvToRgb(proxy: ImageProxy): RgbImage? {
        val w = proxy.width; val h = proxy.height
        if (proxy.planes.size < 3) return null
        val yP = proxy.planes[0]; val uP = proxy.planes[1]; val vP = proxy.planes[2]
        val yB = yP.buffer; val uB = uP.buffer; val vB = vP.buffer
        val yStride = yP.rowStride
        val uStride = uP.rowStride; val vStride = vP.rowStride
        val uStep = uP.pixelStride; val vStep = vP.pixelStride
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            val yRow = y * yStride
            val uvRow = (y / 2)
            val uRow = uvRow * uStride
            val vRow = uvRow * vStride
            for (x in 0 until w) {
                val yv = byteAt(yB, yRow + x)
                val uvIdx = x / 2
                val u = byteAt(uB, uRow + uvIdx * uStep) - 128
                val v = byteAt(vB, vRow + uvIdx * vStep) - 128
                val r = (yv + 1.402 * v).toInt().coerceIn(0, 255)
                val g = (yv - 0.344136 * u - 0.714136 * v).toInt().coerceIn(0, 255)
                val b = (yv + 1.772 * u).toInt().coerceIn(0, 255)
                val o = (y * w + x) * 3
                out[o] = r.toByte(); out[o + 1] = g.toByte(); out[o + 2] = b.toByte()
            }
        }
        return RgbImage(w, h, out)
    }

    private fun byteAt(buf: java.nio.ByteBuffer, index: Int): Int {
        if (index < 0 || index >= buf.limit()) return 0
        return buf.get(index).toInt() and 0xFF
    }

    private fun stopScanning() {
        wantRunning = false
        stopCamera()
        app.coordinator.setScanning(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopCamera() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) { }
        camera = null
    }

    companion object {
        private const val TAG = "ScannerService"
        private const val CHANNEL_ID = "dartlens_scanner"
        private const val NOTIF_ID = 41
        const val ACTION_STOP = "dev.dartlens.action.STOP_SCAN"

        fun start(context: Context) {
            val i = Intent(context, ScannerService::class.java)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            val i = Intent(context, ScannerService::class.java)
            i.action = ACTION_STOP
            // A plain stopService is enough when the service is not running.
            context.stopService(i)
        }
    }
}
