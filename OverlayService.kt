package com.example.screentranslator.service

import android.app.*
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import com.example.screentranslator.R
import com.example.screentranslator.data.Translator
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.common.InputImage
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Keeps one projection session alive in a foreground service; capture occurs only after user taps. */
class OverlayService : LifecycleService() {
    private var windowManager: WindowManager? = null
    private var panel: View? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var translator: Translator? = null
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var busy = false
    private var opacity = .92f
    private var fontSize = 20f

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        opacity = intent.getFloatExtra("opacity", .92f)
        fontSize = intent.getFloatExtra("fontSize", 20f)
        val source = intent.getStringExtra("source")
        val target = intent.getStringExtra("target") ?: "es"
        translator?.close(); translator = Translator(source, target)
        ensureForeground()
        if (panel == null && Settings.canDrawOverlays(this)) createOverlay()
        startProjection(intent)
        return START_NOT_STICKY
    }

    private fun ensureForeground() {
        val channelId = "screen_translation"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "Screen translation", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_search).setContentTitle("Screen Translator is active")
            .setContentText("Tap the overlay to translate visible text").setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(8, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(8, notification)
    }

    private fun createOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_translation, null)
        panel = view
        view.alpha = opacity
        view.findViewById<TextView>(R.id.translatedText).textSize = fontSize
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; x = 0; y = 160 }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX=event.rawX; downY=event.rawY; startX=params.x; startY=params.y; moved=false; true }
                MotionEvent.ACTION_MOVE -> { val dx=(event.rawX-downX).roundToInt(); val dy=(event.rawY-downY).roundToInt(); if (kotlin.math.abs(dx)+kotlin.math.abs(dy)>8) moved=true; params.x=startX+dx; params.y=startY+dy; runCatching { windowManager?.updateViewLayout(view, params) }; true }
                MotionEvent.ACTION_UP -> { if (!moved) captureScreen(); true }
                else -> true
            }
        }
        view.setOnLongClickListener { stopSelf(); true }
        runCatching { windowManager?.addView(view, params) }.onFailure { stopSelf() }
    }

    private fun startProjection(intent: Intent) {
        if (projection != null) return
        val resultCode = intent.getIntExtra("resultCode", Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projectionData", Intent::class.java) else intent.getParcelableExtra("projectionData")
        if (data == null || resultCode != Activity.RESULT_OK) { updateText("Screen-capture authorization missing."); return }
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mgr.getMediaProjection(resultCode, data)
            val metrics = resources.displayMetrics
            val w=metrics.widthPixels; val h=metrics.heightPixels; val density=metrics.densityDpi
            reader = ImageReader.newInstance(w,h,PixelFormat.RGBA_8888,2)
            worker = HandlerThread("screen-ocr").also { it.start() }; workerHandler = Handler(worker!!.looper)
            display = projection?.createVirtualDisplay("screen-translator", w,h,density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, workerHandler)
        } catch (e: Exception) { updateText("Unable to start screen capture: ${e.localizedMessage ?: "error"}") }
    }

    private fun captureScreen() {
        if (busy) return
        val image = reader?.acquireLatestImage()
        if (image == null) { updateText("Preparing screen capture… tap again in a moment."); return }
        busy = true
        try {
            val plane = image.planes[0]; val buffer: ByteBuffer = plane.buffer
            val pixelStride=plane.pixelStride; val rowStride=plane.rowStride
            val paddedWidth=rowStride/pixelStride
            val padded=Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(buffer)
            val bitmap=Bitmap.createBitmap(padded,0,0,image.width,image.height)
            padded.recycle(); image.close()
            recognizer.process(InputImage.fromBitmap(bitmap,0))
                .addOnSuccessListener { result ->
                    bitmap.recycle()
                    val text=Translator.fullText(result)
                    if (text.isBlank()) updateText("No readable text found. Tap to scan again.") else {
                        updateText("Translating…")
                        translator?.translate(text) { translated, error ->
                            updateText(translated ?: "Translation failed: ${error?.localizedMessage ?: "check language/model"}")
                        }
                    }
                }.addOnFailureListener { bitmap.recycle(); updateText("OCR failed: ${it.localizedMessage ?: "try again"}") }
                .addOnCompleteListener { busy=false }
        } catch (e: Exception) { image.close(); busy=false; updateText("Capture failed. Tap to retry.") }
    }
    private fun updateText(text: String) { Handler(Looper.getMainLooper()).post { panel?.findViewById<TextView>(R.id.translatedText)?.text=text } }

    override fun onDestroy() {
        runCatching { windowManager?.removeView(panel) }; panel=null
        display?.release(); display=null
        reader?.close(); reader=null
        projection?.stop(); projection=null
        worker?.quitSafely(); worker=null; workerHandler=null
        runCatching { recognizer.close() }; translator?.close(); translator=null
        super.onDestroy()
    }
}
