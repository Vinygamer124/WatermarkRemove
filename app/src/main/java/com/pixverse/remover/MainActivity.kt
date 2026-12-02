package com.pixverse.remover

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.pixverse.remover.data.*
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
    when (s.phase) {
        Phase.REVIEW -> ReviewScreen(vm, s)
        else -> ListScreen(vm, s)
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

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("PixVerse Watermark Remover", style = MaterialTheme.typography.titleLarge)
        Text("Chi xoa video ti le 3:4 va 4:3; ti le khac se bi bo qua.", style = MaterialTheme.typography.bodySmall)
        if (!ignoring) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("De chay ngam on dinh, hay tat toi uu pin cho app.")
                    Button(onClick = {
                        battery.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                    }) { Text("Tat toi uu pin") }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = { tree.launch(null) }) { Text("Chon thu muc") }
            Button(enabled = !busy, onClick = { files.launch(arrayOf("video/*")) }) { Text("Chon nhieu video") }
        }
        if (Storage.hevcSupported()) Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.hevc, onCheckedChange = { vm.setHevc(it) }, enabled = !busy)
            Spacer(Modifier.width(8.dp)); Text("Xuat HEVC (H.265)")
        }
        s.notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val total = s.items.size
        val ok = s.items.count { it.status != Status.SKIPPED }
        Text("$total video · $ok ho tro · ${total - ok} bo qua", style = MaterialTheme.typography.labelMedium)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(s.items, key = { it.id }) { ItemRow(it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.phase == Phase.PROCESSING) {
                Button(onClick = { vm.stop() }) { Text("Dung") }
            } else {
                Button(enabled = !busy && s.items.any { it.status == Status.PENDING || it.status == Status.FAILED }, onClick = {
                    if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.start()
                }) { Text("Bat dau xu ly") }
            }
            if (s.items.any { it.status == Status.DONE } && !busy) OutlinedButton(onClick = { vm.openReview() }) { Text("Xem & xac nhan") }
            if (s.items.isNotEmpty() && !busy) TextButton(onClick = { vm.clearAll() }) { Text("Xoa danh sach") }
        }
        if (s.phase == Phase.FINISHED) Text("Hoan tat.", color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun ItemRow(v: VideoItem) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Text(v.name, maxLines = 1, style = MaterialTheme.typography.bodyMedium)
            val st = when (v.status) {
                Status.PENDING -> "Cho xu ly · ${v.width}×${v.height} · ${if (v.portrait) "3:4" else "4:3"}"
                Status.PROCESSING -> "Dang xu ly ${(v.progress * 100).toInt()}%"
                Status.DONE -> "Da xu ly - cho xac nhan"
                Status.FAILED -> "Loi: ${v.message}"
                Status.SKIPPED -> "Bo qua: ${v.message}"
                Status.REPLACED -> "Da thay the"
                Status.KEPT -> "Giu ban goc"
            }
            Text(st, style = MaterialTheme.typography.bodySmall)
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

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${idx + 1}/${done.size} · ${cur.name}", maxLines = 1)
        Text(if (showOriginal) "Dang xem: BAN GOC" else "Dang xem: DA XOA WATERMARK", style = MaterialTheme.typography.labelLarge)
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
                Text(if (showOriginal) "Xem ban da xoa" else "So sanh ban goc")
            }
            Checkbox(checked = cur.accepted, onCheckedChange = { vm.toggleAccept(cur.id) })
            Text("Thay the video nay")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = idx > 0, onClick = { pos = 0; idx-- }) { Text("Truoc") }
            OutlinedButton(enabled = idx < done.size - 1, onClick = { pos = 0; idx++ }) { Text("Sau") }
            TextButton(onClick = { vm.backToList() }) { Text("Quay lai") }
        }
        Button(modifier = Modifier.fillMaxWidth(), enabled = true, onClick = { vm.confirmReplace() }) {
            Text("Xac nhan: thay the $accepted/${done.size} video goc")
        }
    }
}
