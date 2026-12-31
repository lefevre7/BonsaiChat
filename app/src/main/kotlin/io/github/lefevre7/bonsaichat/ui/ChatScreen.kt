package io.github.lefevre7.bonsaichat.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.lefevre7.bonsaichat.BonsaiApp
import io.github.lefevre7.bonsaichat.data.Catalog
import io.github.lefevre7.bonsaichat.data.Db
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.data.Message
import io.github.lefevre7.bonsaichat.engine.EngineEvent
import io.github.lefevre7.bonsaichat.util.Media
import io.github.lefevre7.bonsaichat.util.MemoryInfo
import io.github.lefevre7.bonsaichat.util.TextFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A chat's composer: its text, pictures, files and picture detail, until it's sent (BonsaiApp keeps one per chat). */
class Draft {
  var text by mutableStateOf("")
  val images = mutableStateListOf<File>()
  val files = mutableStateListOf<TextFile>()
  var fineDetail by mutableStateOf(false)

  /** The question being edited (owner's answer 12B), or null: sending replaces it. */
  var editing by mutableStateOf<Long?>(null)
    private set
  /** The edited question's own pictures: taking one out doesn't delete it until the edit is sent. */
  private var editedImages: Set<File> = emptySet()
  /** What the composer held before editing began; it comes back after the edit is sent or cancelled. */
  private var stash: Stash? = null

  private class Stash(val text: String, val images: List<File>, val files: List<TextFile>, val fineDetail: Boolean)

  /** Characters the message would carry: its text and its files' text. */
  val chars: Int get() = text.length + files.sumOf { it.text.length }

  /** Puts a question back in the composer to edit it. */
  fun startEditing(m: Message) {
    if (editing == null) stash = Stash(text, images.toList(), files.toList(), fineDetail)
    else images.filter { it !in editedImages }.forEach { it.delete() }  // switching edits: drop pictures added to the last one
    editing = m.id
    editedImages = m.images.map(::File).toSet()
    text = if (m.text == Db.TOO_BIG) "" else m.text  // the placeholder for a text too big to load isn't the question
    images.clear()
    images += editedImages
    files.clear()
    files += m.files.filter { it.note != Db.TOO_BIG }
    fineDetail = false
  }

  /** Back to what the composer held before; pictures added while editing are deleted. */
  fun cancelEditing() {
    images.filter { it !in editedImages }.forEach { it.delete() }
    restore()
  }

  /** Takes a picture out; its file goes too, unless it belongs to the question being edited. */
  fun removeImage(f: File) {
    images.remove(f)
    if (f !in editedImages) f.delete()
  }

  /** The message was sent: an edit's earlier draft comes back, otherwise the composer empties. */
  fun sent() = restore()

  fun clear() {
    text = ""
    images.clear()
    files.clear()
    fineDetail = false
  }

  /** Every picture file the draft holds, an earlier draft's included (the chat is being deleted). */
  fun allImages(): List<File> = images.toList() + stash?.images.orEmpty()

