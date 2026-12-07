package app.gamenative.externaldisplay.gw2

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.Display
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records the top screen (the game) with the game's sound to Movies/GW2 Pad.
 *
 * Android asks once for permission to capture the screen; after that the permission is kept
 * until GameNative closes, so later recordings start straight away. Video is encoded by the
 * phone's hardware encoder (light on the game); game sound is captured separately and joined
 * to the video when the recording stops.
 */
object Gw2ScreenRecorder {
    /** Listeners get (isRecording, message). Always called on the main thread. */
    private val listeners = mutableSetOf<(Boolean, String?) -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var isRecording = false
        internal set
    @Volatile var startedAt = 0L
        internal set

    fun addListener(l: (Boolean, String?) -> Unit) { listeners += l }
    fun removeListener(l: (Boolean, String?) -> Unit) { listeners -= l }

    internal fun notify(recording: Boolean, message: String?) {
        main.post { listeners.toList().forEach { it(recording, message) } }
    }

    fun toggle(context: Context) {
        if (isRecording) {
            context.startService(Intent(context, Gw2RecordService::class.java).setAction(Gw2RecordService.ACTION_STOP))
            return
        }
        if (Gw2RecordService.projection != null) {
            // Permission from earlier in this session is still good.
            context.startService(Intent(context, Gw2RecordService::class.java).setAction(Gw2RecordService.ACTION_START))
        } else {
            // Ask on the top screen, in its own little task, so nothing ends up covering the pad.
            val intent = Intent(context, Gw2RecordPermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY)
            context.applicationContext.startActivity(intent, options.toBundle())
        }
    }
}

/** Invisible screen that asks Android for microphone-free game-audio and screen capture permission. */
class Gw2RecordPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Game sound capture needs RECORD_AUDIO (it never turns on the microphone).
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
        } else {
            askScreen()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        askScreen() // without the audio permission, record video only
    }

    private fun askScreen() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SCREEN)
    }

    @Deprecated("Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCREEN) {
            if (resultCode == RESULT_OK && data != null) {
                val i = Intent(this, Gw2RecordService::class.java)
                    .setAction(Gw2RecordService.ACTION_START)
                    .putExtra(Gw2RecordService.EXTRA_CODE, resultCode)
                    .putExtra(Gw2RecordService.EXTRA_DATA, data)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
            } else {
                Gw2ScreenRecorder.notify(false, "Recording cancelled")
            }
            finish()
        }
    }

    companion object {
        private const val REQ_AUDIO = 41
        private const val REQ_SCREEN = 42
    }
}

