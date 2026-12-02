package com.pixverse.remover.gl

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.view.Surface
import java.nio.ByteBuffer

/** Encoder H.264/HEVC (input surface) + muxer MP4; audio duoc copy nguyen ban tu file goc. */
class VideoEncoder(
    private val ctx: Context,
    private val srcUri: Uri,
    outPath: String,
    width: Int, height: Int, fps: Int, bitrate: Int, hevc: Boolean,
    location: Pair<Float, Float>?
) {
    private val codec: MediaCodec
    val inputSurface: Surface
    private val muxer = MediaMuxer(outPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioEx: MediaExtractor? = null
    private var started = false
    private var done = false

    init {
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val fmt = MediaFormat.createVideoFormat(mime, width, height)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        fmt.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        codec = MediaCodec.createEncoderByType(mime)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
        muxer.setOrientationHint(0)
        if (location != null) try { muxer.setLocation(location.first, location.second) } catch (_: Throwable) {}
        // audio goc (copy nguyen ban, giu nguyen thoi gian)
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, srcUri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    ex.selectTrack(i); audioEx = ex; audioTrack = muxer.addTrack(f); break
                }
            }
            if (audioEx == null) ex.release()
        } catch (t: Throwable) { try { ex.release() } catch (_: Throwable) {}; audioEx = null }
    }

    /** Rut du lieu da ma hoa. eos=true: bao het frame va doi het. */
    fun drain(eos: Boolean) {
        if (eos) codec.signalEndOfInputStream()
        var tries = 0
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            when {
                oi == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!eos) return
                    if (++tries > 500) throw IllegalStateException("Encoder khong ket thuc")
                }
                oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    videoTrack = muxer.addTrack(codec.outputFormat)
                    muxer.start(); started = true
                }
                oi >= 0 -> {
                    val buf: ByteBuffer = codec.getOutputBuffer(oi)!!
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (info.size > 0 && started) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        muxer.writeSampleData(videoTrack, buf, info)
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    /** Ghi audio (sau khi xong video) roi dong muxer. */
    fun finish() {
        val ex = audioEx
        if (ex != null && started) {
            val buf = ByteBuffer.allocate(1 shl 20)
            val bi = MediaCodec.BufferInfo()
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                bi.offset = 0; bi.size = n; bi.presentationTimeUs = ex.sampleTime; bi.flags = ex.sampleFlags
                muxer.writeSampleData(audioTrack, buf, bi)
                ex.advance()
            }
        }
        try { muxer.stop() } catch (_: Throwable) {}
        done = true
        release()
    }

    fun release() {
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
        try { inputSurface.release() } catch (_: Throwable) {}
        try { audioEx?.release() } catch (_: Throwable) {}
        if (!done) try { muxer.release() } catch (_: Throwable) {}
        else try { muxer.release() } catch (_: Throwable) {}
    }
}
