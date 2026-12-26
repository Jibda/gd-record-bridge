
package com.jibda.gdrecordbridge

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.content.Context

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var recordButton: Button
    private lateinit var projectionManager: MediaProjectionManager

    private val requestCode = 1001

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
                val intent =
                    projectionManager.createScreenCaptureIntent()

                startActivityForResult(intent, requestCode)
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(recordButton)

        setContentView(layout)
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
            } catch (e: Exception) {
                statusText.text = "서비스 시작 실패"
                Toast.makeText(
                    this,
                    e.message ?: "알 수 없는 오류",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            statusText.text = "권한 거부됨"
        }
    }

    private fun stopRecording() {
        val intent = Intent(
            this,
            ScreenCaptureService::class.java
        ).apply {
            action = ScreenCaptureService.ACTION_STOP
        }

        startService(intent)

        statusText.text = "녹화 종료 요청됨"
        recordButton.text = "화면 녹화 시작"
        recordButton.setOnClickListener {
            val captureIntent =
                projectionManager.createScreenCaptureIntent()
            startActivityForResult(captureIntent, requestCode)
        }
    }
}
