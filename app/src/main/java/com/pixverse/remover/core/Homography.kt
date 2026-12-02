package com.pixverse.remover.core

import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

/** Ma tran 3x3 (row-major) + RANSAC giong cv2.findHomography(src, dst, RANSAC, 1.5). */
object Homography {
    val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    class Result(val h: DoubleArray, val inliers: Int)

    fun ransac(src: FloatArray, dst: FloatArray, n: Int, thr: Double = 1.5, iters: Int = 600): Result? {
        if (n < 4) return null
        val rnd = Random(12345L)
        var best: DoubleArray? = null
        var bestCnt = 0
        val idx = IntArray(4)
        val thr2 = thr * thr
        repeat(iters) {
            var k = 0
            var guard = 0
            while (k < 4 && guard++ < 50) {
                val c = rnd.nextInt(n)
                var dup = false
                for (j in 0 until k) if (idx[j] == c) dup = true
                if (!dup) idx[k++] = c
            }
            if (k < 4) return@repeat
            val h = fit(src, dst, idx, 4) ?: return@repeat
            var cnt = 0
            for (i in 0 until n) if (err2(h, src, dst, i) < thr2) cnt++
            if (cnt > bestCnt) { bestCnt = cnt; best = h }
        }
        val b = best ?: return null
        if (bestCnt < 4) return null
        // tinh chinh bang tat ca inlier
        val inl = IntArray(bestCnt)
        var m = 0
        for (i in 0 until n) if (err2(b, src, dst, i) < thr2) inl[m++] = i
        val refined = fit(src, dst, inl, m) ?: b
        var cnt2 = 0
        for (i in 0 until n) if (err2(refined, src, dst, i) < thr2) cnt2++
        return if (cnt2 >= bestCnt) Result(refined, cnt2) else Result(b, bestCnt)
    }

    private fun err2(h: DoubleArray, s: FloatArray, d: FloatArray, i: Int): Double {
        val x = s[2 * i].toDouble(); val y = s[2 * i + 1].toDouble()
        val w = h[6] * x + h[7] * y + h[8]
        if (abs(w) < 1e-12) return 1e18
        val px = (h[0] * x + h[1] * y + h[2]) / w
        val py = (h[3] * x + h[4] * y + h[5]) / w
        val dx = px - d[2 * i]; val dy = py - d[2 * i + 1]
        return dx * dx + dy * dy
    }

    /** Fit DLT (h33=1) co chuan hoa Hartley, binh phuong toi thieu tren cac diem idx[0 until m]. */
    private fun fit(s: FloatArray, d: FloatArray, idx: IntArray, m: Int): DoubleArray? {
        var sx = 0.0; var sy = 0.0; var dx = 0.0; var dy = 0.0
        for (j in 0 until m) { val i = idx[j]; sx += s[2*i]; sy += s[2*i+1]; dx += d[2*i]; dy += d[2*i+1] }
        sx /= m; sy /= m; dx /= m; dy /= m
        var ss = 0.0; var ds = 0.0
        for (j in 0 until m) {
            val i = idx[j]
            ss += sqrt((s[2*i]-sx)*(s[2*i]-sx) + (s[2*i+1]-sy)*(s[2*i+1]-sy))
            ds += sqrt((d[2*i]-dx)*(d[2*i]-dx) + (d[2*i+1]-dy)*(d[2*i+1]-dy))
        }
        ss /= m; ds /= m
        if (ss < 1e-9 || ds < 1e-9) return null
        val sc1 = sqrt(2.0) / ss; val sc2 = sqrt(2.0) / ds
        val ata = Array(8) { DoubleArray(8) }
        val atb = DoubleArray(8)
        val ra = DoubleArray(8)
        for (j in 0 until m) {
            val i = idx[j]
            val x = (s[2*i] - sx) * sc1; val y = (s[2*i+1] - sy) * sc1
            val u = (d[2*i] - dx) * sc2; val v = (d[2*i+1] - dy) * sc2
            // hang 1: [x y 1 0 0 0 -ux -uy] = u ; hang 2: [0 0 0 x y 1 -vx -vy] = v
            for (r in 0..1) {
                val b: Double
                if (r == 0) { ra[0]=x; ra[1]=y; ra[2]=1.0; ra[3]=0.0; ra[4]=0.0; ra[5]=0.0; ra[6]=-u*x; ra[7]=-u*y; b=u }
                else { ra[0]=0.0; ra[1]=0.0; ra[2]=0.0; ra[3]=x; ra[4]=y; ra[5]=1.0; ra[6]=-v*x; ra[7]=-v*y; b=v }
                for (p in 0 until 8) { atb[p] += ra[p] * b; for (q in 0 until 8) ata[p][q] += ra[p] * ra[q] }
            }
        }
        val h8 = solve(ata, atb) ?: return null
        val hn = doubleArrayOf(h8[0], h8[1], h8[2], h8[3], h8[4], h8[5], h8[6], h8[7], 1.0)
        // H = Td^-1 * Hn * Ts ; Ts: x' = (x - sx)*sc1
        val ts = doubleArrayOf(sc1, 0.0, -sx * sc1, 0.0, sc1, -sy * sc1, 0.0, 0.0, 1.0)
        val tdInv = doubleArrayOf(1.0 / sc2, 0.0, dx, 0.0, 1.0 / sc2, dy, 0.0, 0.0, 1.0)
        val h = mul(tdInv, mul(hn, ts))
        if (abs(h[8]) < 1e-12) return null
        for (k in 0 until 9) h[k] /= h[8]
        return h
    }

    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = 8
        val m = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) a[r][c] else b[r] } }
        for (c in 0 until n) {
            var piv = c
            for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[piv][c])) piv = r
            if (abs(m[piv][c]) < 1e-12) return null
            val t = m[c]; m[c] = m[piv]; m[piv] = t
            for (r in c + 1 until n) {
                val f = m[r][c] / m[c][c]
                if (f != 0.0) for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = m[r][n]
            for (k in r + 1 until n) s -= m[r][k] * x[k]
            x[r] = s / m[r][r]
        }
        return x
    }

    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += a[i * 3 + k] * b[k * 3 + j]
            r[i * 3 + j] = s
        }
        return r
    }

    fun inverse(h: DoubleArray): DoubleArray? {
        val a = h[0]; val b = h[1]; val c = h[2]; val d = h[3]; val e = h[4]; val f = h[5]; val g = h[6]; val hh = h[7]; val i = h[8]
        val det = a * (e * i - f * hh) - b * (d * i - f * g) + c * (d * hh - e * g)
        if (abs(det) < 1e-12) return null
        val inv = doubleArrayOf(
            (e * i - f * hh), -(b * i - c * hh), (b * f - c * e),
            -(d * i - f * g), (a * i - c * g), -(a * f - c * d),
            (d * hh - e * g), -(a * hh - b * g), (a * e - b * d)
        )
        for (k in 0 until 9) inv[k] /= det
        return inv
    }

    /** Mang float cot-truoc cho glUniformMatrix3fv. */
    fun toColumnMajor(h: DoubleArray): FloatArray {
        val o = FloatArray(9)
        for (r in 0..2) for (c in 0..2) o[c * 3 + r] = h[r * 3 + c].toFloat()
        return o
    }
}
