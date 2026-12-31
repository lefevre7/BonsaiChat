package io.github.lefevre7.bonsaichat.ui

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lefevre7.bonsaichat.BonsaiApp
import io.github.lefevre7.bonsaichat.data.AppSettings
import io.github.lefevre7.bonsaichat.data.Chat
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.SpeedMode
import io.github.lefevre7.bonsaichat.data.MemoryFiles
import io.github.lefevre7.bonsaichat.engine.SamplerSettings
import io.github.lefevre7.bonsaichat.util.BigCores
import io.github.lefevre7.bonsaichat.util.MemoryInfo
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What Settings reads from storage and the system: the chats with memory files, free storage,
 * and the phone's cores and memory. Read on a background thread when Settings opens and again
 * whenever the chats change (a turn saved, a chat or a memory file deleted), so none of it holds
 * up the screen.
 */
internal data class SettingsFacts(
  val chats: List<Pair<Chat, Long>>,  // chats with a memory file, and its size in bytes
  val memoryBytes: Long,
  val freeMb: Long,
  val cores: Int,
  val totalMemMb: Long,
  val availMemMb: Long,
)

internal fun settingsFacts(app: BonsaiApp) = SettingsFacts(
  chats = app.db.chats().map { it to app.db.memory.bytes(it.id) }.filter { it.second > 0 },
  memoryBytes = app.db.memory.totalBytes(),
  freeMb = MemoryInfo.freeStorageMb(app),
  cores = BigCores.count,
  totalMemMb = MemoryInfo.totalMb(app),
  availMemMb = MemoryInfo.availableMb(app),
)

