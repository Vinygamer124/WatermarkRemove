@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.pixverse.remover

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pixverse.remover.core.AppLocale
import com.pixverse.remover.data.*
import com.pixverse.remover.ml.ModelStore
import kotlinx.coroutines.launch

class OpenTreeRW : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent = super.createIntent(context, input).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
}

class OpenVideosRW : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent = super.createIntent(context, input).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val grantLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        vm.onGrantResult(it.resultCode == RESULT_OK)
    }

    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(AppLocale.wrap(newBase)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                vm.grantRequests.collect { grantLauncher.launch(IntentSenderRequest.Builder(it).build()) }
            }
        }
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App(vm) } } }
    }
}

fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

private fun persist(ctx: Context, uri: Uri) {
    try {
        ctx.contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    } catch (_: Throwable) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
    }
}

@Composable
fun App(vm: MainViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val ed = vm.editor
    when {
        ed != null -> MaskEditorScreen(vm, ed)
        vm.showModels -> ModelsScreen(vm)
        s.phase == Phase.REVIEW -> ReviewScreen(vm, s)
        else -> ListScreen(vm, s)
    }
}

@Composable
fun LanguageMenu() {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(stringResource(R.string.lang_name)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf("" to R.string.lang_system, "en" to -1, "vi" to -2).forEach { (code, res) ->
                DropdownMenuItem(
                    text = { Text(when (res) { -1 -> "English"; -2 -> "Tiếng Việt"; else -> stringResource(res) }) },
                    onClick = {
                        open = false
                        if (AppLocale.get(ctx) != code) { AppLocale.set(ctx, code); ctx.findActivity()?.recreate() }
                    })
            }
        }
    }
}

@Composable
fun ListScreen(vm: MainViewModel, s: UiState) {
    val ctx = LocalContext.current
    val tree = rememberLauncherForActivityResult(OpenTreeRW()) { u -> if (u != null) { persist(ctx, u); vm.addTree(u) } }
    val files = rememberLauncherForActivityResult(OpenVideosRW()) { l -> if (l.isNotEmpty()) { l.forEach { persist(ctx, it) }; vm.addFiles(l) } }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.start() }
    val busy = s.phase == Phase.PROCESSING || s.phase == Phase.SCANNING || s.phase == Phase.REPLACING
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    var ignoring by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    val battery = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        ignoring = pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }
    val tick = vm.modelInstalledTick
    val engines = remember(tick, vm.showModels) { listOf("builtin") + ModelStore.installedInpaint(ctx) }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    LanguageMenu()
                }
                Text(stringResource(R.string.subtitle), style = MaterialTheme.typography.bodySmall)
            }
            if (!ignoring) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.battery_hint))
                        Button(onClick = {
                            battery.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                        }) { Text(stringResource(R.string.battery_btn)) }
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = { tree.launch(null) }) { Text(stringResource(R.string.pick_folder)) }
                    Button(enabled = !busy, onClick = { files.launch(arrayOf("video/*")) }) { Text(stringResource(R.string.pick_videos)) }
                }
            }
            if (Storage.hevcSupported()) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = s.hevc, onCheckedChange = { vm.setHevc(it) }, enabled = !busy)
                    Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.export_hevc))
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.engine_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            TextButton(enabled = !busy, onClick = { vm.showModels = true }) { Text(stringResource(R.string.models_btn)) }
                        }
                        engines.forEach { id ->
                            Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { vm.setEngine(id) }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = s.engine == id, onClick = { vm.setEngine(id) }, enabled = !busy)
                                Text(if (id == "builtin") stringResource(R.string.engine_builtin) else ModelStore.label(ctx, id))
                            }
                        }
                        Text(stringResource(R.string.engine_hint), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            s.notice?.let { n -> item { Text(n.get(ctx), color = MaterialTheme.colorScheme.error) } }
            item {
                val total = s.items.size
                val ready = s.items.count { it.runnable() || it.status == Status.DONE || it.status == Status.PROCESSING }
                val need = s.items.count { it.status == Status.NEEDS_MASK }
                Text(stringResource(R.string.summary_fmt, total, ready, need), style = MaterialTheme.typography.labelMedium)
            }
            items(s.items, key = { it.id }) { v -> ItemRow(v, enabled = !busy) { vm.openEditor(v.id) } }
            if (s.phase == Phase.FINISHED) item { Text(stringResource(R.string.finished), color = MaterialTheme.colorScheme.primary) }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.phase == Phase.PROCESSING) {
                Button(onClick = { vm.stop() }) { Text(stringResource(R.string.stop)) }
            } else {
                Button(enabled = !busy && s.items.any { it.runnable() }, onClick = {
                    if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.start()
                }) { Text(stringResource(R.string.start)) }
            }
            if (s.items.any { it.status == Status.DONE } && !busy) OutlinedButton(onClick = { vm.openReview() }) { Text(stringResource(R.string.review_confirm)) }
            if (s.items.isNotEmpty() && !busy) TextButton(onClick = { vm.clearAll() }) { Text(stringResource(R.string.clear_list)) }
        }
    }
}

