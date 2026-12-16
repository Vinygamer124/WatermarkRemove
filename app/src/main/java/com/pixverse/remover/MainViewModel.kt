package com.pixverse.remover

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pixverse.remover.core.MaskDraft
import com.pixverse.remover.data.*
import com.pixverse.remover.ml.MobileSam
import com.pixverse.remover.ml.ModelEntry
import com.pixverse.remover.ml.ModelFile
import com.pixverse.remover.ml.ModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val state = Repo.state
    val grantRequests = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var pendingGrant: List<Pair<VideoItem, Uri>> = emptyList()

    var editor by mutableStateOf<EditorSession?>(null)
        private set
    var showModels by mutableStateOf(false)
    var modelMessage by mutableStateOf<UiText?>(null)
    private var sam: MobileSam? = null

    init {
        val engine = prefs.getString("engine", "builtin") ?: "builtin"
        Repo.update { it.copy(hevc = prefs.getBoolean("hevc", false) && Storage.hevcSupported(), engine = engine) }
    }

    private fun ctx(): Context = getApplication()

    fun setHevc(v: Boolean) {
        prefs.edit().putBoolean("hevc", v).apply()
        Repo.update { it.copy(hevc = v) }
    }

    fun setEngine(id: String) {
        prefs.edit().putString("engine", id).apply()
        Repo.update { it.copy(engine = id, notice = null) }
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
                        notice = if (found.isEmpty()) UiText.res(R.string.notice_no_video) else null)
                }
            } catch (t: Throwable) {
                Repo.update { it.copy(phase = if (it.items.isEmpty()) Phase.IDLE else Phase.READY,
                    notice = UiText.res(R.string.notice_scan_error, t.message ?: t.javaClass.simpleName)) }
            }
        }
    }

    fun start() {
        if (Repo.state.value.items.none { it.runnable() }) return
        Repo.update { it.copy(phase = Phase.PROCESSING, notice = null) }
        ContextCompat.startForegroundService(ctx(), Intent(ctx(), ProcessingService::class.java))
    }

    fun stop() { ctx().startService(Intent(ctx(), ProcessingService::class.java).setAction(ProcessingService.ACTION_STOP)) }

    fun toggleAccept(id: Int) = Repo.updateItem(id) { it.copy(accepted = !it.accepted) }

    fun clearAll() {
        Storage.clearTemp(ctx())
        Repo.update { UiState(hevc = it.hevc, engine = it.engine) }
    }

    fun backToList() { Repo.update { it.copy(phase = Phase.READY) } }
    fun openReview() { Repo.update { it.copy(phase = Phase.REVIEW) } }

    // ------------------------------------------------------------------ mask editor
    fun openEditor(id: Int) {
        val item = Repo.state.value.items.firstOrNull { it.id == id } ?: return
        if (item.status == Status.PROCESSING || item.status == Status.SKIPPED) return
        editor = EditorSession(ctx(), item, viewModelScope) { loadSam() }
    }

    private fun loadSam(): MobileSam? {
        sam?.let { return it }
        if (!ModelStore.samReady(ctx())) return null
        return try {
            MobileSam(ModelStore.file(ctx(), ModelStore.SAM_ENCODER), ModelStore.file(ctx(), ModelStore.SAM_DECODER)).also { sam = it }
        } catch (t: Throwable) { modelMessage = UiText.raw(t.message ?: t.javaClass.simpleName); null }
    }

    /** Save the editor result into the item (and optionally to all similar videos). */
    fun closeEditor(save: Boolean, applyAll: Boolean = false): Int {
        val ed = editor ?: return 0
        editor = null
        if (!save) return 0
        var copied = 0
        if (ed.mode == MaskMode.TEMPLATE) {
            Repo.updateItem(ed.item.id) { it.copy(mode = MaskMode.TEMPLATE, status = if (it.status == Status.NEEDS_MASK) Status.PENDING else it.status) }
            return 0
        }
        val d = ed.finish()
        if (d == null) {
            // empty custom mask: fall back to the template when possible, otherwise ask again
            Repo.updateItem(ed.item.id) {
                if (it.templateOk) it.copy(mode = MaskMode.TEMPLATE, draft = null, status = if (it.status == Status.NEEDS_MASK) Status.PENDING else it.status)
                else it.copy(mode = MaskMode.CUSTOM, draft = null, status = Status.NEEDS_MASK)
            }
            return 0
        }
        Repo.updateItem(ed.item.id) { it.copy(mode = MaskMode.CUSTOM, draft = d, status = Status.PENDING, message = null) }
        if (applyAll) {
            val srcAspect = ed.item.width.toDouble() / ed.item.height
            for (o in Repo.state.value.items) {
                if (o.id == ed.item.id) continue
                if (o.status != Status.PENDING && o.status != Status.NEEDS_MASK && o.status != Status.FAILED) continue
                if (o.width <= 0 || abs(o.width.toDouble() / o.height - srcAspect) > 0.02) continue
                val (ew, eh) = MaskDraft.editSize(o.width, o.height)
                val nd = d.copyResampled(ew, eh)
                Repo.updateItem(o.id) { it.copy(mode = MaskMode.CUSTOM, draft = nd, status = Status.PENDING, message = null) }
                copied++
            }
        }
        return copied
    }

    // ------------------------------------------------------------------ models
    fun downloadEntry(e: ModelEntry) {
        for (f in e.files) if (!ModelStore.has(ctx(), f.name)) downloadFile(f)
    }

    private fun downloadFile(f: ModelFile) {
        if (ModelStore.progress.value.containsKey(f.name)) return
        viewModelScope.launch(Dispatchers.IO) {
            try { ModelStore.download(ctx(), f); resetSam() }
            catch (t: Throwable) { modelMessage = UiText.res(R.string.model_download_error, t.message ?: t.javaClass.simpleName) }
        }
    }

    fun importModel(uri: Uri, targetName: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val name = targetName ?: ModelStore.customNameFor(Storage.displayName(ctx(), uri).first)
                ModelStore.import(ctx(), uri, name)
                resetSam()
                modelMessage = null
            } catch (t: Throwable) { modelMessage = UiText.res(R.string.model_import_error, t.message ?: t.javaClass.simpleName) }
        }
    }

    fun deleteModel(name: String) {
        ModelStore.delete(ctx(), name)
        resetSam()
        if (Repo.state.value.engine == name) setEngine("builtin")
        modelInstalledTick++
    }

    var modelInstalledTick by mutableStateOf(0)
        private set

    private fun resetSam() { try { sam?.close() } catch (_: Throwable) {}; sam = null; modelInstalledTick++ }

    override fun onCleared() { try { sam?.close() } catch (_: Throwable) {}; super.onCleared() }

    // ------------------------------------------------------------------ replace originals
    /** Replace the accepted videos; the rest keep their original. */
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
                    Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = UiText.res(R.string.err_replace, t.message ?: t.javaClass.simpleName)) }
                }
            }
            if (need.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                pendingGrant = need
                val req = MediaStore.createWriteRequest(ctx().contentResolver, need.map { it.second })
                grantRequests.emit(req.intentSender)
            } else {
                need.forEach { (i, _) -> Repo.updateItem(i.id) { it.copy(status = Status.FAILED, message = UiText.res(R.string.err_no_write)) } }
                finish()
            }
        }
    }

    fun onGrantResult(ok: Boolean) {
        val list = pendingGrant; pendingGrant = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            for ((item, media) in list) {
                val tmp = File(item.outPath ?: continue)
                if (!ok) { Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = UiText.res(R.string.err_no_grant)) }; continue }
                try { Storage.overwrite(ctx(), media, tmp); done(item, tmp) }
                catch (t: Throwable) { Repo.updateItem(item.id) { it.copy(status = Status.FAILED, message = UiText.res(R.string.err_replace, t.message ?: t.javaClass.simpleName)) } }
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
