package com.pixverse.remover.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.pixverse.remover.MainActivity
import com.pixverse.remover.R
import com.pixverse.remover.core.AppLocale
import com.pixverse.remover.gl.CustomMaskSource
import com.pixverse.remover.gl.MaskSpec
import com.pixverse.remover.gl.OnnxVideoProcessor
import com.pixverse.remover.gl.TemplateMaskSource
import com.pixverse.remover.gl.WatermarkRemover
import com.pixverse.remover.ml.InpaintModel
import com.pixverse.remover.ml.ModelStore
import java.io.File
import java.util.concurrent.CancellationException

/** Foreground service: processes in the background and keeps running with the screen off. */
class ProcessingService : Service() {
    @Volatile private var cancelled = false
    private var worker: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private lateinit var lc: Context   // localized context

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { cancelled = true; return START_NOT_STICKY }
        if (worker?.isAlive == true) return START_NOT_STICKY
        lc = AppLocale.wrap(applicationContext)
        createChannel()
        val n = notif(lc.getString(R.string.svc_preparing), 0, true)
        if (Build.VERSION.SDK_INT >= 29)
            ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatermarkRemove:work").apply { acquire(6 * 3600_000L) }
        cancelled = false
        worker = Thread({ runAll() }, "wm-worker").also { it.start() }
        return START_NOT_STICKY
    }

    private fun runAll() {
        val ctx = applicationContext
        var model: InpaintModel? = null
        try {
            val st = Repo.state.value
            val items = st.items.filter { it.runnable() }
            val hevc = st.hevc
            if (st.engine != "builtin") {
                if (!ModelStore.has(ctx, st.engine)) {
                    Repo.update { it.copy(notice = UiText.res(R.string.notice_model_missing)) }
                    return
                }
                model = try {
                    InpaintModel(ctx, ModelStore.file(ctx, st.engine), ctx.getSharedPreferences("settings", Context.MODE_PRIVATE))
                } catch (t: Throwable) {
                    Repo.update { it.copy(notice = UiText.raw(t.message ?: t.javaClass.simpleName)) }
                    return
                }
            }
            var done = 0
            for (item in items) {
                if (cancelled) break
                Repo.updateItem(item.id) { it.copy(status = Status.PROCESSING, progress = 0f, message = null) }
                val base = item.name.substringBeforeLast('.', item.name)
                val out = File(Storage.tempDir(ctx), "${item.id}_$base.mp4")
                try {
                    val onP: (Float) -> Unit = { p ->
                        Repo.updateItem(item.id) { it.copy(progress = p) }
                        updateNotif(item.name, done, items.size, p)
                    }
                    val custom = if (item.mode == MaskMode.CUSTOM) item.draft?.let { it.hard() to (it.w to it.h) } else null
                    if (model == null) {
                        val spec = custom?.let { (m, wh) -> MaskSpec.fromCustom(wh.first, wh.second, m) }
                        if (item.mode == MaskMode.CUSTOM && spec == null) throw IllegalStateException(lc.getString(R.string.err_empty_mask))
                        WatermarkRemover(ctx, { cancelled }, onP).run(item.uri, item.info(), item.portrait, hevc, out, spec)
                    } else {
                        val source = if (custom != null) CustomMaskSource(custom.second.first, custom.second.second, custom.first)
                        else TemplateMaskSource(MaskSpec.load(ctx, item.portrait))
                        OnnxVideoProcessor(ctx, model, { cancelled }, onP).run(item.uri, item.info(), hevc, out, source)
                    }
                    Storage.copyMp4Times(ctx, item.uri, out)
                    if (item.lastModified > 0) out.setLastModified(item.lastModified)
                    Repo.updateItem(item.id) { it.copy(status = Status.DONE, progress = 1f, outPath = out.path) }
                } catch (e: CancellationException) {
                    out.delete()
                    Repo.updateItem(item.id) { it.copy(status = Status.PENDING, progress = 0f) }
                } catch (t: Throwable) {
                    out.delete()
                    Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = UiText.raw(t.message ?: t.javaClass.simpleName)) }
                }
                done++
            }
        } finally {
            try { model?.close() } catch (_: Throwable) {}
            val any = Repo.state.value.items.any { it.status == Status.DONE }
            Repo.update { it.copy(phase = if (any) Phase.REVIEW else Phase.READY, notice = if (cancelled) UiText.res(R.string.notice_stopped) else it.notice) }
            finishNotif(any)
            try { wake?.release() } catch (_: Throwable) {}
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, lc.getString(R.string.svc_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun openIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notif(text: String, pct: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher).setContentTitle(lc.getString(R.string.app_name))
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, pct, indeterminate).setContentIntent(openIntent())
            .addAction(0, lc.getString(R.string.stop), PendingIntent.getService(this, 1,
                Intent(this, ProcessingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
            .build()

    private var lastNotif = 0L
    private fun updateNotif(name: String, done: Int, total: Int, p: Float) {
        val now = System.currentTimeMillis()
        if (now - lastNotif < 1000) return
        lastNotif = now
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, notif("${done + 1}/$total · $name", (p * 100).toInt(), false))
    }

    private fun finishNotif(any: Boolean) {
        val n = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(lc.getString(R.string.app_name))
            .setContentText(lc.getString(if (any) R.string.svc_done else R.string.svc_stopped))
            .setAutoCancel(true).setContentIntent(openIntent()).build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
    }

    override fun onDestroy() { cancelled = true; super.onDestroy() }

    companion object {
        const val ACTION_STOP = "com.pixverse.remover.STOP"
        private const val CHANNEL = "work"
        private const val NOTIF_ID = 41
    }
}
