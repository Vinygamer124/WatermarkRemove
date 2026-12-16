package com.pixverse.remover

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pixverse.remover.core.MaskDraft
import com.pixverse.remover.core.MaskOps
import com.pixverse.remover.data.MaskMode
import com.pixverse.remover.data.UiText
import com.pixverse.remover.data.VideoItem
import com.pixverse.remover.ml.MobileSam
import com.pixverse.remover.ml.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class Tool { BRUSH, ERASER, SAM_ADD, SAM_SUB, SAM_BOX }

/** State of the mask editor for one video: preview frame, editable mask, undo, MobileSAM prompts. */
class EditorSession(
    private val app: Context,
    val item: VideoItem,
    private val scope: CoroutineScope,
    private val samProvider: () -> MobileSam?
) {
    val w: Int
    val h: Int
    val draft: MaskDraft
    var mode by mutableStateOf(if (item.templateOk && item.mode == MaskMode.TEMPLATE) MaskMode.TEMPLATE else MaskMode.CUSTOM)
    var tool by mutableStateOf(Tool.BRUSH)
    var brush by mutableFloatStateOf(0.03f)         // fraction of the editor width (diameter)
    var grow by mutableIntStateOf(8)                // SAM expansion, editor px
    var framePos by mutableFloatStateOf(0.1f)       // 0..1 of the video duration
    var frame by mutableStateOf<Bitmap?>(null)
    var overlayVersion by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<UiText?>(null)
    var coverage by mutableIntStateOf(0)
    var hasCandidate by mutableStateOf(false)
    var canUndo by mutableStateOf(false)

    // current SAM prompt (image px)
    val points = ArrayList<FloatArray>()
    var box: FloatArray? = null
    var pointsVersion by mutableIntStateOf(0)
    private var candidate: ByteArray? = null
    private var samFrameKey = -1f

    val overlay: Bitmap
    private val overlayPx: IntArray
    private val undo = ArrayList<Pair<ByteArray, ByteArray>>()   // (paint, sam) snapshots
    private val rebuild = Channel<Unit>(Channel.CONFLATED)

    init {
        val (ew, eh) = MaskDraft.editSize(item.width, item.height)
        w = ew; h = eh
        draft = item.draft?.takeIf { it.w == ew && it.h == eh }?.let { d ->
            MaskDraft(ew, eh).also { n ->
                System.arraycopy(d.paint, 0, n.paint, 0, d.paint.size); n.sam = d.sam.copyOf(); n.growPx = d.growPx
            }
        } ?: MaskDraft(ew, eh)
        grow = draft.growPx
        overlay = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        overlayPx = IntArray(w * h)
        scope.launch(Dispatchers.Default) {
            for (u in rebuild) renderOverlay()
        }
        scope.launch { loadFrame() }
        requestRebuild()
    }

    private fun requestRebuild() { rebuild.trySend(Unit) }

    private fun renderOverlay() {
        draft.growPx = grow
        val hard = draft.hard(candidate)
        val cand = candidate
        for (i in hard.indices) {
            overlayPx[i] = when {
                cand != null && cand[i].toInt() != 0 -> 0xAA2D7FFF.toInt()
                hard[i].toInt() != 0 -> 0x88FF2D55.toInt()
                else -> 0
            }
        }
        overlay.setPixels(overlayPx, 0, w, 0, 0, w, h)
        coverage = MaskOps.coveragePercent(hard)
        overlayVersion++
    }

    // ------------------------------------------------------------------ frame
    suspend fun loadFrame() {
        busy = true
        try {
            val bmp = withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(app, item.uri)
                    val us = (item.durationMs * 1000L * framePos).toLong()
                    val raw = r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST) ?: r.getFrameAtTime(0)
                    raw?.let { if (it.width == w && it.height == h) it else Bitmap.createScaledBitmap(it, w, h, true) }
                } finally { try { r.release() } catch (_: Throwable) {} }
            }
            frame = bmp
            clearPrompt()
            samFrameKey = -1f
        } catch (t: Throwable) {
            message = UiText.res(R.string.err_read, t.message ?: t.javaClass.simpleName)
        } finally { busy = false }
    }

    // ------------------------------------------------------------------ undo
    private fun snapshot() {
        undo.add(draft.paint.copyOf() to draft.sam.copyOf())
        if (undo.size > 20) undo.removeAt(0)
        canUndo = true
    }

    fun undoLast() {
        if (hasCandidate || points.isNotEmpty() || box != null) { clearPrompt(); return }
        val s = undo.removeLastOrNull() ?: return
        System.arraycopy(s.first, 0, draft.paint, 0, s.first.size)
        draft.sam = s.second
        canUndo = undo.isNotEmpty()
        requestRebuild()
    }

    fun clearAll() {
        snapshot()
        java.util.Arrays.fill(draft.paint, 0)
        draft.sam = ByteArray(w * h)
        clearPrompt()
    }

    // ------------------------------------------------------------------ brush / eraser
    fun beginStroke() { snapshot() }

    /** radius in editor px */
    fun stroke(x0: Float, y0: Float, x1: Float, y1: Float, erase: Boolean) {
        val r = max(1f, brush * w / 2f)
        val d = hypot(x1 - x0, y1 - y0)
        val n = max(1, (d / max(1f, r / 2f)).toInt())
        val v: Byte = if (erase) 2 else 1
        for (i in 0..n) {
            val t = i.toFloat() / n
            stamp(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, r, v)
        }
        requestRebuild()
    }

    private fun stamp(cx: Float, cy: Float, r: Float, v: Byte) {
        val x0 = max(0, (cx - r).toInt()); val x1 = min(w - 1, (cx + r).toInt() + 1)
        val y0 = max(0, (cy - r).toInt()); val y1 = min(h - 1, (cy + r).toInt() + 1)
        val r2 = r * r
        for (y in y0..y1) {
            val dy = y - cy
            for (x in x0..x1) {
                val dx = x - cx
                if (dx * dx + dy * dy <= r2) draft.paint[y * w + x] = v
            }
        }
    }

    fun updateGrow(v: Int) { grow = v; requestRebuild() }

    // ------------------------------------------------------------------ MobileSAM
    private suspend fun ensureSam(): MobileSam? {
        val sam = samProvider()
        if (sam == null) { message = UiText.res(R.string.sam_missing); return null }
        val bmp = frame ?: return null
        if (samFrameKey != framePos) {
            message = UiText.res(R.string.sam_encoding)
            busy = true
            try { withContext(Dispatchers.Default) { sam.setImage(bmp) } }
            catch (t: Throwable) { message = UiText.res(R.string.sam_error, t.message ?: t.javaClass.simpleName); busy = false; return null }
            busy = false
            message = null
            samFrameKey = framePos
        }
        return sam
    }

    fun samPoint(x: Float, y: Float, positive: Boolean) {
        points.add(floatArrayOf(x, y, if (positive) 1f else 0f)); pointsVersion++
        runSam()
    }

    fun samBox(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (abs(x1 - x0) < 4 || abs(y1 - y0) < 4) return
        box = floatArrayOf(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1)); pointsVersion++
        runSam()
    }

    private fun abs(v: Float) = if (v < 0) -v else v

    private fun runSam() {
        scope.launch {
            val sam = ensureSam() ?: run { clearPrompt(); return@launch }
            busy = true
            try {
                val m = withContext(Dispatchers.Default) { sam.predict(points.toList(), box) }
                candidate = m
                hasCandidate = m.any { it.toInt() != 0 }
                requestRebuild()
            } catch (t: Throwable) {
                message = UiText.res(R.string.sam_error, t.message ?: t.javaClass.simpleName)
            } finally { busy = false }
        }
    }

    fun clearPrompt() {
        points.clear(); box = null; candidate = null; hasCandidate = false; pointsVersion++
        requestRebuild()
    }

    /** Add the current SAM selection to the mask. */
    fun commitCandidate() {
        val c = candidate ?: return
        snapshot()
        val s = draft.sam
        for (i in s.indices) if (c[i].toInt() != 0) s[i] = 255.toByte()
        // erased pixels under a freshly selected object become paintable again
        for (i in s.indices) if (c[i].toInt() != 0 && draft.paint[i].toInt() == 2) draft.paint[i] = 0
        clearPrompt()
    }

    /** Final draft to store in the item (null when the mask is empty). */
    fun finish(): MaskDraft? {
        if (hasCandidate) commitCandidate()
        draft.growPx = grow
        return if (draft.isBlank()) null else draft
    }
}