  private fun restore() {
    val st = stash
    clear()
    if (st != null) {
      text = st.text
      images += st.images
      files += st.files
      fineDetail = st.fineDetail
    }
    editing = null
    editedImages = emptySet()
    stash = null
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(app: BonsaiApp, chatId: Long, back: () -> Unit, openChat: (Long) -> Unit) {
  val c = LocalContext.current
  val scope = rememberCoroutineScope()
  val dbVersion by app.db.version.collectAsState()
  val chat = remember(dbVersion) { app.db.chat(chatId) }
  val messages = remember(dbVersion) { app.db.messages(chatId) }
  val live by app.engine.live.collectAsState()
  val busyChat by app.engine.busyChat.collectAsState()
  val pendingChats by app.engine.pendingChats.collectAsState()
  val stoppable by app.engine.stoppable.collectAsState()
  val status by app.engine.status.collectAsState()
  val speedNote by app.engine.speedNote.collectAsState()
  val settings by app.settings.state.collectAsState()
  val busyHere = busyChat == chatId
  val pendingHere = chatId in pendingChats  // a turn of this chat runs or waits: no editing until it's done
  val mine = live?.takeIf { it.chatId == chatId }  // the answer being written here, not in another chat
  val draft = remember { app.draft(chatId) }
  var menu by remember { mutableStateOf(false) }
  var attachMenu by remember { mutableStateOf(false) }
  var contextFull by remember { mutableStateOf(false) }
  var details by remember { mutableStateOf<Message?>(null) }
  var askEdit by remember { mutableStateOf<Pair<Message, Int>?>(null) }  // the question to edit, and how many messages follow it
  val snack = remember { SnackbarHostState() }
  val list = rememberLazyListState()

  LaunchedEffect(chatId) {
    app.engine.events.collect { ev ->
      // Snackbars wait their turn in their own coroutines, so the next event isn't held up.
      when (ev) {
        is EngineEvent.ContextFull -> if (ev.chatId == chatId) contextFull = true
        is EngineEvent.Note -> launch { snack.showSnackbar(ev.message) }
        is EngineEvent.Problem -> if (ev.chatId == chatId) launch { snack.showSnackbar(ev.message) }
      }
    }
  }
  // Follow the answer at the very bottom while the list is at the bottom (owner's answer 9A,
  // 2026-12-30). Touching the list stops following; a scroll that ends at the bottom follows again,
  // and so do the ↓ button and sending (owner, 2026-12-30). A chat opens at its bottom. (0.3.1
  // jumped to the top of the last message about 12 times a second, so a long answer couldn't be
  // scrolled down.) Kept when the phone turns.
  var follow by rememberSaveable { mutableStateOf(true) }
  val items = (if (messages.isEmpty() && mine == null) 1 else 0) + messages.size + (if (mine != null) 1 else 0)
  LaunchedEffect(list) {
    // A finger on the list: stop at once, so the next words don't pull it back down mid-drag.
    launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false } }
    // The keyboard or a taller composer makes the list shorter: it stays at the bottom while following
    // (the 0.4.0 live test: otherwise the end of the last answer slipped under the composer).
    launch {
      snapshotFlow { list.layoutInfo.viewportSize.height }.drop(1).collect {
        val n = list.layoutInfo.totalItemsCount
        if (follow && n > 0) list.scrollToEnd(n)
      }
    }
    // After each scroll (a drag, its fling, the ↓ button): at the bottom means follow, anywhere else means don't.
    snapshotFlow { list.isScrollInProgress }.drop(1).collect { scrolling -> if (!scrolling) follow = !list.canScrollForward }
  }
  LaunchedEffect(items, mine?.answer?.length, mine?.thinking?.length) {
    if (follow && items > 0) list.scrollToEnd(items)
  }

