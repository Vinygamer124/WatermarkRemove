package com.pixverse.remover.gl

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class GlException(msg: String) : RuntimeException(msg)

fun glCheck(tag: String) {
    val e = GLES30.glGetError()
    if (e != GLES30.GL_NO_ERROR) throw GlException("GL error 0x${Integer.toHexString(e)} @ $tag")
}

/** Chuong trinh shader + cache uniform location. */
class Prog(ctx: Context, vert: String, frag: String) {
    val id: Int
    private val locs = HashMap<String, Int>()

    init {
        val v = compile(GLES30.GL_VERTEX_SHADER, readAsset(ctx, "shaders/$vert"), vert)
        val f = compile(GLES30.GL_FRAGMENT_SHADER, readAsset(ctx, "shaders/$frag"), frag)
        id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, v)
        GLES30.glAttachShader(id, f)
        GLES30.glLinkProgram(id)
        val st = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, st, 0)
        if (st[0] == 0) throw GlException("Link $frag: " + GLES30.glGetProgramInfoLog(id))
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
    }

    private fun compile(type: Int, src: String, name: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val st = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, st, 0)
        if (st[0] == 0) throw GlException("Compile $name: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    private fun readAsset(ctx: Context, path: String): String =
        ctx.assets.open(path).bufferedReader().use { it.readText() }

    fun use(): Prog { GLES30.glUseProgram(id); return this }
    private fun loc(n: String): Int = locs.getOrPut(n) { GLES30.glGetUniformLocation(id, n) }

    fun i1(n: String, v: Int): Prog { GLES30.glUniform1i(loc(n), v); return this }
    fun f1(n: String, v: Float): Prog { GLES30.glUniform1f(loc(n), v); return this }
    fun i2(n: String, a: Int, b: Int): Prog { GLES30.glUniform2i(loc(n), a, b); return this }
    fun f2(n: String, a: Float, b: Float): Prog { GLES30.glUniform2f(loc(n), a, b); return this }
    fun i4(n: String, a: Int, b: Int, c: Int, d: Int): Prog { GLES30.glUniform4i(loc(n), a, b, c, d); return this }
    fun f4(n: String, a: Float, b: Float, c: Float, d: Float): Prog { GLES30.glUniform4f(loc(n), a, b, c, d); return this }
    fun m3(n: String, m: FloatArray): Prog { GLES30.glUniformMatrix3fv(loc(n), 1, false, m, 0); return this }
    fun m4(n: String, m: FloatArray): Prog { GLES30.glUniformMatrix4fv(loc(n), 1, false, m, 0); return this }

    /** gan texture vao unit `unit` va uniform sampler `n`. */
    fun tex(n: String, unit: Int, target: Int, texId: Int): Prog {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, texId)
        GLES30.glUniform1i(loc(n), unit)
        return this
    }
    fun t2(n: String, unit: Int, t: Tex): Prog = tex(n, unit, GLES30.GL_TEXTURE_2D, t.id)
    fun t3(n: String, unit: Int, t: Tex): Prog = tex(n, unit, GLES30.GL_TEXTURE_2D_ARRAY, t.id)

    fun release() { GLES30.glDeleteProgram(id) }
}

enum class Fmt(val internal: Int, val format: Int, val type: Int, val linear: Boolean) {
    R8(GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, true),
    RGBA8(GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, true),
    RG16F(GLES30.GL_RG16F, GLES30.GL_RG, GLES30.GL_HALF_FLOAT, true),
    RGBA16F(GLES30.GL_RGBA16F, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, true),
    RGBA32F(GLES30.GL_RGBA32F, GLES30.GL_RGBA, GLES30.GL_FLOAT, false)
}

/** Texture 2D hoac 2D-array, luu bat bien (glTexStorage). */
class Tex(val w: Int, val h: Int, val layers: Int, val fmt: Fmt, levels: Int = 1, mip: Boolean = false, linear: Boolean = fmt.linear) {
    val id: Int
    val target = if (layers > 0) GLES30.GL_TEXTURE_2D_ARRAY else GLES30.GL_TEXTURE_2D
    val levels = levels

