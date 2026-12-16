package com.pixverse.remover.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Small CPU helpers for binary/soft masks stored as ByteArray (0..255, row-major). */
object MaskOps {
    private const val INF = Int.MAX_VALUE / 4

    /** Round dilation by r pixels (3-4 chamfer distance transform, O(N)). */
    fun grow(src: ByteArray, w: Int, h: Int, r: Float): ByteArray {
        if (r <= 0f) return src.copyOf()
        val d = IntArray(w * h) { if (src[it].toInt() != 0) 0 else INF }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var v = d[i]
            if (v == 0) continue
            if (x > 0) v = min(v, d[i - 1] + 3)
            if (y > 0) {
                v = min(v, d[i - w] + 3)
                if (x > 0) v = min(v, d[i - w - 1] + 4)
                if (x < w - 1) v = min(v, d[i - w + 1] + 4)
            }
            d[i] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            var v = d[i]
            if (v == 0) continue
            if (x < w - 1) v = min(v, d[i + 1] + 3)
            if (y < h - 1) {
                v = min(v, d[i + w] + 3)
                if (x < w - 1) v = min(v, d[i + w + 1] + 4)
                if (x > 0) v = min(v, d[i + w - 1] + 4)
            }
            d[i] = v
        }
        val lim = (r * 3f).roundToInt()
        return ByteArray(w * h) { if (d[it] <= lim) 255.toByte() else 0 }
    }

    /** Approximate gaussian blur: `passes` x separable box blur with radius r (edges replicated). */
    fun blur(src: ByteArray, w: Int, h: Int, r: Int, passes: Int = 2): ByteArray {
        if (r <= 0) return src.copyOf()
        var a = IntArray(w * h) { src[it].toInt() and 255 }
        var b = IntArray(w * h)
        repeat(passes) {
            boxH(a, b, w, h, r)
            boxV(b, a, w, h, r)
        }
        return ByteArray(w * h) { a[it].coerceIn(0, 255).toByte() }
    }

    private fun boxH(a: IntArray, o: IntArray, w: Int, h: Int, r: Int) {
        val n = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = 0
            for (k in -r..r) sum += a[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                o[row + x] = sum / n
                sum += a[row + min(w - 1, x + r + 1)] - a[row + max(0, x - r)]
            }
        }
    }

    private fun boxV(a: IntArray, o: IntArray, w: Int, h: Int, r: Int) {
        val n = 2 * r + 1
        for (x in 0 until w) {
            var sum = 0
            for (k in -r..r) sum += a[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                o[y * w + x] = sum / n
                sum += a[min(h - 1, y + r + 1) * w + x] - a[max(0, y - r) * w + x]
            }
        }
    }

    fun resizeNearest(src: ByteArray, w: Int, h: Int, nw: Int, nh: Int): ByteArray {
        val out = ByteArray(nw * nh)
        for (y in 0 until nh) {
            val sy = min(h - 1, (y * h.toLong() / nh).toInt())
            for (x in 0 until nw) out[y * nw + x] = src[sy * w + min(w - 1, (x * w.toLong() / nw).toInt())]
        }
        return out
    }

    /** Inclusive bounding box [x0,y0,x1,y1] of non-zero pixels, or null. */
    fun bbox(src: ByteArray, w: Int, h: Int): IntArray? {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) if (src[row + x].toInt() != 0) {
                if (x < x0) x0 = x; if (x > x1) x1 = x
                if (y < y0) y0 = y; if (y > y1) y1 = y
            }
        }
        return if (x1 < 0) null else intArrayOf(x0, y0, x1, y1)
    }

    fun coveragePercent(src: ByteArray): Int {
        if (src.isEmpty()) return 0
        var n = 0
        for (b in src) if (b.toInt() != 0) n++
        return (n * 100L / src.size).toInt()
    }
}
