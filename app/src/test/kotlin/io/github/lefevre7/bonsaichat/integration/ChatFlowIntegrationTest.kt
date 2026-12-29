package io.github.lefevre7.bonsaichat.integration

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lefevre7.bonsaichat.data.KvChoice
import io.github.lefevre7.bonsaichat.engine.ChatFormat
import io.github.lefevre7.bonsaichat.testutil.FakeLlm
import io.github.lefevre7.bonsaichat.testutil.TestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A chat's whole life with the app's real parts (database, settings, model store, engine
 * manager, memory files on disk) and only the engine faked: no mocks.
 */
@RunWith(AndroidJUnit4::class)
class ChatFlowIntegrationTest {
  private val app = TestData.app
  private val db = app.db
  private val sys = ChatFormat.DEFAULT_SYSTEM

  @Test
  fun `chat, restart, lose the memory file, summarize`() {
    TestData.fakeDownload(app.models, TestData.twoB)
    app.settings.update { it.copy(kv = KvChoice.Q8K_Q4V) }
    val s = app.settings.state.value
    val id = db.newChat("2b", s.kv, s.systemPrompt)

    // Two turns.
    val engine1 = FakeLlm()
    val m1 = TestData.engineManager(engine1)
    engine1.reply = "900"
    m1.send(id, "What is 36 x 25?", emptyList(), emptyList(), false)
    engine1.reply = "1000"
    m1.send(id, "Add 100.", emptyList(), emptyList(), false)
    assertEquals("context 8192 q8_0/q4_0", engine1.calls[1])
    val afterTwo = ChatFormat.userTurn(sys, true, "What is 36 x 25?") + ChatFormat.historyTurn("900") +
      ChatFormat.userTurn(sys, false, "Add 100.") + ChatFormat.historyTurn("1000")
    assertEquals(afterTwo, engine1.memory.toString())
    assertTrue(db.stateFile(id).readText().endsWith(afterTwo))
    assertEquals(listOf("What is 36 x 25?", "900", "Add 100.", "1000"), db.messages(id).map { it.text })

    // The app restarts: a new engine loads the memory file and goes on.
    val engine2 = FakeLlm("999")
    val m2 = TestData.engineManager(engine2)
    m2.send(id, "Minus 1?", emptyList(), emptyList(), false)
    assertEquals(afterTwo + ChatFormat.userTurn(sys, false, "Minus 1?") + ChatFormat.historyTurn("999"), engine2.memory.toString())
    assertFalse(engine2.calls.contains("clear"))

    // The memory file is deleted to save space: the chat is re-read from its messages, in order.
    db.deleteMemory(id)
    m2.forgetChat(id)
    engine2.reply = "998"
    m2.send(id, "Minus 1 again?", emptyList(), emptyList(), false)
    assertEquals(
      afterTwo + ChatFormat.userTurn(sys, false, "Minus 1?") + ChatFormat.historyTurn("999") +
        ChatFormat.userTurn(sys, false, "Minus 1 again?") + ChatFormat.historyTurn("998"),
      engine2.memory.toString(),
    )
    assertEquals(engine2.nTokens, db.chat(id)!!.nPast)

    // Continue in a new chat with a summary.
    engine2.reply = "The user did some arithmetic."
    var created = -1L
    m2.summarizeToNewChat(id) { created = it }
    val c = db.chat(created)!!
    assertEquals("Continued: What is 36 x 25?", c.title)
    assertEquals("q8_0" to "q4_0", c.kvK to c.kvV)
    assertTrue(c.system.endsWith("The user did some arithmetic."))
    assertEquals(2, db.chats().size)

    // Deleting the first chat leaves the new one.
    app.db.deleteChat(id)
    assertFalse(db.stateFile(id).exists())
    assertEquals(listOf(created), db.chats().map { it.id })
  }
}
