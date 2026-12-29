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
    db.stateFile(id).writeText("memory")
    db.snapFile(id).writeText("snapshot")
    db.deleteChat(id)
    assertNull(db.chat(id))
    assertTrue(db.messages(id).isEmpty())
    assertFalse(picture.exists())
    assertFalse(db.stateFile(id).exists())
    assertFalse(db.snapFile(id).exists())
  }

  @Test
  fun `deleting only the memory keeps the text and resets the cache count`() {
    val id = TestData.chat(db, "Trip", messages = arrayOf("user" to "Hi", "assistant" to "Hello"))
    db.updateChat(id, ContentValues().apply { put("n_past", 320) })
    db.stateFile(id).writeBytes(ByteArray(1500))
    assertEquals(1500, db.memoryBytes(id))
    db.deleteMemory(id)
    assertFalse(db.stateFile(id).exists())
    assertEquals(0, db.chat(id)!!.nPast)
    assertEquals(2, db.messages(id).size)
  }

  @Test
  fun `memory files add up, snapshots don't count`() {
    val a = db.newChat("2b", KvChoice.Q4, "")
    val b = db.newChat("2b", KvChoice.Q4, "")
    db.stateFile(a).writeBytes(ByteArray(1000))
    db.stateFile(b).writeBytes(ByteArray(2500))
    db.snapFile(b).writeBytes(ByteArray(9999))
    assertEquals(3500, db.totalMemoryBytes())
    assertEquals(0, db.memoryBytes(b + 1))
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
}
