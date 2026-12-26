
package com.jibda.gdrecordbridge

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val TAG = "GDRecordBridge"
        private const val REQUEST_SCREEN_CAPTURE = 1001
        private const val REQUEST_AUDIO_PERMISSION = 1002
    }

    private lateinit var statusText: TextView
    private lateinit var recordButton: Button
    private lateinit var projectionManager: MediaProjectionManager

    private var launchedByLink = false
    private var permissionFlowActive = false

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

        handleStartLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleStartLink(intent)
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
            Log.e(TAG, "Screen capture request failed", e)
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

                statusText.text = "녹화 시작 요청됨"
                recordButton.text = "녹화 중지"

                if (launchedByLink) {
                    finish()
                }
            } catch (e: Exception) {
                statusText.text = "서비스 시작 실패"
                Log.e(TAG, "Service start failed", e)
                Toast.makeText(
                    this,
                    e.message ?: "알 수 없는 오류",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            statusText.text = "화면 녹화 권한이 거부되었습니다."
        }
    }
}
