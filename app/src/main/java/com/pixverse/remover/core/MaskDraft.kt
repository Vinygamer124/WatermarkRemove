package com.pixverse.remover.core

/**
 * Editable custom mask at "editor resolution" (long side = EDIT_LONG, same aspect as the video).
 *  paint: 0 = nothing, 1 = drawn, 2 = erased (later strokes overwrite earlier ones)
 *  sam:   union of the MobileSAM selections (0/255); expanded by [growPx] when rendered
 * final = ((grow(sam) AND NOT erased) OR drawn)
 */
class MaskDraft(val w: Int, val h: Int) {
    val paint = ByteArray(w * h)
    var sam = ByteArray(w * h)
    var growPx = 8

    fun hard(extraSam: ByteArray? = null): ByteArray {
        var s = sam
        if (extraSam != null) {
            s = sam.copyOf()
            for (i in s.indices) if (extraSam[i].toInt() != 0) s[i] = 255.toByte()
        }
        val g = if (growPx > 0) MaskOps.grow(s, w, h, growPx.toFloat()) else s
        val out = ByteArray(w * h)
        for (i in out.indices) {
            val p = paint[i].toInt()
            out[i] = if (p == 1 || (p != 2 && g[i].toInt() != 0)) 255.toByte() else 0
        }
        return out
    }

    fun isBlank(): Boolean {
        for (b in paint) if (b.toInt() == 1) return false
        for (b in sam) if (b.toInt() != 0) return false
        return true
    }

    fun copyResampled(nw: Int, nh: Int): MaskDraft {
        val d = MaskDraft(nw, nh)
        val p = MaskOps.resizeNearest(paint, w, h, nw, nh)
        System.arraycopy(p, 0, d.paint, 0, p.size)
        d.sam = MaskOps.resizeNearest(sam, w, h, nw, nh)
        d.growPx = (growPx * nw.toFloat() / w).toInt().coerceAtLeast(if (growPx > 0) 1 else 0)
        return d
    }

    companion object {
        const val EDIT_LONG = 1024
        fun editSize(vw: Int, vh: Int): Pair<Int, Int> {
            val s = EDIT_LONG.toFloat() / maxOf(vw, vh)
            return maxOf(2, Math.round(vw * s)) to maxOf(2, Math.round(vh * s))
        }
    }
}