@Composable
fun ItemRow(v: VideoItem, enabled: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val canEdit = enabled && v.status != Status.SKIPPED && v.status != Status.PROCESSING && v.status != Status.DONE &&
        v.status != Status.REPLACED && v.status != Status.KEPT
    Card(Modifier.fillMaxWidth().clickable(enabled = canEdit, onClick = onClick)) {
        Column(Modifier.padding(10.dp)) {
            Text(v.name, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
            val st = when (v.status) {
                Status.PENDING -> if (v.mode == MaskMode.TEMPLATE)
                    stringResource(R.string.st_pending_template, v.width, v.height, if (v.portrait) "3:4" else "4:3")
                else stringResource(R.string.st_pending_custom, v.width, v.height)
                Status.PROCESSING -> stringResource(R.string.st_processing, (v.progress * 100).toInt())
                Status.DONE -> stringResource(R.string.st_done)
                Status.FAILED -> stringResource(R.string.st_failed, v.message?.get(ctx) ?: "")
                Status.NEEDS_MASK -> stringResource(R.string.st_needs_mask, v.width, v.height)
                Status.SKIPPED -> stringResource(R.string.st_skipped, v.message?.get(ctx) ?: "")
                Status.REPLACED -> stringResource(R.string.st_replaced)
                Status.KEPT -> stringResource(R.string.st_kept)
            }
            Text(st, style = MaterialTheme.typography.bodySmall)
            if (canEdit) Text(stringResource(R.string.tap_to_edit), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            if (v.status == Status.PROCESSING) LinearProgressIndicator(progress = { v.progress }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun ReviewScreen(vm: MainViewModel, s: UiState) {
    val done = s.items.filter { it.status == Status.DONE }
    if (done.isEmpty()) { LaunchedEffect(Unit) { vm.backToList() }; return }
    var idx by remember { mutableIntStateOf(0) }
    if (idx >= done.size) idx = done.size - 1
    val cur = done[idx]
    var showOriginal by remember(cur.id) { mutableStateOf(false) }
    var pos by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf<VideoView?>(null) }
    val accepted = done.count { it.accepted }
    BackHandler { vm.backToList() }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.review_title, idx + 1, done.size, cur.name), maxLines = 1)
        Text(stringResource(if (showOriginal) R.string.viewing_original else R.string.viewing_cleaned), style = MaterialTheme.typography.labelLarge)
        key(cur.id, showOriginal) {
            AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { c ->
                VideoView(c).also { v ->
                    view = v
                    v.setMediaController(MediaController(c).also { it.setAnchorView(v) })
                    v.setVideoURI(if (showOriginal) cur.uri else Uri.fromFile(java.io.File(cur.outPath!!)))
                    v.setOnPreparedListener { mp -> mp.isLooping = true; v.seekTo(pos); v.start() }
                }
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { pos = view?.currentPosition ?: 0; showOriginal = !showOriginal }) {
                Text(stringResource(if (showOriginal) R.string.see_cleaned else R.string.compare_original))
            }
            Checkbox(checked = cur.accepted, onCheckedChange = { vm.toggleAccept(cur.id) })
            Text(stringResource(R.string.replace_this))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = idx > 0, onClick = { pos = 0; idx-- }) { Text(stringResource(R.string.prev)) }
            OutlinedButton(enabled = idx < done.size - 1, onClick = { pos = 0; idx++ }) { Text(stringResource(R.string.next)) }
            TextButton(onClick = { vm.backToList() }) { Text(stringResource(R.string.back)) }
        }
        Button(modifier = Modifier.fillMaxWidth(), onClick = { vm.confirmReplace() }) {
            Text(stringResource(R.string.confirm_replace, accepted, done.size))
        }
    }
}