    init {
        val a = IntArray(1)
        GLES30.glGenTextures(1, a, 0)
        id = a[0]
        GLES30.glBindTexture(target, id)
        if (layers > 0) GLES30.glTexStorage3D(target, levels, fmt.internal, w, h, layers)
        else GLES30.glTexStorage2D(target, levels, fmt.internal, w, h)
        val mag = if (linear) GLES30.GL_LINEAR else GLES30.GL_NEAREST
        val min = when {
            mip -> GLES30.GL_LINEAR_MIPMAP_NEAREST
            linear -> GLES30.GL_LINEAR
            else -> GLES30.GL_NEAREST
        }
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, min)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, mag)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        glCheck("Tex.init ${fmt.name} ${w}x$h x$layers")
    }

    fun genMip() {
        GLES30.glBindTexture(target, id)
        GLES30.glGenerateMipmap(target)
    }

    fun release() { GLES30.glDeleteTextures(1, intArrayOf(id), 0) }

    companion object {
        fun mipLevels(w: Int, h: Int): Int { var m = maxOf(w, h); var n = 1; while (m > 1) { m = m shr 1; n++ }; return n }
    }
}

/** Texture ngoai (SurfaceTexture). */
fun createOesTexture(): Int {
    val a = IntArray(1)
    GLES30.glGenTextures(1, a, 0)
    GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, a[0])
    GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    return a[0]
}

/** FBO dung chung: gan texture/layer lam dich ve, ve tam giac toan man hinh. */
class Pass {
    private val fbo: Int
    private val emptyVao: Int
    private val drawBuf1 = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0)
    private val drawBuf2 = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1)

    init {
        val a = IntArray(1)
        GLES30.glGenFramebuffers(1, a, 0); fbo = a[0]
        GLES30.glGenVertexArrays(1, a, 0); emptyVao = a[0]
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    private fun begin() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glBindVertexArray(emptyVao)
    }

    /** Dich la mot texture 2D (level 0). */
    fun to(t: Tex, vw: Int = t.w, vh: Int = t.h): Pass {
        begin()
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t.id, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, 0, 0)
        GLES30.glDrawBuffers(1, drawBuf1, 0)
        GLES30.glViewport(0, 0, vw, vh)
        return this
    }

    /** Dich la 1 layer cua texture array. */
    fun toLayer(t: Tex, layer: Int, vw: Int = t.w, vh: Int = t.h): Pass {
        begin()
        GLES30.glFramebufferTextureLayer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, t.id, 0, layer)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, 0, 0)
        GLES30.glDrawBuffers(1, drawBuf1, 0)
        GLES30.glViewport(0, 0, vw, vh)
        return this
    }

    /** Hai dich (MRT). */
    fun to2(a: Tex, b: Tex, vw: Int, vh: Int): Pass {
        begin()
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, a.id, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, b.id, 0)
        GLES30.glDrawBuffers(2, drawBuf2, 0)
        GLES30.glViewport(0, 0, vw, vh)
        return this
    }

    fun clear(): Pass {
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        return this
    }

    fun draw() {
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /** Ve len framebuffer mac dinh (EGL window surface). */
    fun toScreen(w: Int, h: Int): Pass {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glViewport(0, 0, w, h)
        return this
    }

    fun drawStrip() { GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4) }

    /** Doc RGBA float cua texture RGBA32F (level 0). */
    fun readRgba32f(t: Tex, out: FloatBuffer) {
        begin()
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t.id, 0)
        GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
        out.clear()
        GLES30.glReadPixels(0, 0, t.w, t.h, GLES30.GL_RGBA, GLES30.GL_FLOAT, out)
        glCheck("readPixels")
    }

    fun release() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(emptyVao), 0)
    }
}

fun directFloatBuffer(n: Int): FloatBuffer =
    ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
