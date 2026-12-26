
package com.jibda.gdrecordbridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log

class StopActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Log.i("GDRecordBridge", "STOP LINK RECEIVED")

        try {
            val serviceIntent = Intent(
                this,
                ScreenCaptureService::class.java
            ).apply {
                action = ScreenCaptureService.ACTION_STOP
            }

            startService(serviceIntent)

            Log.i("GDRecordBridge", "STOP COMMAND SENT")

        } catch (e: Exception) {
            Log.e("GDRecordBridge", "STOP COMMAND FAILED", e)
        }

        finish()
    }
}
