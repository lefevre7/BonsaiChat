package io.github.lefevre7.bonsaichat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lefevre7.bonsaichat.BonsaiApp
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.data.Chat
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.engine.MemoryPlan
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatListScreen(app: BonsaiApp, openChat: (Long) -> Unit, openModels: () -> Unit, openSettings: () -> Unit) {
  val dbVersion by app.db.version.collectAsState()
  val modelVersion by app.models.version.collectAsState()
  val settings by app.settings.state.collectAsState()
  val chats = remember(dbVersion) { app.db.chats() }
  val downloaded = remember(modelVersion) { app.models.downloaded() }
  var newChat by remember { mutableStateOf(false) }
  var toDelete by remember { mutableStateOf<Chat?>(null) }

  Scaffold(
    topBar = {
      TopAppBar(title = { Text("Bonsai Chat") }, actions = {
        TextButton(onClick = openModels) { Text("Models") }
        IconButton(onClick = openSettings) { Icon(Icons.Default.Settings, "Settings") }
      })
    },
    floatingActionButton = {
      ExtendedFloatingActionButton(onClick = { if (downloaded.isEmpty()) openModels() else newChat = true },
                                   icon = { Icon(Icons.Default.Add, null) }, text = { Text("New chat") })
    },
  ) { pad ->
    if (chats.isEmpty()) {
      Column(Modifier.padding(pad).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Chat with PrismML's Bonsai 2 on this phone, offline.", style = MaterialTheme.typography.titleMedium)
        Text(if (downloaded.isEmpty()) "First download a model (2B or 4B) on the Models screen. Each comes with its image reader, so chats can include pictures."
             else "Tap New chat to start.")
        if (downloaded.isEmpty()) Button(onClick = openModels) { Text("Download a model") }
      }
    // Room at the bottom so the New chat button doesn't cover the last chat's Delete (in landscape too).
    } else LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 88.dp),
               verticalArrangement = Arrangement.spacedBy(8.dp)) {
      items(chats, key = { it.id }) { chat ->
        Card(Modifier.fillMaxWidth().clickable { openChat(chat.id) }) {
          Row(Modifier.padding(12.dp)) {
            Column(Modifier.weight(1f)) {
              Text(chat.title.ifBlank { "New chat" }, style = MaterialTheme.typography.titleSmall, maxLines = 1)
              val mem = app.db.memoryBytes(chat.id)
              Text("${Catalog.byId(chat.modelId)?.title ?: chat.modelId} · ${chat.nPast} of ${ctxLabel(chat.nCtx)} tokens" +
                     (if (mem > 0) " · memory file ${mem / 1_000_000} MB" else "") +
                     " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(chat.updated)),
                   style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = { toDelete = chat }) { Icon(Icons.Default.Delete, "Delete chat") }
          }
        }
      }
    }
  }

  if (newChat) NewChatDialog(app, downloaded.map { it.id }, settings.lastModel, settings.kv, onDismiss = { newChat = false }) { id ->
    newChat = false
    openChat(id)
  }
  toDelete?.let { chat ->
    AlertDialog(
      onDismissRequest = { toDelete = null },
      title = { Text("Delete this chat?") },
      text = { Text("\"${chat.title.ifBlank { "New chat" }}\", its pictures and its memory file are deleted for good.") },
      confirmButton = { TextButton(onClick = { deleteChat(app, chat.id); toDelete = null }) { Text("Delete") } },
      dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
    )
  }
}

fun ctxLabel(n: Int) = MemoryPlan.label(n)

/** Deletes a chat and its draft; a chat being written is stopped first (owner's answer 8A). */
fun deleteChat(app: BonsaiApp, chatId: Long) {
  app.dropDraft(chatId)
  app.engine.deleteChat(chatId)
}

/** Model picker for a new chat (owner's answer 17): the default is the last model used. */
@Composable
fun NewChatDialog(app: BonsaiApp, ids: List<String>, last: String, defaultKv: KvChoice, onDismiss: () -> Unit, onCreated: (Long) -> Unit) {
  var model by remember { mutableStateOf(if (last in ids) last else ids.lastOrNull() ?: "") }
  var kv by remember { mutableStateOf(defaultKv) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("New chat") },
    text = {
      // Scrolls on short screens and with large text, where the choices don't all fit.
      Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Model", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (id in ids) FilterChip(selected = model == id, onClick = { model = id }, label = { Text(Catalog.byId(id)?.title ?: id) })
        }
        Text("Memory of the chat (KV cache)", style = MaterialTheme.typography.labelLarge)
        for (k in KvChoice.entries) Row {
          FilterChip(selected = kv == k, onClick = { kv = k }, label = { Text(k.label) })
        }
        Text(kv.note, style = MaterialTheme.typography.bodySmall)
        Text("Chats start at 8K tokens and grow to 32K and 100K when they need to, if the phone has the memory.",
             style = MaterialTheme.typography.bodySmall)
      }
    },
    confirmButton = {
      TextButton(enabled = model.isNotEmpty(), onClick = {
        app.settings.update { it.copy(lastModel = model) }
        onCreated(app.db.newChat(model, kv, app.settings.state.value.systemPrompt))
      }) { Text("Start") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
  )
}
