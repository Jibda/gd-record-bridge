
package com.jibda.gdrecordbridge

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.LocalServerSocket
import android.os.*
import android.provider.MediaStore
import android.content.ContentValues
import android.net.Uri
import android.view.WindowManager
import java.io.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START = "GD_RECORD_START"
        const val ACTION_STOP = "GD_RECORD_STOP"

        const val ACTION_STATUS_CHANGED =
            "com.jibda.gdrecordbridge.STATUS_CHANGED"

        const val EXTRA_RECORDING = "recording"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"

        private const val CHANNEL_ID = "gd_record_channel"
        private const val PREFS = "gd_record_status"
        private const val KEY_RECORDING = "recording"

        const val SOCKET_NAME = "gd_record_bridge"

        fun isRecording(context: Context): Boolean {
            return context.getSharedPreferences(
                PREFS,
                Context.MODE_PRIVATE
            ).getBoolean(KEY_RECORDING, false)
        }
    }

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var fileDescriptor: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null

    @Volatile
    private var recordingStarted = false

    @Volatile
    private var serverRunning = false

    private var cleaned = true
    private var commandServer: LocalServerSocket? = null
    private var serverThread: Thread? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!recordingStarted) {
                    startRecording(intent)
                }
            }

            ACTION_STOP -> finishRecording(true)
        }

        return START_NOT_STICKY
    }

    private fun updateStatus(recording: Boolean) {
        getSharedPreferences(
            PREFS,
            Context.MODE_PRIVATE
        ).edit()
            .putBoolean(KEY_RECORDING, recording)
            .apply()

        sendBroadcast(
            Intent(ACTION_STATUS_CHANGED).apply {
                setPackage(packageName)
                putExtra(EXTRA_RECORDING, recording)
            }
        )
    }

    private fun createNotification(): Notification {
        val manager =
            getSystemService(NotificationManager::class.java)

        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "GD Record",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        return Notification.Builder(
            this,
            if (Build.VERSION.SDK_INT >= 26) CHANNEL_ID else ""
        )
            .setContentTitle("GD Record")
            .setContentText("녹화 중")
            .setSmallIcon(
                android.R.drawable.presence_video_online
            )
            .build()
    }

    private fun startRecording(intent: Intent) {
        try {
            cleaned = false

            startForeground(
                1,
                createNotification(),
                if (Build.VERSION.SDK_INT >= 30) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else if (Build.VERSION.SDK_INT >= 29) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                }
            )

            val resultCode = intent.getIntExtra(
                EXTRA_RESULT_CODE,
                Activity.RESULT_CANCELED
            )

            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(
                    EXTRA_DATA,
                    Intent::class.java
                )
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Intent>(EXTRA_DATA)
            } ?: throw IllegalStateException(
                "화면 공유 데이터가 없습니다."
            )

            val manager =
                getSystemService(MEDIA_PROJECTION_SERVICE)
                    as MediaProjectionManager

            projection = manager.getMediaProjection(
                resultCode,
                data
            ) ?: throw IllegalStateException(
                "화면 공유를 시작할 수 없습니다."
            )

            val metrics = android.util.DisplayMetrics()

            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(metrics)

            val originalWidth = metrics.widthPixels
            val originalHeight = metrics.heightPixels

            val scale = minOf(
                1f,
                1280f / maxOf(originalWidth, originalHeight),
                720f / minOf(originalWidth, originalHeight)
            )

            val width =
                ((originalWidth * scale).toInt()) and -2

            val height =
                ((originalHeight * scale).toInt()) and -2

            val density = metrics.densityDpi

            val timestamp = SimpleDateFormat(
                "yyyyMMdd_HHmmss",
                Locale.US
            ).format(Date())

            val values = ContentValues().apply {
                put(
                    MediaStore.Video.Media.DISPLAY_NAME,
                    "GDRecord_$timestamp.mp4"
                )
                put(
                    MediaStore.Video.Media.MIME_TYPE,
                    "video/mp4"
                )
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    "Movies/GDRecord"
                )
            }

            outputUri = contentResolver.insert(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IllegalStateException(
                "영상 파일을 만들 수 없습니다."
            )

            fileDescriptor = contentResolver.openFileDescriptor(
                outputUri!!,
                "w"
            ) ?: throw IllegalStateException(
                "영상 파일을 열 수 없습니다."
            )

            recorder = if (Build.VERSION.SDK_INT >= 31) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder?.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)

                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioChannels(1)
                setAudioEncodingBitRate(128000)

                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(width, height)
                setVideoFrameRate(30)
                setVideoEncodingBitRate(6_000_000)

                setOutputFile(fileDescriptor!!.fileDescriptor)
                prepare()
            }

            projectionCallback =
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        finishRecording(false)
                    }
                }

            projection?.registerCallback(
                projectionCallback!!,
                mainHandler
            )

            virtualDisplay = projection?.createVirtualDisplay(
                "GDRecord",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder?.surface,
                null,
                null
            ) ?: throw IllegalStateException(
                "화면 캡처를 시작할 수 없습니다."
            )

            recorder?.start()

            recordingStarted = true
            updateStatus(true)

            startCommandServer()

            android.util.Log.i(
                "GDRecord",
                "Recording started"
            )

        } catch (e: Exception) {
            android.util.Log.e(
                "GDRecord",
                "녹화 시작 실패",
                e
            )
            finishRecording(true)
        }
    }

    private fun startCommandServer() {
        serverRunning = true

        commandServer = LocalServerSocket(SOCKET_NAME)

        serverThread = Thread {
            try {
                while (serverRunning) {
                    val client = commandServer?.accept() ?: break

                    client.use { socket ->
                        val reader = BufferedReader(
                            InputStreamReader(socket.inputStream)
                        )

                        val writer = BufferedWriter(
                            OutputStreamWriter(socket.outputStream)
                        )

                        when (reader.readLine()) {
                            "STATUS" -> {
                                writer.write(
                                    if (recordingStarted) {
                                        "RECORDING\n"
                                    } else {
                                        "IDLE\n"
                                    }
                                )
                                writer.flush()
                            }

                            "STOP" -> {
                                writer.write("STOPPING\n")
                                writer.flush()

                                mainHandler.postDelayed({
                                    finishRecording(true)
                                }, 150)
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                if (serverRunning) {
                    android.util.Log.e(
                        "GDRecord",
                        "명령 서버 오류",
                        e
                    )
                }
            }
        }.apply {
            name = "GDRecordCommandServer"
            start()
        }
    }

    private fun finishRecording(stopProjection: Boolean) {
        if (cleaned) return

        cleaned = true
        recordingStarted = false

        serverRunning = false

        try {
            commandServer?.close()
        } catch (_: Exception) {
        }

        commandServer = null

        var saveSucceeded = false

        try {
            virtualDisplay?.release()
            virtualDisplay = null

            try {
                recorder?.stop()
                saveSucceeded = true
            } catch (e: Exception) {
                android.util.Log.e(
                    "GDRecord",
                    "영상 마무리 실패",
                    e
                )

                outputUri?.let {
                    contentResolver.delete(it, null, null)
                }
            }

            recorder?.release()
            recorder = null

            projectionCallback?.let {
                projection?.unregisterCallback(it)
            }

            projectionCallback = null

            if (stopProjection) {
                projection?.stop()
            }

            projection = null

            fileDescriptor?.close()
            fileDescriptor = null

            outputUri = null

        } catch (e: Exception) {
            android.util.Log.e(
                "GDRecord",
                "정리 실패",
                e
            )
        } finally {
            updateStatus(false)

            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        android.util.Log.i(
            "GDRecord",
            if (saveSucceeded) {
                "Recording saved"
            } else {
                "Recording stopped without saved video"
            }
        )
    }

    override fun onDestroy() {
        finishRecording(true)

        serverRunning = false

        try {
            commandServer?.close()
        } catch (_: Exception) {
        }

        super.onDestroy()
    }
}
