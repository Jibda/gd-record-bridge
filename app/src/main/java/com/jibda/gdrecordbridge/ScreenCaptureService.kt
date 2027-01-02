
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
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp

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

        private const val SAMPLE_RATE = 44100
        private const val AUDIO_BITRATE = 128000
        private const val VIDEO_BITRATE = 6_000_000
        private const val FPS = 30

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

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var muxer: MediaMuxer? = null

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null

    private var videoTrack = -1
    private var audioTrack = -1

    @Volatile
    private var muxerStarted = false

    @Volatile
    private var stopRequested = false

    private var recordingStarted = false
    private var cleaned = true

    private var audioThread: Thread? = null
    private var videoThread: Thread? = null

    private val muxerLock = Object()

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
            stopRequested = false
            muxerStarted = false
            videoTrack = -1
            audioTrack = -1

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

            muxer = MediaMuxer(
                fileDescriptor!!.fileDescriptor,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )

            setupVideoEncoder(width, height)
            setupAudioEncoder()

            projectionCallback =
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        finishRecording(false)
                    }
                }

            projection?.registerCallback(
                projectionCallback!!,
                Handler(Looper.getMainLooper())
            )

            virtualDisplay = projection?.createVirtualDisplay(
                "GDRecord",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                videoEncoder?.createInputSurface(),
                null,
                null
            ) ?: throw IllegalStateException(
                "화면 캡처를 시작할 수 없습니다."
            )

            videoEncoder?.start()
            audioEncoder?.start()
            audioRecord?.startRecording()

            videoThread = Thread {
                drainVideoEncoder()
            }.apply {
                name = "GDRecord-Video"
                start()
            }

            audioThread = Thread {
                recordAudio()
            }.apply {
                name = "GDRecord-Audio"
                start()
            }

            recordingStarted = true
            updateStatus(true)

            Log.i(TAG, "Recording started")

        } catch (e: Exception) {
            Log.e(TAG, "Recording start failed", e)
            finishRecording(true)
        }
    }

    private fun setupVideoEncoder(
        width: Int,
        height: Int
    ) {
        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            width,
            height
        )

        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        )

        format.setInteger(
            MediaFormat.KEY_BIT_RATE,
            VIDEO_BITRATE
        )

        format.setInteger(
            MediaFormat.KEY_FRAME_RATE,
            FPS
        )

        format.setInteger(
            MediaFormat.KEY_I_FRAME_INTERVAL,
            2
        )

        videoEncoder = MediaCodec.createEncoderByType(
            MediaFormat.MIMETYPE_VIDEO_AVC
        ).apply {
            configure(
                format,
                null,
                null,
                MediaCodec.CONFIGURE_FLAG_ENCODE
            )
        }
    }

    private fun setupAudioEncoder() {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        if (minBuffer <= 0) {
            throw IllegalStateException(
                "마이크 버퍼를 만들 수 없습니다."
            )
        }

        val bufferSize = maxOf(minBuffer * 2, 8192)

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException(
                "마이크 초기화에 실패했습니다."
            )
        }

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            SAMPLE_RATE,
            1
        )

        format.setInteger(
            MediaFormat.KEY_AAC_PROFILE,
            MediaCodecInfo.CodecProfileLevel.AACObjectLC
        )

        format.setInteger(
            MediaFormat.KEY_BIT_RATE,
            AUDIO_BITRATE
        )

        format.setInteger(
            MediaFormat.KEY_MAX_INPUT_SIZE,
            bufferSize
        )

        audioEncoder = MediaCodec.createEncoderByType(
            MediaFormat.MIMETYPE_AUDIO_AAC
        ).apply {
            configure(
                format,
                null,
                null,
                MediaCodec.CONFIGURE_FLAG_ENCODE
            )
        }
    }

    /*
     * One-pole high-pass filter.
     * Reduces low-frequency wind and handling rumble.
     */
    private fun recordAudio() {
        val recorder = audioRecord ?: return
        val encoder = audioEncoder ?: return

        val samples = ShortArray(2048)

        val cutoff = 100.0
        val dt = 1.0 / SAMPLE_RATE
        val rc = 1.0 / (2.0 * PI * cutoff)
        val alpha = (rc / (rc + dt)).toFloat()

        var previousInput = 0f
        var previousOutput = 0f
        var totalSamples = 0L

        try {
            while (!stopRequested) {
                val count = recorder.read(
                    samples,
                    0,
                    samples.size,
                    AudioRecord.READ_BLOCKING
                )

                if (count <= 0) {
                    if (stopRequested) break
                    continue
                }

                val inputIndex =
                    encoder.dequeueInputBuffer(10000)

                if (inputIndex < 0) {
                    drainAudioEncoder(false)
                    continue
                }

                val inputBuffer =
                    encoder.getInputBuffer(inputIndex)
                        ?: continue

                inputBuffer.clear()

                for (i in 0 until count) {
                    val input = samples[i].toFloat()

                    val output = alpha *
                        (previousOutput + input - previousInput)

                    previousInput = input
                    previousOutput = output

                    val clipped = output
                        .toInt()
                        .coerceIn(-32768, 32767)

                    inputBuffer.putShort(clipped.toShort())
                }

                val presentationTime =
                    totalSamples * 1_000_000L / SAMPLE_RATE

                encoder.queueInputBuffer(
                    inputIndex,
                    0,
                    count * 2,
                    presentationTime,
                    0
                )

                totalSamples += count

                drainAudioEncoder(false)
            }

            val eosIndex = encoder.dequeueInputBuffer(10000)

            if (eosIndex >= 0) {
                encoder.queueInputBuffer(
                    eosIndex,
                    0,
                    0,
                    totalSamples * 1_000_000L / SAMPLE_RATE,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
            }

            drainAudioEncoder(true)

        } catch (e: Exception) {
            if (!stopRequested) {
                Log.e(TAG, "Audio recording failed", e)
            }
        }
    }

    private fun drainVideoEncoder() {
        val encoder = videoEncoder ?: return
        val info = MediaCodec.BufferInfo()

        try {
            var eos = false

            while (!eos) {
                val index = encoder.dequeueOutputBuffer(
                    info,
                    10000
                )

                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        synchronized(muxerLock) {
                            videoTrack = muxer!!.addTrack(
                                encoder.outputFormat
                            )
                            startMuxerIfReady()
                        }
                    }

                    index >= 0 -> {
                        val buffer =
                            encoder.getOutputBuffer(index)

                        if (
                            info.size > 0 &&
                            buffer != null &&
                            info.flags and
                                MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            writeSample(
                                videoTrack,
                                buffer,
                                info
                            )
                        }

                        if (
                            info.flags and
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        ) {
                            eos = true
                        }

                        encoder.releaseOutputBuffer(
                            index,
                            false
                        )
                    }
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Video encoding failed", e)
        }
    }

    private fun drainAudioEncoder(endOfStream: Boolean) {
        val encoder = audioEncoder ?: return
        val info = MediaCodec.BufferInfo()

        var eos = false

        while (!eos) {
            val index = encoder.dequeueOutputBuffer(
                info,
                if (endOfStream) 10000 else 0
            )

            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        audioTrack = muxer!!.addTrack(
                            encoder.outputFormat
                        )
                        startMuxerIfReady()
                    }
                }

                index >= 0 -> {
                    val buffer =
                        encoder.getOutputBuffer(index)

                    if (
                        info.size > 0 &&
                        buffer != null &&
                        info.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        writeSample(
                            audioTrack,
                            buffer,
                            info
                        )
                    }

                    if (
                        info.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    ) {
                        eos = true
                    }

                    encoder.releaseOutputBuffer(
                        index,
                        false
                    )
                }

                else -> {
                    if (!endOfStream) return
                    if (stopRequested && index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        Thread.sleep(5)
                    }
                }
            }
        }
    }

    private fun startMuxerIfReady() {
        if (
            !muxerStarted &&
            videoTrack >= 0 &&
            audioTrack >= 0
        ) {
            muxer?.start()
            muxerStarted = true
            muxerLock.notifyAll()
            Log.i(TAG, "Muxer started")
        }
    }

    private fun writeSample(
        track: Int,
        buffer: java.nio.ByteBuffer,
        info: MediaCodec.BufferInfo
    ) {
        if (track < 0) return

        synchronized(muxerLock) {
            while (!muxerStarted && !cleaned) {
                muxerLock.wait(100)
            }

            if (!muxerStarted || cleaned) return

            val copy = MediaCodec.BufferInfo().apply {
                set(
                    info.offset,
                    info.size,
                    info.presentationTimeUs,
                    info.flags
                )
            }

            muxer?.writeSampleData(
                track,
                buffer,
                copy
            )
        }
    }

    private fun finishRecording(stopProjection: Boolean) {
        if (cleaned) return

        cleaned = true
        recordingStarted = false
        updateStatus(false)

        stopRequested = true

        try {
            try {
                audioRecord?.stop()
            } catch (_: Exception) {
            }

            try {
                videoEncoder?.signalEndOfInputStream()
            } catch (e: Exception) {
                Log.e(TAG, "Video EOS failed", e)
            }

            try {
                audioThread?.join(5000)
                videoThread?.join(5000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }

            virtualDisplay?.release()
            virtualDisplay = null

            try {
                audioEncoder?.stop()
            } catch (_: Exception) {
            }

            try {
                videoEncoder?.stop()
            } catch (_: Exception) {
            }

            synchronized(muxerLock) {
                if (muxerStarted) {
                    try {
                        muxer?.stop()
                    } catch (e: Exception) {
                        Log.e(TAG, "Muxer stop failed", e)
                    }
                }
                muxerStarted = false
            }

            muxer?.release()
            muxer = null

            audioEncoder?.release()
            audioEncoder = null

            videoEncoder?.release()
            videoEncoder = null

            audioRecord?.release()
            audioRecord = null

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

            if (!muxerStarted && outputUri != null) {
                // A valid MP4 is kept only when the muxer started.
                // If it never started, remove the incomplete file.
                contentResolver.delete(
                    outputUri!!,
                    null,
                    null
                )
            }

            outputUri = null

        } catch (e: Exception) {
            Log.e(TAG, "Cleanup failed", e)
        } finally {
            audioThread = null
            videoThread = null

            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }

            stopSelf()
        }

        Log.i(TAG, "Recording stopped")
    }

    override fun onDestroy() {
        finishRecording(true)
        super.onDestroy()
    }
}