  fun addImages(uris: List<Uri>, after: () -> Unit = {}) = scope.launch {
    for (u in uris) {
      if (draft.images.size >= 4) {
        snack.showSnackbar("Up to 4 pictures per message.")
        break
      }
      withContext(Dispatchers.IO) { Media.importImage(c, u) }?.let { draft.images += it }
    }
    after()
  }
  val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { addImages(it) }
  // Saved across Android rebuilding the screen: the camera app may take long enough for that.
  var cameraPath by rememberSaveable { mutableStateOf("") }
  val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
    val f = File(cameraPath)
    if (ok && cameraPath.isNotEmpty()) addImages(listOf(Uri.fromFile(f))) { f.delete() }  // copied into the app: the photo goes
    else f.delete()
  }
  val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      val tf = withContext(Dispatchers.IO) { Media.readTextFile(c, uri) }
      if (tf == null) snack.showSnackbar("Couldn't read that file.")
      else {
        draft.files += tf
        if (tf.note.isNotEmpty()) snack.showSnackbar(tf.note)
      }
    }
  }

  if (chat == null) {  // deleted
    LaunchedEffect(Unit) { back() }
    return
  }
  val model = Catalog.byId(chat.modelId)

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(chat.title.ifBlank { "New chat" }, maxLines = 1, style = MaterialTheme.typography.titleMedium)
            Text("${model?.title ?: chat.modelId} · ${KvChoice.of(chat.kvK, chat.kvV).label} cache · ${chat.nPast} of ${ctxLabel(chat.nCtx)} tokens",
                 style = MaterialTheme.typography.bodySmall)
          }
        },
        navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        actions = {
          IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
          DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Continue in a new chat with a summary") },
                             enabled = messages.any { (it.role == "user" || it.role == "assistant") && it.text.isNotBlank() },
                             onClick = {
                               menu = false
                               app.engine.summarizeToNewChat(chatId) { id -> scope.launch { openChat(id) } }
                             })
            DropdownMenuItem(text = { Text("Delete this chat's memory file (keeps the text)") }, onClick = {
              menu = false
              app.engine.deleteMemory(chatId)
            })
          }
        },
      )
    },
    snackbarHost = { SnackbarHost(snack) },
  ) { pad ->
    Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
      if (chat.nCtx > 0) LinearProgressIndicator(progress = { (chat.nPast.toFloat() / chat.nCtx).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
      Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                   verticalArrangement = Arrangement.spacedBy(10.dp)) {
          if (messages.isEmpty() && mine == null) item {
            Text("Ask anything, or attach pictures or files with +. Answers are written on this phone; nothing leaves it.",
                 style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(8.dp))
          }
          items(messages, key = { it.id }) { m ->
            MessageBubble(m, onDetails = { details = m }, editEnabled = !pendingHere, onEdit = {
              // Editing replaces this question and deletes what follows it: say so first (13A).
              val after = messages.count { it.id > m.id }
              if (after == 0) draft.startEditing(m) else askEdit = m to after
            })
          }
          mine?.let { l ->
            item(key = "live") {
              MessageBubble(Message(-1, chatId, "assistant", l.answer, l.thinking), liveTokS = l.tokS, onDetails = {})
            }
          }
        }
        if (list.canScrollForward) {
          SmallFloatingActionButton(onClick = {
            follow = true
            scope.launch { list.scrollToEnd(items) }
          }, modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)) { Icon(Icons.Default.KeyboardArrowDown, "Scroll to the bottom") }
        }
      }
      if (busyHere && status.isNotEmpty()) {
        val speed = mine?.takeIf { it.tokS > 0 && status.startsWith("Writing") }
        Text(status + (speed?.let { " %.1f tokens/s".format(it.tokS) } ?: ""),
             style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
      } else if (busyChat >= 0 && !busyHere) {
        // Says what applies (owner, 2026-12-31): a question here waits, or one sent now would.
        Text(if (pendingHere) "Waiting: another chat is writing." else "Another chat is writing; a question sent here waits for it.",
             style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
      }
      if (draft.editing != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
          Text("Editing your message", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
               modifier = Modifier.weight(1f))
          TextButton(onClick = { draft.cancelEditing() }) { Text("Cancel editing") }
        }
      }
      // Attachments
      if (draft.images.isNotEmpty() || draft.files.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (f in draft.images) Box {
            val bmp = remember(f) { Media.thumbnail(f, 160) }
            bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(64.dp), contentScale = ContentScale.Crop) }
            IconButton(onClick = { draft.removeImage(f) }, modifier = Modifier.size(24.dp).align(Alignment.TopEnd)
              .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))) { Icon(Icons.Default.Close, "Remove") }
          }
          for (f in draft.files) FilterChip(selected = true, onClick = { draft.files.remove(f) },
                                            label = { Text("${f.name} (${charsLabel(f.text.length)}) ✕") })
        }
      }
      Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = chat.think, onClick = { app.db.setThink(chatId, !chat.think) }, label = { Text("Think") })
        // Fine detail only means something when Settings' picture detail is below 1,024.
        if (draft.images.isNotEmpty() && settings.imageTokens < 1024) {
          FilterChip(selected = draft.fineDetail, onClick = { draft.fineDetail = !draft.fineDetail },
                     label = { Text(if (draft.fineDetail) "Fine detail (1,024)" else "Detail ${settings.imageTokens}") })
        }
        if (!settings.imageReader && draft.images.isNotEmpty()) Text("Image reading is off in Settings", style = MaterialTheme.typography.bodySmall)
      }
      Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
          IconButton(onClick = { attachMenu = true }) { Icon(Icons.Default.Add, "Attach") }
          DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
            DropdownMenuItem(text = { Text("Pictures") }, onClick = {
              attachMenu = false
              pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            })
            DropdownMenuItem(text = { Text("Camera") }, onClick = {
              attachMenu = false
              val f = File(File(c.cacheDir, "camera").apply { mkdirs() }, "photo-${System.currentTimeMillis()}.jpg")
              cameraPath = f.path
              takePicture.launch(FileProvider.getUriForFile(c, "${c.packageName}.files", f))
            })
            DropdownMenuItem(text = { Text("Text or PDF file") }, onClick = {
              attachMenu = false
              pickFile.launch(arrayOf("text/*", "application/pdf", "application/json", "application/xml"))
            })
          }
        }
        OutlinedTextField(value = draft.text, onValueChange = { draft.text = it }, modifier = Modifier.weight(1f),
                          placeholder = { Text("Message") }, maxLines = 6)
        // Stop while it can stop something: not while the model loads or the turn is saved (3A).
        if (busyHere && stoppable) {
          OutlinedButton(onClick = { app.engine.stop() }, modifier = Modifier.padding(start = 6.dp)) { Text("Stop") }
        } else {
          FilledIconButton(
            enabled = (draft.text.isNotBlank() || draft.images.isNotEmpty() || draft.files.isNotEmpty()) && model != null && app.models.hasModel(model),
            onClick = {
              if (draft.chars > Media.MAX_MESSAGE_CHARS) {
                scope.launch {
                  snack.showSnackbar("This message is too long: ${"%,d".format(draft.chars)} characters, and one message can carry " +
                    "${"%,d".format(Media.MAX_MESSAGE_CHARS)} (about 90K tokens). Remove a file or shorten it.")
                }
              } else {
                follow = true  // sending goes to the bottom and follows the answer (owner, 2026-12-30)
                val editing = draft.editing
                if (editing != null) {
                  app.engine.editAndSend(chatId, editing, draft.text.trim(), draft.images.toList(), draft.files.toList(), draft.fineDetail)
                } else app.engine.send(chatId, draft.text.trim(), draft.images.toList(), draft.files.toList(), draft.fineDetail)
                draft.sent()
              }
            },
            modifier = Modifier.padding(start = 6.dp),
          ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
      }
    }
  }

  if (contextFull) AlertDialog(
    onDismissRequest = { contextFull = false },
    title = { Text("This chat is full") },
    text = { Text("It holds ${ctxLabel(chat.nCtx)} tokens and can't grow further on this phone right now. Continue in a new chat that starts with a summary of this one?") },
    confirmButton = { TextButton(onClick = {
      contextFull = false
      app.engine.summarizeToNewChat(chatId) { id -> scope.launch { openChat(id) } }
    }) { Text("New chat with a summary") } },
    dismissButton = { TextButton(onClick = { contextFull = false }) { Text("Not now") } },
  )
  askEdit?.let { (m, after) ->
    AlertDialog(
      onDismissRequest = { askEdit = null },
      title = { Text("Edit this message?") },
      text = {
        Text("Sending the edited message deletes " + (if (after == 1) "the message after it." else "the $after messages after it.") +
             (if (pendingHere) " Wait until this chat's answer is done." else ""))
      },
      // Checked again here: a question sent in the meantime would be deleted without being counted.
      confirmButton = { TextButton(enabled = !pendingHere, onClick = { draft.startEditing(m); askEdit = null }) { Text("Edit") } },
      dismissButton = { TextButton(onClick = { askEdit = null }) { Text("Cancel") } },
    )
  }
  details?.let { m ->
    AlertDialog(
      onDismissRequest = { details = null },
      title = { Text("About this answer") },
      text = { Text(detailText(m, speedNote) + "\nThis app now uses ${MemoryInfo.appPssMb()} MB; the phone has ${MemoryInfo.availableMb(c)} MB available.") },
      confirmButton = { TextButton(onClick = { copyText(c, m.text); details = null }) { Text("Copy answer") } },
      dismissButton = { TextButton(onClick = { details = null }) { Text("Close") } },
    )
  }
}

