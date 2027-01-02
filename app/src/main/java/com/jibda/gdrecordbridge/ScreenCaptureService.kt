
package com.jibda.gdrecordbridge

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START = "GD_RECORD_START"
        const val ACTION_STOP = "GD_RECORD_STOP"

        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"

        private const val TAG = "GDRecord"
        private const val CHANNEL_ID = "gd_record_channel"
        private const val PREFS = "gd_record_status"
        private const val KEY_RECORDING = "recording"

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

    private var playbackProbe: PlaybackProbe? = null

    private var recordingStarted = false
    private var cleaned = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!recordingStarted && cleaned) {
                    startRecording(intent)
                }
            }

            ACTION_STOP -> {
                if (cleaned) {
                    stopSelf()
                } else {
                    finishRecording(true)
                }
            }

            else -> {
                if (cleaned) stopSelf()
            }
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
    }

    private fun createNotification(): Notification {
        val manager =
            getSystemService(NotificationManager::class.java)

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "GD Record",
                    NotificationManager.IMPORTANCE_LOW
                )
            )

            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("GD Record")
            .setContentText("녹화 및 내부 오디오 검사 중")
            .setSmallIcon(
                android.R.drawable.presence_video_online
            )
            .build()
    }

    private fun startRecording(intent: Intent) {
        try {
            cleaned = false
            recordingStarted = false

            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    1,
                    createNotification(),
                    if (Build.VERSION.SDK_INT >= 30) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    } else {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    }
                )
            } else {
                startForeground(1, createNotification())
            }

            val resultCode = intent.getIntExtra(
                EXTRA_RESULT_CODE,
                Activity.RESULT_CANCELED
            )

            val data: Intent =
                if (Build.VERSION.SDK_INT >= 33) {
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

            val activeProjection =
                manager.getMediaProjection(
                    resultCode,
                    data
                ) ?: throw IllegalStateException(
                    "화면 공유를 시작할 수 없습니다."
                )

            projection = activeProjection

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
                setAudioSource(
                    MediaRecorder.AudioSource.MIC
                )
                setVideoSource(
                    MediaRecorder.VideoSource.SURFACE
                )
                setOutputFormat(
                    MediaRecorder.OutputFormat.MPEG_4
                )

                setAudioEncoder(
                    MediaRecorder.AudioEncoder.AAC
                )
                setAudioSamplingRate(44100)
                setAudioChannels(1)
                setAudioEncodingBitRate(128000)

                setVideoEncoder(
                    MediaRecorder.VideoEncoder.H264
                )
                setVideoSize(width, height)
                setVideoFrameRate(30)
                setVideoEncodingBitRate(6_000_000)

                setOutputFile(
                    fileDescriptor!!.fileDescriptor
                )

                prepare()
            }

            projectionCallback =
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        finishRecording(false)
                    }
                }

            activeProjection.registerCallback(
                projectionCallback!!,
                Handler(Looper.getMainLooper())
            )

            virtualDisplay =
                activeProjection.createVirtualDisplay(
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

            // 기존 녹화가 시작된 다음
            // 내부 오디오 검사만 별도로 실행한다.
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    playbackProbe = PlaybackProbe(
                        activeProjection
                    ).also {
                        it.start()
                    }
                } catch (e: Exception) {
                    Log.e(
                        TAG,
                        "Playback probe start failed",
                        e
                    )
                }
            }

            Log.i(TAG, "Recording started")

        } catch (e: Exception) {
            Log.e(TAG, "Recording start failed", e)
            finishRecording(true)
        }
    }

    /*
     * 내부 오디오 캡처 가능 여부 검사.
     *
     * 마이크 입력을 사용하지 않으며
     * 기존 MP4에 오디오를 추가하지 않는다.
     */
    private class PlaybackProbe(
        private val projection: MediaProjection
    ) {

        companion object {
            private const val SAMPLE_RATE = 48000
            private const val CHANNEL_COUNT = 2
            private const val RMS_THRESHOLD = 32.0
        }

        @Volatile
        private var running = false

        @Volatile
        private var result = "내부 오디오 검사 중"

        private var worker: Thread? = null

        fun start() {
            running = true

            worker = Thread {
                capture()
            }.apply {
                name = "GDRecord-PlaybackProbe"
                start()
            }
        }

        fun requestStop() {
            running = false
        }

        fun awaitResult(): String {
            try {
                worker?.join(700)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }

            return if (worker?.isAlive == true) {
                "내부 오디오 검사 종료 지연"
            } else {
                result
            }
        }

        private fun capture() {
            var input: AudioRecord? = null

            var totalSamples = 0L
            var audibleSamples = 0L
            var maxRms = 0.0

            var failure: String? = null

            try {
                if (Build.VERSION.SDK_INT < 29) {
                    failure = "Android 10 이상 필요"
                    return
                }

                val config =
                    AudioPlaybackCaptureConfiguration
                        .Builder(projection)
                        .addMatchingUsage(
                            AudioAttributes.USAGE_GAME
                        )
                        .addMatchingUsage(
                            AudioAttributes.USAGE_MEDIA
                        )
                        .addMatchingUsage(
                            AudioAttributes.USAGE_UNKNOWN
                        )
                        .build()

                val format = AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                    .setChannelMask(
                        AudioFormat.CHANNEL_IN_STEREO
                    )
                    .build()

                val minBuffer =
                    AudioRecord.getMinBufferSize(
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )

                if (minBuffer <= 0) {
                    throw IllegalStateException(
                        "오디오 버퍼 초기화 실패"
                    )
                }

                val activeRecord = AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(
                        maxOf(minBuffer * 2, 16384)
                    )
                    .setAudioPlaybackCaptureConfig(config)
                    .build()

                input = activeRecord

                if (
                    activeRecord.state !=
                    AudioRecord.STATE_INITIALIZED
                ) {
                    throw IllegalStateException(
                        "내부 오디오 초기화 실패"
                    )
                }

                if (!running) return

                activeRecord.startRecording()

                if (
                    activeRecord.recordingState !=
                    AudioRecord.RECORDSTATE_RECORDING
                ) {
                    throw IllegalStateException(
                        "내부 오디오 시작 실패"
                    )
                }

                val samples = ShortArray(4096)

                while (running) {
                    val count = activeRecord.read(
                        samples,
                        0,
                        samples.size,
                        AudioRecord.READ_NON_BLOCKING
                    )

                    if (count < 0) {
                        if (!running) break

                        throw IllegalStateException(
                            "오디오 읽기 오류: $count"
                        )
                    }

                    if (count == 0) {
                        Thread.sleep(10)
                        continue
                    }

                    var squareSum = 0.0

                    for (i in 0 until count) {
                        val sample = samples[i].toDouble()
                        squareSum += sample * sample
                    }

                    val rms = sqrt(
                        squareSum / count
                    )

                    totalSamples += count.toLong()
                    maxRms = maxOf(maxRms, rms)

                    if (rms >= RMS_THRESHOLD) {
                        audibleSamples += count.toLong()
                    }
                }

            } catch (e: Exception) {
                if (running) {
                    failure = e.message
                        ?: "알 수 없는 오디오 오류"

                    Log.e(
                        TAG,
                        "Playback detection failed",
                        e
                    )
                }

            } finally {
                running = false

                try {
                    input?.stop()
                } catch (_: Exception) {
                }

                try {
                    input?.release()
                } catch (_: Exception) {
                }

                val minimumSamples =
                    SAMPLE_RATE.toLong() * CHANNEL_COUNT

                result = when {
                    audibleSamples >= minimumSamples / 20 -> {
                        "내부 오디오 감지 성공\nRMS: ${maxRms.toInt()}"
                    }

                    failure != null -> {
                        "내부 오디오 검사 실패: $failure"
                    }

                    totalSamples < minimumSamples -> {
                        "검사 시간이 너무 짧습니다"
                    }

                    else -> {
                        "내부 오디오 감지 안 됨\nRMS: ${maxRms.toInt()}"
                    }
                }

                Log.i(
                    TAG,
                    "Playback result: $result, " +
                        "samples=$totalSamples, " +
                        "audible=$audibleSamples"
                )
            }
        }
    }

    private fun finishRecording(stopProjection: Boolean) {
        if (cleaned) return

        cleaned = true

        val wasRecording = recordingStarted

        recordingStarted = false
        updateStatus(false)

        var saveSucceeded = false

        val probe = playbackProbe
        playbackProbe = null

        probe?.requestStop()

        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Display release failed", e)
        }

        virtualDisplay = null

        try {
            if (wasRecording && recorder != null) {
                recorder?.stop()
                saveSucceeded = true
            }
        } catch (e: Exception) {
            Log.e(
                TAG,
                "Video finalization failed",
                e
            )
        }

        try {
            recorder?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Recorder release failed", e)
        }

        recorder = null

        val probeResult = probe?.awaitResult()
            ?: "내부 오디오 검사 실행 안 됨"

        try {
            projectionCallback?.let {
                projection?.unregisterCallback(it)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Callback cleanup failed", e)
        }

        projectionCallback = null

        if (stopProjection) {
            try {
                projection?.stop()
            } catch (e: Exception) {
                Log.e(TAG, "Projection stop failed", e)
            }
        }

        projection = null

        try {
            fileDescriptor?.close()
        } catch (e: Exception) {
            Log.e(TAG, "File close failed", e)
        }

        fileDescriptor = null

        // 정상 저장된 파일은 삭제하지 않는다.
        if (!saveSucceeded) {
            try {
                outputUri?.let {
                    contentResolver.delete(
                        it,
                        null,
                        null
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Invalid file cleanup failed", e)
            }
        }

        outputUri = null

        if (wasRecording) {
            Toast.makeText(
                applicationContext,
                probeResult,
                Toast.LENGTH_LONG
            ).show()
        }

        Log.i(
            TAG,
            if (saveSucceeded) {
                "Recording saved"
            } else {
                "Recording stopped without saved video"
            }
        )

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }

        stopSelf()
    }

    override fun onDestroy() {
        finishRecording(true)
        super.onDestroy()
    }
}
