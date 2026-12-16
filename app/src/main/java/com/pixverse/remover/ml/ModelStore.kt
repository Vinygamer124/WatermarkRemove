package com.pixverse.remover.ml

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import com.pixverse.remover.R
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class ModelFile(val name: String, val url: String)
class ModelEntry(val id: String, @StringRes val title: Int, val files: List<ModelFile>, val inpaint: Boolean)

/**
 * ONNX models live in filesDir/models. Download URLs are the public default locations of each model;
 * if one ever moves, use "Import .onnx" with a file you downloaded yourself.
 */
object ModelStore {
    const val SAM_ENCODER = "mobile_sam_encoder.onnx"
    const val SAM_DECODER = "mobile_sam_decoder.onnx"
    const val CUSTOM_PREFIX = "custom_"

    val CATALOG = listOf(
        ModelEntry("mobilesam", R.string.model_mobilesam, listOf(
            ModelFile(SAM_ENCODER, "https://huggingface.co/Acly/MobileSAM/resolve/main/mobile_sam_image_encoder.onnx"),
            ModelFile(SAM_DECODER, "https://huggingface.co/Acly/MobileSAM/resolve/main/sam_mask_decoder_single.onnx")
        ), inpaint = false),
        ModelEntry("migan", R.string.model_migan, listOf(
            ModelFile("migan.onnx", "https://github.com/Sanster/models/releases/download/migan/migan_pipeline_v2.onnx")
        ), inpaint = true),
        ModelEntry("lama", R.string.model_lama, listOf(
            ModelFile("lama.onnx", "https://huggingface.co/Carve/LaMa-ONNX/resolve/main/lama_fp32.onnx")
        ), inpaint = true)
    )

    /** file name -> percent (0..100) while downloading */
    val progress = MutableStateFlow<Map<String, Int>>(emptyMap())

    fun dir(ctx: Context): File = File(ctx.filesDir, "models").apply { mkdirs() }
    fun file(ctx: Context, name: String) = File(dir(ctx), name)
    fun has(ctx: Context, name: String) = file(ctx, name).let { it.isFile && it.length() > 0 }
    fun installed(ctx: Context, e: ModelEntry) = e.files.all { has(ctx, it.name) }
    fun samReady(ctx: Context) = has(ctx, SAM_ENCODER) && has(ctx, SAM_DECODER)

    /** File names of installed inpainting models (catalog + imported). */
    fun installedInpaint(ctx: Context): List<String> {
        val out = ArrayList<String>()
        for (e in CATALOG) if (e.inpaint && installed(ctx, e)) out.add(e.files[0].name)
        dir(ctx).listFiles()?.filter { it.name.startsWith(CUSTOM_PREFIX) && it.name.endsWith(".onnx") && it.length() > 0 }
            ?.sortedBy { it.name }?.forEach { out.add(it.name) }
        return out
    }

    fun label(ctx: Context, fileName: String): String {
        for (e in CATALOG) if (e.files.firstOrNull()?.name == fileName) return ctx.getString(e.title)
        return fileName.removePrefix(CUSTOM_PREFIX).removeSuffix(".onnx")
    }

    fun delete(ctx: Context, name: String) { file(ctx, name).delete() }

    /** Blocking; run on a background thread. Throws on failure. */
    fun download(ctx: Context, f: ModelFile) {
        val dst = file(ctx, f.name)
        val part = File(dst.path + ".part")
        setProgress(f.name, 0)
        try {
            var url = URL(f.url)
            var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = url.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20000; conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "WatermarkRemove/2.0")
                val code = conn.responseCode
                if (code in 300..399 && hops++ < 8) {
                    url = URL(url, conn.getHeaderField("Location") ?: throw java.io.IOException("Redirect without Location"))
                    conn.disconnect()
                    continue
                }
                if (code != 200) throw java.io.IOException("HTTP $code")
                break
            }
            val total = conn.contentLengthLong
            conn.inputStream.use { ins ->
                part.outputStream().use { os ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val p = (done * 100 / total).toInt()
                            if (p != last) { last = p; setProgress(f.name, p) }
                        }
                    }
                }
            }
            conn.disconnect()
            if (part.length() < 1024) throw java.io.IOException("File too small")
            dst.delete()
            if (!part.renameTo(dst)) throw java.io.IOException("Cannot save file")
        } catch (t: Throwable) {
            part.delete()
            throw t
        } finally {
            setProgress(f.name, null)
        }
    }

    private fun setProgress(name: String, p: Int?) {
        val m = progress.value.toMutableMap()
        if (p == null) m.remove(name) else m[name] = p
        progress.value = m
    }

    /** Copy a picked file into the models folder under [targetName]. */
    fun import(ctx: Context, src: Uri, targetName: String) {
        val dst = file(ctx, targetName)
        val part = File(dst.path + ".part")
        try {
            val ins = ctx.contentResolver.openInputStream(src) ?: throw java.io.IOException("Cannot open file")
            ins.use { i -> part.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            if (part.length() < 1024) throw java.io.IOException("File too small")
            dst.delete()
            if (!part.renameTo(dst)) throw java.io.IOException("Cannot save file")
        } catch (t: Throwable) { part.delete(); throw t }
    }

    fun customNameFor(display: String): String {
        val base = display.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").take(40).ifEmpty { "model" }
        return "$CUSTOM_PREFIX$base.onnx"
    }
}