/** Foreground service that owns the screen capture and does the recording. */
class Gw2RecordService : Service() {
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var audio: AudioRecorderThread? = null
    private var videoFile: File? = null
    private var audioFile: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                goForeground()
                if (projection == null) {
                    val code = intent.getIntExtra(EXTRA_CODE, 0)
                    @Suppress("DEPRECATION")
                    val data: Intent? = intent.getParcelableExtra(EXTRA_DATA)
                    if (data == null) {
                        Gw2ScreenRecorder.notify(false, "Recording needs screen permission")
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projection = mpm.getMediaProjection(code, data)?.also { p ->
                        p.registerCallback(
                            object : MediaProjection.Callback() {
                                override fun onStop() {
                                    if (Gw2ScreenRecorder.isRecording) stopRecording()
                                    projection = null
                                }
                            },
                            Handler(Looper.getMainLooper()),
                        )
                    }
                }
                startRecording()
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "GW2 pad recording", NotificationManager.IMPORTANCE_LOW))
        }
        val n = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle("Recording the game screen")
            .setContentText("Tap Record on the pad again to stop")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun startRecording() {
        val p = projection ?: return
        if (Gw2ScreenRecorder.isRecording) return
        try {
            // Size: the top screen, landscape, capped at 1920 wide, even numbers for the encoder.
            val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            var w = maxOf(metrics.widthPixels, metrics.heightPixels)
            var h = minOf(metrics.widthPixels, metrics.heightPixels)
            if (metrics.heightPixels > metrics.widthPixels) { val t = w; w = h; h = t }
            if (maxOf(w, h) > 1920) {
                val k = 1920f / maxOf(w, h)
                w = (w * k).toInt()
                h = (h * k).toInt()
            }
            w -= w % 2
            h -= h % 2

            val dir = File(cacheDir, "gw2pad-rec").apply { mkdirs() }
            val video = File(dir, "video.mp4").also { it.delete() }
            videoFile = video
            val rec = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()).apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(w, h)
                setVideoFrameRate(30)
                setVideoEncodingBitRate(12_000_000)
                setOutputFile(video.absolutePath)
                prepare()
            }
            recorder = rec
            virtualDisplay = p.createVirtualDisplay(
                "gw2pad-record", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rec.surface, null, null,
            )

            // Game sound, if we may.
            audioFile = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ) {
                val af = File(dir, "audio.m4a").also { it.delete() }
                audioFile = af
                audio = AudioRecorderThread(p, af).also { it.start() }
            }
            rec.start()
            Gw2ScreenRecorder.isRecording = true
            Gw2ScreenRecorder.startedAt = SystemClock.uptimeMillis()
            Gw2ScreenRecorder.notify(true, if (audioFile != null) "Recording (with game sound)" else "Recording (no sound: audio permission off)")
        } catch (e: Exception) {
            Timber.e(e, "GW2 pad: recording failed to start")
            cleanup()
            Gw2ScreenRecorder.notify(false, "Couldn't start recording: ${e.message}")
        }
    }

    private fun stopRecording() {
        if (!Gw2ScreenRecorder.isRecording) return
        Gw2ScreenRecorder.isRecording = false
        Gw2ScreenRecorder.notify(false, "Saving video…")
        try { recorder?.stop() } catch (e: Exception) { Timber.w(e, "GW2 pad: recorder stop") }
        audio?.finish()
        val v = videoFile
        val a = audioFile
        cleanup(keepProjection = true)
        Thread {
            val msg = try {
                val name = "GW2 " + SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date()) + ".mp4"
                val merged = File(cacheDir, "gw2pad-rec/final.mp4").also { it.delete() }
                val source = if (v != null && a != null && a.length() > 0) {
                    if (mergeAudio(v, a, merged)) merged else v
                } else {
                    v
                }
                if (source == null || !source.exists() || source.length() == 0L) throw IllegalStateException("empty recording")
                try {
                    saveToMovies(source, name)
                    "Saved to Movies/GW2 Pad/$name"
                } catch (e: Exception) {
                    Timber.w(e, "GW2 pad: media store refused the video, using the app's media folder")
                    val out = Gw2MediaFallback.file(this, name)
                    source.copyTo(out, overwrite = true)
                    Gw2MediaFallback.scan(this, out, "video/mp4")
                    "Saved to " + Gw2MediaFallback.describe(out)
                }
            } catch (e: Exception) {
                Timber.e(e, "GW2 pad: saving recording failed")
                "Couldn't save the video: ${e.message}"
            } finally {
                v?.delete()
                a?.delete()
            }
            Gw2ScreenRecorder.notify(false, msg)
            Handler(Looper.getMainLooper()).post {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
            }
        }.start()
    }

    private fun cleanup(keepProjection: Boolean = true) {
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        virtualDisplay?.release()
        virtualDisplay = null
        audio = null
        if (!keepProjection) {
            projection?.stop()
            projection = null
        }
    }

    /** Copies the video track and the audio track into one file. */
    private fun mergeAudio(video: File, audioIn: File, out: File): Boolean = try {
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vx = MediaExtractor().apply { setDataSource(video.absolutePath) }
        val ax = MediaExtractor().apply { setDataSource(audioIn.absolutePath) }
        fun track(x: MediaExtractor, prefix: String): Int {
            for (i in 0 until x.trackCount) if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true) return i
            return -1
        }
        val vt = track(vx, "video/")
        val at = track(ax, "audio/")
        if (vt < 0 || at < 0) throw IllegalStateException("missing track")
        vx.selectTrack(vt)
        ax.selectTrack(at)
        val outV = muxer.addTrack(vx.getTrackFormat(vt))
        val outA = muxer.addTrack(ax.getTrackFormat(at))
        muxer.start()
        val buf = ByteBuffer.allocate(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        fun copy(x: MediaExtractor, outTrack: Int) {
            while (true) {
                info.size = x.readSampleData(buf, 0)
                if (info.size < 0) break
                info.offset = 0
                info.presentationTimeUs = x.sampleTime
                info.flags = if (x.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(outTrack, buf, info)
                x.advance()
            }
        }
        copy(vx, outV)
        copy(ax, outA)
        muxer.stop()
        muxer.release()
        vx.release()
        ax.release()
        true
    } catch (e: Exception) {
        Timber.w(e, "GW2 pad: merging sound failed, keeping silent video")
        false
    }

    private fun saveToMovies(file: File, name: String) {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/GW2 Pad")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("media store refused")
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: throw IllegalStateException("couldn't write")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    override fun onDestroy() {
        if (Gw2ScreenRecorder.isRecording) stopRecording()
        super.onDestroy()
    }

    /** Captures game sound (not the microphone) and encodes it to AAC in an .m4a file. */
    private class AudioRecorderThread(projection: MediaProjection, private val out: File) : Thread("gw2pad-rec-audio") {
        @Volatile private var running = true
        private val record: AudioRecord
        private val codec: MediaCodec
        private val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        init {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            @Suppress("MissingPermission")
            record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf, 8192) * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        fun finish() {
            running = false
            join(3000)
        }

        override fun run() {
            var track = -1
            var muxing = false
            var framesIn = 0L
            val pcm = ByteArray(8192)
            val info = MediaCodec.BufferInfo()
            try {
                record.startRecording()
                codec.start()
                var eosSent = false
                var done = false
                while (!done) {
                    if (!eosSent) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            buf.clear()
                            val n = record.read(pcm, 0, minOf(pcm.size, buf.capacity()))
                            val pts = framesIn * 1_000_000L / RATE
                            if (!running) {
                                codec.queueInputBuffer(inIdx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eosSent = true
                            } else if (n > 0) {
                                buf.put(pcm, 0, n)
                                codec.queueInputBuffer(inIdx, 0, n, pts, 0)
                                framesIn += n / 4 // 16-bit stereo: 4 bytes per frame
                            } else {
                                codec.queueInputBuffer(inIdx, 0, 0, pts, 0)
                            }
                        }
                    }
                    var outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    while (outIdx != MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            track = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxing = true
                        } else if (outIdx >= 0) {
                            val ob = codec.getOutputBuffer(outIdx)!!
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                            if (info.size > 0 && muxing) {
                                ob.position(info.offset)
                                ob.limit(info.offset + info.size)
                                muxer.writeSampleData(track, ob, info)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                done = true
                                break
                            }
                        }
                        outIdx = codec.dequeueOutputBuffer(info, 0)
                    }
                }
            } catch (e: Exception) {
                Timber.w(e, "GW2 pad: game sound capture stopped")
            } finally {
                try { record.stop() } catch (_: Exception) {}
                record.release()
                try { codec.stop() } catch (_: Exception) {}
                codec.release()
                try { if (muxing) muxer.stop() } catch (_: Exception) { out.delete() }
                muxer.release()
            }
        }

        companion object {
            private const val RATE = 48_000
        }
    }

    companion object {
        const val ACTION_START = "app.gamenative.gw2pad.RECORD_START"
        const val ACTION_STOP = "app.gamenative.gw2pad.RECORD_STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "gw2pad_record"
        private const val NOTIFICATION_ID = 4207

        /** Kept for the whole session so later recordings don't ask again. */
        @Volatile var projection: MediaProjection? = null
    }
}
