package io.github.lefevre7.bonsaichat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lefevre7.bonsaichat.BonsaiApp
import io.github.lefevre7.bonsaichat.data.Chat
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.SpeedMode
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import io.github.lefevre7.bonsaichat.util.BigCores
import io.github.lefevre7.bonsaichat.util.MemoryInfo
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: BonsaiApp, openLicenses: () -> Unit = {}, back: () -> Unit) {
  val c = LocalContext.current
  val s by app.settings.state.collectAsState()
  val dbVersion by app.db.version.collectAsState()
  var toDelete by remember { mutableStateOf<Chat?>(null) }
  toDelete?.let { chat ->
    AlertDialog(
      onDismissRequest = { toDelete = null },
      title = { Text("Delete this chat?") },
      text = { Text("\"${chat.title.ifBlank { "New chat" }}\", its pictures and its memory file are deleted for good.") },
      confirmButton = { TextButton(onClick = { deleteChat(app, chat.id); toDelete = null }) { Text("Delete") } },
      dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
    )
  }
  Scaffold(topBar = {
    TopAppBar(title = { Text("Settings") },
              navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
  }) { pad ->
    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
           verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Section("Speed or memory")
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (m in SpeedMode.entries) FilterChip(selected = s.speedMode == m, onClick = { app.settings.update { it.copy(speedMode = m) } },
                                               label = { Text(m.label) })
      }
      Text("Faster rearranges the model's weights for this phone's CPU when it loads: on a Galaxy S21 FE, 2.8× faster reading and " +
           "1.8× faster writing, for about a quarter more weight memory. Less memory skips that. Auto picks Faster when it fits " +
           "and tells you when it doesn't. Applies the next time a model loads.", style = MaterialTheme.typography.bodySmall)

      Section("New chats")
      Text("Memory of the chat (KV cache)", style = MaterialTheme.typography.labelLarge)
      for (k in KvChoice.entries) Row(verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = s.kv == k, onClick = { app.settings.update { it.copy(kv = k) } }, label = { Text(k.label) })
        Text("  ${k.note}", style = MaterialTheme.typography.bodySmall)
      }
      Text("System prompt", style = MaterialTheme.typography.labelLarge)
      OutlinedTextField(value = s.systemPrompt, onValueChange = { v -> app.settings.update { it.copy(systemPrompt = v) } },
                        modifier = Modifier.fillMaxWidth(), minLines = 2)

      Section("Pictures")
      Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = s.imageReader, onCheckedChange = { v ->
          app.settings.update { it.copy(imageReader = v) }
          app.engine.settingsChanged()  // off: the loaded image reader's memory is freed (9A)
        })
        Text("  Read pictures (loads the image reader, about 365 MB, the first time a chat has a picture)")
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (t in listOf(512, 1024)) FilterChip(selected = s.imageTokens == t, onClick = { app.settings.update { it.copy(imageTokens = t) } },
                                               label = { Text(if (t == 512) "512 tokens per picture (default)" else "1,024 (fine detail, about 4× slower)") })
      }

      Section("Answer length")
      IntSlider("Longest answer, thinking off", s.maxAnswerTokens, 256, 8192) { v -> app.settings.update { it.copy(maxAnswerTokens = v) } }
      IntSlider("Longest answer, thinking on", s.maxThinkingTokens, 1024, 16384) { v -> app.settings.update { it.copy(maxThinkingTokens = v) } }

      Section("Sampling, thinking off")
      SamplerEditor(s.plain, SamplerSettings.PRISM_PLAIN) { v -> app.settings.update { it.copy(plain = v) } }
      Section("Sampling, thinking on")
      SamplerEditor(s.thinking, SamplerSettings.PRISM_THINKING) { v -> app.settings.update { it.copy(thinking = v) } }

      Section("Storage")
      val total = remember(dbVersion) { app.db.totalMemoryBytes() }
      val free = MemoryInfo.freeStorageMb(c)
      Text("Chat memory files: ${total / 1_000_000} MB in all. Free storage: $free MB.")
      if (free < 1000) Text("Storage is low. Delete some chats below to free space.", color = MaterialTheme.colorScheme.error)
      for (chat in remember(dbVersion) { app.db.chats() }) {
        val b = app.db.memoryBytes(chat.id)
        if (b > 0) Row(verticalAlignment = Alignment.CenterVertically) {
          Text("${chat.title.ifBlank { "New chat" }.take(30)}: ${b / 1_000_000} MB", modifier = Modifier.weight(1f))
          TextButton(onClick = { toDelete = chat }) { Text("Delete chat") }
        }
      }

      Section("This phone")
      Text("${BigCores.count} fast CPU cores used. Memory: ${MemoryInfo.totalMb(c)} MB in all, ${MemoryInfo.availableMb(c)} MB available now.",
           style = MaterialTheme.typography.bodySmall)
      Text("Engine: PrismML's llama.cpp (prism-b12397-30256a2), CPU. The GPU (Vulkan) is off: it crashed on the Adreno 660.",
           style = MaterialTheme.typography.bodySmall)

      Section("About")
      Text("Bonsai Chat ${remember { appVersion(c) }}, free and open source under the Apache License 2.0. " +
           "Source code: ${OpenSourceNotices.SOURCE}", style = MaterialTheme.typography.bodySmall)
      OutlinedButton(onClick = openLicenses) { Text("Open-source licenses") }
    }
  }
}

