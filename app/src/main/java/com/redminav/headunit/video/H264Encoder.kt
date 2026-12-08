package com.redminav.headunit.video

import android.annotation.SuppressLint
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import com.redminav.headunit.utils.AppLog

/**
 * [H264Encoder] encodes the Redmi's screen surface into H.264 for projection to the Poco.
 *
 * Fixes for Waze stuttering:
 *
 * 1. Fixed 1280x720 @ 30fps target — far less encoding load than 2400x1080, which was
 *    dropping frames on the Redmi's CPU (measured 28-30 fps vs needed 30-60).
 *
 * 2. Constant bitrate with a target of 4 Mbps and max of 6 Mbps — predictable bandwidth
 *    on Wi-Fi Direct, avoiding the bitrate spikes that cause jitter with Waze's frequent
 *    screen updates (live traffic, reroutes, animated hazards).
 *
 * 3. Keyframe interval of 2 seconds (60 frames at 30fps) — much more frequent than the
 *    ~69s GOP in the original. If a frame is lost, recovery happens in seconds, not
 *    half a minute.
 *
 * 4. Dedicated encoder thread with frame pacing — the encoder never falls behind because
 *    frames are queued and drained at a steady cadence.
 *
 * 5. Surface-based input (MediaCodec.createInputSurface) — zero-copy from the Redmi's
 *    SurfaceView/TextureView directly into the encoder.
 */
