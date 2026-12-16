package com.pixverse.remover.ml

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * MobileSAM through ONNX Runtime: image encoder (once per frame) + prompt decoder (per tap / box).
 * Standard SAM ONNX layout: image_embeddings, point_coords, point_labels, mask_input, has_mask_input, orig_im_size.
 */
class MobileSam(encFile: File, decFile: File) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val enc: OrtSession
    private val dec: OrtSession
    private var emb: FloatBuffer? = null
    private var embShape = longArrayOf(1, 256, 64, 64)
    private var imgW = 0
    private var imgH = 0
    private var encSize = 1024

    init {
        val so = OrtSession.SessionOptions()
        so.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        enc = env.createSession(encFile.path, so)
        dec = env.createSession(decFile.path, so)
    }

    private fun direct(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    @Synchronized
    fun setImage(bmp: Bitmap) {
        imgW = bmp.width; imgH = bmp.height
        val name = enc.inputNames.first()
        val shape = (enc.inputInfo[name]!!.info as TensorInfo).shape
        val nhwc = shape.size == 4 && shape[1] != 3L && shape[3] == 3L
        encSize = (if (nhwc) shape[1] else shape.getOrElse(2) { 1024L }).let { if (it > 0) it.toInt() else 1024 }
        val s = encSize
        val scale = s.toFloat() / max(imgW, imgH)
        val nw = max(1, (imgW * scale).roundToInt()); val nh = max(1, (imgH * scale).roundToInt())
        val scaled = if (nw == imgW && nh == imgH) bmp else Bitmap.createScaledBitmap(bmp, nw, nh, true)
        val px = IntArray(nw * nh)
        scaled.getPixels(px, 0, nw, 0, 0, nw, nh)
        if (scaled !== bmp) scaled.recycle()
        val f = direct(3 * s * s)           // zero padded (= 0 after normalisation)
        val mean = floatArrayOf(123.675f, 116.28f, 103.53f)
        val std = floatArrayOf(58.395f, 57.12f, 57.375f)
        for (y in 0 until nh) for (x in 0 until nw) {
            val p = px[y * nw + x]
            val c0 = ((p shr 16) and 255).toFloat(); val c1 = ((p shr 8) and 255).toFloat(); val c2 = (p and 255).toFloat()
            val v = floatArrayOf((c0 - mean[0]) / std[0], (c1 - mean[1]) / std[1], (c2 - mean[2]) / std[2])
            for (c in 0 until 3) {
                if (nhwc) f.put((y * s + x) * 3 + c, v[c]) else f.put(c * s * s + y * s + x, v[c])
            }
        }
        val tshape = if (nhwc) longArrayOf(1, s.toLong(), s.toLong(), 3) else longArrayOf(1, 3, s.toLong(), s.toLong())
        OnnxTensor.createTensor(env, f, tshape).use { t ->
            enc.run(mapOf(name to t)).use { r ->
                val o = r.get(0) as OnnxTensor
                embShape = o.info.shape
                val src = o.floatBuffer
                src.rewind()
                val keep = direct(src.remaining())
                keep.put(src); keep.rewind()
                emb = keep
            }
        }
    }

    /** pts: [x, y, label(1=fg,0=bg)] in image pixels. box: [x0,y0,x1,y1] or null. Returns imgW*imgH mask (0/255). */
    @Synchronized
    fun predict(pts: List<FloatArray>, box: FloatArray?): ByteArray {
        val e = emb ?: throw IllegalStateException("Call setImage first")
        val scale = encSize.toFloat() / max(imgW, imgH)
        val n = pts.size + if (box != null) 2 else 1
        val coords = direct(n * 2); val labels = direct(n)
        var k = 0
        for (p in pts) { coords.put(k * 2, p[0] * scale); coords.put(k * 2 + 1, p[1] * scale); labels.put(k, p[2]); k++ }
        if (box != null) {
            coords.put(k * 2, box[0] * scale); coords.put(k * 2 + 1, box[1] * scale); labels.put(k, 2f); k++
            coords.put(k * 2, box[2] * scale); coords.put(k * 2 + 1, box[3] * scale); labels.put(k, 3f)
        } else {
            coords.put(k * 2, 0f); coords.put(k * 2 + 1, 0f); labels.put(k, -1f)
        }
        val tensors = ArrayList<OnnxTensor>()
        try {
            val inputs = HashMap<String, OnnxTensor>()
            for ((name, v) in dec.inputInfo) {
                val info = v.info as TensorInfo
                val ln = name.lowercase()
                val t: OnnxTensor = when {
                    ln.contains("embed") -> OnnxTensor.createTensor(env, e.duplicate(), embShape)
                    ln.contains("coord") -> OnnxTensor.createTensor(env, coords, longArrayOf(1, n.toLong(), 2))
                    ln.contains("label") -> OnnxTensor.createTensor(env, labels, longArrayOf(1, n.toLong()))
                    ln.contains("has_mask") -> OnnxTensor.createTensor(env, floatBufOf(0f), longArrayOf(1))
                    ln.contains("mask_input") -> OnnxTensor.createTensor(env, direct(256 * 256), longArrayOf(1, 1, 256, 256))
                    ln.contains("orig") || ln.contains("size") ->
                        if (info.type == OnnxJavaType.INT64 || info.type == OnnxJavaType.INT32)
                            OnnxTensor.createTensor(env, ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()).asLongBuffer()
                                .also { it.put(0, imgH.toLong()); it.put(1, imgW.toLong()) }, longArrayOf(2))
                        else OnnxTensor.createTensor(env, floatBufOf(imgH.toFloat(), imgW.toFloat()), longArrayOf(2))
                    else -> throw IllegalStateException("Unknown decoder input: $name")
                }
                tensors.add(t); inputs[name] = t
            }
            val result = dec.run(inputs).use { res ->
                val m = res.get(0) as OnnxTensor
                val shape = m.info.shape
                val kk = if (shape.size == 4) shape[1].toInt() else 1
                val oh = shape[shape.size - 2].toInt(); val ow = shape[shape.size - 1].toInt()
                val fb = m.floatBuffer; fb.rewind()
                val arr = FloatArray(fb.remaining()); fb.get(arr)
                var best = 0
                if (kk > 1 && res.size() > 1) {
                    val iou = res.get(1) as? OnnxTensor
                    if (iou != null) {
                        val ib = iou.floatBuffer; ib.rewind()
                        var bv = -Float.MAX_VALUE
                        for (i in 0 until kk) { val v = ib.get(i); if (v > bv) { bv = v; best = i } }
                    }
                }
                val out = ByteArray(imgW * imgH)
                val base = best * oh * ow
                for (y in 0 until imgH) {
                    val sy = if (oh == imgH) y else (y * oh / imgH)
                    for (x in 0 until imgW) {
                        val sx = if (ow == imgW) x else (x * ow / imgW)
                        if (arr[base + sy * ow + sx] > 0f) out[y * imgW + x] = 255.toByte()
                    }
                }
                out
            }
            return result
        } finally { tensors.forEach { try { it.close() } catch (_: Throwable) {} } }
    }

    private fun floatBufOf(vararg v: Float): FloatBuffer = direct(v.size).also { for (i in v.indices) it.put(i, v[i]) }

    override fun close() {
        try { enc.close() } catch (_: Throwable) {}
        try { dec.close() } catch (_: Throwable) {}
    }
}
