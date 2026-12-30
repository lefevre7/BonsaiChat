package io.github.lefevre7.bonsaichat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.lefevre7.bonsaichat.BonsaiApp
import io.github.lefevre7.bonsaichat.ChatService
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.data.Download
import io.github.lefevre7.bonsaichat.data.ModelFile
import io.github.lefevre7.bonsaichat.data.ModelInfo
import io.github.lefevre7.bonsaichat.util.MemoryInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(app: BonsaiApp, back: () -> Unit) {
  val c = LocalContext.current
  val scope = rememberCoroutineScope()
  val downloads by app.models.downloads.collectAsState()
  val version by app.models.version.collectAsState()
  val settings by app.settings.state.collectAsState()
  var message by remember { mutableStateOf("") }
  var toDelete by remember { mutableStateOf<ModelInfo?>(null) }
  // Free storage: Android may count other apps' caches to answer, which can be slow, so off the main thread.
  val freeMb by produceState<Long?>(null, version) { value = withContext(Dispatchers.IO) { MemoryInfo.freeStorageMb(c) } }
  val saved = rememberSavedToast()
  DisposableEffect(Unit) { onDispose { saved.flush() } }
  val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      message = "Importing…"
      message = withContext(Dispatchers.IO) { app.models.import(uri) }
    }
  }
  fun start(m: ModelInfo, source: String) = scope.launch {
    val need = (m.model.bytes + if (settings.imageReader) m.reader.bytes else 0) / 1_000_000 + 200
    val free = withContext(Dispatchers.IO) { MemoryInfo.freeStorageMb(c) }
    if (free < need) {
      message = "Not enough storage for ${m.title}: needs about $need MB, $free MB free."
      return@launch
    }
    app.models.download(m, settings.imageReader, source,
                        onStart = { ChatService.start(app, "Downloading ${m.title}") },
                        onIdle = { ChatService.idle(app) })
  }

  Scaffold(topBar = {
    TopAppBar(title = { Text("Models") },
              navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
  }) { pad ->
    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
           verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text("PrismML's Ternary Bonsai 2, as published (pinned versions, each file checked by sha256). " +
           "Free storage: ${freeMb?.let { "$it MB" } ?: "…"}.", style = MaterialTheme.typography.bodySmall)
      if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
      for (m in Catalog.models) {
        val key = version  // recompose when files change
        Card(Modifier.fillMaxWidth()) {
          Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(m.title, style = MaterialTheme.typography.titleMedium)
            Text(m.note, style = MaterialTheme.typography.bodySmall)
            for (f in listOf(m.model, m.reader)) {
              // Read here, where the store's version is watched: FileRow alone would keep an old answer.
              FileRow(app, f, downloads[f.name], if (f == m.reader) "Image reader" else "Model", has = app.models.has(f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (!app.models.hasModel(m) || (settings.imageReader && !app.models.has(m.reader))) {
                Button(onClick = { start(m, "") }) { Text("Download from Hugging Face") }
                if (settings.wifiServer.isNotBlank()) OutlinedButton(onClick = { start(m, settings.wifiServer) }) { Text("From the computer on Wi-Fi") }
              }
              if (app.models.hasModel(m) || app.models.has(m.reader)) OutlinedButton(onClick = { toDelete = m }) { Text("Delete") }
            }
          }
        }
      }
      OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import a file from the phone") }
      Text("Import copies a .gguf you already have (for example, downloaded with a browser). It's kept only if it's one of the files above.",
           style = MaterialTheme.typography.bodySmall)
      Text("Computer on Wi-Fi (optional)", style = MaterialTheme.typography.titleSmall)
      var server by remember { mutableStateOf(settings.wifiServer) }
      OutlinedTextField(value = server, onValueChange = {
                          server = it
                          app.settings.update { s -> s.copy(wifiServer = it.trim()) }
                          saved.afterTyping("Wi-Fi computer address")  // owner's answer 10A
                        },
                        label = { Text("Address, e.g. http://192.168.1.10:8765") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
  }
  toDelete?.let { m ->
    AlertDialog(
      onDismissRequest = { toDelete = null },
      title = { Text("Delete ${m.title}?") },
      text = { Text("Frees about ${(m.model.bytes + m.reader.bytes) / 1_000_000} MB. Chats with this model stay, but can't continue until you download it again.") },
      confirmButton = { TextButton(onClick = { app.engine.release(); app.models.delete(m); toDelete = null }) { Text("Delete") } },
      dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun FileRow(app: BonsaiApp, f: ModelFile, d: Download?, label: String, has: Boolean) {
  Column {
    Text("$label: ${f.name} · ${f.bytes / 1_000_000} MB · " + when {
      has -> "on the phone"
      d != null && d.error.isNotEmpty() -> "stopped: ${d.error}"
      d != null && !d.finished -> "downloading ${d.done * 100 / maxOf(1, d.total)}%"
      else -> "not downloaded"
    }, style = MaterialTheme.typography.bodySmall)
    if (!has && d != null && !d.finished && d.error.isEmpty()) {
      LinearProgressIndicator(progress = { d.done.toFloat() / maxOf(1, d.total) }, modifier = Modifier.fillMaxWidth())
      TextButton(onClick = { app.models.cancel(f) }) { Text("Stop") }
    }
  }
}
