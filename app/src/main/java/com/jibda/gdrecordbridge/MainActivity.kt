
package com.jibda.gdrecordbridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.graphics.Color

class MainActivity : Activity() {

    companion object {
        private const val REQUEST_SCREEN_CAPTURE = 1001
        private const val REQUEST_AUDIO_PERMISSION = 1002
    }

    private lateinit var statusText: TextView
    private lateinit var recordButton: Button
    private lateinit var projectionManager: MediaProjectionManager

    private var launchedByLink = false
    private var permissionFlowActive = false

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        projectionManager =
            getSystemService(MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
            setBackgroundColor(Color.rgb(18, 20, 28))
        }

        val title = TextView(this).apply {
            text = "GD Record Bridge"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "화면 녹화 관리"
            textSize = 15f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 40)
        }

        statusText = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 20, 0, 30)
        }

        recordButton = Button(this).apply {
            textSize = 17f
            setOnClickListener {
                if (ScreenCaptureService.isRecording(this@MainActivity)) {
                    stopRecording()
                } else {
                    requestAudioPermission()
                }
            }
        }

        layout.addView(title)
        layout.addView(subtitle)
        layout.addView(statusText)
        layout.addView(recordButton)

        setContentView(layout)

        handleStartLink(intent)
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleStartLink(intent)
    }

    private fun refreshStatus() {
        val recording = ScreenCaptureService.isRecording(this)

        if (recording) {
            statusText.text = "● 녹화 중"
            recordButton.text = "녹화 종료"
        } else {
            statusText.text = "녹화 대기 중"
            recordButton.text = "녹화 시작"
        }
    }

    private fun stopRecording() {
        try {
            val serviceIntent = Intent(
                this,
                ScreenCaptureService::class.java
            ).apply {
                action = ScreenCaptureService.ACTION_STOP
            }

            startService(serviceIntent)

            statusText.text = "녹화 종료 중..."
            recordButton.isEnabled = false

            handler.postDelayed({
                refreshStatus()
                recordButton.isEnabled = true
            }, 1000)

        } catch (e: Exception) {
            Toast.makeText(
                this,
                "녹화 종료 실패: ${e.message}",
                Toast.LENGTH_LONG
            ).show()

            refreshStatus()
        }
    }

    private fun handleStartLink(intent: Intent?) {
        if (
            intent?.action == Intent.ACTION_VIEW &&
            intent.data?.scheme == "gdrecordbridge" &&
            intent.data?.host == "start"
        ) {
            launchedByLink = true
            statusText.text = "녹화 시작 준비 중"
            requestAudioPermission()
        }
    }

    private fun requestAudioPermission() {
        if (permissionFlowActive) return

        permissionFlowActive = true

        if (
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            requestScreenCapture()
        } else {
            statusText.text = "마이크 권한 요청 중"

            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_AUDIO_PERMISSION
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == REQUEST_AUDIO_PERMISSION) {
            if (
                grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                requestScreenCapture()
            } else {
                permissionFlowActive = false
                statusText.text = "마이크 권한이 필요합니다."
                Toast.makeText(
                    this,
                    "마이크 권한을 허용해 주세요.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun requestScreenCapture() {
        statusText.text = "화면 녹화 권한 요청 중"

        try {
            startActivityForResult(
                projectionManager.createScreenCaptureIntent(),
                REQUEST_SCREEN_CAPTURE
            )
        } catch (e: Exception) {
            permissionFlowActive = false
            statusText.text = "화면 녹화 권한 요청 실패"
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != REQUEST_SCREEN_CAPTURE) return

        permissionFlowActive = false

        if (resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(
                this,
                ScreenCaptureService::class.java
            ).apply {
                action = ScreenCaptureService.ACTION_START
                putExtra(
                    ScreenCaptureService.EXTRA_RESULT_CODE,
                    resultCode
                )
                putExtra(
                    ScreenCaptureService.EXTRA_DATA,
                    data
                )
            }

            try {
                startForegroundService(serviceIntent)

                statusText.text = "녹화 시작 중"

                if (launchedByLink) {
                    finish()
                } else {
                    handler.postDelayed({
                        refreshStatus()
                    }, 1000)
                }

            } catch (e: Exception) {
                statusText.text = "서비스 시작 실패"
                Toast.makeText(
                    this,
                    e.message ?: "알 수 없는 오류",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            statusText.text = "화면 녹화 권한이 거부되었습니다."
            refreshStatus()
        }
    }
}
