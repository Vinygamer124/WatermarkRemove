package com.pixverse.remover.gl

import android.content.Context
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.pixverse.remover.R
import com.pixverse.remover.core.MaskOps
import com.pixverse.remover.ml.InpaintModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ONNX inpainting engine: decode -> crop a square region of interest around the mask -> model
 * (MI-GAN / LaMa / imported) -> blend back through a feathered mask on the GPU -> encode.
 * The mask can be the built-in template (per frame) or a user mask (static).
 */
class OnnxVideoProcessor(
    private val ctx: Context,
    private val model: InpaintModel,
    private val isCancelled: () -> Boolean,
    private val onProgress: (Float) -> Unit
) {
    private val progs = HashMap<String, Prog>()
    private fun prog(frag: String, vert: String = "fs.vert"): Prog = progs.getOrPut("$vert|$frag") { Prog(ctx, vert, "$frag.frag") }

    fun run(src: Uri, info: VideoInfo, hevc: Boolean, outFile: File, source: MaskSource) {
        val W = info.width; val H = info.height
        val S = model.size
        val bnd = source.bounds(W, H) ?: throw IllegalStateException(ctx.getString(R.string.err_empty_mask))

        // ---- region of interest (square when it fits, otherwise the whole frame)
        val bw = bnd[2] - bnd[0]; val bh = bnd[3] - bnd[1]
        val side = max(bw, bh)
        val minWH = min(W, H)
        val rx0: Int; val ry0: Int; val rw: Int; val rh: Int
        if (side + 16 >= minWH) { rx0 = 0; ry0 = 0; rw = W; rh = H }
        else {
            val l = (side * 2).coerceIn(min(256, minWH), minWH)
            val cx = (bnd[0] + bnd[2]) / 2; val cy = (bnd[1] + bnd[3]) / 2
            rx0 = (cx - l / 2).coerceIn(0, W - l); ry0 = (cy - l / 2).coerceIn(0, H - l); rw = l; rh = l
        }
        val scale = S.toFloat() / max(rw, rh)
        val margin = max(2, (min(W, H) / 768.0 * 4).roundToInt())
        val gm = max(1, (margin * scale).roundToInt())          // hard-mask growth in model px
        val gf = max(2, S / 100)                                 // feather in model px

        val hard = ByteArray(S * S); val soft = ByteArray(S * S)
        var cached = false
        fun buildMasks(t: Int): Boolean {
            if (source.isStatic && cached) return true
            val raw = ByteArray(S * S)
            var any = false
            val vxs = IntArray(S) { u -> (rx0 + (u + 0.5f) / scale).toInt() }
            val vys = IntArray(S) { v -> (ry0 + (v + 0.5f) / scale).toInt() }
            for (v in 0 until S) {
                val vy = vys[v]
                if (vy >= ry0 + rh || vy >= H) continue
                for (u in 0 until S) {
                    val vx = vxs[u]
                    if (vx >= rx0 + rw || vx >= W) continue
                    if (source.isHole(t, vx, vy, W, H)) { raw[v * S + u] = 255.toByte(); any = true }
                }
            }
            if (!any) return false
            System.arraycopy(MaskOps.grow(raw, S, S, gm.toFloat()), 0, hard, 0, S * S)
            System.arraycopy(MaskOps.blur(MaskOps.grow(raw, S, S, (gm + gf).toFloat()), S, S, gf), 0, soft, 0, S * S)
            cached = source.isStatic
            return true
        }

        val outBitrate = if (hevc) (info.bitrate * 0.9).toInt().coerceIn(1_500_000, 40_000_000)
        else (info.bitrate * 1.25).toInt().coerceIn(2_000_000, 40_000_000)
        val enc = VideoEncoder(ctx, src, outFile.path, W, H, info.fps, outBitrate, hevc, info.location)
        var egl: EglCore? = null
        var dec: FrameDecoder? = null
        var pass: Pass? = null
        val owned = ArrayList<Tex>()
        var finished = false
        try {
            egl = EglCore(enc.inputSurface)
            pass = Pass()
            val roiTex = Tex(S, S, 0, Fmt.RGBA8).also { owned.add(it) }
            val aiTex = Tex(S, S, 0, Fmt.RGBA8).also { owned.add(it) }
            val maskTex = Tex(S, S, 0, Fmt.R8).also { owned.add(it) }
            glCheck("onnx alloc")
            dec = FrameDecoder(ctx, src)

            val readBuf = ByteBuffer.allocateDirect(S * S * 4).order(ByteOrder.nativeOrder())
            val aiBuf = ByteBuffer.allocateDirect(S * S * 4).order(ByteOrder.nativeOrder())
            val maskBuf = ByteBuffer.allocateDirect(S * S).order(ByteOrder.nativeOrder())
            val rgba = ByteArray(S * S * 4); val ai = ByteArray(S * S * 4)
            var maskUploaded = false
            val est = max(1, info.frameCount)
            var i = 0
            while (true) {
                if (isCancelled()) throw CancellationException("Cancelled")
                val pts = dec.nextFrame()
                if (pts < 0) break
                val active = source.frameHasMask(i) && buildMasks(i)
                if (active) {
                    // 1) ROI -> S x S
                    pass.to(roiTex)
                    prog("roi_scale").use()
                        .tex("uTex", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, dec.oesTex)
                        .m4("uST", dec.stMatrix).f2("uVid", W.toFloat(), H.toFloat())
                        .f4("uRoi", rx0.toFloat(), ry0.toFloat(), rw.toFloat(), rh.toFloat()).f1("uScale", scale)
                    pass.draw()
                    GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
                    readBuf.clear()
                    GLES30.glReadPixels(0, 0, S, S, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readBuf)
                    glCheck("readPixels roi")
                    readBuf.rewind(); readBuf.get(rgba)
                    // 2) model
                    if (model.holeHigh == null) model.calibrate(rgba, hard)
                    model.run(rgba, hard, ai)
                    aiBuf.clear(); aiBuf.put(ai); aiBuf.rewind()
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, aiTex.id)
                    GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, S, S, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, aiBuf)
                    if (!(source.isStatic && maskUploaded)) {
                        maskBuf.clear(); maskBuf.put(soft); maskBuf.rewind()
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex.id)
                        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, S, S, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, maskBuf)
                        maskUploaded = true
                    }
                    glCheck("upload")
                    // 3) composite onto the encoder surface
                    pass.toScreen(W, H)
                    prog("ai_composite").use()
                        .tex("uOrig", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, dec.oesTex)
                        .m4("uST", dec.stMatrix).f2("uVid", W.toFloat(), H.toFloat())
                        .f4("uRoi", rx0.toFloat(), ry0.toFloat(), rw.toFloat(), rh.toFloat())
                        .f1("uScale", scale).f1("uS", S.toFloat())
                        .t2("uAi", 1, aiTex).t2("uMask", 2, maskTex)
                    pass.draw()
                } else {
                    pass.toScreen(W, H)
                    prog("oes_full").use().tex("uTex", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, dec.oesTex)
                        .m4("uST", dec.stMatrix).f2("uVid", W.toFloat(), H.toFloat())
                    pass.draw()
                }
                egl.setPresentationTime(pts)
                egl.swap()
                enc.drain(false)
                i++
                onProgress(min(0.99f, i.toFloat() / est))
            }
            if (i < 2) throw IllegalStateException(ctx.getString(R.string.err_too_short))
            enc.drain(true)
            finished = true
        } finally {
            try { dec?.release() } catch (_: Throwable) {}
            try { for (t in owned) t.release(); for (p in progs.values) p.release(); pass?.release() } catch (_: Throwable) {}
            try { egl?.release() } catch (_: Throwable) {}
            if (finished) enc.finish() else enc.release()
        }
        onProgress(1f)
    }
}
