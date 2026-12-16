package com.pixverse.remover.gl

import android.content.Context
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.pixverse.remover.core.Homography
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class VideoInfo(
    val width: Int, val height: Int, val fps: Int, val bitrate: Int,
    val frameCount: Int, val location: Pair<Float, Float>?
)

/**
 * Port cua xoa_watermark.sh sang OpenGL ES 3.0, giu nguyen cac buoc:
 * mask theo ti le -> dilate -> inpaint tam -> optical flow (+kiem tra toi/lui, homography camera)
 * -> di theo flow lay toi da 9 mau sach moi pixel -> median -> hieu chinh mau theo vien -> hoa tron.
 * Chay streaming: giai ma A (phan tich) di truoc giai ma B (ghep + ma hoa) MAX_STEPS frame.
 */
class WatermarkRemover(
    private val ctx: Context,
    private val isCancelled: () -> Boolean,
    private val onProgress: (Float) -> Unit
) {
    companion object {
        const val MAX_STEPS = 100
        const val NSAMP = 9
        const val MIN_SAMP = 2
        const val LK_ITERS = 4
        const val LK_WIN_R = 4
        const val LK_LAMBDA = 2e-3f
        const val LK_MAXSTEP = 3f
    }

    private val progs = HashMap<String, Prog>()
    private fun prog(frag: String, vert: String = "fs.vert"): Prog = progs.getOrPut("$vert|$frag") { Prog(ctx, vert, "$frag.frag") }

    private val owned = ArrayList<Tex>()
    private fun tex(w: Int, h: Int, layers: Int, f: Fmt, levels: Int = 1, mip: Boolean = false, linear: Boolean = f.linear): Tex =
        Tex(w, h, layers, f, levels, mip, linear).also { owned.add(it) }

    // hinh hoc
    private var W = 0; private var H = 0
    private var rx0 = 0; private var ry0 = 0; private var rx1 = 0; private var ry1 = 0
    private var rw = 0; private var rh = 0
    private var C = 0
    private var dilateR = 0; private var samplePad = 0; private var ringR = 0; private var u3 = 0; private var d2R = 0
    private var fbTol = 2.2f
    private var sigmaRing = 6f; private var sigmaFill = 3.5f
    private var levels = 1
    private var qw = 0; private var qh = 0
    private lateinit var spec: MaskSpec

    // GPU
    private lateinit var pass: Pass
    private lateinit var texF: Tex; private lateinit var texFw: Tex; private lateinit var texBw: Tex
    private lateinit var texMc: Tex; private lateinit var texMs: Tex; private lateinit var atlas: Tex
    private lateinit var texInp: Tex; private lateinit var pA: Tex; private lateinit var pB: Tex; private lateinit var pFb: Tex
    private lateinit var flowTex: Array<Array<Array<Tex>>>
    private lateinit var prodA: Tex; private lateinit var prodB: Tex; private lateinit var boxA: Tex; private lateinit var boxB: Tex
    private lateinit var fbF: Tex; private lateinit var fbB: Tex; private lateinit var texU: Tex
    private lateinit var qPrep: Tex; private lateinit var qTmp: Tex; private lateinit var qBlur: Tex
    private lateinit var texT: Tex; private lateinit var texD2: Tex; private lateinit var texClone: Tex
    private lateinit var texRing: Tex; private lateinit var texRingB: Tex; private lateinit var texRingBlur: Tex; private lateinit var texOut: Tex
    private lateinit var readBuf: java.nio.FloatBuffer

    private lateinit var enc: VideoEncoder

    fun run(src: Uri, info: VideoInfo, portrait: Boolean, hevc: Boolean, outFile: File, customSpec: MaskSpec? = null) {
        W = info.width; H = info.height
        spec = customSpec ?: MaskSpec.load(ctx, portrait)
        computeGeometry(info.frameCount)

        val outBitrate = if (hevc) (info.bitrate * 0.9).toInt().coerceIn(1_500_000, 40_000_000)
        else (info.bitrate * 1.25).toInt().coerceIn(2_000_000, 40_000_000)
        enc = VideoEncoder(ctx, src, outFile.path, W, H, info.fps, outBitrate, hevc, info.location)
        var egl: EglCore? = null
        var decA: FrameDecoder? = null
        var decB: FrameDecoder? = null
        var finished = false
        try {
            egl = EglCore(enc.inputSurface)
            checkCaps()
            allocate()
            decA = FrameDecoder(ctx, src)
            decB = FrameDecoder(ctx, src)

            var prevP = pA; var curP = pB
            var i = 0
            val est = max(1, info.frameCount)
            while (true) {
                if (isCancelled()) throw CancellationException("Cancelled")
                val pts = decA.nextFrame()
                if (pts < 0) break
                val layer = i % C
                extractRoi(decA, layer)
                buildMask(i)
                makePaint(layer, curP)
                if (i > 0) flowPair(i - 1, i, prevP, curP)
                val tmp = prevP; prevP = curP; curP = tmp
                i++
                if (i - 1 >= MAX_STEPS) emit(i - 1 - MAX_STEPS, i, decB, egl)
                onProgress(min(0.99f, i.toFloat() / est))
            }
            val n = i
            if (n < 2) throw IllegalStateException("Video too short")
            for (t in max(0, n - MAX_STEPS) until n) {
                if (isCancelled()) throw CancellationException("Cancelled")
                emit(t, n, decB, egl)
            }
            enc.drain(true)
            finished = true
        } finally {
            try { decA?.release() } catch (_: Throwable) {}
            try { decB?.release() } catch (_: Throwable) {}
            releaseGpu()
            try { egl?.release() } catch (_: Throwable) {}
            if (finished) enc.finish() else enc.release()
        }
        onProgress(1f)
    }

    private fun computeGeometry(frameCount: Int) {
        val s = min(W, H) / 768.0
        fun sc(v: Int) = max(1, (v * s).roundToInt())
        dilateR = sc(5); samplePad = sc(2); ringR = sc(8); u3 = sc(3); d2R = sc(2)
        val margin = (70 * s).roundToInt()
        fbTol = (2.2 * s).toFloat()
        sigmaRing = (6 * s).toFloat()
        sigmaFill = max(0.5, 14 * s / 4).toFloat()
        // hop union cua mask (toa do video) theo anh xa nearest nguoc
        fun lo(u: Int, vid: Int, m: Int) = ceil(u.toDouble() * vid / m).toInt()
        val vx0 = lo(spec.ux0, W, spec.maskW); val vx1 = lo(spec.ux1 + 1, W, spec.maskW) - 1
        val vy0 = lo(spec.uy0, H, spec.maskH); val vy1 = lo(spec.uy1 + 1, H, spec.maskH) - 1
        rx0 = max(0, vx0 - margin); ry0 = max(0, vy0 - margin)
        rx1 = min(W, vx1 + margin + 1); ry1 = min(H, vy1 + margin + 1)
        rw = rx1 - rx0; rh = ry1 - ry0
        C = min(2 * MAX_STEPS + 4, max(frameCount + 8, 16))
        levels = 1
        while (levels < 4 && (min(rw, rh) shr levels) >= 16) levels++
        qw = (rw + 3) / 4; qh = (rh + 3) / 4
    }

    private fun checkCaps() {
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if (!ext.contains("GL_EXT_color_buffer_float")) throw GlException("GPU lacks GL_EXT_color_buffer_float")
        val mx = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_ARRAY_TEXTURE_LAYERS, mx, 0)
        if (mx[0] < C) throw GlException("GPU supports only ${mx[0]} array layers (need $C)")
        val bytes = C.toLong() * rw * rh * 14L
        if (bytes > 1_100_000_000L) throw GlException("Not enough GPU memory (${bytes / 1_000_000} MB)")
    }

    private fun allocate() {
        pass = Pass()
        atlas = spec.uploadAtlas().also { owned.add(it) }
        texF = tex(rw, rh, C, Fmt.RGBA8)
        texFw = tex(rw, rh, C, Fmt.RG16F); texBw = tex(rw, rh, C, Fmt.RG16F)
        texMc = tex(rw, rh, C, Fmt.R8, linear = false); texMs = tex(rw, rh, C, Fmt.R8)
        val ml = Tex.mipLevels(rw, rh)
        texInp = tex(rw, rh, 0, Fmt.RGBA16F, ml, true)
        pA = tex(rw, rh, 0, Fmt.RGBA8, ml, true); pB = tex(rw, rh, 0, Fmt.RGBA8, ml, true); pFb = tex(rw, rh, 0, Fmt.RGBA8, ml, true)
        flowTex = Array(2) { Array(levels) { l ->
            val lw = max(1, rw shr l); val lh = max(1, rh shr l)
            Array(2) { tex(lw, lh, 0, Fmt.RG16F) }
        } }
        prodA = tex(rw, rh, 0, Fmt.RGBA32F); prodB = tex(rw, rh, 0, Fmt.RGBA32F)
        boxA = tex(rw, rh, 0, Fmt.RGBA32F); boxB = tex(rw, rh, 0, Fmt.RGBA32F)
        fbF = tex(rw, rh, 0, Fmt.RGBA32F); fbB = tex(rw, rh, 0, Fmt.RGBA32F)
        texU = tex(rw, rh, 0, Fmt.R8, linear = false)
        qPrep = tex(qw, qh, 0, Fmt.RGBA16F); qTmp = tex(qw, qh, 0, Fmt.RGBA16F); qBlur = tex(qw, qh, 0, Fmt.RGBA16F)
        texT = tex(rw, rh, 0, Fmt.R8, linear = false); texD2 = tex(rw, rh, 0, Fmt.R8, linear = false)
        texClone = tex(rw, rh, 0, Fmt.RGBA16F, linear = false)
        texRing = tex(rw, rh, 0, Fmt.RGBA16F, linear = false); texRingB = tex(rw, rh, 0, Fmt.RGBA16F, linear = false)
        texRingBlur = tex(rw, rh, 0, Fmt.RGBA16F, linear = false)
        texOut = tex(rw, rh, 0, Fmt.RGBA8)
        readBuf = directFloatBuffer(rw * rh * 4)
        glCheck("allocate")
    }

    private fun releaseGpu() {
        try {
            for (t in owned) t.release()
            owned.clear()
            for (p in progs.values) p.release()
            progs.clear()
            if (::pass.isInitialized) pass.release()
        } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- cac buoc theo tung frame

    private fun extractRoi(dec: FrameDecoder, layer: Int) {
        pass.toLayer(texF, layer)
        prog("roi_extract").use()
            .tex("uTex", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, dec.oesTex)
            .m4("uST", dec.stMatrix).f2("uVid", W.toFloat(), H.toFloat()).f2("uOrigin", rx0.toFloat(), ry0.toFloat())
        pass.draw()
    }

    private fun buildMask(i: Int) {
        val layer = i % C
        pass.toLayer(texMc, layer)
        prog("mask_build").use().t3("uAtlas", 0, atlas)
            .i1("uFrame", if (spec.static) 0 else if (i < spec.frames) i else -1)
            .i2("uVid", W, H).i2("uMaskSize", spec.maskW, spec.maskH)
            .i4("uUnion", spec.ux0, spec.uy0, spec.ux1, spec.uy1)
            .i2("uOrigin", rx0, ry0).i1("uRad", dilateR)
        pass.draw()
        pass.toLayer(texMs, layer)
        prog("dilate").use().t3("uSrc", 0, texMc).i1("uLayerA", layer).i1("uLayerB", -1).i1("uRad", samplePad).i2("uSize", rw, rh)
        pass.draw()
    }

    /** inpaint (push-pull) cua frame o layer, ket qua RGBA8: rgb=anh, a=luma; co mipmap cho LK. */
    private fun makePaint(layer: Int, dst: Tex) {
        pass.to(texInp)
        prog("inpaint_prep").use().t3("uF", 0, texF).t3("uMc", 1, texMc).i1("uLayer", layer)
        pass.draw()
        texInp.genMip()
        pass.to(dst)
        prog("inpaint_fill").use().t2("uInp", 0, texInp).t3("uF", 1, texF).t3("uMc", 2, texMc)
            .i1("uLayer", layer).f2("uSize", rw.toFloat(), rh.toFloat())
        pass.draw()
        dst.genMip()
    }

    private fun dilateTo(dst: Tex, layerA: Int, layerB: Int, rad: Int) {
        pass.to(dst)
        prog("dilate").use().t3("uSrc", 0, texMc).i1("uLayerA", layerA).i1("uLayerB", layerB).i1("uRad", rad).i2("uSize", rw, rh)
        pass.draw()
    }

    private fun flowPair(a: Int, b: Int, pa: Tex, pb: Tex) {
        val la = a % C; val lb = b % C
        dilateTo(texU, la, lb, u3)
        val ff = computeFlow(pa, pb, 0)
        val fbk = computeFlow(pb, pa, 1)
        fbCheck(ff, fbk, fbF)
        fbCheck(fbk, ff, fbB)
        val h = estimateHomography(fbF) ?: Homography.IDENTITY
        val hInv = Homography.inverse(h) ?: Homography.IDENTITY
        fillFlow(fbF, h, texFw, la)
        fillFlow(fbB, hInv, texBw, la)
    }

    private fun computeFlow(p0: Tex, p1: Tex, dir: Int): Tex {
        val cur = IntArray(levels)
        for (l in levels - 1 downTo 0) {
            val lw = max(1, rw shr l); val lh = max(1, rh shr l)
            val fa = flowTex[dir][l]
            var c = 0
            pass.to(fa[0], lw, lh)
            if (l == levels - 1) pass.clear()
            else {
                prog("flow_up").use().t2("uCoarse", 0, flowTex[dir][l + 1][cur[l + 1]]).f2("uSize", lw.toFloat(), lh.toFloat())
                pass.draw()
            }
            repeat(LK_ITERS) {
                pass.to2(prodA, prodB, lw, lh)
                prog("lk_products").use().t2("uP0", 0, p0).t2("uP1", 1, p1).t2("uFlow", 2, fa[c]).i1("uLod", l)
                pass.draw()
                pass.to2(boxA, boxB, lw, lh)
                prog("lk_box").use().t2("uA", 0, prodA).t2("uB", 1, prodB).i2("uDir", 1, 0).i1("uRad", LK_WIN_R).i2("uSize", lw, lh)
                pass.draw()
                pass.to2(prodA, prodB, lw, lh)
                prog("lk_box").use().t2("uA", 0, boxA).t2("uB", 1, boxB).i2("uDir", 0, 1).i1("uRad", LK_WIN_R).i2("uSize", lw, lh)
                pass.draw()
                pass.to(fa[1 - c], lw, lh)
                prog("lk_solve").use().t2("uA", 0, prodA).t2("uB", 1, prodB).t2("uFlow", 2, fa[c])
                    .f1("uLambda", LK_LAMBDA).f1("uMaxStep", LK_MAXSTEP)
                pass.draw()
                c = 1 - c
            }
            cur[l] = c
        }
        return flowTex[dir][0][cur[0]]
    }

    private fun fbCheck(fa: Tex, fb: Tex, out: Tex) {
        pass.to(out)
        prog("fb_check").use().t2("uFa", 0, fa).t2("uFb", 1, fb).t2("uU", 2, texU).f1("uTol", fbTol)
        pass.draw()
    }

    /** RANSAC homography camera tu cac diem flow tin cay ngoai mask (giong script goc). */
    private fun estimateHomography(fb: Tex): DoubleArray? {
        pass.readRgba32f(fb, readBuf)
        var good = 0
        var sel = 0
        for (y in 0 until rh) for (x in 0 until rw) {
            if (readBuf.get((y * rw + x) * 4 + 2) > 0.5f) {
                good++
                if (y % 3 == 0 && x % 3 == 0) sel++
            }
        }
        if (sel < 60) return null
        val step = max(1, good / 4000)
        val src = FloatArray(2 * (good / step + 2)); val dst = FloatArray(src.size)
        var n = 0; var k = 0
        for (y in 0 until rh) for (x in 0 until rw) {
            val o = (y * rw + x) * 4
            if (readBuf.get(o + 2) > 0.5f) {
                if (k % step == 0) {
                    src[2 * n] = x.toFloat(); src[2 * n + 1] = y.toFloat()
                    dst[2 * n] = x + readBuf.get(o); dst[2 * n + 1] = y + readBuf.get(o + 1)
                    n++
                }
                k++
            }
        }
        val r = Homography.ransac(src, dst, n, 1.5) ?: return null
        return if (r.inliers >= 40) r.h else null
    }

    private fun fillFlow(fb: Tex, h: DoubleArray, dst: Tex, layer: Int) {
        val hm = Homography.toColumnMajor(h)
        pass.to(qPrep, qw, qh)
        prog("ff_prep").use().t2("uFb", 0, fb).m3("uH", hm)
        pass.draw()
        val rad = max(1, ceil(3.0 * sigmaFill).toInt())
        pass.to(qTmp, qw, qh)
        prog("blur").use().t2("uSrc", 0, qPrep).i2("uDir", 1, 0).i1("uRad", rad).f1("uSigma", sigmaFill).i4("uBox", 0, 0, qw - 1, qh - 1)
        pass.draw()
        pass.to(qBlur, qw, qh)
        prog("blur").use().t2("uSrc", 0, qTmp).i2("uDir", 0, 1).i1("uRad", rad).f1("uSigma", sigmaFill).i4("uBox", 0, 0, qw - 1, qh - 1)
        pass.draw()
        pass.toLayer(dst, layer, rw, rh)
        prog("flow_fill").use().t2("uFb", 0, fb).t2("uBlur", 1, qBlur).m3("uH", hm).f2("uBlurSize", qw.toFloat(), qh.toFloat())
        pass.draw()
    }

    // ---------------------------------------------------------------- xu ly frame dich + ghep + ma hoa

    private fun emit(t: Int, nKnown: Int, decB: FrameDecoder, egl: EglCore) {
        val pts = decB.nextFrame()
        if (pts < 0) throw IllegalStateException("Decoder B ended early")
        val has = spec.static || t < spec.frames
        if (has) buildTarget(t, nKnown)
        pass.toScreen(W, H)
        prog("oes_full").use().tex("uTex", 0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, decB.oesTex)
            .m4("uST", decB.stMatrix).f2("uVid", W.toFloat(), H.toFloat())
        pass.draw()
        if (has) {
            prog("rect", "rect.vert").use().t2("uTex", 0, texOut)
                .f4("uRect", rx0.toFloat(), ry0.toFloat(), rx1.toFloat(), ry1.toFloat())
                .f2("uVid", W.toFloat(), H.toFloat())
                .f4("uSrcRect", 0f, 0f, rw.toFloat(), rh.toFloat()).f2("uTexSize", rw.toFloat(), rh.toFloat())
            pass.drawStrip()
        }
        egl.setPresentationTime(pts)
        egl.swap()
        enc.drain(false)
    }

    private fun buildTarget(t: Int, nKnown: Int) {
        val layer = t % C
        dilateTo(texT, layer, -1, ringR)
        dilateTo(texD2, layer, -1, d2R)
        makePaint(layer, pFb)
        pass.to(texClone)
        prog("clone").use().t3("uF", 0, texF).t3("uFw", 1, texFw).t3("uBw", 2, texBw).t3("uMs", 3, texMs).t2("uT", 4, texT)
            .i1("uTf", t).i1("uN", nKnown).i1("uC", C).i1("uMaxSteps", MAX_STEPS).i1("uNSamp", NSAMP).i1("uMinSamp", MIN_SAMP)
            .f2("uSize", rw.toFloat(), rh.toFloat())
        pass.draw()
        pass.to(texRing)
        prog("post_ring").use().t2("uClone", 0, texClone).t3("uF", 1, texF).i1("uLayer", layer).t2("uT", 2, texT).t2("uD2", 3, texD2)
        pass.draw()
        val rad = max(1, ceil(3.0 * sigmaRing).toInt())
        pass.to(texRingB)
        prog("blur").use().t2("uSrc", 0, texRing).i2("uDir", 1, 0).i1("uRad", rad).f1("uSigma", sigmaRing).i4("uBox", 0, 0, rw - 1, rh - 1)
        pass.draw()
        pass.to(texRingBlur)
        prog("blur").use().t2("uSrc", 0, texRingB).i2("uDir", 0, 1).i1("uRad", rad).f1("uSigma", sigmaRing).i4("uBox", 0, 0, rw - 1, rh - 1)
        pass.draw()
        pass.to(texOut)
        prog("post_final").use().t2("uClone", 0, texClone).t2("uBlur", 1, texRingBlur).t2("uPfb", 2, pFb).t2("uD2", 3, texD2)
            .t3("uF", 4, texF).i1("uLayer", layer).i4("uBox", 0, 0, rw - 1, rh - 1).f1("uMaxOff", 30f / 255f)
        pass.draw()
    }
}
