package com.pixverse.remover.gl

import android.content.Context
import android.opengl.GLES30
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/** Mask da bake (nhi phan, cat theo hop union) cua mask.mp4 goc. Dung THEO TI LE nen chay moi do phan giai. */
class MaskSpec(
    val maskW: Int, val maskH: Int, val frames: Int,
    val ux0: Int, val uy0: Int, val ux1: Int, val uy1: Int,
    val data: ByteArray, // frames * aw * ah, 0/255
    val static: Boolean = false // true: the same mask is used for every video frame (custom mask)
) {
    val aw get() = ux1 - ux0 + 1
    val ah get() = uy1 - uy0 + 1

    /** Dong goi 4 frame / layer vao 4 kenh RGBA, de khong vuot MAX_ARRAY_TEXTURE_LAYERS. */
    fun uploadAtlas(): Tex {
        val layers = (frames + 3) / 4
        val tex = Tex(aw, ah, layers, Fmt.RGBA8, linear = false)
        val plane = aw * ah
        val buf = ByteBuffer.allocateDirect(plane * 4 * layers).order(ByteOrder.nativeOrder())
        val arr = ByteArray(plane * 4 * layers)
        for (f in 0 until frames) {
            val layer = f shr 2
            val ch = f and 3
            val src = f * plane
            val dst = layer * plane * 4 + ch
            for (i in 0 until plane) arr[dst + i * 4] = data[src + i]
        }
        buf.put(arr).position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, tex.id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexSubImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, 0, aw, ah, layers,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        glCheck("atlas upload")
        return tex
    }

    companion object {
        /** Static user mask (editor resolution, 0/255) -> spec cropped to its bounding box; null if empty. */
        fun fromCustom(w: Int, h: Int, hard: ByteArray): MaskSpec? {
            val bb = com.pixverse.remover.core.MaskOps.bbox(hard, w, h) ?: return null
            val aw = bb[2] - bb[0] + 1; val ah = bb[3] - bb[1] + 1
            val d = ByteArray(aw * ah)
            for (y in 0 until ah) System.arraycopy(hard, (bb[1] + y) * w + bb[0], d, y * aw, aw)
            return MaskSpec(w, h, 1, bb[0], bb[1], bb[2], bb[3], d, static = true)
        }

        private val cache = HashMap<String, MaskSpec>()

        @Synchronized
        fun load(ctx: Context, portrait: Boolean): MaskSpec {
            val name = if (portrait) "mask_34" else "mask_43"
            return cache.getOrPut(name) {
                val meta = JSONObject(ctx.assets.open("masks/$name.json").bufferedReader().use { it.readText() })
                val bytes = GZIPInputStream(ctx.assets.open("masks/$name.dat")).use { it.readBytes() }
                MaskSpec(
                    meta.getInt("maskW"), meta.getInt("maskH"), meta.getInt("frames"),
                    meta.getInt("x0"), meta.getInt("y0"), meta.getInt("x1"), meta.getInt("y1"), bytes
                )
            }
        }
    }
}
