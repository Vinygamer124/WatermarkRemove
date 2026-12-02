package com.pixverse.remover

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pixverse.remover.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val state = Repo.state
    val grantRequests = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var pendingGrant: List<Pair<VideoItem, Uri>> = emptyList()

    init {
        Repo.update { it.copy(hevc = prefs.getBoolean("hevc", false) && Storage.hevcSupported()) }
    }

    private fun ctx(): Context = getApplication()

    fun setHevc(v: Boolean) {
        prefs.edit().putBoolean("hevc", v).apply()
        Repo.update { it.copy(hevc = v) }
    }

    fun addTree(uri: Uri) = scan { Storage.listTree(ctx(), uri) }

    fun addFiles(uris: List<Uri>) = scan {
        uris.map { u -> val (n, m) = Storage.displayName(ctx(), u); Storage.Found(u, n, m) }
    }

    private fun scan(source: () -> List<Storage.Found>) {
        if (Repo.state.value.phase == Phase.PROCESSING) return
        Repo.update { it.copy(phase = Phase.SCANNING, notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val found = source()
                val known = Repo.state.value.items.map { it.uri }.toSet()
                var id = (Repo.state.value.items.maxOfOrNull { it.id } ?: 0) + 1
                val add = found.filter { it.uri !in known }.map { Storage.probe(ctx(), id++, it) }
                Repo.update { s ->
                    s.copy(phase = if (s.items.isEmpty() && add.isEmpty()) Phase.IDLE else Phase.READY,
                        items = s.items + add,
                        notice = if (found.isEmpty()) "Khong tim thay video nao" else null)
                }
            } catch (t: Throwable) {
                Repo.update { it.copy(phase = if (it.items.isEmpty()) Phase.IDLE else Phase.READY, notice = "Loi quet: ${t.message}") }
            }
        }
    }

    fun start() {
        val pending = Repo.state.value.items.any { it.status == Status.PENDING || it.status == Status.FAILED }
        if (!pending) return
        Repo.update { it.copy(phase = Phase.PROCESSING, notice = null) }
        ContextCompat.startForegroundService(ctx(), Intent(ctx(), ProcessingService::class.java))
    }

    fun stop() { ctx().startService(Intent(ctx(), ProcessingService::class.java).setAction(ProcessingService.ACTION_STOP)) }

    fun toggleAccept(id: Int) = Repo.updateItem(id) { it.copy(accepted = !it.accepted) }

    fun clearAll() {
        Storage.clearTemp(ctx())
        Repo.update { UiState(hevc = it.hevc) }
    }

    fun backToList() { Repo.update { it.copy(phase = Phase.READY) } }
    fun openReview() { Repo.update { it.copy(phase = Phase.REVIEW) } }

    /** Thay the cac video da duoc chap nhan; phan con lai giu nguyen ban goc. */
    fun confirmReplace() {
        Repo.update { it.copy(phase = Phase.REPLACING) }
        viewModelScope.launch(Dispatchers.IO) {
            val need = ArrayList<Pair<VideoItem, Uri>>()
            for (item in Repo.state.value.items.filter { it.status == Status.DONE }) {
                val tmp = File(item.outPath ?: continue)
                if (!item.accepted) {
                    tmp.delete(); Repo.updateItem(item.id) { it.copy(status = Status.KEPT, outPath = null) }; continue
                }
                try {
                    Storage.overwrite(ctx(), item.uri, tmp)
                    done(item, tmp)
                } catch (g: Storage.NeedGrant) {
                    need.add(item to g.mediaUri)
                } catch (t: Throwable) {
                    Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = "Thay the loi: ${t.message}") }
                }
            }
            if (need.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                pendingGrant = need
                val req = MediaStore.createWriteRequest(ctx().contentResolver, need.map { it.second })
                grantRequests.emit(req.intentSender)
            } else {
                need.forEach { (i, _) -> Repo.updateItem(i.id) { it.copy(status = Status.FAILED, message = "Khong co quyen ghi") } }
                finish()
            }
        }
    }

    fun onGrantResult(ok: Boolean) {
        val list = pendingGrant; pendingGrant = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            for ((item, media) in list) {
                val tmp = File(item.outPath ?: continue)
                if (!ok) { Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = "Chua cap quyen ghi") }; continue }
                try { Storage.overwrite(ctx(), media, tmp); done(item, tmp) }
                catch (t: Throwable) { Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = "Thay the loi: ${t.message}") } }
            }
            finish()
        }
    }

    private fun done(item: VideoItem, tmp: File) {
        Storage.restoreTimes(ctx(), item.uri, item.lastModified)
        tmp.delete()
        Repo.updateItem(item.id) { it.copy(status = Status.REPLACED, outPath = null, message = null) }
    }

    private fun finish() { Repo.update { it.copy(phase = Phase.FINISHED) } }
}
