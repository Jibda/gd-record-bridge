package com.jibda.gdrecordbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class StopReceiver : BroadcastReceiver() {

    override fun onReceive(
        context: Context,
        intent: Intent?
    ) {
        Log.i("GDRecordBridge", "STOP RECEIVER")

        val serviceIntent = Intent(
            context,
            ScreenCaptureService::class.java
        ).apply {
            action = ScreenCaptureService.ACTION_STOP
        }

        try {
            context.startService(serviceIntent)
            Log.i("GDRecordBridge", "STOP COMMAND SENT")
        } catch (e: Exception) {
            Log.e("GDRecordBridge", "STOP FAILED", e)
        }
    }
}
