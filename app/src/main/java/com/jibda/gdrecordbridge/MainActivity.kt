
package com.jibda.gdrecordbridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var recordButton: Button
    private lateinit var projectionManager: MediaProjectionManager

    private val requestCode = 1001
    private val audioPermissionCode = 1002

    private var launchedByLink = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        projectionManager =
            getSystemService(MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
        }

        val title = TextView(this).apply {
            text = "GD Record Bridge"
            textSize = 26f
            gravity = Gravity.CENTER
        }

        statusText = TextView(this).apply {
            text = "녹화 대기 중"
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 32)
        }

        recordButton = Button(this).apply {
            text = "화면 녹화 시작"
            setOnClickListener {
                requestAudioPermission()
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(recordButton)

        setContentView(layout)

        handleLink(intent)
    }

    private fun handleLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return

        val uri: Uri = intent.data ?: return

        if (uri.scheme != "gdrecordbridge") return

        launchedByLink = true

        when (uri.host) {
            "start" -> requestAudioPermission()

            "stop" -> stopRecordingFromLink()

            else -> {
                launchedByLink = false
            }
        }
    }

    private fun requestAudioPermission() {
        if (
            checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            requestScreenCapture()
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                audioPermissionCode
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

        if (requestCode == audioPermissionCode) {
            if (
                grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                requestScreenCapture()
            } else {
                statusText.text = "마이크 권한이 거부됨"
                if (launchedByLink) finish()
            }
        }
    }

    private fun requestScreenCapture() {
        val captureIntent =
            projectionManager.createScreenCaptureIntent()

        startActivityForResult(captureIntent, requestCode)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != this.requestCode) return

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

                statusText.text = "녹화 시작 요청됨"
                recordButton.text = "녹화 중지"
                recordButton.setOnClickListener {
                    stopRecording()
                }

                if (launchedByLink) {
                    finish()
                }
            } catch (e: Exception) {
                statusText.text = "서비스 시작 실패"

                Toast.makeText(
                    this,
                    e.message ?: "알 수 없는 오류",
                    Toast.LENGTH_LONG
                ).show()

                if (launchedByLink) finish()
            }
        } else {
            statusText.text = "화면 녹화 권한 거부됨"

            if (launchedByLink) finish()
        }
    }

    private fun stopRecordingFromLink() {
        val serviceIntent = Intent(
            this,
            ScreenCaptureService::class.java
        ).apply {
            action = ScreenCaptureService.ACTION_STOP
        }

        startService(serviceIntent)
        finish()
    }

    private fun stopRecording() {
        val serviceIntent = Intent(
            this,
            ScreenCaptureService::class.java
        ).apply {
            action = ScreenCaptureService.ACTION_STOP
        }

        startService(serviceIntent)

        statusText.text = "녹화 종료 요청됨"
        recordButton.text = "화면 녹화 시작"
        recordButton.setOnClickListener {
            requestAudioPermission()
        }
    }
}