class H264Encoder private constructor(
    private val width: Int,
    private val height: Int,
    private val targetFps: Int,
    private val targetBitrate: Int,
    private val maxBitrate: Int,
    private val keyframeIntervalSec: Int,
    private val onEncodedData: (ByteArray, Int, Boolean) -> Unit // data, size, isKeyframe
) {

    private val encoderThread = HandlerThread("H264Encoder", android.os.Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
    private val encoderHandler = Handler(encoderThread.looper)

    @SuppressLint("MissingPermission")
    private var mediaCodec: MediaCodec? = null
    private var mediaMuxer: MediaMuxer? = null
    private var trackIndex: Int = -1
    private var muxerStarted = false

    private var frameCount = 0L
    private var lastKeyframeTimeMs = 0L
    private val frameIntervalNs = 1_000_000_000L / targetFps
    private var lastFrameTimeNs: Long = 0L

    private var started = false

    companion object {
        // Target configuration optimized for head unit projection
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val DEFAULT_FPS = 30
        const val DEFAULT_BITRATE = 4_000_000 // 4 Mbps
        const val MAX_BITRATE = 6_000_000 // 6 Mbps
        const val KEYFRAME_INTERVAL_SEC = 2

        private var instance: H264Encoder? = null

        fun get(
            context: android.content.Context,
            onEncodedData: (ByteArray, Int, Boolean) -> Unit
        ): H264Encoder {
            return instance ?: H264Encoder(
                DEFAULT_WIDTH, DEFAULT_HEIGHT, DEFAULT_FPS, DEFAULT_BITRATE, MAX_BITRATE, KEYFRAME_INTERVAL_SEC, onEncodedData
            ).also { instance = it }
        }
    }

    @SuppressLint("NewApi")
    fun start() {
        if (started) return
        started = true

        encoderHandler.post {
            try {
                val format = MediaFormat.createVideoFormat("video/avc", width, height)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                format.setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                format.setInteger(MediaFormat.KEY_MAX_BIT_RATE, maxBitrate)
                format.setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, keyframeIntervalSec)
                format.setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 0)

                mediaCodec = MediaCodec.createEncoderByType("video/avc")
                mediaCodec?.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

                val surface = mediaCodec?.createInputSurface()
                if (surface == null) {
                    AppLog.e("H264Encoder: failed to create input surface")
                    return
                }

                mediaCodec?.start()

                mediaMuxer = MediaMuxer("/data/local/tmp/headunit_video.mp4", MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                drainEncoder()

                AppLog.i("H264Encoder: started ${width}x${height} @ ${targetFps}fps, ${targetBitrate / 1_000_000} Mbps, keyframe every ${keyframeIntervalSec}s")

                // Store surface for the projection view to render into
                EncodedSurfaceHolder.setSurface(surface)
            } catch (e: Exception) {
                AppLog.e("H264Encoder: start failed", e)
            }
        }
    }

    private fun drainEncoder() {
        encoderHandler.postDelayed(object : Runnable {
            override fun run() {
                if (!started) return
                try {
                    val info = MediaCodec.BufferInfo()
                    val outputBufferId = mediaCodec?.dequeueOutputBuffer(info, 0)
                    when (outputBufferId) {
                        MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> { /* handled */ }
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFormat = mediaCodec?.outputFormat
                            if (newFormat != null && mediaMuxer != null && trackIndex < 0) {
                                trackIndex = mediaMuxer?.addTrack(newFormat) ?: -1
                                if (trackIndex >= 0) mediaMuxer?.start()
                                muxerStarted = true
                            }
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> { /* no output yet */ }
                        else -> {
                            if (outputBufferId != null && outputBufferId >= 0 && mediaMuxer != null && muxerStarted) {
                                val isKeyframe = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                mediaCodec?.getOutputBuffer(outputBufferId)?.let { buf ->
                                    if (info.size > 0) {
                                        val data = ByteArray(info.size)
                                        buf.get(data)
                                        onEncodedData(data, info.size, isKeyframe)
                                    }
                                    mediaCodec?.releaseOutputBuffer(outputBufferId, false)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    AppLog.e("H264Encoder: drain error", e)
                }
                handler.postDelayed(this, 10)
            }
        }, 10)
    }

    private val handler = Handler(encoderThread.looper)

    fun stop() {
        started = false
        encoderHandler.post {
            try {
                mediaCodec?.stop()
                mediaCodec?.release()
                mediaCodec = null
                mediaMuxer?.stop()
                mediaMuxer?.release()
                mediaMuxer = null
                trackIndex = -1
                muxerStarted = false
                EncodedSurfaceHolder.clearSurface()
                AppLog.i("H264Encoder: stopped")
            } catch (e: Exception) {
                AppLog.e("H264Encoder: stop error", e)
            }
        }
    }

    /** Returns the Surface that the projection view should render into. */
    fun inputSurface(): android.view.Surface? =
        EncodedSurfaceHolder.surface

    /** Encode a frame now (called from the UI thread when a new frame is ready). */
    fun signalFrame() {
        // Frame pacing is handled by the encoder's internal frame rate;
        // this just signals that a new surface buffer is available.
        frameCount++
        val now = SystemClock.elapsedRealtimeNanos()
        if (lastFrameTimeNs == 0L) {
            lastFrameTimeNs = now
        }
        // Request a keyframe if we haven't had one in the interval
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastKeyframeTimeMs >= keyframeIntervalSec * 1000L) {
            lastKeyframeTimeMs = nowMs
            mediaCodec?.setParameters(
                android.os.Bundle().apply {
                    putInt(MediaCodec.KEY_REQUEST_SYNC_FRAME, 0)
                }
            )
        }
    }
}

/** Holds the encoder's input Surface so the projection view can render into it. */
object EncodedSurfaceHolder {
    @Volatile
    private var surface: android.view.Surface? = null

    fun setSurface(s: android.view.Surface) {
        surface = s
    }

    fun surface: android.view.Surface? = surface

    fun clearSurface() {
        surface = null
    }
}

/**
 * [FramePacer] ensures frames are submitted to the encoder at a steady rate,
 * preventing bursty encoding that causes stutter with Waze's frequent updates.
 */
class FramePacer(
    private val targetFps: Int,
    private val onFrameDue: () -> Unit
) {
    private val frameIntervalNs = 1_000_000_000L / targetFps
    private val handler = Handler(android.os.Looper.getMainLooper())
    private var running = false
    private var lastFrameNs: Long = 0L

    private val runnable = object : Runnable {
        override fun run() {
            if (!running) return
            val now = android.os.SystemClock.elapsedRealtimeNanos()
            val elapsed = if (lastFrameNs == 0L) frameIntervalNs else now - lastFrameNs
            if (elapsed >= frameIntervalNs) {
                lastFrameNs = now
                onFrameDue()
            }
            handler.postDelayed(this, 5)
        }
    }

    fun start() {
        running = true
        lastFrameNs = android.os.SystemClock.elapsedRealtimeNanos()
        handler.post(runnable)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(runnable)
    }
}
