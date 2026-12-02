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
import com.pixverse.remover.gl.WatermarkRemover
import java.io.File
import java.util.concurrent.CancellationException

/** Foreground service: xu ly nen, tiep tuc khi tat man hinh. */
class ProcessingService : Service() {
    @Volatile private var cancelled = false
    private var worker: Thread? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { cancelled = true; return START_NOT_STICKY }
        if (worker?.isAlive == true) return START_NOT_STICKY
        createChannel()
        val n = notif("Dang chuan bi...", 0, true)
        if (Build.VERSION.SDK_INT >= 29)
            ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PixVerseRemover:work").apply { acquire(6 * 3600_000L) }
        cancelled = false
        worker = Thread({ runAll() }, "pv-worker").also { it.start() }
        return START_NOT_STICKY
    }

    private fun runAll() {
        val ctx = applicationContext
        try {
            val items = Repo.state.value.items.filter { it.status == Status.PENDING || it.status == Status.FAILED }
            val hevc = Repo.state.value.hevc
            var done = 0
            for (item in items) {
                if (cancelled) break
                Repo.updateItem(item.id) { it.copy(status = Status.PROCESSING, progress = 0f, message = null) }
                val base = item.name.substringBeforeLast('.', item.name)
                val out = File(Storage.tempDir(ctx), "${item.id}_$base.mp4")
                try {
                    val remover = WatermarkRemover(ctx, { cancelled }) { p ->
                        Repo.updateItem(item.id) { it.copy(progress = p) }
                        updateNotif(item.name, done, items.size, p)
                    }
                    remover.run(item.uri, item.info(), item.portrait, hevc, out)
                    Storage.copyMp4Times(ctx, item.uri, out)
                    if (item.lastModified > 0) out.setLastModified(item.lastModified)
                    Repo.updateItem(item.id) { it.copy(status = Status.DONE, progress = 1f, outPath = out.path) }
                } catch (e: CancellationException) {
                    out.delete()
                    Repo.updateItem(item.id) { it.copy(status = Status.PENDING, progress = 0f) }
                } catch (t: Throwable) {
                    out.delete()
                    Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = t.message ?: t.javaClass.simpleName) }
                }
                done++
            }
        } finally {
            val any = Repo.state.value.items.any { it.status == Status.DONE }
            Repo.update { it.copy(phase = if (any) Phase.REVIEW else Phase.READY, notice = if (cancelled) "Da dung" else null) }
            finishNotif(any)
            try { wake?.release() } catch (_: Throwable) {}
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Xu ly video", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun openIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notif(text: String, pct: Int, indeterminate: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher).setContentTitle("PixVerse Remover")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, pct, indeterminate).setContentIntent(openIntent())
            .addAction(0, "Dung", PendingIntent.getService(this, 1,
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
            .setContentTitle("PixVerse Remover")
            .setContentText(if (any) "Xong! Mo app de xem va xac nhan thay the." else "Da dung")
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
