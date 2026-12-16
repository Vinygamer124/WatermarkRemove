@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.pixverse.remover

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pixverse.remover.data.MaskMode
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun MaskEditorScreen(vm: MainViewModel, ed: EditorSession) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var applyAll by remember { mutableStateOf(false) }
    BackHandler { vm.closeEditor(false) }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.editor_title, ed.item.name), maxLines = 1, style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mask_source), style = MaterialTheme.typography.labelMedium)
            FilterChip(selected = ed.mode == MaskMode.TEMPLATE, enabled = ed.item.templateOk,
                onClick = { ed.mode = MaskMode.TEMPLATE }, label = { Text(stringResource(R.string.mode_template)) })
            FilterChip(selected = ed.mode == MaskMode.CUSTOM,
                onClick = { ed.mode = MaskMode.CUSTOM }, label = { Text(stringResource(R.string.mode_custom)) })
        }

        if (ed.mode == MaskMode.CUSTOM) {
            MaskCanvas(ed, Modifier.weight(1f).fillMaxWidth())
            Text(
                ed.message?.get(ctx) ?: (stringResource(R.string.zoom_hint) + " · " + stringResource(R.string.mask_covers, ed.coverage)),
                style = MaterialTheme.typography.labelSmall, maxLines = 1,
                color = if (ed.message != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ToolChip(ed, Tool.BRUSH, R.string.tool_brush)
                ToolChip(ed, Tool.ERASER, R.string.tool_eraser)
                ToolChip(ed, Tool.SAM_ADD, R.string.tool_sam_add)
                ToolChip(ed, Tool.SAM_SUB, R.string.tool_sam_sub)
                ToolChip(ed, Tool.SAM_BOX, R.string.tool_sam_box)
            }
            LabeledSlider(R.string.brush_size, ed.brush, 0.008f..0.15f) { ed.brush = it }
            LabeledSlider(R.string.sam_grow, ed.grow.toFloat(), 0f..60f) { ed.updateGrow(it.roundToInt()) }
            LabeledSlider(R.string.frame_pos, ed.framePos, 0f..1f, onFinished = { scope.launch { ed.loadFrame() } }) { ed.framePos = it }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = ed.canUndo || ed.hasCandidate || ed.points.isNotEmpty(), onClick = { ed.undoLast() }) { Text(stringResource(R.string.undo)) }
                OutlinedButton(onClick = { ed.clearAll() }) { Text(stringResource(R.string.clear_mask)) }
                if (ed.hasCandidate) Button(onClick = { ed.commitCandidate() }) { Text(stringResource(R.string.add_selection)) }
                if (ed.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = applyAll, onCheckedChange = { applyAll = it })
                Text(stringResource(R.string.apply_all), style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Spacer(Modifier.weight(1f))
            Text(stringResource(R.string.subtitle), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.closeEditor(false) }) { Text(stringResource(R.string.back)) }
            Button(modifier = Modifier.weight(1f), onClick = {
                if (ed.mode == MaskMode.CUSTOM && ed.draft.isBlank() && !ed.hasCandidate && !ed.item.templateOk) {
                    Toast.makeText(ctx, ctx.getString(R.string.mask_empty), Toast.LENGTH_SHORT).show()
                } else {
                    val n = vm.closeEditor(true, applyAll && ed.mode == MaskMode.CUSTOM)
                    if (n > 0) Toast.makeText(ctx, ctx.getString(R.string.applied_all, n), Toast.LENGTH_SHORT).show()
                }
            }) { Text(stringResource(R.string.done)) }
        }
    }
}

@Composable
private fun ToolChip(ed: EditorSession, t: Tool, label: Int) {
    FilterChip(selected = ed.tool == t, onClick = { ed.tool = t; if (t == Tool.BRUSH || t == Tool.ERASER) ed.clearPrompt() }, label = { Text(stringResource(label)) })
}

@Composable
private fun LabeledSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, onFinished: (() -> Unit)? = null, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(112.dp), maxLines = 2)
        Slider(value = value, onValueChange = onChange, valueRange = range, onValueChangeFinished = onFinished, modifier = Modifier.weight(1f).height(28.dp))
    }
}

