package io.github.lefevre7.bonsaichat.data

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.testutil.TestData
import io.github.lefevre7.bonsaichat.util.TextFile
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DbTest {
  private val app = TestData.app
  private val db = app.db

  @Test
  fun `a new chat starts at 8K with the chosen model, cache and system prompt`() {
    val id = db.newChat("4b", KvChoice.Q8K_Q4V, "Be brief.")
    val c = db.chat(id)!!
    assertEquals("", c.title)
    assertEquals("4b", c.modelId)
    assertEquals("q8_0" to "q4_0", c.kvK to c.kvV)
    assertEquals(8192, c.nCtx)
    assertFalse(c.think)
    assertEquals("Be brief.", c.system)
    assertEquals(0, c.nPast)
    assertNull(db.chat(id + 100))
  }

  @Test
  fun `every write changes the version screens watch`() {
    val v0 = db.version.value
    val id = db.newChat("2b", KvChoice.Q4, "")
    db.setThink(id, true)
    db.addMessage(Message(0, id, "user", "Hi"))
    assertEquals(v0 + 3, db.version.value)  // newChat, setThink, addMessage (through its chat update)
    assertTrue(db.chat(id)!!.think)
  }

  @Test
  fun `the most recently used chat comes first`() {
    val a = db.newChat("2b", KvChoice.Q4, "")
    Thread.sleep(5)
    val b = db.newChat("2b", KvChoice.Q4, "")
    assertEquals(listOf(b, a), db.chats().map { it.id })
    Thread.sleep(5)
    db.updateChat(a, ContentValues().apply { put("title", "Older chat, used again") })
    assertEquals(listOf(a, b), db.chats().map { it.id })
    assertEquals("Older chat, used again", db.chat(a)!!.title)
  }

  @Test
  fun `messages keep pictures, files, thinking and numbers, in order`() {
    val id = db.newChat("2b", KvChoice.Q4, "")
    db.addMessage(Message(0, id, "user", "Look", images = listOf("/x/a.jpg", "/x/b.jpg"),
                          files = listOf(TextFile("notes.txt", "milk, eggs"), TextFile("scan.pdf", "", "1 page(s) had no text"))))
    db.addMessage(Message(0, id, "assistant", "Two pictures.", thinking = "Count them.", stats = JSONObject().put("written_tokens", 3)))
    db.addMessage(Message(0, id, "note", "Stopped while reading."))
    val ms = db.messages(id)
    assertEquals(listOf("user", "assistant", "note"), ms.map { it.role })
    assertEquals(listOf("/x/a.jpg", "/x/b.jpg"), ms[0].images)
    assertEquals(listOf(TextFile("notes.txt", "milk, eggs"), TextFile("scan.pdf", "", "1 page(s) had no text")), ms[0].files)
    assertNull(ms[0].stats)
    assertEquals("Count them.", ms[1].thinking)
    assertEquals(3, ms[1].stats!!.getInt("written_tokens"))
    assertTrue(db.messages(id + 1).isEmpty())
  }

  @Test
  fun `deleting a chat removes its messages, pictures and memory files`() {
    val id = db.newChat("2b", KvChoice.Q4, "")
    val picture = File(app.filesDir, "images/p.jpg").apply { parentFile!!.mkdirs(); writeText("jpg") }
    db.addMessage(Message(0, id, "user", "Look", images = listOf(picture.path)))
    db.memory.state(id).writeText("memory")
    db.memory.snapshot(id).writeText("snapshot")
    db.deleteChat(id)
    assertNull(db.chat(id))
    assertTrue(db.messages(id).isEmpty())
    assertFalse(picture.exists())
    assertFalse(db.memory.state(id).exists())
    assertFalse(db.memory.snapshot(id).exists())
  }

  @Test
  fun `deleting only the memory keeps the text and resets the cache count`() {
    val id = TestData.chat(db, "Trip", messages = arrayOf("user" to "Hi", "assistant" to "Hello"))
    db.updateChat(id, ContentValues().apply { put("n_past", 320) })
    db.memory.state(id).writeBytes(ByteArray(1500))
    assertEquals(1500, db.memory.bytes(id))
    db.deleteMemory(id)
    assertFalse(db.memory.state(id).exists())
    assertEquals(0, db.chat(id)!!.nPast)
    assertEquals(2, db.messages(id).size)
  }

  @Test
  fun `memory files add up, snapshots don't count`() {
    val a = db.newChat("2b", KvChoice.Q4, "")
    val b = db.newChat("2b", KvChoice.Q4, "")
    db.memory.state(a).writeBytes(ByteArray(1000))
    db.memory.state(b).writeBytes(ByteArray(2500))
    db.memory.snapshot(b).writeBytes(ByteArray(9999))
    assertEquals(3500, db.memory.totalBytes())
    assertEquals(0, db.memory.bytes(b + 1))
  }

  @Test
  fun `damaged JSON in a row reads as empty instead of failing`() {
    val id = db.newChat("2b", KvChoice.Q4, "")
    db.writableDatabase.insert("messages", null, ContentValues().apply {
      put("chat_id", id); put("role", "user"); put("text", "x"); put("images", "not json"); put("files", "{")
      put("stats", "[oops"); put("created", 1L)
    })
    val m = db.messages(id).single()
    assertTrue(m.images.isEmpty())
    assertTrue(m.files.isEmpty())
    assertNull(m.stats)
    assertNotNull(db.chat(id))
  }

  @Test
  fun `a row too big to read (saved by 0_1_x) opens as a note and can still be deleted`() {
    // 0.2.0 and before had no attachment limit: a 1.99 MB file made a 2.1 MB row, which crashed the chat and its Delete.
    val id = TestData.chat(db, "Big")
    val pic = File(app.filesDir, "images/big-chat.jpg").apply { parentFile!!.mkdirs(); writeText("a picture") }
    db.addMessage(Message(0, id, "user", "Summarize this.", images = listOf(pic.path),
                          files = listOf(TextFile("big.txt", "é".repeat(800_000)))))  // 1.6 MB in UTF-8
    db.addMessage(Message(0, id, "assistant", "x".repeat(10)))
    val msgs = db.messages(id)
    assertEquals(listOf(TextFile("attachment", "", Db.TOO_BIG)), msgs[0].files)
    assertEquals("Summarize this.", msgs[0].text)
    assertEquals("x".repeat(10), msgs[1].text)
    db.deleteChat(id)
    assertNull(db.chat(id))
    assertFalse(pic.exists())
  }

  @Test
  fun `whether a chat has a question yet, and every picture in use`() {
    val id = TestData.chat(db, messages = arrayOf("note" to "a note"))
    assertFalse(db.hasUserMessages(id))
    db.addMessage(Message(0, id, "user", "Hi", images = listOf("/a.jpg", "/b.jpg")))
    db.addMessage(Message(0, TestData.chat(db), "user", "Hi", images = listOf("/c.jpg")))
    assertTrue(db.hasUserMessages(id))
    assertEquals(setOf("/a.jpg", "/b.jpg", "/c.jpg"), db.allImagePaths())
  }

  @Test
  fun `deleting from a message on removes it, what follows, and their pictures except the kept ones`() {
    val id = TestData.chat(db)
    val keep = File(app.cacheDir, "keep.jpg").apply { writeText("x") }
    val drop = File(app.cacheDir, "drop.jpg").apply { writeText("x") }
    db.addMessage(Message(0, id, "user", "First"))
    db.addMessage(Message(0, id, "assistant", "One"))
    val edited = db.addMessage(Message(0, id, "user", "Second", images = listOf(keep.path, drop.path)))
    db.addMessage(Message(0, id, "assistant", "Two"))
    assertEquals(2, db.deleteMessagesFrom(id, edited, keepImages = setOf(keep.path)))
    assertEquals(listOf("First", "One"), db.messages(id).map { it.text })
    assertTrue(keep.exists())
    assertFalse(drop.exists())
  }

  @Test
  fun `the memory kept from before the last question is recorded, counted and deleted with the chat`() {
    val id = TestData.chat(db)
    assertNull(db.memory.readPrev(id))
    db.memory.writePrev(id, MemoryFiles.Prev(42, 1234))
    assertEquals(MemoryFiles.Prev(42, 1234), db.memory.readPrev(id))
    db.memory.state(id).writeBytes(ByteArray(10))
    db.memory.prev(id).writeBytes(ByteArray(5))
    assertEquals(15, db.memory.bytes(id))
    assertEquals(15, db.memory.totalBytes())
    db.memory.prevInfo(id).writeText("not json")
    assertNull(db.memory.readPrev(id))  // damaged: treated as none
    db.deleteChat(id)
    assertFalse(db.memory.prev(id).exists() || db.memory.prevInfo(id).exists())
  }

  @Test
  fun `the screens hear when a memory file goes`() {
    // The three-chat rule deleted another chat's .prev after the turn's last write, so a size could stay 20 MB too high (review 2).
    val id = TestData.chat(db)
    db.memory.prev(id).writeBytes(ByteArray(4))
    val before = db.version.value
    db.memory.forgetPrev(id)
    assertTrue(db.version.value > before)
  }

  @Test
  fun `chats with memory files, newest first, and dropping one keeps its size for the screens`() {
    val a = TestData.chat(db)
    val b = TestData.chat(db)
    db.memory.state(a).apply { writeBytes(ByteArray(3)); setLastModified(2_000_000) }
    db.memory.state(b).apply { writeBytes(ByteArray(3)); setLastModified(1_000_000) }
    db.memory.prev(b).writeBytes(ByteArray(2))
    db.memory.writePrev(a, MemoryFiles.Prev(1, 0))
    db.updateChat(b, ContentValues().apply { put("n_past", 77) })
    assertEquals(listOf(a, b), db.memory.withState())
    assertEquals(setOf(a, b), db.memory.withPrev())
    db.memory.drop(b)
    assertEquals(listOf(a), db.memory.withState())
    assertFalse(db.memory.prev(b).exists())
    assertEquals(77, db.chat(b)!!.nPast)
  }
}
