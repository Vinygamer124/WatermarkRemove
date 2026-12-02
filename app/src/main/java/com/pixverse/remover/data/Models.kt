package com.pixverse.remover.data

import android.net.Uri
import com.pixverse.remover.gl.VideoInfo

enum class Status { PENDING, PROCESSING, DONE, FAILED, SKIPPED, REPLACED, KEPT }
enum class Phase { IDLE, SCANNING, READY, PROCESSING, REVIEW, REPLACING, FINISHED }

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
    val message: String? = null,
    val accepted: Boolean = true
) {
    fun info() = VideoInfo(width, height, fps, bitrate, frameCount, location)
}

data class UiState(
    val phase: Phase = Phase.IDLE,
    val items: List<VideoItem> = emptyList(),
    val hevc: Boolean = false,
    val notice: String? = null
)
