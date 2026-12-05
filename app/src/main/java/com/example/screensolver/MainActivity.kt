package com.example.screensolver

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnStart: Button
    private var pendingProjectionData: Intent? = null
    private var pendingResultCode: Int = Activity.RESULT_CANCELED

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (Settings.canDrawOverlays(this)) {
                requestScreenCapture()
            } else {
                tvStatus.text = "يلزم منح إذن الظهور فوق التطبيقات الأخرى"
            }
        }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                pendingResultCode = result.resultCode
                pendingProjectionData = result.data
                startOverlayService(pendingResultCode, pendingProjectionData!!)
            } else {
                tvStatus.text = "تم إلغاء إذن تصوير الشاشة"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = TextView(this).apply {
            text = "اضغط للبدء ومنح صلاحية الظهور وتصوير الشاشة"
            textSize = 16f
            setPadding(32, 64, 32, 32)
        }

        btnStart = Button(this).apply {
            text = "تشغيل نافذة الحل"
            setOnClickListener { checkPermissionsAndStart() }
        }

        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(32, 64, 32, 32)
            addView(tvStatus)
            addView(btnStart)
        }
        setContentView(layout)
    }

    private fun checkPermissionsAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        } else {
            requestScreenCapture()
        }
    }

    private fun requestScreenCapture() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun startOverlayService(resultCode: Int, data: Intent) {
        val serviceIntent = Intent(this, OverlaySolverService::class.java).apply {
            putExtra(OverlaySolverService.EXTRA_RESULT_CODE, resultCode)
            putExtra(OverlaySolverService.EXTRA_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        tvStatus.text = "النافذة العائمة قيد التشغيل"
    }
}
