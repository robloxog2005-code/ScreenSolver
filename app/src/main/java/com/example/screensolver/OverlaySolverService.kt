package com.example.screensolver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.arabic.ArabicTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class OverlaySolverService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_DATA = "EXTRA_DATA"
        private const val CHANNEL_ID = "screen_solver_channel"
        private const val NOTIFICATION_ID = 1001
        private const val GEMINI_API_KEY = "AQ.Ab8RN6KMWBtTSJGV7Z2ddu9FOn-byIisz2nuVPb7x5L4su63Uw"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val httpClient = OkHttpClient()

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private lateinit var tvAnswer: TextView

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, -1) ?: -1
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)

        if (resultCode != -1 && data != null && mediaProjection == null) {
            setupMediaProjection(resultCode, data)
        }

        if (overlayView == null) {
            showOverlayWindow()
        }

        return START_STICKY
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = manager.getMediaProjection(resultCode, data)

        val metrics: DisplayMetrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenSolverCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )
    }

    private fun showOverlayWindow() {
        val inflater = getSystemService(LAYOUT_INFLATER_SERVICE) as LayoutInflater
        val view = inflater.inflate(R.layout.overlay_layout, null)

        val btnSolve = view.findViewById<Button>(R.id.btnSolve)
        val btnClose = view.findViewById<Button>(R.id.btnClose)
        tvAnswer = view.findViewById(R.id.tvAnswer)

        btnSolve.setOnClickListener {
            captureAndSolve()
        }

        btnClose.setOnClickListener {
            stopSelf()
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 200
        }

        windowManager.addView(view, params)
        overlayView = view
    }

    private fun captureAndSolve() {
        val image = imageReader?.acquireLatestImage()
        if (image == null) {
            tvAnswer.text = "ما قدرت ألتقط الشاشة، جرّب مرة ثانية"
            return
        }

        val bitmap = imageToBitmap(image)
        image.close()

        if (bitmap == null) {
            tvAnswer.text = "تعذر تحويل الصورة"
            return
        }

        tvAnswer.text = "جاري قراءة النص..."
        recognizeText(bitmap) { extractedText ->
            if (extractedText.isBlank()) {
                tvAnswer.text = "لم يتم العثور على نص واضح"
                return@recognizeText
            }
            tvAnswer.text = "جاري إرسال السؤال..."
            askGemini(extractedText)
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        val bitmap = Bitmap.createBitmap(
            image.width + rowPadding / pixelStride,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        bitmap.copyPixelsFromBuffer(buffer)
        return Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
    }

    private fun recognizeText(bitmap: Bitmap, onResult: (String) -> Unit) {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val arabicRecognizer = TextRecognition.getClient(ArabicTextRecognizerOptions.Builder().build())
        val latinRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

        arabicRecognizer.process(inputImage)
            .addOnSuccessListener { arabicResult ->
                if (arabicResult.text.isNotBlank()) {
                    onResult(arabicResult.text)
                } else {
                    latinRecognizer.process(inputImage)
                        .addOnSuccessListener { latinResult ->
                            onResult(latinResult.text)
                        }
                        .addOnFailureListener { e ->
                            tvAnswer.text = "خطأ OCR: ${e.localizedMessage}"
                        }
                }
            }
            .addOnFailureListener { e ->
                tvAnswer.text = "خطأ OCR: ${e.localizedMessage}"
            }
    }

    private fun askGemini(questionText: String) {
        serviceScope.launch {
            val answer = withContext(Dispatchers.IO) {
                try {
                    val prompt = "أجب باختصار ودقة على السؤال أو اللغز التالي:\n$questionText"
                    val jsonBody = JSONObject().apply {
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                        }))
                    }

                    val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$GEMINI_API_KEY"
                    val request = Request.Builder()
                        .url(url)
                        .post(jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()

                    httpClient.newCall(request).execute().use { response ->
                        val bodyStr = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            "خطأ من API (${response.code})"
                        } else {
                            extractGeminiAnswer(bodyStr)
                        }
                    }
                } catch (e: Exception) {
                    "تعذر الاتصال: ${e.localizedMessage}"
                }
            }
            tvAnswer.text = answer
        }
    }

    private fun extractGeminiAnswer(jsonResponse: String): String {
        return try {
            val root = JSONObject(jsonResponse)
            val candidates = root.optJSONArray("candidates") ?: return "لا يوجد رد"
            val first = candidates.optJSONObject(0) ?: return "لا يوجد رد"
            val content = first.optJSONObject("content") ?: return "لا يوجد رد"
            val parts = content.optJSONArray("parts") ?: return "لا يوجد رد"
            parts.optJSONObject(0)?.optString("text")?.trim().orEmpty().ifBlank { "لا يوجد رد" }
        } catch (_: Exception) {
            "تعذر قراءة الرد"
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ScreenSolver Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("ScreenSolver")
            .setContentText("خدمة قراءة الشاشة والحل نشطة")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        virtualDisplay?.release()
        mediaProjection?.stop()
        imageReader?.close()
    }
}
