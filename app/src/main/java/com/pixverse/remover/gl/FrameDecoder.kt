package com.pixverse.remover.gl

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface

/** Giai ma video -> SurfaceTexture (OES). Moi nextFrame() de frame ke tiep trong texture, tra pts (us) hoac -1 khi het. */
class FrameDecoder(ctx: Context, uri: Uri) {
    val oesTex: Int = createOesTexture()
    val stMatrix = FloatArray(16)
    private val st = SurfaceTexture(oesTex)
    private val surface = Surface(st)
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private val thread = HandlerThread("frame-cb").apply { start() }
    private val lock = Object()
    private var frameReady = false
    private var inputDone = false
    private var sawEos = false

    init {
        st.setOnFrameAvailableListener({
            synchronized(lock) { frameReady = true; lock.notifyAll() }
        }, Handler(thread.looper))
        extractor.setDataSource(ctx, uri, null)
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) { track = i; fmt = f; break }
        }
        if (track < 0 || fmt == null) throw IllegalStateException("No video track")
        extractor.selectTrack(track)
        codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, surface, null, 0)
        codec.start()
    }

    fun nextFrame(): Long {
        if (sawEos) return -1
        var idle = 0
        while (true) {
            if (!inputDone) {
                val ii = codec.dequeueInputBuffer(0)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 10_000)
            if (oi >= 0) {
                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                val render = info.size > 0
                val pts = info.presentationTimeUs
                codec.releaseOutputBuffer(oi, render)
                if (eos) sawEos = true
                if (render) {
                    awaitFrame()
                    st.updateTexImage()
                    st.getTransformMatrix(stMatrix)
                    return pts
                }
                if (eos) return -1
                idle = 0
            } else {
                if (++idle > 3000) throw IllegalStateException("Decoder stalled")
            }
        }
    }

    private fun awaitFrame() {
        synchronized(lock) {
            val end = System.currentTimeMillis() + 5000
            while (!frameReady) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) throw IllegalStateException("Timed out waiting for decoder frame")
                lock.wait(left)
            }
            frameReady = false
        }
    }

    fun release() {
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
        try { extractor.release() } catch (_: Throwable) {}
        try { surface.release() } catch (_: Throwable) {}
        try { st.release() } catch (_: Throwable) {}
        thread.quitSafely()
    }
}
