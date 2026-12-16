package com.pixverse.remover.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.pixverse.remover.R
import com.pixverse.remover.core.Mp4TimePatcher
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

object Storage {
    /** App-private temp folder (not the cache dir, so the system does not clear it). */
    fun tempDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, "temp").apply { mkdirs() }
    }

    fun clearTemp(ctx: Context) { tempDir(ctx).listFiles()?.forEach { it.delete() } }

    fun hevcSupported(): Boolean = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { ci ->
            ci.isEncoder && ci.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) }
        }
    } catch (_: Throwable) { false }

    // ------------------------------------------------------------ quet video

    class Found(val uri: Uri, val name: String, val lastModified: Long)

    fun listTree(ctx: Context, tree: Uri): List<Found> {
        val out = ArrayList<Found>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        fun walk(docId: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val name = c.getString(1) ?: "video"; val mime = c.getString(2) ?: ""
                    val mod = if (c.isNull(3)) 0L else c.getLong(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) walk(id)
                    else if (mime.startsWith("video/")) out.add(Found(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, mod))
                }
            }
        }
        walk(rootId)
        return out
    }

    fun displayName(ctx: Context, uri: Uri): Pair<String, Long> {
        var name = "video.mp4"; var mod = 0L
        try {
            ctx.contentResolver.query(uri, arrayOf(
                android.provider.OpenableColumns.DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) mod = c.getLong(1)
                }
            }
        } catch (_: Throwable) {
            try {
                ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.let { name = it }
                }
            } catch (_: Throwable) {}
        }
        return name to mod
    }

    /** Reads video info. Videos are always accepted (except unreadable/rotated/too short); the built-in template only applies to 3:4 / 4:3. */
    fun probe(ctx: Context, id: Int, f: Found): VideoItem {
        fun skipped(msg: UiText, w: Int = 0, h: Int = 0) = VideoItem(
            id, f.uri, f.name, w, h, 0, 0, 0, 0, f.lastModified, false, null, Status.SKIPPED, message = msg
        )
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, f.uri)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return skipped(UiText.res(R.string.err_cant_read))
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return skipped(UiText.res(R.string.err_cant_read))
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (rot != 0) return skipped(UiText.res(R.string.err_rotation, rot), w, h)
            val ratio = w.toDouble() / h
            val portrait = abs(ratio - 0.75) < 0.02
            val landscape = abs(ratio - 4.0 / 3.0) < 0.03
            val templateOk = portrait || landscape
            // count frames + bitrate
            var frames = 0; var fps = 0; var bitrate = 0
            val ex = MediaExtractor()
            try {
                ex.setDataSource(ctx, f.uri, null)
                for (i in 0 until ex.trackCount) {
                    val fm = ex.getTrackFormat(i)
                    if ((fm.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                        ex.selectTrack(i)
                        if (fm.containsKey(MediaFormat.KEY_FRAME_RATE)) fps = try { fm.getInteger(MediaFormat.KEY_FRAME_RATE) } catch (_: Throwable) { fm.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }
                        if (fm.containsKey(MediaFormat.KEY_BIT_RATE)) bitrate = fm.getInteger(MediaFormat.KEY_BIT_RATE)
                        break
                    }
                }
                while (ex.sampleTime >= 0) { frames++; if (!ex.advance()) break }
            } finally { ex.release() }
            if (frames < 2) return skipped(UiText.res(R.string.err_too_short), w, h)
            if (dur > 0 && fps <= 0) fps = Math.round(frames * 1000f / dur)
            if (fps !in 1..120) fps = 24
            if (bitrate <= 0) bitrate = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 4_000_000
            val loc = parseLocation(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            return VideoItem(id, f.uri, f.name, w, h, fps, bitrate, frames, dur, f.lastModified, portrait, loc,
                if (templateOk) Status.PENDING else Status.NEEDS_MASK, templateOk = templateOk,
                mode = if (templateOk) MaskMode.TEMPLATE else MaskMode.CUSTOM)
        } catch (t: Throwable) {
            return skipped(UiText.res(R.string.err_read, t.message ?: t.javaClass.simpleName))
        } finally { try { r.release() } catch (_: Throwable) {} }
    }

    private fun parseLocation(s: String?): Pair<Float, Float>? {
        if (s == null) return null
        val m = Regex("([+-][0-9.]+)([+-][0-9.]+)").find(s) ?: return null
        return try { m.groupValues[1].toFloat() to m.groupValues[2].toFloat() } catch (_: Throwable) { null }
    }

    // ------------------------------------------------------------ thoi gian goc

    /** Chep creation/modification time trong header MP4 goc sang file moi. */
    fun copyMp4Times(ctx: Context, src: Uri, dst: File) {
        try {
            ctx.contentResolver.openFileDescriptor(src, "r")?.use { pfd ->
                val times = RandomAccessFile("/proc/self/fd/${pfd.fd}", "r").use { Mp4TimePatcher.read(it) } ?: return
                RandomAccessFile(dst, "rw").use { Mp4TimePatcher.write(it, times) }
            }
        } catch (_: Throwable) { /* khong bat buoc */ }
    }

    // ------------------------------------------------------------ thay the file goc

    class NeedGrant(val mediaUri: Uri) : Exception()

    /** Ghi de noi dung file goc (cung URI => giu ten + vi tri). */
    fun overwrite(ctx: Context, target: Uri, tmp: File) {
        try {
            val os = ctx.contentResolver.openOutputStream(target, "wt") ?: throw java.io.IOException("Cannot open file for writing")
            os.use { out -> tmp.inputStream().use { it.copyTo(out, 1 shl 16) } }
        } catch (e: SecurityException) {
            throw toGrant(ctx, target) ?: e
        } catch (e: java.io.FileNotFoundException) {
            throw toGrant(ctx, target) ?: e
        }
    }

    private fun toGrant(ctx: Context, uri: Uri): NeedGrant? {
        if (Build.VERSION.SDK_INT < 30) return null
        return try { MediaStore.getMediaUri(ctx, uri)?.let { NeedGrant(it) } } catch (_: Throwable) { null }
    }

    /** Khoi phuc ngay sua/ngay quay goc (best effort). */
    fun restoreTimes(ctx: Context, uri: Uri, lastModified: Long) {
        if (lastModified <= 0) return
        try {
            val media = if (Build.VERSION.SDK_INT >= 29) MediaStore.getMediaUri(ctx, uri) else null
            if (media != null) {
                val cv = ContentValues().apply {
                    put(MediaStore.Video.Media.DATE_MODIFIED, lastModified / 1000)
                    put(MediaStore.Video.Media.DATE_TAKEN, lastModified)
                }
                ctx.contentResolver.update(media, cv, null, null)
            }
        } catch (_: Throwable) {}
        try {
            if (uri.authority == "com.android.externalstorage.documents") {
                val id = DocumentsContract.getDocumentId(uri)
                val parts = id.split(":", limit = 2)
                if (parts.size == 2 && parts[0].equals("primary", true)) {
                    val f = File("/storage/emulated/0/${parts[1]}")
                    if (f.exists()) f.setLastModified(lastModified)
                }
            }
        } catch (_: Throwable) {}
    }
}