@Composable
private fun MaskCanvas(ed: EditorSession, modifier: Modifier) {
    var cw by remember { mutableFloatStateOf(1f) }
    var chh by remember { mutableFloatStateOf(1f) }
    var scale by remember { mutableFloatStateOf(1f) }
    var off by remember { mutableStateOf(Offset.Zero) }
    var boxPreview by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    val frameImg = remember(ed.frame) { ed.frame?.asImageBitmap() }
    val overlayImg = remember(ed) { ed.overlay.asImageBitmap() }

    fun base() = min(cw / ed.w, chh / ed.h)
    fun baseTl() = Offset((cw - ed.w * base()) / 2f, (chh - ed.h * base()) / 2f)
    fun tl() = baseTl() + off
    fun toEd(p: Offset): Offset { val t = tl(); val k = base() * scale; return Offset((p.x - t.x) / k, (p.y - t.y) / k) }

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { cw = it.width.toFloat(); chh = it.height.toFloat() }
            .pointerInput(ed.tool) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tool = ed.tool
                    val erase = tool == Tool.ERASER
                    val startPos = down.position
                    var last = startPos
                    var multi = false
                    var moved = false
                    var started = false
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            multi = true
                            boxPreview = null
                            val zoom = event.calculateZoom(); val pan = event.calculatePan(); val c = event.calculateCentroid()
                            val ns = (scale * zoom).coerceIn(1f, 10f)
                            val t0 = tl()
                            val newTl = c - (c - t0) * (ns / scale)
                            off = newTl - baseTl() + pan
                            scale = ns
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (!multi) {
                            val ch = event.changes.first()
                            val pos = ch.position
                            if (!moved && (pos - startPos).getDistance() > viewConfiguration.touchSlop) moved = true
                            when (tool) {
                                Tool.BRUSH, Tool.ERASER -> if (moved) {
                                    if (!started) {
                                        ed.beginStroke(); started = true
                                        val p = toEd(startPos); ed.stroke(p.x, p.y, p.x, p.y, erase)
                                    }
                                    val a = toEd(last); val b = toEd(pos)
                                    ed.stroke(a.x, a.y, b.x, b.y, erase)
                                    last = pos
                                    ch.consume()
                                }
                                Tool.SAM_BOX -> if (moved) { boxPreview = toEd(startPos) to toEd(pos); ch.consume() }
                                else -> {}
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (!multi) {
                        when (tool) {
                            Tool.BRUSH, Tool.ERASER -> if (!started) {
                                ed.beginStroke(); val p = toEd(startPos); ed.stroke(p.x, p.y, p.x, p.y, erase)
                            }
                            Tool.SAM_ADD, Tool.SAM_SUB -> if (!moved) {
                                val p = toEd(startPos)
                                if (p.x >= 0 && p.y >= 0 && p.x < ed.w && p.y < ed.h) ed.samPoint(p.x, p.y, tool == Tool.SAM_ADD)
                            }
                            Tool.SAM_BOX -> {
                                boxPreview?.let { (a, b) -> ed.samBox(a.x, a.y, b.x, b.y) }
                                boxPreview = null
                            }
                        }
                    }
                }
            }
    ) {
        val k = base() * scale
        val t = tl()
        val dstSize = IntSize((ed.w * k).roundToInt(), (ed.h * k).roundToInt())
        val dstOff = IntOffset(t.x.roundToInt(), t.y.roundToInt())
        frameImg?.let { drawImage(it, dstOffset = dstOff, dstSize = dstSize) }
        ed.overlayVersion // observe: redraw when the overlay bitmap changes
        drawImage(overlayImg, dstOffset = dstOff, dstSize = dstSize)
        ed.pointsVersion
        for (p in ed.points) {
            drawCircle(if (p[2] > 0.5f) Color(0xFF00E676) else Color(0xFFFF1744), radius = 9f, center = Offset(t.x + p[0] * k, t.y + p[1] * k))
            drawCircle(Color.White, radius = 9f, center = Offset(t.x + p[0] * k, t.y + p[1] * k), style = Stroke(2f))
        }
        val b = ed.box
        val bp = boxPreview
        val rect = when {
            bp != null -> floatArrayOf(minOf(bp.first.x, bp.second.x), minOf(bp.first.y, bp.second.y), maxOf(bp.first.x, bp.second.x), maxOf(bp.first.y, bp.second.y))
            b != null -> b
            else -> null
        }
        if (rect != null) drawRect(Color(0xFF2D7FFF), topLeft = Offset(t.x + rect[0] * k, t.y + rect[1] * k),
            size = Size((rect[2] - rect[0]) * k, (rect[3] - rect[1]) * k), style = Stroke(3f))
    }
}