/**
 * Settings. Only the part on screen is built (a lazy list), the storage and phone numbers come
 * from a background thread, and each finished change says "<setting> saved" (owner's answers
 * 7A, 8A, 9B, 2026-12-30). logcat (tag BonsaiChat) gives the time to the first frame.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(app: BonsaiApp, openLicenses: () -> Unit = {}, back: () -> Unit) {
  val c = LocalContext.current
  val s by app.settings.state.collectAsState()
  val dbVersion by app.db.version.collectAsState()
  val facts by produceState<SettingsFacts?>(null, dbVersion) { value = withContext(Dispatchers.IO) { settingsFacts(app) } }
  val saved = rememberSavedToast()
  DisposableEffect(Unit) { onDispose { saved.flush() } }  // leaving mid-typing still says it was saved
  val opened = remember { SystemClock.uptimeMillis() }
  LaunchedEffect(Unit) {
    withFrameMillis { }
    Log.i("BonsaiChat", "Settings: first frame after ${SystemClock.uptimeMillis() - opened} ms")
  }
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
  fun change(name: String, now: Boolean, edit: (AppSettings) -> AppSettings) {
    app.settings.update(edit)
    if (now) saved.now(name) else saved.afterTyping(name)
  }
  Scaffold(topBar = {
    TopAppBar(title = { Text("Settings") },
              navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
  }) { pad ->
    LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      section("Speed or memory")
      item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (m in SpeedMode.entries) FilterChip(selected = s.speedMode == m, onClick = { change("Speed or memory", true) { it.copy(speedMode = m) } },
                                                 label = { Text(m.label) })
        }
      }
      item {
        Text("Faster rearranges the model's weights for this phone's CPU when it loads: on a Galaxy S21 FE, 2.8× faster reading and " +
             "1.8× faster writing, for about a quarter more weight memory. Less memory skips that. Auto picks Faster when it fits " +
             "and tells you when it doesn't. Applies the next time a model loads.", style = MaterialTheme.typography.bodySmall)
      }

      section("New chats")
      item { Text("Memory of the chat (KV cache)", style = MaterialTheme.typography.labelLarge) }
      items(KvChoice.entries) { k ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          FilterChip(selected = s.kv == k, onClick = { change("KV cache for new chats", true) { it.copy(kv = k) } }, label = { Text(k.label) })
          Text("  ${k.note}", style = MaterialTheme.typography.bodySmall)
        }
      }
      item { Text("System prompt", style = MaterialTheme.typography.labelLarge) }
      item {
        OutlinedTextField(value = s.systemPrompt, onValueChange = { v -> change("System prompt", false) { it.copy(systemPrompt = v) } },
                          modifier = Modifier.fillMaxWidth().testTag("system prompt"), minLines = 2)
      }

      section("Pictures")
      item {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Switch(checked = s.imageReader, onCheckedChange = { v ->
            change("Read pictures", true) { it.copy(imageReader = v) }
            app.engine.settingsChanged()  // off: the loaded image reader's memory is freed (9A)
          })
          Text("  Read pictures (loads the image reader, about 365 MB, the first time a chat has a picture)")
        }
      }
      item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (t in listOf(512, 1024)) FilterChip(selected = s.imageTokens == t, onClick = { change("Picture detail", true) { it.copy(imageTokens = t) } },
                                                 label = { Text(if (t == 512) "512 tokens per picture (default)" else "1,024 (fine detail, about 4× slower)") })
        }
      }

      section("Answer length")
      item {
        IntSlider("Longest answer, thinking off", s.maxAnswerTokens, 256, 8192, onDone = { saved.now("Longest answer (thinking off)") }) { v ->
          app.settings.update { it.copy(maxAnswerTokens = v) }
        }
      }
      item {
        IntSlider("Longest answer, thinking on", s.maxThinkingTokens, 1024, 16384, onDone = { saved.now("Longest answer (thinking on)") }) { v ->
          app.settings.update { it.copy(maxThinkingTokens = v) }
        }
      }

      samplerEditor("Sampling, thinking off", "thinking off", s.plain, SamplerSettings.PRISM_PLAIN, saved) { v -> app.settings.update { it.copy(plain = v) } }
      samplerEditor("Sampling, thinking on", "thinking on", s.thinking, SamplerSettings.PRISM_THINKING, saved) { v -> app.settings.update { it.copy(thinking = v) } }

      section("Storage")
      val f = facts
      item {
        Text(if (f == null) "Chat memory files: … Free storage: …" else "Chat memory files: ${f.memoryBytes / 1_000_000} MB in all. Free storage: ${f.freeMb} MB.")
      }
      item {
        Text("Only the ${MemoryFiles.KEEP_CHATS} most recently used chats keep a memory file, so they " +
             "continue at once: about 20 MB each with the 2B and 53 MB with the 4B, however short the chat. The chat " +
             "written last also keeps a copy from before its last question, for editing it. Other chats are re-read " +
             "when you continue them.",
             style = MaterialTheme.typography.bodySmall)
      }
      if (f != null && f.freeMb < 1000) item {
        Text("Storage is low. Delete some chats below to free space.", color = MaterialTheme.colorScheme.error)
      }
      items(f?.chats.orEmpty(), key = { it.first.id }) { (chat, bytes) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text("${chat.title.ifBlank { "New chat" }.take(30)}: ${bytes / 1_000_000} MB", modifier = Modifier.weight(1f))
          TextButton(onClick = { toDelete = chat }) { Text("Delete chat") }
        }
      }

      section("This phone")
      item {
        Text(if (f == null) "…" else "${f.cores} fast CPU cores used. Memory: ${f.totalMemMb} MB in all, ${f.availMemMb} MB available now.",
             style = MaterialTheme.typography.bodySmall)
      }
      item {
        Text("Engine: PrismML's llama.cpp (prism-b12397-30256a2), CPU. The GPU (Vulkan) is off: it crashed on the Adreno 660.",
             style = MaterialTheme.typography.bodySmall)
      }

      section("About")
      item {
        Text("Bonsai Chat ${remember { appVersion(c) }}, free and open source under the Apache License 2.0. " +
             "Source code: ${OpenSourceNotices.SOURCE}", style = MaterialTheme.typography.bodySmall)
      }
      item { OutlinedButton(onClick = openLicenses) { Text("Open-source licenses") } }
    }
  }
}

private fun LazyListScope.section(title: String) = item(key = "section $title") {
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    HorizontalDivider()
    Text(title, style = MaterialTheme.typography.titleMedium)
  }
}

@Composable
private fun IntSlider(label: String, value: Int, min: Int, max: Int, onDone: () -> Unit, onChange: (Int) -> Unit) {
  Column {
    Text("$label: $value tokens", style = MaterialTheme.typography.bodyMedium)
    Slider(value = value.toFloat(), onValueChange = { onChange(it.toInt()) }, onValueChangeFinished = onDone,
           valueRange = min.toFloat()..max.toFloat())
  }
}

/** A slider and a number box for each sampler value, plus a reset to PrismML's values. [set] names the set in toasts. */
private fun LazyListScope.samplerEditor(title: String, set: String, v: SamplerSettings, defaults: SamplerSettings, saved: SavedToast,
                                        onChange: (SamplerSettings) -> Unit) {
  section(title)
  item { FloatRow("Temperature", set, v.temperature, 0f, 2f, saved) { onChange(v.copy(temperature = it)) } }
  item { FloatRow("Top-p", set, v.topP, 0f, 1f, saved) { onChange(v.copy(topP = it)) } }
  item { FloatRow("Top-k", set, v.topK.toFloat(), 1f, 100f, saved, whole = true) { onChange(v.copy(topK = it.toInt())) } }
  item { FloatRow("Min-p", set, v.minP, 0f, 1f, saved) { onChange(v.copy(minP = it)) } }
  item { FloatRow("Presence penalty", set, v.presencePenalty, 0f, 2f, saved) { onChange(v.copy(presencePenalty = it)) } }
  item { FloatRow("Repetition penalty", set, v.repetitionPenalty, 1f, 2f, saved) { onChange(v.copy(repetitionPenalty = it)) } }
  item { FloatRow("Penalty window (tokens)", set, v.penaltyLastN.toFloat(), 0f, 256f, saved, whole = true) { onChange(v.copy(penaltyLastN = it.toInt())) } }
  item {
    OutlinedButton(onClick = {
      onChange(defaults)
      saved.now("Sampling ($set)", "Sampling ($set) is back to PrismML's values")
    }) { Text("Reset to PrismML's values") }
  }
}

