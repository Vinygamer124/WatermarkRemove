package com.pixverse.remover.ml

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.content.SharedPreferences
import com.pixverse.remover.R
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs

/**
 * Generic ONNX inpainting model (MI-GAN, LaMa, ...). Detected automatically from the graph:
 *  - one image input (rank 4, 3 channels, NCHW or NHWC, float 0..1 or uint8 0..255)
 *  - one mask input (rank 4, 1 channel, float 0/1 or uint8 0/255)
 *  - fixed square size (or 512 when dynamic)
 * What cannot be read from the graph (which mask value means "hole", output range) is detected at run time.
 */
class InpaintModel(ctx: Context, val file: File, private val prefs: SharedPreferences) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val imgName: String
    private val maskName: String
    private val imgNchw: Boolean
    private val maskNchw: Boolean
    private val imgType: OnnxJavaType
    private val maskType: OnnxJavaType
    val size: Int

    /** true: mask input is 1/255 on the hole; false: 1/255 on the known area; null: not calibrated yet. */
    var holeHigh: Boolean? = prefs.getString(polKey(), null)?.let { it == "hi" }
        private set

    private fun polKey() = "pol_${file.name}_${file.length()}"

    init {
        val so = OrtSession.SessionOptions()
        so.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        session = env.createSession(file.path, so)

        val ins = session.inputInfo.map { it.key to (it.value.info as? TensorInfo) }
        fun fail(): Nothing = throw IllegalStateException(ctx.getString(R.string.err_model_io,
            session.inputInfo.map { (k, v) -> "$k${(v.info as? TensorInfo)?.shape?.toList()}" }.joinToString()))
        if (ins.size != 2 || ins.any { it.second == null || it.second!!.shape.size != 4 }) fail()

        fun channels(s: LongArray): Int = when {
            s[1] == 3L || s[1] == 1L -> s[1].toInt()
            s[3] == 3L || s[3] == 1L -> s[3].toInt()
            else -> -1
        }
        var img = ins.firstOrNull { channels(it.second!!.shape) == 3 }
        var msk = ins.firstOrNull { channels(it.second!!.shape) == 1 }
        if (img == null || msk == null) fail()
        if (img === msk) fail()
        // name hint when both look alike
        if (ins.all { channels(it.second!!.shape) == 3 }) {
            img = ins.firstOrNull { !it.first.contains("mask", true) } ?: fail()
            msk = ins.firstOrNull { it.first.contains("mask", true) } ?: fail()
        }
        imgName = img.first; maskName = msk.first
        val is_ = img.second!!.shape; val ms = msk.second!!.shape
        imgNchw = is_[1] == 3L; maskNchw = ms[1] == 1L
        imgType = img.second!!.type; maskType = msk.second!!.type
        if (imgType != OnnxJavaType.FLOAT && imgType != OnnxJavaType.UINT8) fail()
        if (maskType != OnnxJavaType.FLOAT && maskType != OnnxJavaType.UINT8) fail()
        val h = if (imgNchw) is_[2] else is_[1]
        val w = if (imgNchw) is_[3] else is_[2]
        size = when {
            h > 0 && w > 0 && h == w -> h.toInt()
            h > 0 && w > 0 -> fail()
            else -> 512
        }
    }

    private fun directFloats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /**
     * rgba: size*size*4 (RGBA, top row first); hole: size*size (non-zero = hole to fill);
     * out: size*size*4 receives the model output (alpha = 255).
     */
    fun run(rgba: ByteArray, hole: ByteArray, out: ByteArray, holeIsHigh: Boolean = holeHigh ?: true) {
        val s = size; val n = s * s
        val imgT: OnnxTensor
        val imgShape = if (imgNchw) longArrayOf(1, 3, s.toLong(), s.toLong()) else longArrayOf(1, s.toLong(), s.toLong(), 3)
        if (imgType == OnnxJavaType.UINT8) {
            val b = ByteBuffer.allocateDirect(n * 3)
            for (i in 0 until n) for (c in 0 until 3) {
                val v = rgba[i * 4 + c]
                if (imgNchw) b.put(c * n + i, v) else b.put(i * 3 + c, v)
            }
            imgT = OnnxTensor.createTensor(env, b, imgShape, OnnxJavaType.UINT8)
        } else {
            val f = directFloats(n * 3)
            for (i in 0 until n) for (c in 0 until 3) {
                val v = (rgba[i * 4 + c].toInt() and 255) / 255f
                if (imgNchw) f.put(c * n + i, v) else f.put(i * 3 + c, v)
            }
            imgT = OnnxTensor.createTensor(env, f, imgShape)
        }
        val maskShape = if (maskNchw) longArrayOf(1, 1, s.toLong(), s.toLong()) else longArrayOf(1, s.toLong(), s.toLong(), 1)
        val maskT: OnnxTensor
        if (maskType == OnnxJavaType.UINT8) {
            val b = ByteBuffer.allocateDirect(n)
            for (i in 0 until n) {
                val isHole = hole[i].toInt() != 0
                b.put(i, if (isHole == holeIsHigh) 255.toByte() else 0)
            }
            maskT = OnnxTensor.createTensor(env, b, maskShape, OnnxJavaType.UINT8)
        } else {
            val f = directFloats(n)
            for (i in 0 until n) {
                val isHole = hole[i].toInt() != 0
                f.put(i, if (isHole == holeIsHigh) 1f else 0f)
            }
            maskT = OnnxTensor.createTensor(env, f, maskShape)
        }
        try {
            session.run(mapOf(imgName to imgT, maskName to maskT)).use { res ->
                val o = res.get(0) as OnnxTensor
                readOutput(o, out)
            }
        } finally { imgT.close(); maskT.close() }
    }

    private fun readOutput(o: OnnxTensor, out: ByteArray) {
        val s = size; val n = s * s
        val shape = o.info.shape
        val nchw = when (shape.size) {
            4 -> shape[1] == 3L
            3 -> shape[0] == 3L
            else -> throw IllegalStateException("Unexpected output shape ${shape.toList()}")
        }
        val vals = ByteArray(n * 3)
        if (o.info.type == OnnxJavaType.UINT8) {
            val b = o.byteBuffer
            for (i in 0 until n) for (c in 0 until 3) vals[i * 3 + c] = if (nchw) b.get(c * n + i) else b.get(i * 3 + c)
        } else {
            val fb = o.floatBuffer
            val fa = FloatArray(n * 3)
            fb.rewind(); fb.get(fa)
            var mn = Float.MAX_VALUE; var mx = -Float.MAX_VALUE
            for (v in fa) { if (v < mn) mn = v; if (v > mx) mx = v }
            val a: Float; val b: Float
            when {
                mx > 2f -> { a = 1f; b = 0f }                 // 0..255
                mn < -0.05f -> { a = 127.5f; b = 127.5f }     // -1..1
                else -> { a = 255f; b = 0f }                  // 0..1
            }
            for (i in 0 until n) for (c in 0 until 3) {
                val v = if (nchw) fa[c * n + i] else fa[i * 3 + c]
                vals[i * 3 + c] = (v * a + b).toInt().coerceIn(0, 255).toByte()
            }
        }
        for (i in 0 until n) {
            out[i * 4] = vals[i * 3]; out[i * 4 + 1] = vals[i * 3 + 1]; out[i * 4 + 2] = vals[i * 3 + 2]; out[i * 4 + 3] = 255.toByte()
        }
    }

    /**
     * Finds out which mask value marks the hole: with the right polarity the model leaves the known
     * pixels (almost) untouched; with the wrong one it repaints them. Runs the model twice, once.
     */
    fun calibrate(rgba: ByteArray, hole: ByteArray) {
        if (holeHigh != null) return
        val tmp = ByteArray(rgba.size)
        fun err(high: Boolean): Double {
            run(rgba, hole, tmp, high)
            var sum = 0.0; var cnt = 0
            var i = 0
            while (i < size * size) {
                if (hole[i].toInt() == 0) {
                    sum += abs((rgba[i * 4].toInt() and 255) - (tmp[i * 4].toInt() and 255)) +
                        abs((rgba[i * 4 + 1].toInt() and 255) - (tmp[i * 4 + 1].toInt() and 255)) +
                        abs((rgba[i * 4 + 2].toInt() and 255) - (tmp[i * 4 + 2].toInt() and 255))
                    cnt++
                }
                i += 5
            }
            return if (cnt == 0) 0.0 else sum / cnt
        }
        val eHigh = err(true)
        val eLow = err(false)
        val high = eHigh <= eLow
        holeHigh = high
        prefs.edit().putString(polKey(), if (high) "hi" else "lo").apply()
    }

    override fun close() { try { session.close() } catch (_: Throwable) {} }
}
