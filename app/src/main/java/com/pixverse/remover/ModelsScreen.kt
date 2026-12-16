@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.pixverse.remover

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pixverse.remover.ml.ModelStore

@Composable
fun ModelsScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val progress by ModelStore.progress.collectAsStateWithLifecycle()
    val tick = vm.modelInstalledTick
    var target by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.importModel(u, target) }
    BackHandler { vm.showModels = false }

    fun pick(name: String?) { target = name; picker.launch(arrayOf("*/*")) }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.models_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.showModels = false }) { Text(stringResource(R.string.close)) }
        }
        vm.modelMessage?.let { Text(it.get(ctx), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (e in ModelStore.CATALOG) item(key = e.id) {
                val installed = remember(tick, progress) { ModelStore.installed(ctx, e) }
                val busyPct = e.files.mapNotNull { progress[it.name] }.maxOrNull()
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(e.title), style = MaterialTheme.typography.titleSmall)
                        Text(
                            when {
                                busyPct != null -> stringResource(R.string.model_downloading, busyPct)
                                installed -> stringResource(R.string.model_installed)
                                else -> stringResource(R.string.model_not_installed)
                            }, style = MaterialTheme.typography.bodySmall
                        )
                        if (busyPct != null) LinearProgressIndicator(progress = { busyPct / 100f }, modifier = Modifier.fillMaxWidth())
                        if (e.id == "mobilesam") Text(stringResource(R.string.model_sam_import_hint), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!installed && busyPct == null) Button(onClick = { vm.downloadEntry(e) }) { Text(stringResource(R.string.model_download)) }
                            if (installed) OutlinedButton(onClick = { e.files.forEach { vm.deleteModel(it.name) } }) { Text(stringResource(R.string.model_delete)) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (e.id == "mobilesam") {
                                TextButton(onClick = { pick(ModelStore.SAM_ENCODER) }) { Text(stringResource(R.string.import_sam_encoder)) }
                                TextButton(onClick = { pick(ModelStore.SAM_DECODER) }) { Text(stringResource(R.string.import_sam_decoder)) }
                            } else TextButton(onClick = { pick(e.files[0].name) }) { Text(stringResource(R.string.model_import)) }
                        }
                    }
                }
            }
            item(key = "custom") {
                val customs = remember(tick) { ModelStore.installedInpaint(ctx).filter { it.startsWith(ModelStore.CUSTOM_PREFIX) } }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.model_custom), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.model_import_hint), style = MaterialTheme.typography.bodySmall)
                        customs.forEach { n ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(ModelStore.label(ctx, n), modifier = Modifier.weight(1f))
                                TextButton(onClick = { vm.deleteModel(n) }) { Text(stringResource(R.string.model_delete)) }
                            }
                        }
                        Button(onClick = { pick(null) }) { Text(stringResource(R.string.model_import)) }
                    }
                }
            }
        }
    }
}
