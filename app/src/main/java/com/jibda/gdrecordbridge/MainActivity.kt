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

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var projectionManager: MediaProjectionManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        projectionManager =
            getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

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

        val recordButton = Button(this).apply {
            text = "화면 녹화 시작"

            setOnClickListener {
                val intent =
                    projectionManager.createScreenCaptureIntent()

                startActivityForResult(intent, 1001)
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

        if (requestCode == 1001) {
            if (resultCode == RESULT_OK && data != null) {
                statusText.text = "화면 녹화 권한 허용됨"
                Toast.makeText(
                    this,
                    "권한 허용 성공!",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                statusText.text =
                    "권한 거부 또는 결과 수신 실패"

                Toast.makeText(
                    this,
                    "권한을 다시 확인해 주세요.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
