package com.pixverse.remover.gl

import com.pixverse.remover.core.MaskOps
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/** Where the watermark is, per frame, in video pixel coordinates (used by the ONNX engine). */
interface MaskSource {
    val isStatic: Boolean
    /** union of all masks in video px: x0, y0, x1, y1 (end exclusive); null if empty */
    fun bounds(vw: Int, vh: Int): IntArray?
    fun frameHasMask(t: Int): Boolean
    fun isHole(t: Int, vx: Int, vy: Int, vw: Int, vh: Int): Boolean
}

/** Built-in PixVerse template (per-frame masks baked from mask.mp4). */
class TemplateMaskSource(private val spec: MaskSpec) : MaskSource {
    override val isStatic = false
    override fun bounds(vw: Int, vh: Int): IntArray {
        val x0 = floor(spec.ux0.toDouble() * vw / spec.maskW).toInt().coerceAtLeast(0)
        val y0 = floor(spec.uy0.toDouble() * vh / spec.maskH).toInt().coerceAtLeast(0)
        val x1 = min(vw, ceil((spec.ux1 + 1).toDouble() * vw / spec.maskW).toInt())
        val y1 = min(vh, ceil((spec.uy1 + 1).toDouble() * vh / spec.maskH).toInt())
        return intArrayOf(x0, y0, x1, y1)
    }
    override fun frameHasMask(t: Int) = t < spec.frames
    override fun isHole(t: Int, vx: Int, vy: Int, vw: Int, vh: Int): Boolean {
        if (t >= spec.frames) return false
        val mx = min(spec.maskW - 1, (vx.toLong() * spec.maskW / vw).toInt())
        val my = min(spec.maskH - 1, (vy.toLong() * spec.maskH / vh).toInt())
        if (mx < spec.ux0 || my < spec.uy0 || mx > spec.ux1 || my > spec.uy1) return false
        return spec.data[t * spec.aw * spec.ah + (my - spec.uy0) * spec.aw + (mx - spec.ux0)].toInt() != 0
    }
}

/** User mask (editor resolution, 0/255), identical on every frame. */
class CustomMaskSource(private val w: Int, private val h: Int, private val data: ByteArray) : MaskSource {
    override val isStatic = true
    override fun bounds(vw: Int, vh: Int): IntArray? {
        val bb = MaskOps.bbox(data, w, h) ?: return null
        return intArrayOf(
            floor(bb[0].toDouble() * vw / w).toInt().coerceAtLeast(0), floor(bb[1].toDouble() * vh / h).toInt().coerceAtLeast(0),
            min(vw, ceil((bb[2] + 1).toDouble() * vw / w).toInt()), min(vh, ceil((bb[3] + 1).toDouble() * vh / h).toInt())
        )
    }
    override fun frameHasMask(t: Int) = true
    override fun isHole(t: Int, vx: Int, vy: Int, vw: Int, vh: Int): Boolean {
        val mx = min(w - 1, (vx.toLong() * w / vw).toInt())
        val my = min(h - 1, (vy.toLong() * h / vh).toInt())
        return data[my * w + mx].toInt() != 0
    }
}