@Composable
private fun Section(title: String) {
  HorizontalDivider()
  Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun IntSlider(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
  Column {
    Text("$label: $value tokens", style = MaterialTheme.typography.bodyMedium)
    Slider(value = value.toFloat(), onValueChange = { onChange(it.toInt()) }, valueRange = min.toFloat()..max.toFloat())
  }
}

/** A slider and a number box for each sampler value, plus a reset to PrismML's values. */
@Composable
private fun SamplerEditor(v: SamplerSettings, defaults: SamplerSettings, onChange: (SamplerSettings) -> Unit) {
  FloatRow("Temperature", v.temperature, 0f, 2f) { onChange(v.copy(temperature = it)) }
  FloatRow("Top-p", v.topP, 0f, 1f) { onChange(v.copy(topP = it)) }
  FloatRow("Top-k", v.topK.toFloat(), 1f, 100f, whole = true) { onChange(v.copy(topK = it.toInt())) }
  FloatRow("Min-p", v.minP, 0f, 1f) { onChange(v.copy(minP = it)) }
  FloatRow("Presence penalty", v.presencePenalty, 0f, 2f) { onChange(v.copy(presencePenalty = it)) }
  FloatRow("Repetition penalty", v.repetitionPenalty, 1f, 2f) { onChange(v.copy(repetitionPenalty = it)) }
  FloatRow("Penalty window (tokens)", v.penaltyLastN.toFloat(), 0f, 256f, whole = true) { onChange(v.copy(penaltyLastN = it.toInt())) }
  OutlinedButton(onClick = { onChange(defaults) }) { Text("Reset to PrismML's values") }
}

/** A value as its number box shows it: "20", or "0.70" (with a dot in every language). */
internal fun numberText(value: Float, whole: Boolean) = if (whole) value.toInt().toString() else String.format(Locale.ROOT, "%.2f", value)

/** What was typed, as a number: a dot or a comma for decimals; null while it isn't one yet ("", "-"). */
internal fun parseNumber(text: String): Float? = text.trim().replace(',', '.').toFloatOrNull()

@Composable
private fun FloatRow(label: String, value: Float, min: Float, max: Float, whole: Boolean = false, onChange: (Float) -> Unit) {
  // The box keeps what's being typed and shows the saved value again only when it isn't focused
  // (the slider moved, or Reset). Rewriting it while typing turned "0." into "0.00".
  var text by remember { mutableStateOf(numberText(value, whole)) }
  var focused by remember { mutableStateOf(false) }
  LaunchedEffect(value, focused) { if (!focused) text = numberText(value, whole) }
  Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(label, style = MaterialTheme.typography.bodySmall)
      Slider(value = value.coerceIn(min, max), onValueChange = { onChange(if (whole) Math.round(it).toFloat() else Math.round(it * 100) / 100f) },
             valueRange = min..max)
    }
    OutlinedTextField(value = text, onValueChange = {
      text = it
      parseNumber(it)?.let { f -> onChange(f.coerceIn(min, max)) }
    }, modifier = Modifier.width(88.dp).onFocusChanged { focused = it.isFocused }, singleLine = true,
       keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
  }
}