private fun detailText(m: Message, speedNote: String): String {
  val s = m.stats ?: return "No numbers for this message."
  return buildString {
    appendLine("Read ${s.optInt("read_tokens")} tokens at %.1f tokens/s".format(s.optDouble("read_tok_s")))
    appendLine("Wrote ${s.optInt("written_tokens")} tokens at %.1f tokens/s".format(s.optDouble("write_tok_s")))
    appendLine("First token after %.1f s".format(s.optDouble("first_token_s")))
    appendLine("Context: ${s.optInt("context_used")} of ${s.optInt("context_size")} tokens")
    appendLine("Cache: ${s.optString("kv")}; mode: ${s.optString("speed_mode")}")
    if (s.optInt("images") > 0) appendLine("Pictures: ${s.optInt("images")} at ${s.optInt("image_tokens")} tokens each")
    appendLine("App memory after the answer: ${s.optLong("app_memory_mb")} MB")
    if (s.optBoolean("hit_limit")) appendLine("Stopped at the answer length limit (Settings).")
    if (speedNote.isNotEmpty()) appendLine("Now: $speedNote")
  }
}

@Composable
private fun MessageBubble(m: Message, liveTokS: Double = 0.0, onDetails: () -> Unit, editEnabled: Boolean = false, onEdit: () -> Unit = {}) {
  val c = LocalContext.current
  when (m.role) {
    "user" -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
      Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
           modifier = Modifier.padding(start = 40.dp)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          if (m.images.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (p in m.images) {
              val bmp = remember(p) { Media.thumbnail(File(p), 200) }
              bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(72.dp), contentScale = ContentScale.Crop) }
            }
          }
          for (f in m.files) Text("📄 ${f.name}", style = MaterialTheme.typography.bodySmall)
          if (m.text.isNotEmpty()) SelectionContainer { Text(m.text) }
        }
      }
      // Copy and Edit, like an answer's Copy (owner's answer 11A); Edit waits while this chat writes or has a question waiting (14A).
      Row {
        if (m.text.isNotEmpty()) TextButton(onClick = { copyText(c, m.text) }) { Text("Copy") }
        TextButton(onClick = onEdit, enabled = editEnabled) { Text("Edit") }
      }
    }
    "note" -> Markdown(m.text, Modifier.padding(horizontal = 8.dp), MaterialTheme.typography.bodySmall,
                       MaterialTheme.colorScheme.secondary)
    else -> Column(Modifier.fillMaxWidth().clickable { onDetails() }) {
      var showThinking by remember { mutableStateOf(false) }
      if (m.thinking.isNotEmpty()) {
        TextButton(onClick = { showThinking = !showThinking }) {
          Text(if (showThinking) "Hide thinking" else "Show thinking (${m.thinking.length / 4} tokens or so)")
        }
        if (showThinking) Text(m.thinking, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
      }
      Markdown(m.text)
      m.stats?.let { s ->
        Text("${s.optInt("written_tokens")} tokens · read %.0f/s · wrote %.1f/s · first token %.1f s · ${s.optInt("context_used")}/${ctxLabel(s.optInt("context_size"))}".format(
          s.optDouble("read_tok_s"), s.optDouble("write_tok_s"), s.optDouble("first_token_s")),
          style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
      }
      if (m.id >= 0) TextButton(onClick = { copyText(c, m.text) }) { Text("Copy") }
    }
  }
}

/** Scrolls to the very end of the last of [items] items, however tall it is. */
internal suspend fun LazyListState.scrollToEnd(items: Int) {
  scrollToItem(items - 1)
  scrollBy(1_000_000f)  // past the last item's top to its end; the list stops at its own end
}

/** "800 chars" or "3K chars": a file's size in the composer. */
internal fun charsLabel(n: Int) = if (n < 1000) "$n chars" else "${n / 1000}K chars"
