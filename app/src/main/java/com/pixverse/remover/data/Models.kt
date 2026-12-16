package com.pixverse.remover.data

import android.net.Uri
import com.pixverse.remover.core.MaskDraft
import com.pixverse.remover.gl.VideoInfo

enum class Status { PENDING, PROCESSING, DONE, FAILED, SKIPPED, NEEDS_MASK, REPLACED, KEPT }
enum class Phase { IDLE, SCANNING, READY, PROCESSING, REVIEW, REPLACING, FINISHED }
enum class MaskMode { TEMPLATE, CUSTOM }

data class VideoItem(
    val id: Int,
    val uri: Uri,
    val name: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val frameCount: Int,
    val durationMs: Long,
    val lastModified: Long,
    val portrait: Boolean,
    val location: Pair<Float, Float>?,
    val status: Status,
    val progress: Float = 0f,
    val outPath: String? = null,
    val message: UiText? = null,
    val accepted: Boolean = true,
    /** true when the video is 3:4 / 4:3 and the built-in PixVerse template applies */
    val templateOk: Boolean = false,
    val mode: MaskMode = MaskMode.TEMPLATE,
    val draft: MaskDraft? = null
) {
    fun info() = VideoInfo(width, height, fps, bitrate, frameCount, location)
    fun runnable() = (status == Status.PENDING || status == Status.FAILED) &&
        ((mode == MaskMode.TEMPLATE && templateOk) || (mode == MaskMode.CUSTOM && draft != null && !draft.isBlank()))
}

data class UiState(
    val phase: Phase = Phase.IDLE,
    val items: List<VideoItem> = emptyList(),
    val hevc: Boolean = false,
    val notice: UiText? = null,
    /** "builtin" or the file name of an installed ONNX inpainting model */
    val engine: String = "builtin"
)
