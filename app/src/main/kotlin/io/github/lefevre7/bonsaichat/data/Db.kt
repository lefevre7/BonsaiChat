package io.github.lefevre7.bonsaichat.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.lefevre7.bonsaichat.util.TextFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class Chat(
  val id: Long,
  val title: String,
  val modelId: String,
  val kvK: String,
  val kvV: String,
  val nCtx: Int,
  val think: Boolean,
  val system: String,
  val created: Long,
  val updated: Long,
  val nPast: Int,            // cache cells in use (a picture fills 512), recorded after each turn
)

data class Message(
  val id: Long,
  val chatId: Long,
  val role: String,          // "user", "assistant" or "note"
  val text: String,
  val thinking: String = "",
  val images: List<String> = emptyList(),  // stored picture files
  val files: List<TextFile> = emptyList(), // attached text files (name and text)
  val stats: JSONObject? = null,
  val created: Long = System.currentTimeMillis(),
)

/**
 * Chats and messages in SQLite (Android's own, no extra library). Each chat's model memory
 * (KV cache + linear-attention state) is a file next to the database: chats/<id>.state.
 */
class Db(private val c: Context) : SQLiteOpenHelper(c, "chats.db", null, 1) {
  private val _version = MutableStateFlow(0)
  /** Changes on every write, so screens can reload. */
  val version: StateFlow<Int> = _version

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      "CREATE TABLE chats (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, model TEXT, kv_k TEXT, kv_v TEXT, " +
        "n_ctx INTEGER, think INTEGER, system TEXT, created INTEGER, updated INTEGER, n_past INTEGER)")
    db.execSQL(
      "CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, chat_id INTEGER, role TEXT, text TEXT, " +
        "thinking TEXT, images TEXT, files TEXT, stats TEXT, created INTEGER)")
    db.execSQL("CREATE INDEX messages_chat ON messages(chat_id, id)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

  fun chatsDir() = File(c.filesDir, "chats").apply { mkdirs() }
  fun stateFile(chatId: Long) = File(chatsDir(), "$chatId.state")
  fun snapFile(chatId: Long) = File(chatsDir(), "$chatId.snap")

  /**
   * The chat's memory from before its last question (owner's answer 12B, 2026-12-30): the previous
   * memory file, kept when a turn saves a new one, so editing the last question needs no re-read.
   * [prevInfoFile] says which question it comes before, and the cache cells it holds.
   */
  fun prevFile(chatId: Long) = File(chatsDir(), "$chatId.prev")
  fun prevInfoFile(chatId: Long) = File(chatsDir(), "$chatId.prev.json")

  /** Which question [prevFile] is the memory before, and its cache cells (0: the memory was empty, no file). */
  data class PrevMemory(val messageId: Long, val nPast: Int)

  fun prevMemory(chatId: Long): PrevMemory? = runCatching {
    JSONObject(prevInfoFile(chatId).readText()).let { PrevMemory(it.getLong("message"), it.getInt("n_past")) }
  }.getOrNull()

  fun savePrevMemory(chatId: Long, p: PrevMemory) {
    prevInfoFile(chatId).writeText(JSONObject().put("message", p.messageId).put("n_past", p.nPast).toString())
  }

  /** Forgets the memory from before the last question. */
  fun deletePrevMemory(chatId: Long) {
    prevFile(chatId).delete()
    prevInfoFile(chatId).delete()
  }

  private fun bump() {
    _version.update { it + 1 }  // writes come from the screen and the engine thread
  }

  private fun Cursor.chat() = Chat(
    getLong(0), getString(1) ?: "", getString(2) ?: "", getString(3) ?: "q4_0", getString(4) ?: "q4_0",
    getInt(5), getInt(6) != 0, getString(7) ?: "", getLong(8), getLong(9), getInt(10))

  private val chatCols = "id, title, model, kv_k, kv_v, n_ctx, think, system, created, updated, n_past"

  fun chats(): List<Chat> = readableDatabase.rawQuery("SELECT $chatCols FROM chats ORDER BY updated DESC", null).use { cur ->
    buildList { while (cur.moveToNext()) add(cur.chat()) }
  }

  fun chat(id: Long): Chat? = readableDatabase.rawQuery("SELECT $chatCols FROM chats WHERE id = ?", arrayOf(id.toString())).use { cur ->
    if (cur.moveToFirst()) cur.chat() else null
  }

  fun newChat(modelId: String, kv: KvChoice, system: String, nCtx: Int = 8192): Long {
    val now = System.currentTimeMillis()
    val id = writableDatabase.insert("chats", null, ContentValues().apply {
      put("title", "")
      put("model", modelId)
      put("kv_k", kv.k)
      put("kv_v", kv.v)
      put("n_ctx", nCtx)
      put("think", 0)
      put("system", system)
      put("created", now)
      put("updated", now)
      put("n_past", 0)
    })
    bump()
    return id
  }

  fun updateChat(id: Long, values: ContentValues) {
    values.put("updated", System.currentTimeMillis())
    writableDatabase.update("chats", values, "id = ?", arrayOf(id.toString()))
    bump()
  }

  fun setThink(id: Long, think: Boolean) = updateChat(id, ContentValues().apply { put("think", if (think) 1 else 0) })

  fun deleteChat(id: Long) {
    // Only the picture lists: a row too big to load (0.1.x had no size limit) can still be deleted.
    readableDatabase.rawQuery("SELECT images FROM messages WHERE chat_id = ?", arrayOf(id.toString())).use { cur ->
      while (cur.moveToNext()) strings(cur.getString(0)).forEach { File(it).delete() }
    }
    writableDatabase.delete("messages", "chat_id = ?", arrayOf(id.toString()))
    writableDatabase.delete("chats", "id = ?", arrayOf(id.toString()))
    stateFile(id).delete()
    snapFile(id).delete()
    deletePrevMemory(id)
    bump()
  }

  /**
   * Deletes a message and every message after it (editing a question, owner's answer 12). Their
   * pictures go too, except [keepImages]: the edited question's pictures that are sent again.
   * Returns how many messages went.
   */
  fun deleteMessagesFrom(chatId: Long, messageId: Long, keepImages: Set<String> = emptySet()): Int {
    val args = arrayOf(chatId.toString(), messageId.toString())
    readableDatabase.rawQuery("SELECT images FROM messages WHERE chat_id = ? AND id >= ?", args).use { cur ->
      while (cur.moveToNext()) strings(cur.getString(0)).filter { it !in keepImages }.forEach { File(it).delete() }
    }
    val n = writableDatabase.delete("messages", "chat_id = ? AND id >= ?", args)
    updateChat(chatId, ContentValues())
    return n
  }

  /** Deletes only the chat's model memory; the text stays, and the chat is re-read when opened. */
  fun deleteMemory(id: Long) {
    stateFile(id).delete()
    deletePrevMemory(id)
    updateChat(id, ContentValues().apply { put("n_past", 0) })
  }

  /**
   * A chat's messages, oldest first. A text or file list over [MAX_FIELD_BYTES] (only possible
   * from 0.1.x, which had no attachment limit) reads as a short note instead: Android can't
   * load a row over 2 MB, and the whole chat would fail to open.
   */
  fun messages(chatId: Long): List<Message> =
    readableDatabase.rawQuery(
      "SELECT id, chat_id, role, " +
        "CASE WHEN $TEXT_BYTES > $MAX_FIELD_BYTES THEN NULL ELSE text END, thinking, images, " +
        "CASE WHEN $FILES_BYTES > $MAX_FIELD_BYTES THEN NULL ELSE files END, stats, created, " +
        "$TEXT_BYTES > $MAX_FIELD_BYTES, $FILES_BYTES > $MAX_FIELD_BYTES " +
        "FROM messages WHERE chat_id = ? ORDER BY id",
      arrayOf(chatId.toString())).use { cur ->
      buildList {
        while (cur.moveToNext()) add(Message(
          cur.getLong(0), cur.getLong(1), cur.getString(2) ?: "",
          if (cur.getInt(9) != 0) TOO_BIG else cur.getString(3) ?: "", cur.getString(4) ?: "",
          strings(cur.getString(5)),
          if (cur.getInt(10) != 0) listOf(TextFile("attachment", "", TOO_BIG)) else textFiles(cur.getString(6)),
          cur.getString(7)?.let { runCatching { JSONObject(it) }.getOrNull() }, cur.getLong(8)))
      }
    }

  /** Whether the chat has any user message yet (its first one names the chat). */
  fun hasUserMessages(chatId: Long): Boolean =
    readableDatabase.rawQuery("SELECT 1 FROM messages WHERE chat_id = ? AND role = 'user' LIMIT 1", arrayOf(chatId.toString()))
      .use { it.moveToFirst() }

  fun addMessage(m: Message): Long {
    val id = writableDatabase.insert("messages", null, ContentValues().apply {
      put("chat_id", m.chatId)
      put("role", m.role)
      put("text", m.text)
      put("thinking", m.thinking)
      put("images", JSONArray(m.images).toString())
      put("files", JSONArray(m.files.map { JSONObject().put("name", it.name).put("text", it.text).put("note", it.note) }).toString())
      put("stats", m.stats?.toString())
      put("created", m.created)
    })
    updateChat(m.chatId, ContentValues())
    return id
  }

  /** Every picture a message uses (paths). */
  fun allImagePaths(): Set<String> = readableDatabase.rawQuery("SELECT images FROM messages", null).use { cur ->
    buildSet { while (cur.moveToNext()) addAll(strings(cur.getString(0))) }
  }

  /** A chat's memory files: its memory, and the one from before its last question. */
  fun memoryBytes(chatId: Long): Long = stateFile(chatId).length() + prevFile(chatId).length()
  fun totalMemoryBytes(): Long =
    chatsDir().listFiles()?.filter { it.name.endsWith(".state") || it.name.endsWith(".prev") }?.sumOf { it.length() } ?: 0L

  companion object {
    /** Longest text or file list read back from a row, in UTF-8 bytes (how Android holds it); see [messages]. */
    const val MAX_FIELD_BYTES = 1_500_000
    private const val TEXT_BYTES = "length(CAST(text AS BLOB))"
    private const val FILES_BYTES = "length(CAST(files AS BLOB))"
    const val TOO_BIG = "(too big to show: this message was saved by an older version without a size limit)"
  }

  private fun textFiles(json: String?): List<TextFile> = runCatching {
    JSONArray(json ?: "[]").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { TextFile(it.optString("name"), it.optString("text"), it.optString("note")) } } }
  }.getOrDefault(emptyList())

  private fun strings(json: String?): List<String> =
    runCatching { JSONArray(json ?: "[]").let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
}