/** A value as its number box shows it: "20", or "0.70" (with a dot in every language). */
internal fun numberText(value: Float, whole: Boolean) = if (whole) value.toInt().toString() else String.format(Locale.ROOT, "%.2f", value)

/** What was typed, as a number: a dot or a comma for decimals; null while it isn't one yet ("", "-"). */
internal fun parseNumber(text: String): Float? = text.trim().replace(',', '.').toFloatOrNull()

@Composable
private fun FloatRow(label: String, set: String, value: Float, min: Float, max: Float, saved: SavedToast, whole: Boolean = false,
                     onChange: (Float) -> Unit) {
  val name = "${label.removeSuffix(" (tokens)")} ($set)"  // "Penalty window (thinking on)", not "… (tokens) (thinking on)"
  // The box keeps what's being typed ("0." stays "0.", not "0.00"; "5" in a box that stops at 1
  // stays "5") and shows the saved value again when it isn't focused, or when the value changed
  // to something other than what's typed: Reset or the slider while the box still has focus
  // (0.3.1 kept showing the old number then, found in the 0.4.0 live test).
  var text by remember { mutableStateOf(numberText(value, whole)) }
  var focused by remember { mutableStateOf(false) }
  LaunchedEffect(value, focused) {
    if (!focused || parseNumber(text)?.coerceIn(min, max) != value) text = numberText(value, whole)
  }
  Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(label, style = MaterialTheme.typography.bodySmall)
      Slider(value = value.coerceIn(min, max), onValueChange = { onChange(if (whole) Math.round(it).toFloat() else Math.round(it * 100) / 100f) },
             onValueChangeFinished = { saved.now(name) }, valueRange = min..max)
    }
    OutlinedTextField(value = text, onValueChange = {
      text = it
      val f = parseNumber(it)
      if (f == null) saved.cancel(name)  // not a number yet: nothing new is saved, so no toast
      else {
        onChange(f.coerceIn(min, max))
        saved.afterTyping(name)
      }
    }, modifier = Modifier.width(88.dp).testTag("number $name").onFocusChanged { focused = it.isFocused }, singleLine = true,
       keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
  }
}
